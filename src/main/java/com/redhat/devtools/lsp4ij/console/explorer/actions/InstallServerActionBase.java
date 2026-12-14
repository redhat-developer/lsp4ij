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

import com.intellij.notification.Notification;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServerManager;
import com.redhat.devtools.lsp4ij.installation.ServerInstallationContext;
import com.redhat.devtools.lsp4ij.installation.ServerInstallerBase;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.function.BiConsumer;
import java.util.function.Consumer;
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
    private @Nullable BiConsumer<@NotNull AnActionEvent, @NotNull Notification> feedbackHandler;
    private @Nullable Consumer<@NotNull Notification> notificationPreparer;
    private @Nullable Supplier<@Nullable String> disabledReasonSupplier;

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

    @ApiStatus.Internal
    public void setFeedbackHandler(@Nullable BiConsumer<@NotNull AnActionEvent, @NotNull Notification> feedbackHandler) {
        this.feedbackHandler = feedbackHandler;
    }

    @ApiStatus.Internal
    public void setNotificationPreparer(@Nullable Consumer<@NotNull Notification> notificationPreparer) {
        this.notificationPreparer = notificationPreparer;
    }

    @ApiStatus.Internal
    public void setDisabledReasonSupplier(@Nullable Supplier<@Nullable String> disabledReasonSupplier) {
        this.disabledReasonSupplier = disabledReasonSupplier;
    }

    @Override
    public void update(@NotNull AnActionEvent e) {
        e.getPresentation().setDescription(getTemplatePresentation().getDescription());
        if (project.isDisposed()) {
            e.getPresentation().setEnabled(false);
            return;
        }
        String disabledReason = disabledReasonSupplier != null ? disabledReasonSupplier.get() : null;
        if (disabledReason != null) {
            e.getPresentation().setEnabled(false);
            e.getPresentation().setDescription(disabledReason);
            return;
        }
        LanguageServerDefinition serverDefinition = serverDefinitionSupplier.get();
        if (serverDefinition != null && isInstalling(serverDefinition)) {
            e.getPresentation().setEnabled(false);
            e.getPresentation().setDescription(LanguageServerBundle.message("action.lsp.console.explorer.install.server.running"));
            return;
        }
        boolean enabled = serverDefinition != null && canInstall.test(serverDefinition);
        e.getPresentation().setEnabled(enabled);
    }

    /**
     * Returns true while an installation of the given language server runs: another one, as a second Reinstall, would
     * end it, and with it the start of the language server which it stopped for itself, as the second one finds it
     * stopped (#2657).
     */
    private static boolean isInstalling(@NotNull LanguageServerDefinition serverDefinition) {
        return serverDefinition.getServerInstaller() instanceof ServerInstallerBase installer && installer.isInstalling();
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
        if (disabledReasonSupplier != null && disabledReasonSupplier.get() != null) {
            return;
        }
        LanguageServerDefinition serverDefinition = serverDefinitionSupplier.get();
        if (serverDefinition == null || !canInstall.test(serverDefinition) || isInstalling(serverDefinition)) {
            return;
        }
        ServerInstallationContext invocationContext = new ServerInstallationContext()
                .setForceInstall(context.isForceInstall())
                .setStartServerAfterInstallation(context.isStartServerAfterInstallation())
                .setUserInitiated(true);
        if (notificationPreparer != null) {
            invocationContext.setNotificationPreparer(notificationPreparer);
        }
        if (feedbackHandler != null) {
            invocationContext.setNotificationListener(notification -> feedbackHandler.accept(anActionEvent, notification));
        }
        LanguageServerManager.getInstance(project)
                .install(serverDefinition, invocationContext);
    }
}
