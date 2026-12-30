/*******************************************************************************
 * Copyright (c) 2022 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 * FalsePattern - port to declarative inlay hint API
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.inlayhint;

import com.intellij.codeInsight.hints.declarative.*;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.LSPFileSupport;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.client.features.LSPInlayHintFeature;
import com.redhat.devtools.lsp4ij.features.AbstractLSPDeclarativeInlayHintsProvider;
import com.redhat.devtools.lsp4ij.features.documentation.MarkdownConverter;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;
import org.eclipse.lsp4j.*;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static com.redhat.devtools.lsp4ij.internal.CompletableFutures.isDoneNormally;
import static com.redhat.devtools.lsp4ij.internal.CompletableFutures.awaitWithCheckCanceled;

/**
 * LSP textDocument/inlayHint support.
 */
public class LSPInlayHintsProvider extends AbstractLSPDeclarativeInlayHintsProvider {

    private static final Logger LOGGER = LoggerFactory.getLogger(LSPInlayHintsProvider.class);

    public static final String PROVIDER_ID_PREFIX = "LSPInlayHintsProvider";

    /**
     * @deprecated each language has its own provider id: use {@link #getProviderId(String)}.
     */
    @Deprecated(since = "0.30.0", forRemoval = true)
    @ApiStatus.ScheduledForRemoval(inVersion = "0.32.0")
    public static final String PROVIDER_ID = PROVIDER_ID_PREFIX;

    public static @NotNull String getProviderId(@NotNull String languageId) {
        return PROVIDER_ID_PREFIX + "." + languageId;
    }
    private static final HintFormat TYPE_HINT_FORMAT =
        HintFormat.Companion.getDefault()
                .withFontSize(HintFontSize.ABitSmallerThanInEditor);

    private static final HintFormat PARAMETER_HINT_FORMAT =
        TYPE_HINT_FORMAT.withColorKind(HintColorKind.Parameter);

    /**
     * The padding an inlay hint gets on a side for which its language server asks for padding with
     * {@link InlayHint#getPaddingLeft() paddingLeft} or {@link InlayHint#getPaddingRight() paddingRight}: a space, as
     * the margin of a declarative inlay is the same on both sides.
     */
    private static final String PADDING = " ";
    // What ends a label part which is cut, as VS Code ends it
    private static final String ELLIPSIS = "\u2026";

    private static HintFormat getHintFormat(@NotNull InlayHint inlayHint) {
        return inlayHint.getKind() == InlayHintKind.Parameter
                ? PARAMETER_HINT_FORMAT
                : TYPE_HINT_FORMAT;
    }

    /**
     * Builds the label of the given inlay hint, with the padding its language server asks for before and after it.
     * The padding is a text of its own, so that it is never shortened with a long label nor clickable.
     *
     * @param inlayHint the inlay hint.
     * @param builder   the builder of the inlay.
     * @param label     builds the label of the inlay hint.
     */
    private static void buildWithPadding(@NotNull InlayHint inlayHint,
                                         @NotNull PresentationTreeBuilder builder,
                                         @NotNull Consumer<PresentationTreeBuilder> label) {
        if (Boolean.TRUE.equals(inlayHint.getPaddingLeft())) {
            builder.text(PADDING, null);
        }
        label.accept(builder);
        if (Boolean.TRUE.equals(inlayHint.getPaddingRight())) {
            builder.text(PADDING, null);
        }
    }

    @Override
    protected void doCollect(@NotNull PsiFile psiFile,
                             @NotNull Editor editor,
                             @NotNull InlayTreeSink inlayHintsSink) {
        // Get LSP inlay hints from cache or create them
        LSPInlayHintsSupport inlayHintSupport = LSPFileSupport.getSupport(psiFile).getInlayHintsSupport();
        Range viewPortRange = getViewPortRange(editor);
        InlayHintParams params = new InlayHintParams(new TextDocumentIdentifier(), viewPortRange);
        CompletableFuture<List<InlayHintData>> future = inlayHintSupport.getInlayHints(params);

        try {
            awaitWithCheckCanceled(future);
        } catch (ProcessCanceledException e) {
            throw e;
        } catch (CancellationException e) {
            return;
        }

        if (isDoneNormally(future)) {
            List<Pair<Integer, InlayHintData>> inlayHints = new ArrayList<>();
            List<InlayHintData> data = future.getNow(Collections.emptyList());
            fillInlayHints(editor.getDocument(), data, inlayHints);
            Map<Integer, List<ShownHint>> shownHints = fitToLines(psiFile, editor.getDocument(), inlayHints).stream()
                    .collect(Collectors.groupingBy(ShownHint::offset, LinkedHashMap::new, Collectors.toList()));
            long modificationStamp = editor.getDocument().getModificationStamp();
            InsertableInlayHints.keep(editor, new InsertableInlayHints(modificationStamp, shownHints.values().stream()
                    .filter(LSPInlayHintsProvider::isInsertedByDoubleClick)
                    .collect(Collectors.toMap(hints -> hints.get(0).offset(),
                            hints -> hints.get(0).hintData().inlayHint()))));
            shownHints.forEach((offset, hints) -> {
                var position = new InlineInlayPosition(offset, false, 0);
                buildInlayHints(psiFile, hints, position, modificationStamp, inlayHintsSink);
            });
        }
    }

    /**
     * An inlay hint as it is shown: its label, cut where its line goes over the maximum length of the inlay hints of a
     * line, with its whole label then, which its tooltip shows if it has none.
     *
     * @param offset    the offset of the inlay hint.
     * @param hintData  the inlay hint.
     * @param label     the label which is shown.
     * @param wholeText the text of the whole label when the label is cut, and null otherwise.
     */
    private record ShownHint(int offset,
                             @NotNull InlayHintData hintData,
                             @NotNull Either<String, List<InlayHintLabelPart>> label,
                             @Nullable String wholeText) {
    }

    /**
     * Returns the given inlay hints as they are shown, in the order of their offsets, as VS Code shows them with
     * {@code editor.inlayHints.maximumLength} (#441): the label part where the inlay hints of a line go over the
     * maximum length that the language server of a hint gives ({@link LSPInlayHintFeature#getMaximumLength}) is cut
     * with an ellipsis, and the next inlay hints of the line aren't shown. A maximum length of 0 doesn't limit the
     * inlay hint.
     */
    private static @NotNull List<ShownHint> fitToLines(@NotNull PsiFile psiFile,
                                                       @NotNull Document document,
                                                       @NotNull List<Pair<Integer, InlayHintData>> inlayHints) {
        var shown = new ArrayList<ShownHint>();
        int line = -1;
        int length = 0;
        for (var inlayHint : inlayHints.stream().sorted(Comparator.comparingInt(p -> p.first)).toList()) {
            int hintLine = document.getLineNumber(inlayHint.first);
            if (hintLine != line) {
                line = hintLine;
                length = 0;
            }
            InlayHintData hintData = inlayHint.second;
            Either<String, List<InlayHintLabelPart>> label = hintData.inlayHint().getLabel();
            int maximum = hintData.languageServer().getClientFeatures().getInlayHintFeature().getMaximumLength(psiFile);
            if (maximum > 0 && length > maximum) {
                // The line has no room left
                continue;
            }
            List<String> texts = label.isLeft() ? List.of(label.getLeft()) : label.getRight().stream()
                    .map(part -> Objects.requireNonNullElse(part.getValue(), ""))
                    .toList();
            int shownParts = 0;
            String cutText = null;
            for (String text : texts) {
                length += text.length();
                shownParts++;
                if (maximum > 0 && length > maximum) {
                    cutText = text.substring(0, text.length() - (length - maximum)) + ELLIPSIS;
                    break;
                }
            }
            if (cutText == null) {
                shown.add(new ShownHint(inlayHint.first, hintData, label, null));
                continue;
            }
            Either<String, List<InlayHintLabelPart>> cutLabel;
            if (label.isLeft()) {
                cutLabel = Either.forLeft(cutText);
            } else {
                var parts = new ArrayList<>(label.getRight().subList(0, shownParts));
                var cutPart = parts.get(shownParts - 1);
                var shownPart = new InlayHintLabelPart(cutText);
                shownPart.setTooltip(cutPart.getTooltip());
                shownPart.setLocation(cutPart.getLocation());
                shownPart.setCommand(cutPart.getCommand());
                parts.set(shownParts - 1, shownPart);
                cutLabel = Either.forRight(parts);
            }
            shown.add(new ShownHint(inlayHint.first, hintData, cutLabel, String.join("", texts)));
        }
        return shown;
    }

    private static void fillInlayHints(Document document, List<InlayHintData> data, List<Pair<Integer, InlayHintData>> inlayHints) {
        for (var inlayHintData : data) {
            int offset = LSPIJUtils.toOffset(inlayHintData.inlayHint().getPosition(), document);
            inlayHints.add(Pair.create(offset, inlayHintData));
        }
    }

    @NotNull
    private static Range getViewPortRange(Editor editor) {
        // LSP textDocument/inlayHint request parameter expects to fill the visible view port range.
        // As Intellij inlay hint provider is refreshed just only when editor is opened or editor content changed
        // and not when editor is scrolling, the view port range must be created with full text document offsets.
        Position start = new Position(0, 0);
        Document document = editor.getDocument();
        Position end = LSPIJUtils.toPosition(document.getTextLength(), document);
        return new Range(start, end);
    }

    /**
     * Returns true if a double-click inserts the one of the given hints at an offset: the only one there, which the
     * language server gave with text edits (#2951).
     */
    private static boolean isInsertedByDoubleClick(@NotNull List<ShownHint> hints) {
        return hints.size() == 1 && InsertableInlayHints.isInsertable(hints.get(0).hintData().inlayHint());
    }

    private void buildInlayHints(@NotNull PsiFile psiFile,
                                 @NotNull List<ShownHint> elements,
                                 @NotNull InlayPosition position,
                                 long modificationStamp,
                                 @NotNull InlayTreeSink hintsSink) {
        boolean doubleClick = isInsertedByDoubleClick(elements);
        elements.forEach(hint -> {
            var sink = new HintSink(psiFile, hint.hintData().inlayHint(), modificationStamp, doubleClick, hintsSink);
            if (hint.label().isLeft()) {
                buildBasicInlayHint(psiFile, hint.label().getLeft(), hint.hintData(), hint.wholeText(), position, sink);
            } else {
                buildMultipartInlayHint(psiFile, hint.label().getRight(), hint.hintData(), hint.wholeText(), position, sink);
            }
        });
    }

    private void buildBasicInlayHint(@NotNull PsiFile psiFile,
                                     @NotNull String label,
                                     @NotNull InlayHintData hintData,
                                     @Nullable String wholeText,
                                     @NotNull InlayPosition position,
                                     @NotNull HintSink sink) {
        // The tooltip of the hint, or else the whole label of a cut hint
        String hintTooltip = toHtmlTooltip(hintData.inlayHint().getTooltip(), psiFile);
        String tooltip = hintTooltip != null ? hintTooltip : toHtml(wholeText);
        sink.add(position, tooltip, builder -> {
            buildWithPadding(hintData.inlayHint(), builder, labelBuilder -> labelBuilder.text(label, null));
            return null;
        });
    }

    /**
     * Adds the inlay of an inlay hint. When the language server gave the hint with text edits, its context menu has
     * {@link InsertInlayHintAction}, and its tooltip says so when a double-click inserts it too (#2951).
     *
     * @param psiFile           the file of the hint.
     * @param inlayHint         the hint.
     * @param modificationStamp the modification stamp of the document which the hint is for.
     * @param doubleClick       true if a double-click inserts the hint.
     * @param sink              the sink of the inlays of the file.
     */
    private record HintSink(@NotNull PsiFile psiFile,
                            @NotNull InlayHint inlayHint,
                            long modificationStamp,
                            boolean doubleClick,
                            @NotNull InlayTreeSink sink) {

        void add(@NotNull InlayPosition position,
                 @Nullable String tooltip,
                 @NotNull Function1<PresentationTreeBuilder, Unit> builder) {
            List<InlayPayload> payloads = null;
            if (InsertableInlayHints.isInsertable(inlayHint)) {
                var project = psiFile.getProject();
                payloads = List.of(new InlayPayload(InsertInlayHintAction.PAYLOAD_NAME,
                        LSPDeclarativeInlayActionHandler.createPayload(project, editor ->
                                InsertableInlayHints.insert(project, editor, inlayHint, modificationStamp))));
            }
            String shownTooltip = doubleClick ? InsertableInlayHints.withTooltip(tooltip) : tooltip;
            sink.addPresentation(position, payloads, shownTooltip, getHintFormat(inlayHint), builder);
        }
    }

    private record InlayHintPartBuildInfo(@Nullable String tooltip,
                                          @NotNull Consumer<PresentationTreeBuilder> build) {}

    private void buildMultipartInlayHint(@NotNull PsiFile psiFile,
                                         @NotNull List<InlayHintLabelPart> parts,
                                         @NotNull InlayHintData hintData,
                                         @Nullable String wholeText,
                                         @NotNull InlayPosition position,
                                         @NotNull HintSink sink) {
        if (parts.isEmpty()) {
            return;
        }
        int index = 0;
        var builds = new ArrayList<Consumer<PresentationTreeBuilder>>();
        var tooltip = new StringBuilder();
        boolean hasTooltip = false;
        for (InlayHintLabelPart part : parts) {
            var info = buildSingleInlayHint(psiFile, hintData, index, part);
            builds.add(info.build);
            if (info.tooltip != null) {
                if (hasTooltip) {
                    tooltip.append("<br>");
                }
                tooltip.append(info.tooltip);
                hasTooltip = true;
            }
            index++;
        }
        // The tooltip of the hint, if it has one, and otherwise the tooltips of its label parts, or else the whole label
        // of a cut hint
        String hintTooltip = toHtmlTooltip(hintData.inlayHint().getTooltip(), psiFile);
        String shownTooltip = hintTooltip != null ? hintTooltip : hasTooltip ? tooltip.toString() : toHtml(wholeText);
        sink.add(position, shownTooltip, builder -> {
            buildWithPadding(hintData.inlayHint(), builder, labelBuilder -> {
                for (var build: builds) {
                    build.accept(labelBuilder);
                }
            });
            return null;
        });
    }

    private InlayHintPartBuildInfo buildSingleInlayHint(
            PsiFile psiFile,
            InlayHintData hintData,
            int index,
            InlayHintLabelPart part) {
        final String tooltipStr = toHtmlTooltip(part.getTooltip(), psiFile);
        String text = part.getValue();
        final InlayActionData data;
        if (hasCommand(part)) {
            // InlayHintLabelPart defines a Command, create a clickable inlay hint
            InlayActionPayload payload = LSPDeclarativeInlayActionHandler.createPayload(psiFile.getProject(), editor -> {
                executeCommand(psiFile, editor, hintData.languageServer(), hintData.inlayHint(), index);
            });
            data = new InlayActionData(payload, LSPDeclarativeInlayActionHandler.HANDLER_ID);
        } else {
            data = null;
        }
        return new InlayHintPartBuildInfo(tooltipStr, builder -> {
            if (!text.isEmpty()) {
                builder.text(text, data);
            }
        });
    }

    /**
     * Returns the tooltip of an inlay hint or of one of its label parts as HTML, which is how IntelliJ shows the
     * tooltip of an inlay: Markdown converted to HTML, and plain text escaped, with its line breaks kept.
     *
     * @param tooltip the tooltip, or null.
     * @param psiFile the file of the inlay hint.
     * @return the tooltip as HTML, and null if there is none.
     */
    static @Nullable String toHtmlTooltip(@Nullable Either<String, MarkupContent> tooltip, @NotNull PsiFile psiFile) {
        if (tooltip == null) {
            return null;
        }
        if (tooltip.isLeft()) {
            return toHtml(tooltip.getLeft());
        }
        MarkupContent content = tooltip.getRight();
        if (content == null || StringUtil.isEmpty(content.getValue())) {
            return null;
        }
        if (MarkupKind.MARKDOWN.equals(content.getKind())) {
            return MarkdownConverter.getInstance(psiFile.getProject()).toHtml(content.getValue(), psiFile);
        }
        return toHtml(content.getValue());
    }

    private static @Nullable String toHtml(@Nullable String text) {
        if (StringUtil.isEmpty(text)) {
            return null;
        }
        return StringUtil.escapeXmlEntities(text).replace("\n", "<br>");
    }

    private static boolean hasCommand(InlayHintLabelPart part) {
        Command command = part.getCommand();
        return (command != null && command.getCommand() != null && !command.getCommand().isEmpty());
    }

    /**
     * Execute InlayHint command.
     *
     * @param psiFile        the Psi file.
     * @param editor         the editor.
     * @param languageServer the language server.
     * @param inlayHint      the inlay hint.
     * @param index          the inlay part index where the command should be defined.
     */
    private void executeCommand(@NotNull PsiFile psiFile,
                                @NotNull Editor editor,
                                @NotNull LanguageServerItem languageServer,
                                @NotNull InlayHint inlayHint,
                                int index) {
        if (languageServer.getClientFeatures().getInlayHintFeature().isResolveInlayHintSupported(psiFile)) {
            languageServer.getTextDocumentService()
                    .resolveInlayHint(inlayHint)
                    .thenAcceptAsync(resolvedInlayHint -> {
                                if (resolvedInlayHint != null) {
                                    executeCommand(getCommand(resolvedInlayHint, index), psiFile, editor, null, languageServer);
                                }
                            }
                    );
        } else {
            executeCommand(getCommand(inlayHint, index), psiFile, editor, null, languageServer);
        }
    }

    private static @Nullable Command getCommand(@Nullable InlayHint inlayHint, int index) {
        if (inlayHint == null) {
            return null;
        }
        if (inlayHint.getLabel() != null && inlayHint.getLabel().isRight()) {
            List<InlayHintLabelPart> parts = inlayHint.getLabel().getRight();
            if (index < parts.size()) {
                return parts.get(index).getCommand();
            }
        }
        return null;
    }

}
