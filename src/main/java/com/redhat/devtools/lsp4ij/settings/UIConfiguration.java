/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.settings;

import org.jetbrains.annotations.ApiStatus;

/**
 * Configuration class controlling the visibility and editability of various UI components
 * in the language server panel UI ({@link com.redhat.devtools.lsp4ij.settings.ui.LanguageServerPanel}).
 * <p>
 * This includes settings for the Server tab, Mapping tab, Configuration tab, Debug tab,
 * and Installer tab, allowing customization of which sections or features are displayed
 * and whether certain UI elements are editable.
 */
public class UIConfiguration {

    // Server tab configuration
    private boolean showServerName;
    private boolean showCommandLine;
    // With the command line, but for a language server which a project shares, which stores none (#2588)
    private boolean showEnvironmentVariables = true;

    // Mapping tab configuration
    private boolean serverMappingsEditable;

    // Configuration tab configuration
    private boolean showServerConfiguration;
    private boolean showProjectConfiguration;
    private boolean showVSCodeSettings;
    private boolean showServerInitializationOptions;
    private boolean showServerExperimental;
    private boolean showClientConfiguration;

    // Debug tab configuration
    private boolean showDebug;
    private boolean showDebugPortAndSuspend;

    // Installer tab configuration
    private boolean showInstaller;

    // Workspace folders tab configuration
    private boolean showWorkspaceFolders;

    /**
     * Returns whether the server name should be displayed in the UI.
     *
     * @return true if the server name is shown, false otherwise
     */
    public boolean isShowServerName() {
        return showServerName;
    }

    /**
     * Sets whether the server name should be displayed in the UI.
     *
     * @param showServerName true to show the server name, false to hide it
     */
    public void setShowServerName(boolean showServerName) {
        this.showServerName = showServerName;
    }

    /**
     * Returns whether the command line used to launch the server should be displayed.
     *
     * @return true if the command line is shown, false otherwise
     */
    public boolean isShowCommandLine() {
        return showCommandLine;
    }

    /**
     * Sets whether the command line used to launch the server should be displayed.
     *
     * @param showCommandLine true to show the command line, false to hide it
     */
    public void setShowCommandLine(boolean showCommandLine) {
        this.showCommandLine = showCommandLine;
    }

    /**
     * Returns whether the environment variables of the server are displayed with its command line, which they are by
     * default.
     *
     * @return true if the environment variables are shown with the command line, false otherwise
     */
    public boolean isShowEnvironmentVariables() {
        return showEnvironmentVariables;
    }

    /**
     * Sets whether the environment variables of the server are displayed with its command line.
     *
     * @param showEnvironmentVariables true to show the environment variables with the command line, false to hide them
     */
    public void setShowEnvironmentVariables(boolean showEnvironmentVariables) {
        this.showEnvironmentVariables = showEnvironmentVariables;
    }

    /**
     * Returns whether the server mappings are editable in the UI.
     *
     * @return true if editable, false otherwise
     */
    public boolean isServerMappingsEditable() {
        return serverMappingsEditable;
    }

    /**
     * Sets whether the server mappings are editable in the UI.
     *
     * @param serverMappingsEditable true to allow editing, false to make read-only
     */
    public void setServerMappingsEditable(boolean serverMappingsEditable) {
        this.serverMappingsEditable = serverMappingsEditable;
    }

    /**
     * Returns whether the server configuration section is shown.
     *
     * @return true if shown, false otherwise
     */
    public boolean isShowServerConfiguration() {
        return showServerConfiguration;
    }

    /**
     * Sets whether the server configuration section is shown.
     *
     * @param showServerConfiguration true to show the section, false to hide it
     */
    public void setShowServerConfiguration(boolean showServerConfiguration) {
        this.showServerConfiguration = showServerConfiguration;
    }

    /**
     * Returns whether the server configuration section also lets the user edit the configuration of the project,
     * which is merged over the configuration of all projects.
     *
     * @return true if the configuration of the project is shown, false otherwise
     */
    public boolean isShowProjectConfiguration() {
        return showProjectConfiguration;
    }

    /**
     * Sets whether the server configuration section also lets the user edit the configuration of the project, which
     * is merged over the configuration of all projects. It has no effect when the server configuration is not shown.
     *
     * @param showProjectConfiguration true to show the configuration of the project, false to hide it
     */
    public void setShowProjectConfiguration(boolean showProjectConfiguration) {
        this.showProjectConfiguration = showProjectConfiguration;
    }

    /**
     * Returns whether the server configuration section tells that {@code .vscode/settings.json} has settings for the
     * language server.
     */
    @ApiStatus.Internal
    public boolean isShowVSCodeSettings() {
        return showVSCodeSettings;
    }

    /**
     * Sets whether the server configuration section tells that {@code .vscode/settings.json} has settings for the
     * language server. It has no effect when the configuration of the project is not shown.
     */
    @ApiStatus.Internal
    public void setShowVSCodeSettings(boolean showVSCodeSettings) {
        this.showVSCodeSettings = showVSCodeSettings;
    }

    /**
     * Returns whether the server initialization options are shown.
     *
     * @return true if shown, false otherwise
     */
    public boolean isShowServerInitializationOptions() {
        return showServerInitializationOptions;
    }

    /**
     * Sets whether the server initialization options are shown.
     *
     * @param showServerInitializationOptions true to show the options, false to hide them
     */
    public void setShowServerInitializationOptions(boolean showServerInitializationOptions) {
        this.showServerInitializationOptions = showServerInitializationOptions;
    }

    /**
     * Returns whether experimental server features/configuration are shown.
     *
     * @return true if shown, false otherwise
     */
    public boolean isShowServerExperimental() {
        return showServerExperimental;
    }

    /**
     * Sets whether experimental server features/configuration are shown.
     *
     * @param showServerExperimental true to show experimental features, false to hide them
     */
    public void setShowServerExperimental(boolean showServerExperimental) {
        this.showServerExperimental = showServerExperimental;
    }

    /**
     * Returns whether client-side configuration is shown.
     *
     * @return true if shown, false otherwise
     */
    public boolean isShowClientConfiguration() {
        return showClientConfiguration;
    }

    /**
     * Sets whether client-side configuration is shown.
     *
     * @param showClientConfiguration true to show client configuration, false to hide it
     */
    public void setShowClientConfiguration(boolean showClientConfiguration) {
        this.showClientConfiguration = showClientConfiguration;
    }

    /**
     * Returns whether the debug tab is shown.
     *
     * @return true if shown, false otherwise
     */
    public boolean isShowDebug() {
        return showDebug;
    }

    /**
     * Sets whether the debug tab is shown.
     *
     * @param showDebug true to show the debug tab, false to hide it
     */
    public void setShowDebug(boolean showDebug) {
        this.showDebug = showDebug;
    }

    /**
     * Returns whether debug port and suspend options are shown in the debug tab.
     *
     * @return true if shown, false otherwise
     */
    public boolean isShowDebugPortAndSuspend() {
        return showDebugPortAndSuspend;
    }

    /**
     * Sets whether debug port and suspend options are shown in the debug tab.
     *
     * @param showDebugPortAndSuspend true to show debug port and suspend options, false to hide them
     */
    public void setShowDebugPortAndSuspend(boolean showDebugPortAndSuspend) {
        this.showDebugPortAndSuspend = showDebugPortAndSuspend;
    }

    /**
     * Returns whether the installer tab is shown.
     *
     * @return true if shown, false otherwise
     */
    public boolean isShowInstaller() {
        return showInstaller;
    }

    /**
     * Sets whether the installer tab is shown.
     *
     * @param showInstaller true to show the installer tab, false to hide it
     */
    public void setShowInstaller(boolean showInstaller) {
        this.showInstaller = showInstaller;
    }

    /**
     * Returns whether the workspace folders tab is shown.
     *
     * @return true if shown, false otherwise
     */
    public boolean isShowWorkspaceFolders() {
        return showWorkspaceFolders;
    }

    /**
     * Sets whether the workspace folders tab is shown.
     *
     * @param showWorkspaceFolders true to show the workspace folders tab, false to hide it
     */
    public void setShowWorkspaceFolders(boolean showWorkspaceFolders) {
        this.showWorkspaceFolders = showWorkspaceFolders;
    }
}
