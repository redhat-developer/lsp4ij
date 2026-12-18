/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.console.explorer.actions;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.ui.treeStructure.Tree;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerProcessTreeNode;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerTreeNode;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.LanguageServerEnablement;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.tree.TreePath;

/**
 * Switches the language server of the selected node off in its settings, in all projects or in the project of the LSP
 * Consoles, and stops it there: unlike Stop, it stays off after a restart of the IDE, until it is switched on again in
 * its settings or with Enable and Start. The {@code Disable} menu of a language server and of its instances has one
 * action for each scope, each grayed out where its own scope already switches the language server off: In This Project
 * stays available while the language server is disabled in all projects, so that it stays off in this project once it
 * is switched on again in all projects. The LSP Consoles leave the menu out for a language server whose plugin doesn't
 * let the user stop it.
 */
public abstract class DisableServerAction extends TreeAction implements DumbAware {

    /**
     * The id of the {@code Disable} menu, with {@link InAllProjects} and {@link InThisProject}.
     */
    public static final String GROUP_ID = "lsp.console.explorer.disable";

    private final @NotNull LanguageServerEnablement.Scope scope;

    protected DisableServerAction(@NotNull LanguageServerEnablement.Scope scope) {
        this.scope = scope;
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        // It reads the selection of the tree
        return ActionUpdateThread.EDT;
    }

    @Override
    public void update(@NotNull AnActionEvent e) {
        var target = findTarget(getTree(e), e);
        // A language server which a project shares is switched off in its project only
        boolean hasScope = target == null || LanguageServerEnablement.hasScope(target.definition(), scope);
        e.getPresentation().setVisible(hasScope);
        e.getPresentation().setEnabled(target != null && hasScope
                && LanguageServerEnablement.isEnabled(target.definition(), scope, target.project()));
    }

    @Override
    protected void actionPerformed(@NotNull Tree tree, @NotNull AnActionEvent e) {
        var target = findTarget(tree, e);
        if (target != null) {
            LanguageServerEnablement.setEnabled(target.definition(), scope, false, target.project());
        }
    }

    /**
     * Returns the language server of the selected node, a language server or one of its instances, with the project
     * of the LSP Consoles, and null if there is none.
     */
    private static @Nullable Target findTarget(@Nullable Tree tree, @NotNull AnActionEvent e) {
        TreePath path = tree != null ? tree.getSelectionPath() : null;
        Object node = path != null ? path.getLastPathComponent() : null;
        if (node instanceof LanguageServerProcessTreeNode processTreeNode) {
            var languageServer = processTreeNode.getLanguageServer();
            return Target.of(languageServer.getServerDefinition(), languageServer.getProject());
        }
        if (node instanceof LanguageServerTreeNode serverTreeNode) {
            Project project = serverTreeNode.getProject();
            return Target.of(serverTreeNode.getServerDefinition(), project != null ? project : e.getProject());
        }
        return null;
    }

    private record Target(@NotNull LanguageServerDefinition definition, @NotNull Project project) {

        static @Nullable Target of(@NotNull LanguageServerDefinition definition, @Nullable Project project) {
            return project != null && !project.isDisposed() ? new Target(definition, project) : null;
        }
    }

    /**
     * Switches the language server of the selected node off in all projects.
     */
    public static final class InAllProjects extends DisableServerAction {

        public InAllProjects() {
            super(LanguageServerEnablement.Scope.ALL_PROJECTS);
        }
    }

    /**
     * Switches the language server of the selected node off in the project of the LSP Consoles.
     */
    public static final class InThisProject extends DisableServerAction {

        public InThisProject() {
            super(LanguageServerEnablement.Scope.PROJECT);
        }
    }
}
