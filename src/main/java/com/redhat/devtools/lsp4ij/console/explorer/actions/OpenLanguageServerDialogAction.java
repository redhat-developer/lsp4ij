/*******************************************************************************
 * Copyright (c) 2024 Red Hat Inc. and others.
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
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.util.IconUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.launching.ui.NewLanguageServerDialog;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Set;
import java.util.function.Supplier;

/**
 * Action to open the new Language Server dialog: New Language Server..., with the {@code +} icon, in the LSP Consoles
 * and on the settings page of the language servers alike (#2765).
 */
public class OpenLanguageServerDialogAction extends AnAction implements DumbAware {

        private final Project project;
        private final @Nullable Supplier<? extends @NotNull Set<String>> takenNames;

        public OpenLanguageServerDialogAction(@NotNull Project project) {
            this(project, null);
        }

        /**
         * Creates the action whose dialog refuses the names which the given supplier gives, as the settings page of the
         * language servers gives those of its pages which aren't applied yet.
         *
         * @param project    the project.
         * @param takenNames gives the names which the new language server can't take, or null for those of the
         *                   language servers of the IDE and of the project.
         */
        @ApiStatus.Internal
        public OpenLanguageServerDialogAction(@NotNull Project project,
                                              @Nullable Supplier<? extends @NotNull Set<String>> takenNames) {
            super(
                    LanguageServerBundle.message("action.lsp.console.new.language.server.text"),
                    LanguageServerBundle.message("action.lsp.console.new.language.server.description"),
                    IconUtil.getAddIcon());
            this.project = project;
            this.takenNames = takenNames;
        }

        @Override
        public void actionPerformed(@NotNull AnActionEvent e) {
            if (project.isDisposed()) {
                return;
            }
            NewLanguageServerDialog dialog = new NewLanguageServerDialog(project);
            if (takenNames != null) {
                dialog.setTakenNames(takenNames);
            }
            dialog.show();
        }

        @Override
        public void update(@NotNull AnActionEvent e) {
            e.getPresentation().setEnabled(!project.isDisposed());
        }

        @Override
        public @NotNull ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.BGT;
        }
    }
