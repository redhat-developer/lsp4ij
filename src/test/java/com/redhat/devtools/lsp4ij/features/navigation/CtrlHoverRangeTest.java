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
package com.redhat.devtools.lsp4ij.features.navigation;

import com.intellij.codeInsight.navigation.CtrlMouseHandler2;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.actionSystem.MouseShortcut;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.editor.EditorMouseHoverPopupManager;
import com.intellij.openapi.editor.event.EditorMouseEvent;
import com.intellij.openapi.editor.event.EditorMouseEventArea;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.editor.markup.HighlighterLayer;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.keymap.KeymapManager;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestApplicationManager;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import kotlinx.coroutines.Job;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;

import java.awt.event.MouseEvent;
import java.util.Arrays;
import java.util.List;

/**
 * Ctrl/Cmd+hover over a reference which the language server resolves, in a plain text file without semantic tokens,
 * whose PSI is one element, underlines the reference at once, as IntelliJ's own Ctrl/Cmd+hover handler does it (#1153).
 */
public class CtrlHoverRangeTest extends LSPCodeInsightFixtureTestCase {

    private static final String TEXT = "class Foo\nnew Foo()";
    // In "Foo" of "new Foo()"
    private static final int REFERENCE = TEXT.lastIndexOf("Foo");
    // In "new"
    private static final int NO_REFERENCE = TEXT.lastIndexOf("new") + 1;

    public CtrlHoverRangeTest() {
        super("*.foo");
    }

    @Override
    protected void setUp() throws Exception {
        // IntelliJ's Ctrl/Cmd+hover handler gets this application service, which adds a caret listener for the
        // lifetime of the application: create it before the fixture records the listeners a test must not leave behind
        TestApplicationManager.getInstance();
        EditorMouseHoverPopupManager.getInstance();
        super.setUp();
        // The information of the target reads the JSON schemas of LSP4IJ from its jar in the test sandbox, which is
        // outside the roots that a test may read when the checkout isn't in the user's home directory
        String jar = PathManager.getResourceRoot(LanguageServerTemplateManager.class, "/templates/lsp");
        assertNotNull(jar);
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), jar);
    }

    public void testCtrlHoverUnderlinesTheReferenceAtOnce() {
        var file = myFixture.configureByText("main.foo", TEXT);
        MockLanguageServer.INSTANCE.setDefinition(List.of(new Location(LSPIJUtils.toUriAsString(file),
                new Range(new Position(0, 6), new Position(0, 9)))));
        awaitLanguageServers(file);
        var editor = (EditorEx) myFixture.getEditor();

        Job hover = hover(editor, REFERENCE + 1);

        assertFalse("the hover is not given up", hover.isCancelled());
        assertEquals(List.of(new TextRange(REFERENCE, REFERENCE + "Foo".length())), hyperlinks(editor));
    }

    public void testCtrlHoverUnderlinesNothingWhichTheLanguageServerDoesNotResolve() {
        var file = myFixture.configureByText("main.foo", TEXT);
        MockLanguageServer.INSTANCE.setDefinition(List.of());
        awaitLanguageServers(file);
        var editor = (EditorEx) myFixture.getEditor();

        hover(editor, NO_REFERENCE);

        assertEmpty(hyperlinks(editor));
    }

    /**
     * Tells IntelliJ's Ctrl/Cmd+hover handler, as the editor does, that the mouse moves over the offset with the
     * modifiers of Go to Declaration, and waits until the handler has computed what it underlines.
     *
     * @return the job of the handler, which is cancelled when the hover is given up
     */
    private Job hover(EditorEx editor, int offset) {
        int modifiers = Arrays.stream(KeymapManager.getInstance().getActiveKeymap().getShortcuts(IdeActions.ACTION_GOTO_DECLARATION))
                .filter(shortcut -> shortcut instanceof MouseShortcut mouse && mouse.getButton() == MouseEvent.BUTTON1 && mouse.getClickCount() == 1)
                .mapToInt(shortcut -> ((MouseShortcut) shortcut).getModifiers())
                .findFirst()
                .orElseThrow();
        var point = editor.offsetToXY(offset);
        var mouseEvent = new MouseEvent(editor.getContentComponent(), MouseEvent.MOUSE_MOVED, System.currentTimeMillis(),
                modifiers, point.x, point.y, point.x, point.y, 0, false, MouseEvent.NOBUTTON);
        var event = new EditorMouseEvent(editor, mouseEvent, EditorMouseEventArea.EDITING_AREA, offset,
                editor.offsetToLogicalPosition(offset), editor.offsetToVisualPosition(offset), true, null, null, null);
        var handler = myFixture.getProject().getService(CtrlMouseHandler2.class);
        handler.mouseMoved(event);
        Job job = handler.handlerJob();
        assertNotNull("the handler computes the hover", job);
        PlatformTestUtil.waitWithEventsDispatching("the hover is computed", job::isCompleted, IN_MEMORY_TIMEOUT_SECONDS);
        return job;
    }

    private static List<TextRange> hyperlinks(EditorEx editor) {
        return Arrays.stream(editor.getMarkupModel().getAllHighlighters())
                .filter(highlighter -> highlighter.getLayer() == HighlighterLayer.HYPERLINK)
                .map(RangeHighlighter::getTextRange)
                .toList();
    }
}
