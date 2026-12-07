/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.inlayhint;

import com.intellij.codeInsight.hints.declarative.CollapseState;
import com.intellij.codeInsight.hints.declarative.CollapsiblePresentationTreeBuilder;
import com.intellij.codeInsight.hints.declarative.HintFormat;
import com.intellij.codeInsight.hints.declarative.InlayActionData;
import com.intellij.codeInsight.hints.declarative.InlayPayload;
import com.intellij.codeInsight.hints.declarative.InlayPosition;
import com.intellij.codeInsight.hints.declarative.InlayTreeSink;
import com.intellij.codeInsight.hints.declarative.InlineInlayPosition;
import com.intellij.codeInsight.hints.declarative.OwnBypassCollector;
import com.intellij.codeInsight.hints.declarative.PresentationTreeBuilder;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.redhat.devtools.lsp4ij.JSONUtils;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.ClientConfigurationSettings;
import kotlin.Unit;
import kotlin.jvm.functions.Function0;
import kotlin.jvm.functions.Function1;
import org.eclipse.lsp4j.Command;
import org.eclipse.lsp4j.InlayHint;
import org.eclipse.lsp4j.InlayHintLabelPart;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * The inlay hints of a line are cut where they go over the maximum length that the client configuration of the language
 * server gives, as VS Code's {@code editor.inlayHints.maximumLength} cuts them (#441).
 */
public class InlayHintMaximumLengthTest extends LSPCodeInsightFixtureTestCase {

    private static final String TEXT = "aaa bbb ccc\nddd\n";

    private MockLanguageServerDefinition definition;

    public InlayHintMaximumLengthTest() {
        super("*.foo");
        setClientConfigurable(true);
    }

    @Override
    protected @NotNull MockLanguageServerDefinition createServerDefinition(boolean clientConfigurable) {
        definition = super.createServerDefinition(clientConfigurable);
        return definition;
    }

    public void testWithoutAMaximumLengthTheHintsOfALineAreShownWhole() throws Exception {
        assertEquals(List.of(
                new Inlay(3, List.of(text("abcdef")), null),
                new Inlay(7, List.of(text("ghijkl")), null),
                new Inlay(11, List.of(text("mno")), null),
                new Inlay(15, List.of(text("pqrstu")), null)), collect(null, lineHints()));
    }

    public void testTheHintWhichGoesOverTheMaximumLengthIsCutAndTheNextHintsOfItsLineAreNotShown() throws Exception {
        assertEquals(List.of(
                new Inlay(3, List.of(text("abcdef")), null),
                // 6 + 4 characters, and the ellipsis; its tooltip is its whole label
                new Inlay(7, List.of(text("ghij…")), "ghijkl"),
                // The next line has a length of its own
                new Inlay(15, List.of(text("pqrstu")), null)), collect(10, lineHints()));
    }

    public void testThePartWhichGoesOverTheMaximumLengthIsCutAndKeepsItsCommand() throws Exception {
        var type = new InlayHintLabelPart("Map<String, List<Integer>>");
        type.setCommand(new Command("Show the type", "show.type"));
        var hint = new InlayHint(new Position(0, 3), Either.forRight(List.of(new InlayHintLabelPart(": "), type,
                new InlayHintLabelPart(" = new"))));

        // Its tooltip is its whole label, as HTML
        assertEquals(List.of(new Inlay(3, List.of(text(": "), clickableText("Map<Stri…")),
                        ": Map&lt;String, List&lt;Integer&gt;&gt; = new")),
                collect(10, List.of(hint)));
    }

    /**
     * Hints of 6, 6 and 3 characters on the first line, and one of 6 on the second.
     */
    private static List<InlayHint> lineHints() {
        return List.of(
                new InlayHint(new Position(0, 3), Either.forLeft("abcdef")),
                new InlayHint(new Position(0, 7), Either.forLeft("ghijkl")),
                new InlayHint(new Position(0, 11), Either.forLeft("mno")),
                new InlayHint(new Position(1, 3), Either.forLeft("pqrstu")));
    }

    private static Segment text(@NotNull String text) {
        return new Segment(text, false);
    }

    private static Segment clickableText(@NotNull String text) {
        return new Segment(text, true);
    }

    /**
     * Opens a file with a language server whose client configuration has the given maximum length, and which gives the
     * given inlay hints, and collects the inlays of the file, in the order of their offsets.
     */
    private List<Inlay> collect(@Nullable Integer maximumLength, @NotNull List<InlayHint> hints) throws Exception {
        if (maximumLength != null) {
            // As the client configuration of a user-defined language server says it
            var configured = JSONUtils.getLsp4jGson().fromJson("{\"inlayHint\": {\"maximumLength\": " + maximumLength + "}}",
                    ClientConfigurationSettings.class);
            Objects.requireNonNull(definition.getLanguageServerClientConfiguration()).inlayHint = configured.inlayHint;
        }
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            capabilities.setInlayHintProvider(true);
            return capabilities;
        });
        MockLanguageServer.INSTANCE.getTextDocumentService().setMockInlayHints(hints);
        var file = myFixture.configureByText("main.foo", TEXT);
        LanguageServiceAccessor.getInstance(myFixture.getProject()).getLanguageServers(file, null, null)
                .get(30, TimeUnit.SECONDS);

        var collector = (OwnBypassCollector) new LSPInlayHintsProvider().createCollector(file, myFixture.getEditor());
        assertNotNull(collector);
        var sink = new InlaySink();
        // IntelliJ collects the inlay hints off the EDT, in a read action
        ApplicationManager.getApplication()
                .executeOnPooledThread(() -> ReadAction.run(() -> collector.collectHintsForFile(file, sink)))
                .get(30, TimeUnit.SECONDS);
        return sink.inlays.stream().sorted(Comparator.comparingInt(Inlay::offset)).toList();
    }

    private record Segment(@NotNull String text, boolean clickable) {
    }

    private record Inlay(int offset, @NotNull List<Segment> segments, @Nullable String tooltip) {
    }

    /**
     * Keeps the offset, the text segments and the tooltip of the inlays which are added.
     */
    private static final class InlaySink implements InlayTreeSink {

        private final List<Inlay> inlays = new ArrayList<>();

        @Override
        public void addPresentation(@NotNull InlayPosition position,
                                    @Nullable List<InlayPayload> payloads,
                                    @Nullable String tooltip,
                                    @NotNull HintFormat hintFormat,
                                    @NotNull Function1<? super PresentationTreeBuilder, Unit> builder) {
            var segments = new SegmentBuilder();
            builder.invoke(segments);
            inlays.add(new Inlay(((InlineInlayPosition) position).getOffset(), segments.segments, tooltip));
        }

        @Override
        public void whenOptionEnabled(@NotNull String optionId, @NotNull Function0<Unit> block) {
            block.invoke();
        }
    }

    /**
     * Keeps the text segments of an inlay, and whether each is clickable.
     */
    private static final class SegmentBuilder implements PresentationTreeBuilder {

        private final List<Segment> segments = new ArrayList<>();

        @Override
        public void list(@NotNull Function1<? super PresentationTreeBuilder, Unit> builder) {
            builder.invoke(this);
        }

        @Override
        public void collapsibleList(@NotNull CollapseState state,
                                    @NotNull Function1<? super CollapsiblePresentationTreeBuilder, Unit> expandedState,
                                    @NotNull Function1<? super CollapsiblePresentationTreeBuilder, Unit> collapsedState) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void text(@NotNull String text, @Nullable InlayActionData actionData) {
            segments.add(new Segment(text, actionData != null));
        }

        @Override
        public void clickHandlerScope(@NotNull InlayActionData actionData,
                                      @NotNull Function1<? super PresentationTreeBuilder, Unit> builder) {
            builder.invoke(this);
        }
    }
}
