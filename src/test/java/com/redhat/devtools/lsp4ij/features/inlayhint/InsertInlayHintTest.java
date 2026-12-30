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

import com.intellij.codeInsight.hints.declarative.HintFormat;
import com.intellij.codeInsight.hints.declarative.InlayActionPayload;
import com.intellij.codeInsight.hints.declarative.InlayHintsProvider;
import com.intellij.codeInsight.hints.declarative.InlayPayload;
import com.intellij.codeInsight.hints.declarative.InlayPosition;
import com.intellij.codeInsight.hints.declarative.InlayTreeSink;
import com.intellij.codeInsight.hints.declarative.OwnBypassCollector;
import com.intellij.codeInsight.hints.declarative.PresentationTreeBuilder;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.undo.UndoManager;
import com.intellij.openapi.editor.EditorCustomElementRenderer;
import com.intellij.openapi.editor.EditorMouseHoverPopupManager;
import com.intellij.openapi.editor.Inlay;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.testFramework.TestApplicationManager;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import kotlin.Unit;
import kotlin.jvm.functions.Function0;
import kotlin.jvm.functions.Function1;
import org.eclipse.lsp4j.InlayHint;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * A double-click on an inlay hint, or its context menu, inserts the hint when the language server gave it with text
 * edits (#2951).
 */
public class InsertInlayHintTest extends LSPCodeInsightFixtureTestCase {

    private static final String TEXT = "let user = find()";
    private static final String INSERTED = "let user: User = find()";
    // After "user" in TEXT
    private static final int OFFSET = 8;

    private final InlaySink sink = new InlaySink();

    public InsertInlayHintTest() {
        super("*.foo");
    }

    public void testADoubleClickInsertsTheHintInOneStep() throws Exception {
        collect(insertable());

        click(2, 0);

        myFixture.checkResult(INSERTED);
        assertFalse("IntelliJ selects the word next to the hint otherwise",
                myFixture.getEditor().getSelectionModel().hasSelection());
        var fileEditor = FileEditorManager.getInstance(myFixture.getProject())
                .getSelectedEditor(myFixture.getFile().getVirtualFile());
        UndoManager.getInstance(myFixture.getProject()).undo(fileEditor);
        assertEquals(TEXT, myFixture.getEditor().getDocument().getText());
    }

    public void testAnotherClickDoesNot() throws Exception {
        collect(insertable());

        click(1, 0);
        // Which runs the command of a hint, or selects
        click(2, InputEvent.CTRL_DOWN_MASK);
        click(2, InputEvent.SHIFT_DOWN_MASK);

        myFixture.checkResult(TEXT);
    }

    public void testAHintIsNotInsertedOnceTheFileHasChanged() throws Exception {
        collect(insertable());
        myFixture.type("x");
        String changed = myFixture.getEditor().getDocument().getText();

        click(2, 0);
        performMenuAction();

        assertEquals(changed, myFixture.getEditor().getDocument().getText());
    }

    public void testAHintWithoutTextEditsIsNotInserted() throws Exception {
        collect(hint());

        click(2, 0);

        assertEquals("The word is selected, as without the change", "user",
                myFixture.getEditor().getSelectionModel().getSelectedText());
        assertNull(sink.tooltip);
        assertEmpty(sink.payloads.keySet());
        myFixture.checkResult(TEXT);
    }

    public void testWithTwoHintsAtAnOffsetWhichOneIsMeantIsUnknown() throws Exception {
        collect(insertable(), insertable());

        click(2, 0);

        myFixture.checkResult(TEXT);
        assertNull("The tooltip doesn't promise it", sink.tooltip);
        // The context menu is the one of a hint
        performMenuAction();
        myFixture.checkResult(INSERTED);
    }

    public void testNextToAHintWithoutTextEditsWhichOneIsMeantIsUnknown() throws Exception {
        collect(insertable(), hint());

        click(2, 0);

        myFixture.checkResult(TEXT);
    }

    public void testADoubleClickOnTheInlayOfAnotherProviderDoesNot() throws Exception {
        collect(insertable());
        var other = myFixture.getEditor().getInlayModel().addInlineElement(OFFSET, renderer());
        assertNotNull(other);
        try {
            click(2, 0);
        } finally {
            Disposer.dispose(other);
        }

        myFixture.checkResult(TEXT);
    }

    @Override
    protected void setUp() throws Exception {
        // IntelliJ makes it at the first event of a mouse, with listeners which the test framework then takes for a
        // leak
        TestApplicationManager.getInstance();
        EditorMouseHoverPopupManager.getInstance();
        super.setUp();
    }

    public void testTheContextMenuInsertsTheHint() throws Exception {
        collect(insertable());
        var menu = (DefaultActionGroup) ActionManager.getInstance().getAction("InlayMenu");
        var action = ActionManager.getInstance().getAction("LSP.InsertInlayHint");
        // Its children, rather than containsAction, which doesn't know an action by its stub
        assertContainsElements(List.of(menu.getChildren(ActionManager.getInstance())), action);

        performMenuAction();

        myFixture.checkResult(INSERTED);
    }

    public void testTheContextMenuOfAnotherHintDoesNotHaveIt() throws Exception {
        collect(hint());

        var event = menuEvent();
        ActionManager.getInstance().getAction("LSP.InsertInlayHint").update(event);

        assertFalse(event.getPresentation().isEnabledAndVisible());
    }

    public void testTheTooltipSaysThatADoubleClickInsertsTheHint() throws Exception {
        collect(insertable());

        assertEquals(LanguageServerBundle.message("lsp.hints.insert.tooltip"), sink.tooltip);
    }

    public void testTheTooltipOfTheLanguageServerComesFirst() throws Exception {
        var hint = insertable();
        hint.setTooltip("The <type>");
        collect(hint);

        assertEquals("The &lt;type&gt;<br>" + LanguageServerBundle.message("lsp.hints.insert.tooltip"), sink.tooltip);
    }

    private static @NotNull InlayHint hint() {
        return new InlayHint(new Position(0, OFFSET), Either.forLeft(": User"));
    }

    private static @NotNull InlayHint insertable() {
        var hint = hint();
        var position = new Position(0, OFFSET);
        hint.setTextEdits(List.of(new TextEdit(new Range(position, position), ": User")));
        return hint;
    }

    /**
     * Clicks the given number of times on an inlay at the offset of the hint, with the mouse events which the editor
     * gets from a mouse, and waits for what they start.
     */
    private void click(int count, int modifiers) {
        var editor = myFixture.getEditor();
        EditorTestUtil.setEditorVisibleSize(editor, 100, 10);
        var inlay = editor.getInlayModel().addInlineElement(OFFSET, renderer());
        assertNotNull(inlay);
        try {
            var bounds = inlay.getBounds();
            assertNotNull(bounds);
            for (int click = 1; click <= count; click++) {
                for (int id : new int[]{MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED}) {
                    editor.getContentComponent().dispatchEvent(new MouseEvent(editor.getContentComponent(), id,
                            click, modifiers | InputEvent.BUTTON1_DOWN_MASK, (int) bounds.getCenterX(),
                            (int) bounds.getCenterY(), click, false, MouseEvent.BUTTON1));
                }
            }
        } finally {
            // Before the insertion, which the IDE runs once it handled the events: without the hint, as the IDE then
            // shows the file, one Undo takes the insertion back
            Disposer.dispose(inlay);
        }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    }

    private static @NotNull EditorCustomElementRenderer renderer() {
        return new EditorCustomElementRenderer() {
            @Override
            @SuppressWarnings("rawtypes") // The parameter of the EditorCustomElementRenderer of IntelliJ is raw
            public int calcWidthInPixels(@NotNull Inlay inlay) {
                return 40;
            }
        };
    }

    private void performMenuAction() {
        ActionManager.getInstance().getAction("LSP.InsertInlayHint").actionPerformed(menuEvent());
    }

    private @NotNull AnActionEvent menuEvent() {
        return TestActionEvent.createTestEvent(SimpleDataContext.builder()
                .add(CommonDataKeys.PROJECT, myFixture.getProject())
                .add(CommonDataKeys.EDITOR, myFixture.getEditor())
                .add(InlayHintsProvider.getINLAY_PAYLOADS(), sink.payloads)
                .build());
    }

    /**
     * Opens a file with a language server which gives the given inlay hints, and collects the inlays of the file.
     */
    private void collect(@NotNull InlayHint... hints) throws Exception {
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            capabilities.setInlayHintProvider(true);
            return capabilities;
        });
        MockLanguageServer.INSTANCE.getTextDocumentService().setMockInlayHints(List.of(hints));
        var file = myFixture.configureByText("main.foo", TEXT);
        LanguageServiceAccessor.getInstance(myFixture.getProject()).getLanguageServers(file, null, null)
                .get(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        var collector = (OwnBypassCollector) new LSPInlayHintsProvider().createCollector(file, myFixture.getEditor());
        assertNotNull(collector);
        // IntelliJ collects the inlay hints off the EDT, in a read action
        ApplicationManager.getApplication()
                .executeOnPooledThread(() -> ReadAction.run(() -> collector.collectHintsForFile(file, sink)))
                .get(IN_MEMORY_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    /**
     * Keeps the tooltip and the payloads of the last inlay which is added.
     */
    private static final class InlaySink implements InlayTreeSink {

        private @Nullable String tooltip;
        private final Map<String, InlayActionPayload> payloads = new HashMap<>();

        @Override
        public void addPresentation(@NotNull InlayPosition position,
                                    @Nullable List<InlayPayload> payloads,
                                    @Nullable String tooltip,
                                    @NotNull HintFormat hintFormat,
                                    @NotNull Function1<? super PresentationTreeBuilder, Unit> builder) {
            this.tooltip = tooltip;
            this.payloads.clear();
            for (InlayPayload payload : payloads != null ? payloads : new ArrayList<InlayPayload>()) {
                this.payloads.put(payload.getPayloadName(), payload.getPayload());
            }
        }

        @Override
        public void whenOptionEnabled(@NotNull String optionId, @NotNull Function0<Unit> block) {
            block.invoke();
        }
    }
}
