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

import com.intellij.icons.AllIcons;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.installation.ServerInstallationContext;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Action to re-install the selected language server definition/process.
 */
public class ReinstallServerAction extends InstallServerActionBase {

    public ReinstallServerAction(@NotNull LanguageServerDefinition serverDefinition,
                                 @NotNull Project project) {
        super(new ServerInstallationContext().setForceInstall(true), serverDefinition, project);
        initPresentation();
    }

    @ApiStatus.Internal
    public ReinstallServerAction(@NotNull Supplier<@Nullable LanguageServerDefinition> serverDefinitionSupplier,
                                 @NotNull Predicate<@NotNull LanguageServerDefinition> canInstall,
                                 @NotNull ActionUpdateThread updateThread,
                                 @NotNull Project project) {
        super(new ServerInstallationContext().setForceInstall(true), serverDefinitionSupplier, canInstall, updateThread, project);
        initPresentation();
    }

    private void initPresentation() {
        getTemplatePresentation().setText(LanguageServerBundle.message("action.lsp.console.explorer.reinstall.server.text"));
        getTemplatePresentation().setDescription(LanguageServerBundle.message("action.lsp.console.explorer.reinstall.server.description"));
        // Arrows, as the settings page of the language servers has had: a reinstall replaces what is installed, and
        // its icon tells it from the one of Install if Needed, next to it (#2765)
        getTemplatePresentation().setIcon(AllIcons.Actions.ForceRefresh);
    }

}
