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
package com.redhat.devtools.lsp4ij.launching;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.xmlb.annotations.Tag;
import com.intellij.util.xmlb.annotations.Transient;
import com.intellij.util.xmlb.annotations.XCollection;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateBase;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.*;

/**
 * User defined launch configuration language server settings for a given Language server definition to define:
 *
 * <ul>
 *     <li>The server name</li>
 *     <li>The process command to start the language server</li>
 *     <li>Language / file type mappings/li>
 * </ul>
 */
@State(
        name = "UserDefinedLanguageServerSettingsState",
        storages = @Storage("UserDefinedLanguageServerSettings.xml")
)
public class UserDefinedLanguageServerSettings implements PersistentStateComponent<UserDefinedLanguageServerSettings.MyState> {

    private final List<Runnable> myChangeHandlers = ContainerUtil.createConcurrentList();
    private volatile MyState myState = new MyState();

    public static UserDefinedLanguageServerSettings getInstance() {
        return ApplicationManager.getApplication().getService(UserDefinedLanguageServerSettings.class);
    }

    @Nullable
    @Override
    public MyState getState() {
        return myState;
    }

    @Override
    public void loadState(@NotNull MyState state) {
        // The storage of the application expanded the path macros of the settings, as the $USER_HOME$ of a command
        // which an installer gave: the command and the working directory show, and export, as stored (#2384)
        state.myState.values().forEach(settings -> {
            settings.setCommandLine(CommandUtils.collapsePathMacros(settings.getCommandLine()));
            settings.setWorkingDir(CommandUtils.collapsePathMacros(settings.getWorkingDir()));
            // And the values of the inputs of the command, as a path which the installer gave (#2368)
            var inputValues = settings.getInputValues();
            if (!inputValues.isEmpty()) {
                Map<String, String> collapsed = new HashMap<>();
                inputValues.forEach((id, value) -> collapsed.put(id, CommandUtils.collapsePathMacros(value)));
                settings.setInputValues(collapsed);
            }
            // And the values of the template which it was created from, which the base keeps as the template has
            // them (#2604)
            var templateBase = settings.getTemplateBase();
            if (templateBase != null) {
                templateBase.collapsePathMacros();
            }
        });
        myState = state;
    }

    public UserDefinedLanguageServerItemSettings getUserDefinedLanguageServerSettings(String languageServerId) {
        return myState.myState.get(languageServerId);
    }

    public void setUserDefinedLanguageServerSettings(String languageServerId, UserDefinedLanguageServerItemSettings settings) {
        myState.myState.put(languageServerId, settings);
        fireStateChanged();
    }

    public void removeServerDefinition(String languageServerId) {
        myState.myState.remove(languageServerId);
        fireStateChanged();
    }

    public Collection<UserDefinedLanguageServerItemSettings> getUserDefinedLanguageServerSettings() {
        return myState.myState.values();
    }

    /**
     * Adds the given changeHandler to the list of registered change handlers
     *
     * @param changeHandler the changeHandler to remove
     */
    public void addChangeHandler(@NotNull Runnable changeHandler) {
        myChangeHandlers.add(changeHandler);
    }

    /**
     * Removes the given changeHandler from the list of registered change handlers
     *
     * @param changeHandler the changeHandler to remove
     */
    public void removeChangeHandler(@NotNull Runnable changeHandler) {
        myChangeHandlers.remove(changeHandler);
    }

    /**
     * Notifies all registered change handlers when the state changed
     */
    private void fireStateChanged() {
        for (Runnable handler : myChangeHandlers) {
            handler.run();
        }
    }

    public static class UserDefinedLanguageServerItemSettings {

        private String serverId;

        private String templateId;

        // The values of the template which the language server was created from, and its version, for a later update
        // from the template (#2604). Null for a language server created without a template, or before LSP4IJ 0.31.0
        private LanguageServerTemplateBase templateBase;

        // The version of its template which the user chose to ignore, until the template changes again (#2589)
        private String ignoredTemplateVersion;

        private String serverName;

        private String serverUrl;

        // The icon of the language server, the text of an SVG image, or null for the default one (#3081)
        private String icon;

        private String commandLine;

        private String workingDir;

        private Map<String, String> userEnvironmentVariables;

        private boolean includeSystemEnvironmentVariables = true;

        private String clientConfigurationContent = "{}";

        private String installerConfigurationContent;

        private boolean installAlreadyDone;

        private String workspaceFolderStrategyConfiguration;

        // How LSP4IJ talks to the language server, and the host and port of a socket. Settings saved without a mode
        // talk over the standard input and output, as they did.
        private @NotNull UserDefinedTransport.Mode transportMode = UserDefinedTransport.Mode.STDIO;

        private String socketHost;

        private int socketPort;

        @XCollection(elementTypes = ServerMappingSettings.class)
        private List<ServerMappingSettings> mappings;

        // The inputs of the command, as its template declares them, and their values, by id (#2368). Null without
        // inputs, so that the settings of a language server without inputs stay as they were
        @XCollection(elementTypes = UserDefinedInputSettings.class)
        private List<UserDefinedInputSettings> inputs;

        private Map<String, String> inputValues;

        public String getServerId() {
            return serverId;
        }

        public void setServerId(String serverId) {
            this.serverId = serverId;
        }

        public String getTemplateId() {
            return templateId;
        }

        public void setTemplateId(String templateId) {
            this.templateId = templateId;
        }

        /**
         * Returns the values of the template which the language server was created from, as the template had them
         * then, and the version of the template.
         *
         * @return the base of the language server, or null if it was created without a template, or by an LSP4IJ
         * before 0.31.0, which didn't store it.
         */
        public @Nullable LanguageServerTemplateBase getTemplateBase() {
            return templateBase;
        }

        public void setTemplateBase(@Nullable LanguageServerTemplateBase templateBase) {
            this.templateBase = templateBase;
        }

        /**
         * Returns the version of its template which the user chose to ignore for the language server: no update from the
         * template is offered until the template changes again (#2589).
         *
         * @return the ignored version of the template, or null.
         */
        public @Nullable String getIgnoredTemplateVersion() {
            return ignoredTemplateVersion;
        }

        public void setIgnoredTemplateVersion(@Nullable String ignoredTemplateVersion) {
            this.ignoredTemplateVersion = ignoredTemplateVersion;
        }

        public String getServerName() {
            return serverName;
        }

        public void setServerName(String serverName) {
            this.serverName = serverName;
        }

        public String getServerUrl() {
            return serverUrl;
        }

        public void setServerUrl(String serverUrl) {
            this.serverUrl = serverUrl;
        }

        /**
         * Returns the icon of the language server, as {@code ServerIcons} makes it from an image.
         *
         * @return the text of an SVG image, or null for the default icon.
         */
        @ApiStatus.Internal
        public @Nullable String getIcon() {
            return icon;
        }

        @ApiStatus.Internal
        public void setIcon(@Nullable String icon) {
            // None as no value, so that the settings of a language server without an icon stay as they were
            this.icon = icon != null && !icon.isBlank() ? icon : null;
        }

        public String getCommandLine() {
            return commandLine;
        }

        public void setCommandLine(String commandLine) {
            this.commandLine = commandLine;
        }

        public String getWorkingDir() {
            return workingDir;
        }

        public @NotNull UserDefinedTransport.Mode getTransportMode() {
            return transportMode;
        }

        public void setTransportMode(@Nullable UserDefinedTransport.Mode transportMode) {
            this.transportMode = transportMode != null ? transportMode : UserDefinedTransport.Mode.STDIO;
        }

        public String getSocketHost() {
            return socketHost;
        }

        public void setSocketHost(String socketHost) {
            this.socketHost = socketHost;
        }

        public int getSocketPort() {
            return socketPort;
        }

        public void setSocketPort(int socketPort) {
            this.socketPort = socketPort;
        }

        /**
         * Returns how LSP4IJ talks to the language server, from the transport mode, socket host and socket port.
         *
         * @return how LSP4IJ talks to the language server.
         */
        @Transient
        public @NotNull UserDefinedTransport getTransport() {
            return UserDefinedTransport.of(transportMode, socketHost, socketPort);
        }

        /**
         * Sets the transport mode, socket host and socket port from how LSP4IJ talks to the language server.
         *
         * @param transport how LSP4IJ talks to the language server.
         */
        public void setTransport(@NotNull UserDefinedTransport transport) {
            this.transportMode = transport.mode();
            this.socketHost = transport.host();
            this.socketPort = transport.port();
        }

        public void setWorkingDir(String workingDir) {
            this.workingDir = workingDir;
        }

        /**
         * Returns the User environment variables used to start the language server process.
         *
         * @return the User environment variables used to start the language server process.
         */
        @NotNull
        public Map<String, String> getUserEnvironmentVariables() {
            return userEnvironmentVariables != null ? userEnvironmentVariables : Collections.emptyMap();
        }

        /**
         * Set the User environment variables used to start the language server process.
         *
         * @param userEnvironmentVariables the User environment variables.
         */
        public void setUserEnvironmentVariables(Map<String, String> userEnvironmentVariables) {
            this.userEnvironmentVariables = userEnvironmentVariables;
        }

        /**
         * Returns true if System environment variables must be included when language server process starts and false otherwise.
         *
         * @return true if System environment variables must be included when language server process starts and false otherwise.
         */
        public boolean isIncludeSystemEnvironmentVariables() {
            return includeSystemEnvironmentVariables;
        }

        /**
         * Set true if System environment variables must be included when language server process starts and false otherwise.
         *
         * @param includeSystemEnvironmentVariables true if System environment variables must be included when language server process starts and false otherwise.
         */
        public void setIncludeSystemEnvironmentVariables(boolean includeSystemEnvironmentVariables) {
            this.includeSystemEnvironmentVariables = includeSystemEnvironmentVariables;
        }

        /**
         * Returns the inputs of the command, which it takes as {@code ${input:id}}.
         *
         * @return the inputs of the command, empty if it has none.
         */
        public @NotNull List<UserDefinedInputSettings> getInputs() {
            return inputs != null ? inputs : Collections.emptyList();
        }

        /**
         * Sets the inputs of the command.
         *
         * @param inputs the inputs of the command, or null if it has none.
         */
        public void setInputs(@Nullable List<UserDefinedInputSettings> inputs) {
            this.inputs = inputs != null && !inputs.isEmpty() ? inputs : null;
        }

        /**
         * Returns the values of the inputs of the command, by their id.
         *
         * @return the values of the inputs, by their id, empty if none has a value.
         */
        public @NotNull Map<String, String> getInputValues() {
            return inputValues != null ? inputValues : Collections.emptyMap();
        }

        /**
         * Sets the values of the inputs of the command, by their id.
         *
         * @param inputValues the values of the inputs, by their id, or null if none has a value.
         */
        public void setInputValues(@Nullable Map<String, String> inputValues) {
            // Sorted, so that the settings save the values in the same order each time
            this.inputValues = inputValues != null && !inputValues.isEmpty() ? new TreeMap<>(inputValues) : null;
        }

        public List<ServerMappingSettings> getMappings() {
            return mappings != null ? mappings : Collections.emptyList();
        }

        public void setMappings(List<ServerMappingSettings> mappings) {
            this.mappings = mappings;
        }

        public String getClientConfigurationContent() {
            return clientConfigurationContent;
        }

        public void setClientConfigurationContent(String clientConfigurationContent) {
            this.clientConfigurationContent = clientConfigurationContent;
        }

        public String getInstallerConfigurationContent() {
            return installerConfigurationContent;
        }

        public void setInstallerConfigurationContent(String installerConfigurationContent) {
            this.installerConfigurationContent = installerConfigurationContent;
        }

        public boolean isInstallAlreadyDone() {
            return installAlreadyDone;
        }

        public void setInstallAlreadyDone(boolean installAlreadyDone) {
            this.installAlreadyDone = installAlreadyDone;
        }

        public String getWorkspaceFolderStrategyConfiguration() {
            return workspaceFolderStrategyConfiguration;
        }

        public void setWorkspaceFolderStrategyConfiguration(String workspaceFolderStrategyConfiguration) {
            this.workspaceFolderStrategyConfiguration = workspaceFolderStrategyConfiguration;
        }
    }

    public static class MyState {
        @Tag("state")
        @XCollection
        public Map<String, UserDefinedLanguageServerItemSettings> myState = new TreeMap<>();

        MyState() {
        }
    }
}
