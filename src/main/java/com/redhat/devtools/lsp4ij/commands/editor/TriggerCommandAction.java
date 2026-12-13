/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.commands.editor;

import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.actionSystem.ex.ActionUtil;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.TextEditor;
import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.commands.LSPCommand;
import com.redhat.devtools.lsp4ij.commands.LSPCommandAction;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Base class for trigger command action.
 */
public class TriggerCommandAction extends LSPCommandAction {

    private final @NotNull String actionName;
    private final @NotNull String actionPlace;
    private final @NotNull ActionUiKind actionUiKind;

    /**
     * Creates an action which triggers the given action at the given place, without a kind of UI
     * ({@link ActionUiKind#NONE}), as a shortcut does.
     *
     * @param actionName  the id of the action to trigger.
     * @param actionPlace the place of the action event.
     */
    public TriggerCommandAction(@NotNull String actionName,
                                @NotNull String actionPlace) {
        this(actionName, actionPlace, ActionUiKind.NONE);
    }

    /**
     * Creates an action which triggers the given action at the given place, from the given kind of UI, as
     * {@link ActionUiKind#POPUP} for a place of a popup menu.
     *
     * @param actionName   the id of the action to trigger.
     * @param actionPlace  the place of the action event.
     * @param actionUiKind the kind of UI of the place.
     */
    public TriggerCommandAction(@NotNull String actionName,
                                @NotNull String actionPlace,
                                @NotNull ActionUiKind actionUiKind) {
        this.actionName = actionName;
        this.actionPlace = actionPlace;
        this.actionUiKind = actionUiKind;
    }

    @Override
    protected void commandPerformed(@NotNull LSPCommand command, @NotNull AnActionEvent e) {
        Project project = e.getProject();
        if (project == null) {
            return;
        }

        @Nullable TextEditor activeEditor = findActiveEditor(project);
        if (activeEditor == null) {
            return;
        }

        AnAction action = ActionManager.getInstance().getAction(actionName);
        if (action != null) {
            DataContext dataContext = createDataContext(activeEditor, project);
            // As the deprecated ActionUtil.invokeAction(AnAction, DataContext, String, InputEvent, Runnable) does, with
            // the kind of UI of the place given rather than told by the deprecated ActionPlaces.isPopupPlace (#1971)
            AnActionEvent event = AnActionEvent.createEvent(action, dataContext, null, actionPlace, actionUiKind, null);
            ActionUtil.performAction(action, event);
        }
    }

    private static DataContext createDataContext(TextEditor activeEditor, Project project) {
        SimpleDataContext.Builder contextBuilder = SimpleDataContext.builder();
        contextBuilder.add(CommonDataKeys.PROJECT, project)
                .add(CommonDataKeys.EDITOR, activeEditor.getEditor());
        return contextBuilder.build();
    }

    public static @Nullable TextEditor findActiveEditor(Project project) {
        FileEditorManager fileEditorManager = FileEditorManager.getInstance(project);
        FileEditor editor = fileEditorManager.getSelectedEditor();
        return editor instanceof TextEditor? (TextEditor) editor: null;
    }
}
