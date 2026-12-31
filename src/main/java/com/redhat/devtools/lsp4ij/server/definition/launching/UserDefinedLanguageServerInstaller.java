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
package com.redhat.devtools.lsp4ij.server.definition.launching;

import com.intellij.ide.actions.ShowLogAction;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.util.text.StringUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.ServerMessageHandler;
import com.redhat.devtools.lsp4ij.installation.DeclarativeLanguageServerInstaller;
import com.redhat.devtools.lsp4ij.installation.ServerInstallationContext;
import com.redhat.devtools.lsp4ij.installation.ServerInstallationStatus;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.launching.ServerLocalValues;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerSettings;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerStore;
import com.redhat.devtools.lsp4ij.launching.ui.UICommandLineUpdater;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;

/**
 * Language server installer specifically for user-defined language servers.
 * <p>
 * This implementation extends {@link DeclarativeLanguageServerInstaller}
 * and provides additional logic for remembering whether installation
 * has already been performed, in order to prevent re-installation
 * on subsequent startups.
 * </p>
 *
 * <p>
 * It also configures the {@link InstallerContext} to include a {@link UICommandLineUpdater}
 * based on the user-defined language server settings.
 * </p>
 */
public class UserDefinedLanguageServerInstaller extends DeclarativeLanguageServerInstaller {

    private boolean initialized;

    /**
     * Constructs a new installer for the specified user-defined language server definition.
     *
     * @param serverDefinition the user-defined server definition
     */
    public UserDefinedLanguageServerInstaller(@Nullable LanguageServerDefinition serverDefinition) {
        super(serverDefinition);
        this.initialized = false;
    }

    /**
     * Executes the installation check and ensures settings are updated once.
     *
     * @param checkInstallationFuture future representing the status of the check
     * @return the same future passed as input
     */
    @Override
    protected @NotNull CompletableFuture<ServerInstallationStatus> execute(@NotNull CompletableFuture<ServerInstallationStatus> checkInstallationFuture) {
        if (!initialized) {
            initialize(checkInstallationFuture);
        }
        return checkInstallationFuture;
    }

    /**
     * Registers a one-time completion handler that sets {@code installAlreadyDone = true}
     * in the user's configuration once the installation check completes, unless the installation or its run failed.
     *
     * @param checkInstallationFuture the future to attach the handler to
     */
    private synchronized void initialize(@NotNull CompletableFuture<ServerInstallationStatus> checkInstallationFuture) {
        if (initialized) {
            return;
        }
        checkInstallationFuture.handle((result, error) -> {
            var settings = getSettings();
            // An installation whose run failed, or which failed, isn't done, so that the first start of the language
            // server in the next IDE session checks it again, and installs the server if the check fails. One that the
            // user cancelled is done, as before, so that the installer doesn't run again by itself
            if (settings != null && !hasRunFailed() && (error == null || error instanceof CancellationException)) {
                setInstallAlreadyDone(true);
            }
            return result;
        });
        initialized = true;
    }

    /**
     * Returns the installer descriptor for the current user-defined language server.
     *
     * @return the installer descriptor, or {@code null} if not available
     */
    @Override
    protected @Nullable ServerInstallerDescriptor getServerInstallerDescriptor() {
        var serverDefinition = getUserDefinedLanguageServerDefinition();
        return serverDefinition != null ? serverDefinition.getServerInstallerDescriptor() : null;
    }

    @Override
    protected boolean checkServerInstalled(@NotNull ProgressIndicator indicator) throws Exception {
        if (isBrokenDescriptor()) {
            // Treat a broken installer descriptor as installed so the server can still start
            // with its configured command; explicit user Install reports "Install error" via notifyAlreadyInstalled.
            return true;
        }
        var descriptor = getServerInstallerDescriptor();
        if (descriptor != null && hasNoCheckOrRunTasks(descriptor)) {
            var activeContext = getActiveInstallationContext();
            // On automatic startup, treat start-only / metadata-only installers as already satisfied so no spurious
            // "Nothing to install" warning appears; explicit user actions proceed to report "Nothing to install".
            return activeContext == null || !activeContext.isUserInitiated();
        }
        return super.checkServerInstalled(indicator);
    }

    @Override
    protected void install(@NotNull ProgressIndicator indicator) throws Exception {
        if (hasBrokenDescriptorAndReport()) {
            return;
        }
        super.install(indicator);
    }

    @Override
    protected void notifyAlreadyInstalled(@NotNull ServerInstallationContext context) {
        if (isBrokenDescriptor()) {
            reportBrokenDescriptorError(context);
            return;
        }
        var descriptor = getServerInstallerDescriptor();
        if (descriptor != null && hasNoCheckOrRunTasks(descriptor)) {
            var notification = new Notification(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID,
                    StringUtil.escapeXmlEntities(LanguageServerBundle.message(
                            "server.installer.nothing.to.install.title", descriptor.getNameWithKind())),
                    "The installer has no <code>run</code>.",
                    NotificationType.WARNING);
            Notifications.Bus.notify(notification, getProject());
            var listener = context.getNotificationListener();
            if (listener != null) {
                listener.accept(notification);
            }
            return;
        }
        super.notifyAlreadyInstalled(context);
    }

    private static boolean hasNoCheckOrRunTasks(@NotNull ServerInstallerDescriptor descriptor) {
        return descriptor.getCheck() == null
                && descriptor.getRun() == null
                && descriptor.checkMinLsp4ijVersion() == null;
    }

    private boolean isBrokenDescriptor() {
        var serverDefinition = getUserDefinedLanguageServerDefinition();
        return serverDefinition != null
                && serverDefinition.getServerInstallerDescriptor() == null
                && serverDefinition.getServerInstallerDescriptorError() != null;
    }

    private boolean hasBrokenDescriptorAndReport() {
        if (!isBrokenDescriptor()) {
            return false;
        }
        var activeContext = getActiveInstallationContext();
        if (activeContext != null && activeContext.isUserInitiated()) {
            reportBrokenDescriptorError(activeContext);
        }
        return true;
    }

    private void reportBrokenDescriptorError(@NotNull ServerInstallationContext context) {
        var serverDefinition = getUserDefinedLanguageServerDefinition();
        if (serverDefinition == null) {
            return;
        }
        String error = serverDefinition.getServerInstallerDescriptorError();
        if (error == null) {
            return;
        }
        var notification = new Notification(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID,
                "Install error",
                error,
                NotificationType.ERROR);
        if (ShowLogAction.isSupported()) {
            notification.addAction(ShowLogAction.notificationAction());
        }
        Notifications.Bus.notify(notification, getProject());
        var listener = context.getNotificationListener();
        if (listener != null) {
            listener.accept(notification);
        }
    }

    /**
     * Creates an installer context and attaches a UI-based command-line updater.
     *
     * @param action    the installer action (CHECK or RUN)
     * @param indicator the progress indicator
     * @return the customized installer context
     */
    @Override
    protected @NotNull InstallerContext createInstallerContext(InstallerContext.@NotNull InstallerAction action,
                                                               @NotNull ProgressIndicator indicator) {
        var context = super.createInstallerContext(action, indicator);
        var serverDefinition = getUserDefinedLanguageServerDefinition();
        if (serverDefinition != null) {
            context.setCommandLineUpdater(new UICommandLineUpdater(serverDefinition, getProject()));
        }
        return context;
    }

    /**
     * Gets the user-defined language server definition, if applicable.
     *
     * @return the {@link UserDefinedLanguageServerDefinition}, or {@code null} if not applicable
     */
    private @Nullable UserDefinedLanguageServerDefinition getUserDefinedLanguageServerDefinition() {
        var serverDefinition = getServerDefinition();
        if (serverDefinition instanceof UserDefinedLanguageServerDefinition ls) {
            return ls;
        }
        return null;
    }

    /**
     * Checks if installation should be executed, even if the descriptor says not to.
     * <p>
     * If {@link ServerLocalValues#isInstallAlreadyDone(String)} is false for a language server which its store has,
     * installation will proceed regardless of the descriptor's settings.
     * </p>
     *
     * @param serverInstallerDescriptor the installer descriptor
     * @return {@code true} if installation should proceed
     */
    @Override
    protected boolean canExecute(@NotNull ServerInstallerDescriptor serverInstallerDescriptor) {
        if (super.canExecute(serverInstallerDescriptor)) {
            return true;
        }
        UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings settings = getSettings();
        if (settings != null) {
            return !isInstallAlreadyDone();
        }
        return false;
    }

    /**
     * Retrieves the user's stored settings for the current user-defined language server.
     *
     * @return the item settings or {@code null} if not found
     */
    private UserDefinedLanguageServerSettings.@Nullable UserDefinedLanguageServerItemSettings getSettings() {
        var serverDefinition = getUserDefinedLanguageServerDefinition();
        if (serverDefinition == null) {
            return null;
        }
        String languageServerId = serverDefinition.getId();
        return UserDefinedLanguageServerStore.of(serverDefinition).getItemSettings(languageServerId);
    }

    /**
     * Returns true if the installer of the current user-defined language server has run, as the values which its store
     * keeps on this machine for it say, and false otherwise.
     */
    private boolean isInstallAlreadyDone() {
        var serverDefinition = getUserDefinedLanguageServerDefinition();
        return serverDefinition != null && UserDefinedLanguageServerStore.of(serverDefinition)
                .localValuesOf(serverDefinition)
                .isInstallAlreadyDone(serverDefinition.getId());
    }

    /**
     * Sets whether the installer of the current user-defined language server has run, in the values which its store
     * keeps on this machine for it: not for another one of its id, which replaced it while it ran (#2588).
     */
    private void setInstallAlreadyDone(boolean installAlreadyDone) {
        var serverDefinition = getUserDefinedLanguageServerDefinition();
        if (serverDefinition != null) {
            UserDefinedLanguageServerStore.of(serverDefinition).localValuesOf(serverDefinition)
                    .setInstallAlreadyDone(serverDefinition.getId(), installAlreadyDone);
        }
    }


    @Override
    public void reset() {
        super.reset();
        var settings = getSettings();
        if (settings != null) {
            setInstallAlreadyDone(false);
        }
    }
}
