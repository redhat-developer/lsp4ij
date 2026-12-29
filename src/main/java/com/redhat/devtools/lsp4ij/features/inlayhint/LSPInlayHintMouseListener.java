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

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.editor.event.EditorMouseEvent;
import com.intellij.openapi.editor.event.EditorMouseEventArea;
import com.intellij.openapi.editor.event.EditorMouseListener;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.awt.event.MouseEvent;

/**
 * Inserts an inlay hint on a double-click, as VS Code does, when the language server gave it with text edits (#2951).
 * IntelliJ tells the handlers of an inlay hint only of a click with Ctrl, or Cmd on macOS, which runs a command.
 */
@ApiStatus.Internal
public class LSPInlayHintMouseListener implements EditorMouseListener {

    /**
     * As the button goes down for the second time: IntelliJ selects the word next to the hint then, unless the event is
     * consumed, and tells of no click.
     */
    @Override
    public void mousePressed(@NotNull EditorMouseEvent event) {
        var editor = event.getEditor();
        var project = editor.getProject();
        var inlay = event.getInlay();
        MouseEvent press = event.getMouseEvent();
        if (inlay == null || project == null || event.isConsumed()
                || event.getArea() != EditorMouseEventArea.EDITING_AREA || press.getButton() != MouseEvent.BUTTON1
                || press.getClickCount() != 2 || press.isControlDown() || press.isMetaDown() || press.isAltDown()
                || press.isShiftDown()) {
            return;
        }
        var insertion = InsertableInlayHints.findInsertion(project, editor, inlay);
        if (insertion != null) {
            event.consume();
            // Once the editor has handled the event
            ApplicationManager.getApplication().invokeLater(insertion, ModalityState.stateForComponent(
                    editor.getComponent()), project.getDisposed());
        }
    }
}
