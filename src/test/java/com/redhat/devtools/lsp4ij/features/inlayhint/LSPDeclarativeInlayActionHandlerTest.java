/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.inlayhint;

import com.intellij.codeInsight.hints.declarative.InlayActionHandler;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.event.EditorMouseEvent;
import com.intellij.openapi.editor.event.EditorMouseEventArea;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;

import java.awt.event.MouseEvent;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A click on a clickable part of an inlay hint runs its action with the editor of the click: IntelliJ finds the handler
 * of LSP4IJ's inlay hints by its id, and gives it the mouse event of the click.
 */
public class LSPDeclarativeInlayActionHandlerTest extends BasePlatformTestCase {

    public void testAClickRunsTheActionOfThePartWithTheEditorOfTheClick() {
        myFixture.configureByText("click.txt", "text");
        // Another editor than the selected one, which the action must not get instead
        Editor editor = EditorFactory.getInstance().createEditor(myFixture.getEditor().getDocument(), getProject());
        try {
            var clicked = new CopyOnWriteArrayList<Editor>();
            var payload = LSPDeclarativeInlayActionHandler.createPayload(getProject(), clicked::add);

            var handler = InlayActionHandler.Companion.getActionHandler(LSPDeclarativeInlayActionHandler.HANDLER_ID);
            assertInstanceOf(handler, LSPDeclarativeInlayActionHandler.class);
            var click = new MouseEvent(editor.getContentComponent(), MouseEvent.MOUSE_CLICKED,
                    System.currentTimeMillis(), 0, 0, 0, 1, false);
            handler.handleClick(new EditorMouseEvent(editor, click, EditorMouseEventArea.EDITING_AREA), payload);

            assertEquals("the action runs once, with the editor of the click", List.of(editor), clicked);
        } finally {
            EditorFactory.getInstance().releaseEditor(editor);
        }
    }
}
