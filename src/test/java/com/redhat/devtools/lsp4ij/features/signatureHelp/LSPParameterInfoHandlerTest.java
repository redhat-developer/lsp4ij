/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.signatureHelp;

import com.intellij.codeInsight.CodeInsightBundle;
import com.intellij.codeInsight.hint.ParameterInfoControllerBase;
import com.intellij.lang.parameterInfo.UpdateParameterInfoContext;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.util.CheckedDisposable;
import com.intellij.openapi.util.Disposer;
import com.intellij.lang.parameterInfo.ParameterInfoUIContext;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiElement;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.internal.capabilities.ClientCapabilitiesFactory;
import com.redhat.devtools.lsp4ij.internal.capabilities.LSPSignatureInformationCapabilities;
import org.eclipse.lsp4j.MarkupContent;
import org.eclipse.lsp4j.MarkupKind;
import org.eclipse.lsp4j.ParameterInformation;
import org.eclipse.lsp4j.SignatureHelp;
import org.eclipse.lsp4j.SignatureInformation;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.jsonrpc.messages.Tuple;
import org.jetbrains.annotations.NotNull;

import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static com.redhat.devtools.lsp4ij.internal.adapters.NoActiveParameterTypeAdapterFactory.NO_ACTIVE_PARAMETER;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.dispatchTheEventsQueuedSoFar;

/** Exercises parameter popup rendering and overload refreshes. */
public class LSPParameterInfoHandlerTest extends BasePlatformTestCase {

    public void testMissingParametersShowTheSignatureLabel() {
        var signature = new SignatureInformation("read(value: Int): Int");
        signature.setParameters(null);
        var ui = render(signature, 0, false);
        assertEquals(signature.getLabel(), ui.text);
        assertEquals(-1, ui.start);
        assertEquals(-1, ui.end);
    }

    public void testMissingParametersShowTheEscapedLabelAsASingleParameter() {
        var signature = new SignatureInformation("first(items: List<T>): T");
        signature.setParameters(null);
        assertEquals("first(items: List&lt;T&gt;): T", render(signature, 0, true).text);
    }

    public void testEmptyParametersStillSayThereAreNone() {
        var signature = new SignatureInformation("read(): Int");
        signature.setParameters(List.of());
        assertEquals(CodeInsightBundle.message("parameter.info.no.parameters"), render(signature, 0, false).text);
    }

    public void testCurrentParameterIsHighlighted() {
        assertEquals(" second", render(signature(), 1, false).highlight());
    }

    public void testParameterLabelOffsetsUseSignatureText() {
        var signature = signature();
        var first = new ParameterInformation();
        first.setLabel(Either.forRight(Tuple.two(5, 10)));
        var second = new ParameterInformation();
        second.setLabel(Either.forRight(Tuple.two(12, 18)));
        signature.setParameters(List.of(first, second));
        assertEquals(" second", render(signature, 1, false).highlight());
    }

    public void testSingleParameterPresentationIncludesTheParameter() {
        assertEquals("<b>second</b>", render(signature(), 1, true).text);
    }

    public void testSingleParameterPresentationEscapesTheParameter() {
        var signature = new SignatureInformation("first(items: List<T>): T");
        signature.setParameters(List.of(new ParameterInformation("items: List<T>")));
        assertEquals("<b>items: List&lt;T&gt;</b>", render(signature, 0, true).text);
    }

    public void testSingleParameterPresentationShowsOnlyTheCurrentParameter() {
        assertEquals("<b>first</b>", render(signature(), 0, true).text);
    }

    public void testSingleParameterPresentationUsesLabelOffsets() {
        var signature = new SignatureInformation("first(items: List<T>, count: Int): T");
        var items = new ParameterInformation();
        items.setLabel(Either.forRight(Tuple.two(6, 20)));
        var count = new ParameterInformation();
        count.setLabel(Either.forRight(Tuple.two(22, 32)));
        signature.setParameters(List.of(items, count));
        assertEquals("<b>items: List&lt;T&gt;</b>", render(signature, 0, true).text);
    }

    public void testCurrentParameterOutsideTheSignatureDefaultsToTheFirst() {
        assertEquals(" first", render(signature(), 5, false).highlight());
        assertEquals("<b>first</b>", render(signature(), 5, true).text);
    }

    public void testTheClientAdvertisesASignaturesOwnActiveParameter() {
        assertEquals(Boolean.TRUE, ClientCapabilitiesFactory.create(null).getTextDocument()
                .getSignatureHelp().getSignatureInformation().getActiveParameterSupport());
    }

    public void testASignaturesOwnActiveParameterIsHighlighted() {
        var signature = signature();
        signature.setActiveParameter(1);
        // LSP: if provided, it is used in place of the signature help's active parameter
        assertEquals(" second", render(signature, 0, false).highlight());
    }

    // LSP 3.18: an activeParameter which is null, read as NO_ACTIVE_PARAMETER, is no active parameter (#2469)

    public void testTheClientAnnouncesThatThereMayBeNoActiveParameter() {
        var capabilities = ClientCapabilitiesFactory.create(null).getTextDocument().getSignatureHelp().getSignatureInformation();
        assertEquals(Boolean.TRUE, ((LSPSignatureInformationCapabilities) capabilities).getNoActiveParameterSupport());
    }

    public void testASignatureWithoutAnActiveParameterHighlightsNone() {
        var signature = signature();
        signature.setActiveParameter(NO_ACTIVE_PARAMETER);
        var ui = render(signature, 1, false);
        assertEquals(" first,  second", ui.text);
        assertEquals(-1, ui.start);
        assertEquals(-1, ui.end);
    }

    public void testASingleParameterRowWithoutAnActiveParameterShowsEveryParameterNoneInBold() {
        var signature = new SignatureInformation("first(items: List<T>, count: Int): T");
        signature.setParameters(List.of(new ParameterInformation("items: List<T>"), new ParameterInformation("count: Int")));
        signature.setActiveParameter(NO_ACTIVE_PARAMETER);
        assertEquals("items: List&lt;T&gt;, count: Int", render(signature, 0, true).text);
    }

    public void testASignatureHelpWithoutAnActiveParameterHighlightsNone() {
        // The signature has no active parameter of its own
        var ui = render(signature(), 0, false, owner(new SignatureHelp(List.of(signature()), 0, NO_ACTIVE_PARAMETER)));
        assertEquals(" first,  second", ui.text);
        assertEquals(-1, ui.start);
    }

    public void testASignaturesOwnActiveParameterIsUsedInPlaceOfNone() {
        var signature = signature();
        signature.setActiveParameter(1);
        var ui = render(signature, 0, false, owner(new SignatureHelp(List.of(signature), 0, NO_ACTIVE_PARAMETER)));
        assertEquals(" second", ui.highlight());
    }

    public void testASignaturesOwnNoActiveParameterIsUsedInPlaceOfTheSignatureHelps() {
        var signature = signature();
        signature.setActiveParameter(NO_ACTIVE_PARAMETER);
        var ui = render(signature, 1, false, owner(new SignatureHelp(List.of(signature), 0, 1)));
        assertEquals(-1, ui.start);
    }

    public void testASignatureHelpWithoutAnActiveParameterHasNoCurrentParameter() {
        var popup = new Popup(List.of(signature()));
        popup.update(new SignatureHelp(List.of(signature()), 0, 1));
        assertEquals(1, popup.parameter);

        popup.update(new SignatureHelp(List.of(signature()), 0, NO_ACTIVE_PARAMETER));
        assertEquals(-1, popup.parameter);
    }

    public void testTheLatestSignatureHelpDescribesTheShownOverload() {
        // The popup keeps the signatures of the reply that opened it; a retrigger's reply describes them now
        var retriggered = new SignatureInformation("read(first, second)");
        retriggered.setParameters(List.of(new ParameterInformation("first: Int"), new ParameterInformation("second: String")));
        retriggered.setActiveParameter(1);
        var ui = render(signature(), 0, false, owner(new SignatureHelp(List.of(retriggered), 0, 0)));
        assertEquals(" first: Int,  second: String", ui.text);
        assertEquals(" second: String", ui.highlight());
    }

    public void testWithoutAnOverloadOfTheSameLabelTheShownSignatureIsRendered() {
        var other = new SignatureInformation("write(value)");
        other.setParameters(List.of(new ParameterInformation("value")));
        var ui = render(signature(), 1, false, owner(new SignatureHelp(List.of(other), 0, 0)));
        assertEquals(" first,  second", ui.text);
        assertEquals(" second", ui.highlight());
    }

    public void testTheClientAnnouncesMarkdownAndPlainTextDocumentation() {
        assertEquals(List.of(MarkupKind.MARKDOWN, MarkupKind.PLAINTEXT), ClientCapabilitiesFactory.create(null)
                .getTextDocument().getSignatureHelp().getSignatureInformation().getDocumentationFormat());
    }

    public void testTheDocumentationOfTheParameterAndOfTheSignatureShowsUnderTheParameters() {
        var signature = signature();
        signature.getParameters().get(0).setDocumentation(markdown("The `first` value."));
        signature.setDocumentation(markdown("Reads two values.\n\nThe second paragraph."));
        var ui = render(signature, 0, false, owner(new SignatureHelp(List.of(signature), 0, 0)));
        assertEquals("<b> first</b>,  second"
                + "<div style=\"margin-top: 4pt\">The <code>first</code> value.</div>"
                + "<div style=\"margin-top: 4pt\">Reads two values.</div>", ui.text);
    }

    public void testASingleParameterShowsItsDocumentation() {
        var signature = signature();
        signature.getParameters().get(1).setDocumentation(Either.forLeft("The second value."));
        var ui = render(signature, 1, true, owner(new SignatureHelp(List.of(signature), 0, 1)));
        assertEquals("<b>second</b><div style=\"margin-top: 4pt\">The second value.</div>", ui.text);
    }

    public void testPlainTextDocumentationIsEscapedAndShowsItsFirstParagraph() {
        var signature = signature();
        signature.setDocumentation(Either.forRight(new MarkupContent(MarkupKind.PLAINTEXT, "\nReturns <T> & more.\n  \nDetails.")));
        var ui = render(signature, 0, false, owner(new SignatureHelp(List.of(signature), 0, 0)));
        assertTrue(ui.text, ui.text.endsWith("<div style=\"margin-top: 4pt\">Returns &lt;T&gt; &amp; more.</div>"));
    }

    public void testMarkdownDocumentationSkipsTheCodeBeforeItsFirstParagraph() {
        var signature = signature();
        signature.setDocumentation(markdown("```ts\nread(first, second)\n```\n\nReads two values."));
        var ui = render(signature, 0, false, owner(new SignatureHelp(List.of(signature), 0, 0)));
        assertTrue(ui.text, ui.text.endsWith("<div style=\"margin-top: 4pt\">Reads two values.</div>"));
    }

    public void testOnlyTheActiveSignatureShowsItsDocumentation() {
        var first = signature();
        first.setDocumentation(Either.forLeft("Reads two values."));
        var second = otherSignature();
        second.setDocumentation(Either.forLeft("Writes a value."));
        var owner = owner(new SignatureHelp(List.of(first, second), 1, 0));

        var inactive = render(first, 0, false, owner);
        assertEquals(" first,  second", inactive.text);
        assertEquals(" first", inactive.highlight());
        assertTrue(render(second, 0, false, owner).text.endsWith("<div style=\"margin-top: 4pt\">Writes a value.</div>"));
    }

    public void testAnActiveSignatureOutsideTheSignaturesShowsTheDocumentationOfTheFirst() {
        var first = signature();
        first.setDocumentation(Either.forLeft("Reads two values."));
        var second = otherSignature();
        second.setDocumentation(Either.forLeft("Writes a value."));
        var owner = owner(new SignatureHelp(List.of(first, second), 7, 0));
        assertTrue(render(first, 0, false, owner).text.endsWith("Reads two values.</div>"));
        assertFalse(render(second, 0, false, owner).text.contains("Writes a value."));
    }

    public void testLongDocumentationWrapsInsteadOfWideningThePopup() {
        var signature = signature();
        signature.setDocumentation(Either.forLeft("Reads two values. ".repeat(40)));
        var ui = render(signature, 0, false, owner(new SignatureHelp(List.of(signature), 0, 0)));
        assertTrue(ui.text, ui.text.contains("<div style=\"width: "));

        signature.setDocumentation(Either.forLeft("Reads two values."));
        assertFalse(render(signature, 0, false, owner(new SignatureHelp(List.of(signature), 0, 0))).text.contains("width: "));
    }

    public void testGrowingOverloadsReplaceTheControllerWithoutWritingPastItsRows() {
        checkChangedOverloads(List.of(signature()), List.of(signature(), otherSignature()));
    }

    public void testShrinkingOverloadsRemoveOldRows() {
        checkChangedOverloads(List.of(signature(), otherSignature()), List.of(otherSignature()));
    }

    public void testReorderingOverloadsReplacesTheirRows() {
        checkChangedOverloads(List.of(signature(), otherSignature()), List.of(otherSignature(), signature()));
    }

    public void testDifferentOverloadWithTheSameRowCountReplacesTheRow() {
        checkChangedOverloads(List.of(signature()), List.of(otherSignature()));
    }

    public void testUnchangedOverloadsUpdateTheActiveRowWithoutReplacingTheController() {
        var popup = new Popup(List.of(signature(), otherSignature()));
        var reply = new SignatureHelp(List.of(signature(), otherSignature()), 1, 1);
        popup.update(reply);
        assertFalse(popup.enabled[0]);
        assertTrue(popup.enabled[1]);
        assertEquals(1, popup.parameter);
        dispatchTheEventsQueuedSoFar();
        assertSame(popup.controller, popup.current());
        assertSame(reply, popup.owner.getActiveSignatureHelp());
    }

    public void testInvalidActiveSignatureDoesNotDisableEveryRow() {
        var popup = new Popup(List.of(signature()));
        popup.update(new SignatureHelp(List.of(signature()), 4, 0));
        assertTrue(popup.enabled[0]);
    }

    public void testDuplicateLabelsWithNewParametersReplaceTheRows() {
        var withoutParameters = new SignatureInformation(signature().getLabel());
        checkChangedOverloads(List.of(withoutParameters, signature()), List.of(signature(), signature()));
    }

    public void testDuplicateLabelsWithChangedActiveParametersReplaceTheRows() {
        var before = signature();
        before.setActiveParameter(0);
        var after = signature();
        after.setActiveParameter(1);
        checkChangedOverloads(List.of(before, signature()), List.of(after, signature()));
    }

    public void testUnchangedDuplicateLabelsKeepTheController() {
        var popup = new Popup(List.of(signature(), signature()));
        popup.update(new SignatureHelp(List.of(signature(), signature()), 1, 1));
        dispatchTheEventsQueuedSoFar();
        assertSame(popup.controller, popup.current());
        assertFalse(popup.enabled[0]);
        assertTrue(popup.enabled[1]);
    }

    public void testUniqueLabelUsesNewParametersWithoutReplacingTheController() {
        var withoutParameters = new SignatureInformation(signature().getLabel());
        var popup = new Popup(List.of(withoutParameters));
        popup.update(new SignatureHelp(List.of(signature()), 0, 1));
        dispatchTheEventsQueuedSoFar();
        assertSame(popup.controller, popup.current());
        var ui = render(withoutParameters, -1, false, popup.owner);
        assertEquals(" first,  second", ui.text);
        assertEquals(" second", ui.highlight());
    }

    public void testRecreatedPopupUsesTheLatestGlobalActiveParameter() {
        var shown = signature();
        var ui = render(shown, -1, false, owner(new SignatureHelp(List.of(signature()), 0, 1)));
        assertEquals(" second", ui.highlight());
    }

    public void testQueuedRefreshDoesNotReopenADismissedPopup() {
        var popup = new Popup(List.of(signature()));
        updateThen(popup, new SignatureHelp(List.of(signature(), otherSignature()), 1, 0),
                () -> Disposer.dispose(popup.controller));
        dispatchTheEventsQueuedSoFar();
        assertNull(popup.current());
    }

    public void testQueuedRefreshDoesNotReplaceANewerPopup() {
        var popup = new Popup(List.of(signature()));
        var newer = new AtomicReference<ParameterInfoControllerBase>();
        updateThen(popup, new SignatureHelp(List.of(signature(), otherSignature()), 1, 0), () -> {
            Disposer.dispose(popup.controller);
            newer.set(popup.create(List.of(otherSignature())));
        });
        dispatchTheEventsQueuedSoFar();
        assertNotReplaced(popup, newer.get());
    }

    public void testQueuedRefreshIsDiscardedAfterAnEdit() {
        var popup = new Popup(List.of(signature()));
        var document = myFixture.getEditor().getDocument();
        // After the parameter list, so that the caret and the popup stay where they are: only the document changes
        updateThen(popup, new SignatureHelp(List.of(signature(), otherSignature()), 1, 0),
                () -> document.insertString(document.getTextLength(), " "));
        dispatchTheEventsQueuedSoFar();
        assertNotReplaced(popup, popup.controller);
    }

    public void testQueuedRefreshIsDiscardedAfterTheCaretMoves() {
        var popup = new Popup(List.of(signature()));
        updateThen(popup, new SignatureHelp(List.of(signature(), otherSignature()), 1, 0),
                () -> myFixture.getEditor().getCaretModel().moveToOffset(1));
        dispatchTheEventsQueuedSoFar();
        assertNotReplaced(popup, popup.controller);
    }

    public void testOnlyTheLatestQueuedReplyReplacesThePopup() {
        var popup = new Popup(List.of(signature()));
        popup.update(new SignatureHelp(List.of(signature(), otherSignature()), 0, 0));
        var latest = new SignatureHelp(List.of(otherSignature()), 0, 0);
        popup.update(latest);
        dispatchTheEventsQueuedSoFar();
        assertEquals(List.of(otherSignature()), List.of(popup.current().getObjects()));
        assertSame(latest, popup.owner.getActiveSignatureHelp());
    }

    public void testEmptyReplyCancelsAPendingOverloadRefresh() {
        var popup = new Popup(List.of(signature()));
        popup.update(new SignatureHelp(List.of(signature(), otherSignature()), 0, 0));
        popup.update(new SignatureHelp(List.of(), null, null));
        assertTrue(popup.removed);
        dispatchTheEventsQueuedSoFar();
        assertNotReplaced(popup, popup.controller);
    }

    /**
     * Applies the reply and then makes the change, in one write action, so that the refresh which the reply queues
     * runs after the change: nothing queued with invokeLater runs during a write action. Otherwise whatever runs the
     * queued events between the reply and the change, as something did on a Windows runner before the write action
     * of an edit started, runs the refresh first, and it rightly replaces the popup.
     */
    private void updateThen(@NotNull Popup popup, @NotNull SignatureHelp reply, @NotNull Runnable change) {
        WriteCommandAction.runWriteCommandAction(getProject(), () -> {
            popup.update(reply);
            change.run();
        });
    }

    /**
     * Asserts that no queued refresh replaced the given controller: the controller at the popup's offset is still
     * that one, or there is none if the platform closed the popup on its own.
     */
    private static void assertNotReplaced(@NotNull Popup popup, @NotNull ParameterInfoControllerBase controller) {
        var current = popup.current();
        if (current != null && current != controller) {
            fail("A queued refresh replaced the controller with one that shows " + Stream.of(current.getObjects())
                    .map(signature -> ((SignatureInformation) signature).getLabel()).toList());
        }
    }

    /**
     * Returns a child of the given controller in the Disposer's tree, which tells whether the Disposer disposed it, as
     * the deprecated Disposer.isDisposed did.
     */
    private static @NotNull CheckedDisposable disposalOf(@NotNull Disposable disposable) {
        return Disposer.newCheckedDisposable(disposable);
    }

    private void checkChangedOverloads(List<SignatureInformation> before, List<SignatureInformation> after) {
        var popup = new Popup(before);
        var disposed = disposalOf(popup.controller);
        var reply = new SignatureHelp(after, after.size() - 1, 1);
        popup.update(reply);
        assertEquals("No writes to the obsolete update context", 0, popup.enableWrites);
        dispatchTheEventsQueuedSoFar();
        assertTrue(disposed.isDisposed());
        assertNotNull(popup.current());
        assertEquals(after, List.of(popup.current().getObjects()));
        assertSame(reply, popup.owner.getActiveSignatureHelp());
    }

    private static SignatureInformation otherSignature() {
        var signature = new SignatureInformation("read(value)");
        signature.setParameters(List.of(new ParameterInformation("value")));
        return signature;
    }

    /**
     * Models a real popup with the update context's original, fixed row count.
     * The proxy deliberately keeps its enabled-state array at that size so
     * stale row writes fail exactly as they do in IntelliJ.
     */
    private final class Popup {
        private final LSPSignatureHelperPsiElement owner;
        private final LSPParameterInfoHandler handler = new LSPParameterInfoHandler() {
            // The response under test is supplied explicitly; automatic controller
            // refreshes must not start an unrelated language server in this fixture.
            @Override public void updateParameterInfo(LSPSignatureHelperPsiElement element, UpdateParameterInfoContext context) { }
        };
        private final ParameterInfoControllerBase controller;
        private final UpdateParameterInfoContext context;
        private final boolean[] enabled;
        private int enableWrites;
        private int parameter = -1;
        private boolean removed;

        private Popup(List<SignatureInformation> signatures) {
            var file = myFixture.configureByText("call.txt", "read(<caret>)");
            owner = new LSPSignatureHelperPsiElement(file, new TextRange(5, 5));
            owner.setActiveSignatureHelp(new SignatureHelp(signatures, 0, 0));
            controller = create(signatures);
            Object[] shown = controller.getObjects();
            enabled = new boolean[shown.length];
            context = (UpdateParameterInfoContext) Proxy.newProxyInstance(UpdateParameterInfoContext.class.getClassLoader(),
                    new Class<?>[]{UpdateParameterInfoContext.class}, (proxy, method, args) -> switch (method.getName()) {
                        case "getProject" -> getProject();
                        case "getEditor" -> myFixture.getEditor();
                        case "getFile" -> file;
                        case "getOffset" -> 5;
                        case "getParameterListStart" -> 5;
                        case "getParameterOwner" -> owner;
                        case "getObjectsToView" -> shown;
                        case "setUIComponentEnabled" -> {
                            enabled[(int) args[0]] = (boolean) args[1];
                            enableWrites++;
                            yield null;
                        }
                        case "setCurrentParameter" -> { parameter = (int) args[0]; yield null; }
                        case "removeHint" -> { removed = true; yield null; }
                        default -> throw new AssertionError("Unexpected context operation: " + method.getName());
                    });
        }

        private ParameterInfoControllerBase create(List<SignatureInformation> signatures) {
            return ParameterInfoControllerBase.createParameterInfoController(getProject(), myFixture.getEditor(), 5,
                    signatures.toArray(), null, owner, handler, true, false);
        }

        private void update(SignatureHelp reply) { handler.updateParameterInfo(owner, context, reply); }
        private ParameterInfoControllerBase current() {
            return ParameterInfoControllerBase.findControllerAtOffset(myFixture.getEditor(), 5);
        }
    }

    private LSPSignatureHelperPsiElement owner(SignatureHelp signatureHelp) {
        var owner = new LSPSignatureHelperPsiElement(myFixture.configureByText("call.txt", ""), new TextRange(0, 0));
        owner.setActiveSignatureHelp(signatureHelp);
        return owner;
    }

    private static Either<String, MarkupContent> markdown(String value) {
        return Either.forRight(new MarkupContent(MarkupKind.MARKDOWN, value));
    }

    private static SignatureInformation signature() {
        var signature = new SignatureInformation("read(first, second)");
        signature.setParameters(List.of(new ParameterInformation("first"), new ParameterInformation("second")));
        return signature;
    }

    private static Presentation render(SignatureInformation signature, int index, boolean single) {
        return render(signature, index, single, null);
    }

    private static Presentation render(SignatureInformation signature, int index, boolean single, PsiElement owner) {
        var ui = new Presentation(index, single, owner);
        new LSPParameterInfoHandler().updateUI(signature, ui);
        return ui;
    }

    private static final class Presentation implements ParameterInfoUIContext {
        private final int index;
        private final boolean single;
        private final PsiElement owner;
        private String text;
        private int start = -1;
        private int end = -1;

        private Presentation(int index, boolean single, PsiElement owner) {
            this.index = index;
            this.single = single;
            this.owner = owner;
        }

        private String highlight() {
            return text.substring(start, end);
        }

        @Override
        public String setupUIComponentPresentation(String text, int start, int end, boolean disabled,
                                                    boolean strikeout, boolean disabledBeforeHighlight, Color color) {
            this.text = text;
            this.start = start;
            this.end = end;
            return text;
        }

        @Override public void setupRawUIComponentPresentation(String text) { this.text = text; }
        @Override public boolean isUIComponentEnabled() { return true; }
        @Override public void setUIComponentEnabled(boolean enabled) { }
        @Override public int getCurrentParameterIndex() { return index; }
        @Override public PsiElement getParameterOwner() { return owner; }
        @Override public boolean isSingleOverload() { return true; }
        @Override public boolean isSingleParameterInfo() { return single; }
        @Override public Color getDefaultParameterColor() { return Color.BLACK; }
    }
}
