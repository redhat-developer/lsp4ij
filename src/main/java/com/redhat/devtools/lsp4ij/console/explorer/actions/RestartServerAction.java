/*******************************************************************************
 * Copyright (c) 2023 Red Hat Inc. and others.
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
import com.intellij.ui.treeStructure.Tree;
import com.redhat.devtools.lsp4ij.LanguageServerManager;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

/**
 * Action to restart the selected language server process from the language explorer.
 */
public class RestartServerAction extends TreeAction implements DumbAware {

    public static final String ACTION_ID = "lsp.console.explorer.restart";

    @Override
    protected void actionPerformed(@NotNull Tree tree, @NotNull AnActionEvent e) {
        LanguageServerWrapper languageServer = getSelectedLanguageServer(tree);
        if (languageServer != null) {
            restart(languageServer);
        }
    }

    /**
     * Restarts the given language server, or starts the one of its root if it went meanwhile. The other instances of
     * its definition stay as they are, as the ones which the user paused.
     *
     * @param languageServer the language server.
     */
    @ApiStatus.Internal
    public static void restart(@NotNull LanguageServerWrapper languageServer) {
        if (!languageServer.isDisposed()) {
            if (languageServer.getInstanceRoot() != null) {
                languageServer.restartOnItsOwn();
            } else {
                languageServer.restart();
            }
            return;
        }
        startTheLanguageServerOfItsRoot(languageServer);
    }

    /**
     * Starts the language server of the root of the given one, which went while its node stayed, and which takes the
     * node over.
     *
     * @param languageServer the disposed language server of a node.
     */
    static void startTheLanguageServerOfItsRoot(@NotNull LanguageServerWrapper languageServer) {
        var options = new LanguageServerManager.StartOptions().setForceStart(true).setWillEnable(true);
        var manager = LanguageServerManager.getInstance(languageServer.getProject());
        var instanceRoot = languageServer.getInstanceRoot();
        if (instanceRoot != null) {
            manager.start(languageServer.getServerDefinition().getId(), instanceRoot, options);
        } else {
            manager.start(languageServer.getServerDefinition(), options);
        }
    }
}
