/*******************************************************************************
 * Copyright (c) 2027 Red Hat Inc. and others.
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
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.console.explorer.RestartWithDebugDialog;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.function.Supplier;

/**
 * Action to restart the selected language server process with a debug port, which it asks for, for one start (#3077).
 */
@ApiStatus.Internal
public class RestartWithDebugServerAction extends TreeAction implements DumbAware {

    public static final String ACTION_ID = "lsp.console.explorer.restart.with.debug";

    @Override
    protected void actionPerformed(@NotNull Tree tree, @NotNull AnActionEvent e) {
        askAndRestart(() -> getSelectedLanguageServer(tree));
    }

    /**
     * Asks for the debug port, and restarts the given language server with it.
     *
     * @param languageServer gives the language server of the process, as another one can take its place while the
     *                       dialog is open.
     */
    public static void askAndRestart(@NotNull Supplier<@Nullable LanguageServerWrapper> languageServer) {
        var asked = languageServer.get();
        if (asked == null || !asked.canRestartWithDebug()) {
            return;
        }
        var dialog = new RestartWithDebugDialog(asked);
        dialog.show();
        if (!dialog.isOK()) {
            return;
        }
        var current = languageServer.get();
        if (current != null && !current.isDisposed()
                && current.getServerDefinition() == asked.getServerDefinition()) {
            current.restartWithDebug(dialog.getOptions());
        }
    }
}
