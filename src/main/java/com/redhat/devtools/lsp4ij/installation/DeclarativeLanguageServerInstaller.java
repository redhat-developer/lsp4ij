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
package com.redhat.devtools.lsp4ij.installation;

import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.LanguageServerManager;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerManager;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.RuntimeVersionOffer;
import com.redhat.devtools.lsp4ij.installation.updates.InstalledReleases;
import com.redhat.devtools.lsp4ij.installation.updates.ReleaseUpdateChecker;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.LanguageServerEnablement;
import java.util.function.Consumer;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Abstract base class for declarative language server installers in IntelliJ.
 * <p>
 * This class provides a framework for installing language servers based on
 * a {@code serverInstallerDescriptor}, typically declared in a {@code installer.json}
 * file associated with a {@link LanguageServerDefinition}.
 * </p>
 *
 * <p>
 * It supports both checking and executing installation steps via a {@link ServerInstallerManager}
 * using an {@link InstallerContext}. Subclasses must provide a concrete implementation of
 * {@link #getServerInstallerDescriptor()} to specify how the installer descriptor is resolved.
 * </p>
 *
 * <p>
 * If no installer descriptor is available, or if the descriptor is not meant to be executed,
 * the language server is considered already installed.
 * </p>
 *
 * @see LanguageServerInstallerBase
 * @see ServerInstallerDescriptor
 * @see ServerInstallerManager
 */
public abstract class DeclarativeLanguageServerInstaller extends LanguageServerInstallerBase {

    /**
     * Constructs a new declarative language server installer with no initial definition.
     */
    public DeclarativeLanguageServerInstaller() {
        this(null);
    }

    /**
     * Constructs a new declarative language server installer for the given definition.
     *
     * @param serverDefinition the language server definition
     */
    public DeclarativeLanguageServerInstaller(@Nullable LanguageServerDefinition serverDefinition) {
        super(serverDefinition);
    }

    /**
     * Checks whether the language server installation is needed or already completed.
     * <p>
     * If a {@link ServerInstallerDescriptor} is provided and marked as executable,
     * defers to {@link #execute(CompletableFuture)} to proceed with installation checks.
     * </p>
     *
     * @return a {@link CompletableFuture} indicating the installation status
     */
    @Override
    public @NotNull CompletableFuture<ServerInstallationStatus> checkInstallation() {
        ServerInstallerDescriptor serverInstallerDescriptor = getServerInstallerDescriptor();
        if (serverInstallerDescriptor == null) {
            // The user defined language server doesn't define an installer.json
            // we consider that installation is done
            return INSTALLED_FUTURE;
        }
        if (!canExecute(serverInstallerDescriptor)) {
            // The installer cannot be executed
            // we consider that installation is done
            return INSTALLED_FUTURE;
        }
        if (ServerInstallerManager.getInstance().isNotCheckable(serverInstallerDescriptor, getProject())) {
            // The installer needs a newer LSP4IJ, which would misread its check and its run (#2090): the server
            // starts as one without an installer
            return INSTALLED_FUTURE;
        }
        return execute(super.checkInstallation());
    }

    /**
     * Hook method to optionally wrap or modify the given future for installation checking.
     * Subclasses may override to add additional logic (e.g., notifications, logging).
     *
     * @param checkInstallationFuture the future returned by the superclass
     * @return the modified or original future
     */
    protected @NotNull CompletableFuture<ServerInstallationStatus> execute(@NotNull CompletableFuture<ServerInstallationStatus> checkInstallationFuture) {
        return checkInstallationFuture;
    }

    /**
     * Executes a declarative check for whether the language server is already installed.
     * <p>
     * This uses the {@link ServerInstallerManager} in CHECK mode and disables user notifications.
     * </p>
     *
     * @param indicator the IntelliJ progress indicator
     * @return {@code true} if the server is already installed; {@code false} otherwise
     * @throws Exception if an error occurs during the check
     */
    @Override
    protected boolean checkServerInstalled(@NotNull ProgressIndicator indicator) throws Exception {
        ServerInstallerDescriptor serverInstallerDescriptor = getServerInstallerDescriptor();
        if (serverInstallerDescriptor == null) {
            return true;
        }
        var context = createInstallerContext(InstallerContext.InstallerAction.CHECK, indicator);
        context.setShowNotification(false);
        return ServerInstallerManager.getInstance().install(serverInstallerDescriptor, context);
    }
    @Override
    protected boolean isServerEnabled() {
        var serverDefinition = getServerDefinition();
        return serverDefinition == null || !LanguageServerEnablement.isDisabledInOpenProjects(serverDefinition);
    }

    /**
     * Returns the question to ask before the language server is installed by itself, at its start, when its
     * {@code installer.json} says {@code "scope": "global"}, as it installs the language server into the user's
     * environment outside LSP4IJ, and null otherwise (#1958).
     *
     * @return the question to ask before the language server is installed by itself, or null.
     */
    @Override
    protected @Nullable InstallQuestion getInstallQuestion() {
        var serverDefinition = getServerDefinition();
        var project = getCommandsProject();
        var descriptor = getServerInstallerDescriptor();
        var server = serverDefinition instanceof CommandLineUpdater commandLineUpdater ? commandLineUpdater : null;
        var question = InstallQuestion.of(descriptor, getServerName(), project, server,
                serverDefinition != null
                        ? new InstallQuestion.ServerSettingsPage(ServerInstallerDescriptor.ServerKind.LANGUAGE_SERVER,
                        serverDefinition.getId())
                        : null);
        if (question == null || server == null) {
            return question;
        }
        // The server may be there, in a version of its runtime which mise or asdf don't set for the project (#2865)
        var context = createInstallerContext(InstallerContext.InstallerAction.CHECK, new EmptyProgressIndicator());
        return question.withVersionOffer(RuntimeVersionOffer.find(descriptor,
                InstallQuestion.getProgram(server, project), project, context.getEnvironment(), this));
    }

    /**
     * Determines whether the installer should be executed on language server startup.
     *
     * @param serverInstallerDescriptor the installer descriptor to inspect
     * @return {@code true} if executable; {@code false} otherwise
     */
    protected boolean canExecute(@NotNull ServerInstallerDescriptor serverInstallerDescriptor) {
        return serverInstallerDescriptor.isExecuteOnStartServer();
    }

    /**
     * Runs the declarative installation process using the {@link ServerInstallerManager}
     * in RUN mode.
     *
     * @param indicator the IntelliJ progress indicator
     * @throws Exception if the installation fails
     */
    @Override
    protected void install(@NotNull ProgressIndicator indicator) throws Exception {
        ServerInstallerDescriptor serverInstallerDescriptor = getServerInstallerDescriptor();
        if (serverInstallerDescriptor == null) {
            return;
        }
        setRunFailed(false);
        var context = createInstallerContext(InstallerContext.InstallerAction.RUN, indicator);
        // Once another installation into the same directory, which it waited for, installed the server, as with the
        // CSS and ESLint language servers, an installation that the check started isn't needed
        context.setCheckAgainAfterWaiting(isInstallingAfterFailedCheck());
        if (!ServerInstallerManager.getInstance().install(serverInstallerDescriptor, context)) {
            // The run failed, as its output and its notification say. The installation ends as before, and the language
            // server starts: a run can report a failure for a server that it installed, as when a command of an
            // installer that a user wrote prints a warning on its standard error. See hasRunFailed()
            setRunFailed(true);
        }
    }

    @Override
    public boolean hasStartCheck() {
        var serverInstallerDescriptor = getServerInstallerDescriptor();
        return serverInstallerDescriptor != null && serverInstallerDescriptor.getStart() != null;
    }

    @Override
    public @Nullable InstallerContext.StartFailure checkStart(@Nullable Project project,
                                                             @Nullable String commandLine,
                                                             @Nullable String startDirectory,
                                                             @Nullable Map<String, String> environment,
                                                             @Nullable Runnable startAgain,
                                                             @NotNull Consumer<String> runtimePath) {
        // Once the runtime runs, an installation which failed without it, as npm install, runs again before the start
        Runnable installAndStartAgain = startAgain == null ? null : () -> {
            if (hasRunFailed()) {
                // A restart alone doesn't install the server
                installAgain(project);
            } else {
                startAgain.run();
            }
        };
        return ServerInstallerManager.checkStart(getServerInstallerDescriptor(), project, commandLine, startDirectory,
                environment, installAndStartAgain, runtimePath, this::getConsoleProviders);
    }

    /**
     * Creates an {@link InstallerContext} for the given action and attaches
     * the provided {@link ProgressIndicator}.
     *
     * @param action    the action to be performed (CHECK or RUN)
     * @param indicator the progress indicator to report progress
     * @return a fully initialized {@link InstallerContext}
     */
    protected @NotNull InstallerContext createInstallerContext(@NotNull InstallerContext.InstallerAction action,
                                                               @NotNull ProgressIndicator indicator) {
        var context = new InstallerContext(getCommandsProject(), action);
        context.setProgressIndicator(indicator);
        context.setConsoleProviders(this::getConsoleProviders);
        // What the installation printed, from the notification which says how it ended, failed or not, as the Settings
        // dialog has it in its balloon, over which the LSP Consoles can't be seen (#2772)
        context.addNotificationAction(new ShowInstallerOutputAction(context.getOutput(), getServerName()));
        var installationContext = getActiveInstallationContext();
        if (installationContext != null) {
            context.setNotificationListener(installationContext.getNotificationListener());
            context.setNotificationPreparer(installationContext.getNotificationPreparer());
            context.setUserInitiated(installationContext.isUserInitiated());
        }
        // A successful run keeps the releases that it downloaded, for the check of a newer release (#2835)
        context.setInstalledServerKey(getInstalledServerKey());
        // Once the runtime which it needs is downloaded, from the notification of its failure (#3017)
        context.setStartAgain(() -> installAgain(context.getProject()));
        return context;
    }

    /**
     * Installs the language server, and starts it in the given project, on the request of the user.
     */
    private void installAgain(@Nullable Project project) {
        var serverDefinition = getServerDefinition();
        if (serverDefinition != null && project != null && !project.isDisposed()) {
            LanguageServerManager.getInstance(project).install(serverDefinition, new ServerInstallationContext()
                    .setForceInstall(true)
                    .setStartServerAfterInstallation(true)
                    .setUserInitiated(true));
        }
    }

    /**
     * Checks in the background whether a newer release of what this installer downloaded is available, at most once a
     * day, as the start of the language server does (#2835).
     */
    @ApiStatus.Internal
    public void checkForNewerRelease() {
        String serverKey = getInstalledServerKey();
        if (serverKey != null) {
            ReleaseUpdateChecker.checkIfDue(serverKey, this::getServerInstallerDescriptor);
        }
    }

    private @Nullable String getInstalledServerKey() {
        var serverDefinition = getServerDefinition();
        String id = serverDefinition != null ? serverDefinition.getId() : null;
        return id != null ? InstalledReleases.languageServerKey(id) : null;
    }

    /**
     * Returns the installer descriptor used to drive the declarative installation process.
     * <p>
     * Subclasses must provide this to define how the {@code installer.json} is resolved.
     * </p>
     *
     * @return the installer descriptor, or {@code null} if none is available
     */
    protected abstract @Nullable ServerInstallerDescriptor getServerInstallerDescriptor();

    @ApiStatus.Internal
    @Override
    public @Nullable ServerInstallerDescriptor getDeclaredInstaller() {
        return getServerInstallerDescriptor();
    }
}
