/*******************************************************************************
 * Copyright (c) 2025 Red Hat Inc. and others.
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
import com.redhat.devtools.lsp4ij.LanguageServerManager;
import com.redhat.devtools.lsp4ij.installation.ServerInstallationContext;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Base Action to install the selected language server definition/process.
 */
public abstract class InstallServerActionBase extends AnAction implements DumbAware {

    private final @NotNull Supplier<@Nullable LanguageServerDefinition> serverDefinitionSupplier;
    private final @NotNull Predicate<@NotNull LanguageServerDefinition> canInstall;
    private final @NotNull ActionUpdateThread updateThread;
    private final @NotNull Project project;
    private final @NotNull ServerInstallationContext context;

    public InstallServerActionBase(@NotNull ServerInstallationContext context,
                                   @NotNull LanguageServerDefinition serverDefinition,
                                   @NotNull Project project) {
        this(context, () -> serverDefinition, LanguageServerDefinition::hasInstaller, ActionUpdateThread.BGT, project);
    }

    @ApiStatus.Internal
    protected InstallServerActionBase(@NotNull ServerInstallationContext context,
                                      @NotNull Supplier<@Nullable LanguageServerDefinition> serverDefinitionSupplier,
                                      @NotNull Predicate<@NotNull LanguageServerDefinition> canInstall,
                                      @NotNull ActionUpdateThread updateThread,
                                      @NotNull Project project) {
        this.context = context
                .setStartServerAfterInstallation(false);
        this.serverDefinitionSupplier = serverDefinitionSupplier;
        this.canInstall = canInstall;
        this.updateThread = updateThread;
        this.project = project;
    }

    @Override
    public void update(@NotNull AnActionEvent e) {
        LanguageServerDefinition serverDefinition = serverDefinitionSupplier.get();
        boolean enabled = !project.isDisposed()
                && serverDefinition != null
                && canInstall.test(serverDefinition);
        e.getPresentation().setEnabled(enabled);
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return updateThread;
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent anActionEvent) {
        if (project.isDisposed()) {
            return;
        }
        LanguageServerDefinition serverDefinition = serverDefinitionSupplier.get();
        if (serverDefinition == null || !canInstall.test(serverDefinition)) {
            return;
        }
        LanguageServerManager.getInstance(project)
                .install(serverDefinition, context);
    }
}
