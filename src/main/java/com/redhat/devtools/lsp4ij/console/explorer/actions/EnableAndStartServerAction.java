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

import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.ui.treeStructure.Tree;
import com.redhat.devtools.lsp4ij.LanguageServerManager;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerProcessTreeNode;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerTreeNode;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.LanguageServerEnablement;
import com.redhat.devtools.lsp4ij.settings.actions.EnableAndStartLanguageServerAction;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.tree.TreePath;

/**
 * Switches on a language server that is switched off, as by a stop, its settings or too many failed starts, and starts
 * it: the instance of a selected process node, as the notification of too many failed starts does, or the language
 * server of a selected language server node. A language server that the user switched off in its settings is switched
 * on there too, in all projects and in this one.
 */
public class EnableAndStartServerAction extends TreeAction implements DumbAware {

    public static final String ACTION_ID = "lsp.console.explorer.enable.and.start";

    @Override
    protected void actionPerformed(@NotNull Tree tree, @NotNull AnActionEvent e) {
        TreePath path = tree.getSelectionPath();
        Object node = path != null ? path.getLastPathComponent() : null;
        enableAndStart(node, e.getProject());
    }

    /**
     * Switches the language server of the given node on, and starts it.
     *
     * @param node         the node of a language server or of a process.
     * @param eventProject the project for a language server node without one.
     */
    @ApiStatus.Internal
    public static void enableAndStart(@Nullable Object node, @Nullable Project eventProject) {
        if (node instanceof LanguageServerProcessTreeNode processTreeNode) {
            enableAndStart(processTreeNode.getLanguageServer());
        } else if (node instanceof LanguageServerTreeNode serverTreeNode) {
            Project project = serverTreeNode.getProject() != null ? serverTreeNode.getProject() : eventProject;
            if (project != null && !project.isDisposed()) {
                LanguageServerEnablement.enableInAllScopes(serverTreeNode.getServerDefinition(), project);
                enableAndStart(serverTreeNode.getServerDefinition(), project);
            }
        }
    }

    private static void enableAndStart(@NotNull LanguageServerWrapper languageServer) {
        if (languageServer.isDisposed()) {
            // Its settings first, which would keep it off otherwise, as the enableAndStart of the notification does
            LanguageServerEnablement.enableInAllScopes(languageServer.getServerDefinition(), languageServer.getProject());
            RestartServerAction.startTheLanguageServerOfItsRoot(languageServer);
        } else {
            // Its settings too, as the notification of too many failed starts does
            EnableAndStartLanguageServerAction.enableAndStart(languageServer);
        }
    }

    private static void enableAndStart(@NotNull LanguageServerDefinition serverDefinition, @NotNull Project project) {
        // The definition, which a stop switched off for the IDE session, as its settings are switched on already: the
        // start then switches on the instances which a stop or too many failed starts switched off, and starts them
        serverDefinition.setEnabled(true, project);
        LanguageServerManager.getInstance(project).start(serverDefinition, new LanguageServerManager.StartOptions()
                .setWillEnable(true)
                // An instance which runs goes on
                .setForceRestart(false)
                // Without a file, nothing tells which instance of a definition with several to create: the open files
                // start theirs
                .setForceStart(!serverDefinition.hasServerInstances()));
    }
}
