/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.installation;

import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.redhat.devtools.lsp4ij.*;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatureAware;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.ref.WeakReference;

/**
 * Base class to install language server.
 */
public abstract class LanguageServerInstallerBase extends ServerInstallerBase implements LSPClientFeatureAware {

    private final @Nullable LanguageServerDefinition serverDefinition;
    private @Nullable LSPClientFeatures clientFeatures;
    // The project whose language server asked last, for an installer which the projects share, and the one of the
    // installation, which it keeps while others ask (#2945)
    private volatile @NotNull WeakReference<@Nullable Project> askingProject = new WeakReference<>(null);
    private volatile @NotNull WeakReference<@Nullable Project> commandsProject = askingProject;


    public LanguageServerInstallerBase() {
        this(null);
    }

    public LanguageServerInstallerBase(@Nullable LanguageServerDefinition serverDefinition) {
        this.serverDefinition = serverDefinition;
    }

    private static @NotNull ServerStatus getServerStatus(@NotNull ServerInstallationStatus status) {
        return switch (status) {
            case CHECKING_INSTALLED -> ServerStatus.checking_installed;
            case INSTALLING -> ServerStatus.installing;
            case INSTALLED -> ServerStatus.installed;
            case NOT_INSTALLED -> ServerStatus.not_installed;
        };
    }

    @Override
    public @Nullable Runnable getAfterCode(@NotNull ServerInstallationContext context) {
        if (context.isStartServerAfterInstallation()) {
            return () -> {
                // The language server is installed, start the language server
                var singleProject = getProject();
                var serverDefinition = getServerDefinition();
                if (serverDefinition == null) {
                    return;
                }
                LanguageServerManager.StartOptions options = new LanguageServerManager.StartOptions()
                        .setForceRestart(false);
                if (singleProject != null) {
                    LanguageServerManager
                            .getInstance(singleProject)
                            .start(serverDefinition, options);
                } else {
                    for (var project : ProjectManager.getInstance().getOpenProjects()) {
                        if (!project.isDisposed()) {
                            LanguageServerManager
                                    .getInstance(project)
                                    .start(serverDefinition, options);
                        }
                    }
                }
            };
        }
        return null;
    }

    protected @Nullable LanguageServerDefinition getServerDefinition() {
        if (serverDefinition != null) {
            return serverDefinition;
        }
        var clientFeatures = getClientFeatures();
        if (clientFeatures != null) {
            return clientFeatures.getServerDefinition();
        }
        return null;
    }

    /**
     * Gets the title of the installation task.
     *
     * @return the title for the installation task.
     */
    protected String getInstallationTaskTitle() {
        return LanguageServerBundle.message("server.installer.lsp.task.installing", getServerName());
    }

    /**
     * Displays progress while checking if the server is installed.
     *
     * @param indicator the progress indicator to update with progress.
     */
    protected void progressCheckingServerInstalled(@NotNull ProgressIndicator indicator) {
        progress(LanguageServerBundle.message("server.installer.lsp.progress.check.installed", getServerName()), 0.1d, indicator);
    }

    /**
     * Displays progress during the installation process.
     *
     * @param indicator the progress indicator to update with progress.
     */
    protected void progressInstallingServer(@NotNull ProgressIndicator indicator) {
        progress(LanguageServerBundle.message("server.installer.lsp.progress.installing", getServerName()), 0.2d, indicator);
    }

    /**
     * Returns the language server name.
     *
     * @return the language server name.
     */
    protected @NotNull String getServerName() {
        var serverDefinition = getServerDefinition();
        return serverDefinition != null ? serverDefinition.getDisplayName() : "";
    }

    /**
     * Returns the LSP client features.
     *
     * @return the LSP client features.
     */
    public @Nullable LSPClientFeatures getClientFeatures() {
        return clientFeatures;
    }

    /**
     * Set the LSP client features.
     *
     * @param clientFeatures the LSP client features.
     */
    @ApiStatus.Internal
    @Override
    public final void setClientFeatures(@NotNull LSPClientFeatures clientFeatures) {
        this.clientFeatures = clientFeatures;
    }

    @Override
    protected void updateStatus(@NotNull ServerInstallationStatus status) {
        super.updateStatus(status);
        var serverStatus = getServerStatus(status);
        if (clientFeatures != null) {
            clientFeatures.getServerWrapper().updateStatus(serverStatus);
        } else {
            var serverDefinition = getServerDefinition();
            for (var project : ProjectManager.getInstance().getOpenProjects()) {
                if (!project.isDisposed()) {
                    LanguageServiceAccessor.getInstance(project)
                            .getStartedServers()
                            .forEach(serverWrapper -> {
                                if (serverWrapper.getServerDefinition().equals(serverDefinition)) {
                                    if (canUpdateServerStatus(status, serverWrapper)) {
                                        serverWrapper.updateStatus(serverStatus);
                                    }
                                }
                            });
                }
            }
        }
    }

    @Override
    protected @NotNull String getNotInstalledMessage() {
        return LanguageServerBundle.message("server.installer.lsp.not.installed", getServerName());
    }

    /**
     * Makes the language servers of the definition say why they don't start, as the user answered Not now to the
     * question which asks whether to install it: the "Cannot start server" notification and the LSP console show the
     * given error, as for a start which fails (#1958).
     *
     * @param error the error which says that the language server isn't installed, and how to install it.
     */
    @Override
    protected void onInstallationDeclined(@NotNull ServerNotInstalledException error) {
        if (clientFeatures != null) {
            clientFeatures.getServerWrapper().reportNotInstalled(error);
            return;
        }
        var serverDefinition = getServerDefinition();
        for (var project : ProjectManager.getInstance().getOpenProjects()) {
            if (!project.isDisposed()) {
                LanguageServiceAccessor.getInstance(project)
                        .getStartedServers()
                        .forEach(serverWrapper -> {
                            if (serverWrapper.getServerDefinition().equals(serverDefinition)) {
                                serverWrapper.reportNotInstalled(error);
                            }
                        });
            }
        }
    }

    private static boolean canUpdateServerStatus(@NotNull ServerInstallationStatus status, LanguageServerWrapper serverWrapper) {
        // When installer has installed status and language server is started or starting, we ignore
        // the update language server status to avoid stopping the server
        return !(status == ServerInstallationStatus.INSTALLED &&
                (serverWrapper.getServerStatus() == ServerStatus.started ||
                        serverWrapper.getServerStatus() == ServerStatus.starting));
    }

    @Override
    public @Nullable Project getProject() {
        return clientFeatures != null ? clientFeatures.getProject() : null;
    }

    /**
     * Sets the project whose language server asks for the installation, for an installer which the projects share, as
     * the one of a user-defined language server: its commands without a {@code workingDir} run in the directory of the
     * project, so that they get the tools which the project selects, as with mise or asdf (#2945). An installation
     * which runs, or waits for the answer to its question, goes on in the project which it started in. The installer
     * keeps the project weakly.
     *
     * @param project the project whose language server asks for the installation.
     */
    @ApiStatus.Internal
    public void setCommandsProject(@NotNull Project project) {
        askingProject = new WeakReference<>(project);
    }

    @ApiStatus.Internal
    @Override
    protected void onInstallationCreated() {
        commandsProject = askingProject;
    }

    @Override
    protected @Nullable Project getProjectOfCheck() {
        return getCommandsProject();
    }

    @Override
    protected void setProjectOfNextCheck(@NotNull Project project) {
        setCommandsProject(project);
    }

    /**
     * Returns the project in whose directory the commands of this installer run, which isn't the one of
     * {@link #getProject()} for an installer which the projects share: the installed language server then starts in all
     * of them.
     *
     * @return the project in whose directory the commands run, or null for none.
     */
    @ApiStatus.Internal
    public @Nullable Project getCommandsProject() {
        var project = getProject() != null ? getProject() : commandsProject.get();
        return project != null && !project.isDisposed() ? project : null;
    }
}
