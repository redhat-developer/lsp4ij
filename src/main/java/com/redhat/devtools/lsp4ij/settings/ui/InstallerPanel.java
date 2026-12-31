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
package com.redhat.devtools.lsp4ij.settings.ui;

import com.intellij.execution.filters.TextConsoleBuilder;
import com.intellij.execution.filters.TextConsoleBuilderFactory;
import com.intellij.execution.ui.ConsoleView;
import com.intellij.execution.ui.ConsoleViewContentType;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.ui.HyperlinkLabel;
import com.intellij.ui.OnePixelSplitter;
import com.intellij.ui.components.JBLabel;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.ServerMessageHandler;
import com.redhat.devtools.lsp4ij.installation.CommandLineUpdater;
import com.redhat.devtools.lsp4ij.installation.ConsoleProvider;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerManager;
import com.redhat.devtools.lsp4ij.installation.updates.InstalledReleases;
import com.redhat.devtools.lsp4ij.installation.updates.InstalledReleasesListener;
import com.redhat.devtools.lsp4ij.settings.jsonSchema.ServerInstallerJsonSchemaFileProvider;
import com.redhat.devtools.lsp4ij.ui.FormPanelBuilder;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import javax.swing.*;
import java.awt.*;
import java.util.*;
import java.util.List;

/**
 * UI panel which display in a tabbed pane the server installer:
 *
 * <ul>
 *     <li>on the left the JSON editor which hosts the JSON installer description.</li>
 *     <li>on the right a console which shows the result of the check/run installation.</li>
 * </ul>
 */
public class InstallerPanel implements Disposable {

    private final @NotNull Project project;
    // What the installer installs, which gives it the default ${serverDist} (#2699)
    private final @Nullable ServerInstallerDescriptor.ServerKind serverKind;
    private final @NotNull JsonTextField installerConfigurationWidget;
    private final @Nullable ConsoleView console;
    private @Nullable CommandLineUpdater commandLineUpdater;
    private @Nullable Set<Runnable> onPreInstall;
    private @Nullable Set<Runnable> onPostInstall;
    // The newer release of what the installer of the server downloaded, and the link which runs it again (#2835)
    private final @Nullable JBLabel updateLabel;
    private final @Nullable HyperlinkLabel reinstallLink;
    private volatile @Nullable String installedServerKey;
    private volatile boolean disposed;

    @ApiStatus.Internal
    public InstallerPanel(@NotNull FormPanelBuilder builder,
                          boolean canExecuteInstaller,
                          @NotNull Project project) {
        this(builder, canExecuteInstaller, null, project);
    }

    /**
     * Creates the panel of the installer of the given kind of server.
     *
     * @param builder             the builder of the form which the panel is added to.
     * @param canExecuteInstaller true to show the links which check and run the installer, and its console.
     * @param serverKind          what the installer installs, which gives it the default {@code ${serverDist}} (#2699),
     *                            or null for none.
     * @param project             the project.
     */
    @ApiStatus.Internal
    public InstallerPanel(@NotNull FormPanelBuilder builder,
                          boolean canExecuteInstaller,
                          @Nullable ServerInstallerDescriptor.ServerKind serverKind,
                          @NotNull Project project) {
        this.project = project;
        this.serverKind = serverKind;

        if (canExecuteInstaller) {
            // Display on the left Json editor to fill installer.json content
            JPanel linksPanel = new JPanel(new FlowLayout(FlowLayout.LEFT));

            // Check hyperlink
            HyperlinkLabel checkInstallerAction = new HyperlinkLabel(LanguageServerBundle.message("language.server.installer.check"));
            checkInstallerAction.addHyperlinkListener(e -> {
                processInstall(InstallerContext.InstallerAction.CHECK);
            });
            linksPanel.add(checkInstallerAction);

            // Run hyperlink
            HyperlinkLabel runInstallerAction = new HyperlinkLabel(LanguageServerBundle.message("language.server.installer.run"));
            runInstallerAction.addHyperlinkListener(e -> {
                processInstall(InstallerContext.InstallerAction.RUN);
            });
            linksPanel.add(runInstallerAction);

            // Check & Run hyperlink
            HyperlinkLabel checkAndRunInstallerAction = new HyperlinkLabel(LanguageServerBundle.message("language.server.installer.check.and.run"));
            checkAndRunInstallerAction.addHyperlinkListener(e -> {
                processInstall(InstallerContext.InstallerAction.CHECK_AND_RUN);
            });
            linksPanel.add(checkAndRunInstallerAction);

            // Shown once a newer release is available: the run installs it, as Reinstall does (#2835)
            updateLabel = new JBLabel();
            updateLabel.setVisible(false);
            linksPanel.add(updateLabel);
            reinstallLink = new HyperlinkLabel(LanguageServerBundle.message("language.server.installer.reinstall"));
            reinstallLink.addHyperlinkListener(e -> processInstall(InstallerContext.InstallerAction.RUN));
            reinstallLink.setVisible(false);
            linksPanel.add(reinstallLink);

            builder.addLabeledComponent(LanguageServerBundle.message("language.server.configuration"), linksPanel);
        } else {
            updateLabel = null;
            reinstallLink = null;
        }

        installerConfigurationWidget = new JsonTextField(project);
        installerConfigurationWidget.setJsonFilename(ServerInstallerJsonSchemaFileProvider.INSTALLER_JSON_FILE_NAME);

        if (canExecuteInstaller) {
            // Display on the right, console which shows traces of execution of installer
            TextConsoleBuilder consoleBuilder = TextConsoleBuilderFactory.getInstance().createBuilder(project);
            console = consoleBuilder.getConsole();
            Disposer.register(this, console);
            OnePixelSplitter splitter = new OnePixelSplitter(false, 0.5f);
            splitter.setShowDividerControls(true);
            splitter.setHonorComponentsMinimumSize(true);
            splitter.setFirstComponent(installerConfigurationWidget.getComponent());
            splitter.setSecondComponent(console.getComponent());
            builder.addComponentFillVertically(splitter).withoutGapAbove();
        } else {
            console = null;
            builder.addComponentFillVertically(installerConfigurationWidget.getComponent()).withoutGapAbove();
        }

    }

    void processInstall(@NotNull InstallerContext.InstallerAction action) {
        var context = createInstallerContext(action);
        try {
            ServerInstallerManager
                    .getInstance()
                    .install(installerConfigurationWidget.getText(), serverKind, context);
        } catch (Exception s) {
            String message = s.getMessage() != null ? s.getMessage() : s.toString();
            // In the console too, which shows what a check or a run did, rather than nothing (#2480)
            context.clear();
            context.printError(message);
            Notification notification = new Notification(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID,
                    "Install error",
                    message,
                    NotificationType.ERROR);
            Notifications.Bus.notify(notification, project);
        }
    }

    private @NotNull InstallerContext createInstallerContext(InstallerContext.@NotNull InstallerAction action) {
        var context = new InstallerContext(project, action);
        context.setUserInitiated(true);
        if (console != null) {
            context.setConsoleProviders(() -> List.of(new ConsoleProvider(console, project)));
        }
        context.setCommandLineUpdater(commandLineUpdater);
        if (action == InstallerContext.InstallerAction.RUN || action == InstallerContext.InstallerAction.CHECK_AND_RUN) {
            context.setOnPreInstall(onPreInstall);
            context.setOnPostInstall(onPostInstall);
            // A successful run keeps the releases that it downloaded, for the check of a newer release (#2835)
            context.setInstalledServerKey(installedServerKey);
        }
        return context;
    }

    /**
     * Sets the server whose installer this panel runs: a successful run keeps the releases that it downloaded, and the
     * panel shows when a newer release is available, as "Update available: 0.17.1 (installed: 0.17.0)", with a link
     * which runs the installer again (#2835).
     *
     * @param serverKey the key of the server, as {@link InstalledReleases#languageServerKey(String)} gives it.
     */
    @ApiStatus.Internal
    public void setInstalledServerKey(@NotNull String serverKey) {
        boolean first = installedServerKey == null;
        installedServerKey = serverKey;
        if (updateLabel == null) {
            return;
        }
        if (first) {
            ApplicationManager.getApplication().getMessageBus().connect(this)
                    .subscribe(InstalledReleasesListener.TOPIC, key -> {
                        if (key.equals(installedServerKey)) {
                            // Also in the modal Settings dialog
                            ApplicationManager.getApplication().invokeLater(this::refreshUpdate, ModalityState.any());
                        }
                    });
        }
        refreshUpdate();
    }

    private void refreshUpdate() {
        String serverKey = installedServerKey;
        if (disposed || updateLabel == null || reinstallLink == null || serverKey == null) {
            return;
        }
        var update = InstalledReleases.getInstance().getUpdate(serverKey);
        updateLabel.setText(update != null ? LanguageServerBundle.message("language.server.installer.update.available",
                update.latest(), update.installed()) : "");
        updateLabel.setVisible(update != null);
        reinstallLink.setVisible(update != null);
    }

    /**
     * Returns the text which says that a newer release is available, or null if the panel doesn't show one.
     */
    @VisibleForTesting
    @Nullable String getUpdateText() {
        return updateLabel != null && updateLabel.isVisible() ? updateLabel.getText() : null;
    }

    public void setCommandLineUpdater(@Nullable CommandLineUpdater commandLineUpdater) {
        this.commandLineUpdater = commandLineUpdater;
    }

    public void addPreInstallAction(@NotNull Runnable action) {
        if (onPreInstall == null) {
            onPreInstall = new HashSet<>();
        }
        onPreInstall.add(action);
    }

    public void addPostInstallAction(@NotNull Runnable action) {
        if (onPostInstall == null) {
            onPostInstall = new HashSet<>();
        }
        onPostInstall.add(action);
    }

    /**
     * Prints the given text into the console of this panel, if it has one, as what an installation which ran
     * elsewhere printed, as the one which ran at the start of a debug session.
     *
     * @param text        the text, with its line separators.
     * @param contentType the content type of the text.
     */
    public void print(@NotNull String text, @NotNull ConsoleViewContentType contentType) {
        if (console != null) {
            console.print(text, contentType);
        }
    }

    public @NotNull JsonTextField getInstallerConfigurationWidget() {
        return installerConfigurationWidget;
    }

    @Override
    public void dispose() {
        // Console is automatically disposed via Disposer.register, as the subscription to the releases
        disposed = true;
    }
}
