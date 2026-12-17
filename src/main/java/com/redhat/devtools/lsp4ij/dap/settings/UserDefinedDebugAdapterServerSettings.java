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
package com.redhat.devtools.lsp4ij.dap.settings;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.openapi.diagnostic.ControlFlowException;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.xmlb.annotations.Tag;
import com.intellij.util.xmlb.annotations.Transient;
import com.intellij.util.xmlb.annotations.XCollection;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateBase;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.eclipse.lsp4j.debug.ExceptionBreakpointsFilter;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.stream.Collectors;

/**
 * User defined debug adapter server settings.
 */
@State(
        name = "debugAdapterServerSettingsState",
        storages = @Storage("DebugAdapterServerSettings.xml")
)
public class UserDefinedDebugAdapterServerSettings implements PersistentStateComponent<UserDefinedDebugAdapterServerSettings.MyState> {

    private static final Logger LOGGER = LoggerFactory.getLogger(UserDefinedDebugAdapterServerSettings.class);

    private final List<Runnable> myChangeHandlers = ContainerUtil.createConcurrentList();
    private volatile MyState myState = new MyState();

    public static UserDefinedDebugAdapterServerSettings getInstance() {
        return ApplicationManager.getApplication().getService(UserDefinedDebugAdapterServerSettings.class);
    }

    @Nullable
    @Override
    public MyState getState() {
        return myState;
    }

    @Override
    public void loadState(@NotNull MyState state) {
        // The storage of the application expanded the path macros of the settings, as the $USER_HOME$ of a command
        // which an installer gave: the command shows, and exports, as stored (#2384)
        state.myState.values().forEach(settings -> {
            settings.setCommandLine(CommandUtils.collapsePathMacros(settings.getCommandLine()));
            // And the values of the template which it was created from, which the base keeps as the template has
            // them (#2604)
            var templateBase = settings.getTemplateBase();
            if (templateBase != null) {
                templateBase.collapsePathMacros();
            }
            if (settings.getTransportMode() == null) {
                // A debug adapter stored before it had a transport talks as its command and its ready pattern made
                // LSP4IJ talk to it, and is stored with that transport at the next save (#2563)
                settings.setTransport(settings.getTransport());
            }
            // One which the migration of LSP4IJ 0.31.0 created, and stored without saying from what, is told, and is
            // stored with it at the next save (#2731)
            settings.tellCreatedFromRunConfigurationWithoutDebugAdapter();
        });
        myState = state;
    }

    /**
     * Returns the Debug Adapter server settings for the given server Id and null otherwise.
     *
     * @param debugAdapterServerId the Debug Adapter server id.
     * @return the Debug Adapter server settings for the given server Id and null otherwise.
     */
    @Nullable
    public ItemSettings getSettings(@NotNull String debugAdapterServerId) {
        return myState.myState.get(debugAdapterServerId);
    }

    /**
     * Register the Debug Adapter descriptor factory settings for the given factory Id.
     * @param debugAdapterServerId the Debug Adapter descriptor factory id.
     * @param settings the Debug Adapter descriptor factory settings.
     */
    public void setSettings(@NotNull String debugAdapterServerId, @NotNull ItemSettings settings) {
        myState.myState.put(debugAdapterServerId, settings);
        fireStateChanged();
    }

    public void removeSettings(String debugAdapterServerId) {
        myState.myState.remove(debugAdapterServerId);
        myState.myFilters.remove(debugAdapterServerId);
        fireStateChanged();
    }

    public Collection<ItemSettings> getSettings() {
        return myState.myState.values();
    }

    /**
     * Returns the Debug Adapter server settings for the given server Id and null otherwise.
     *
     * @param debugAdapterServerId the Debug Adapter server id.
     * @return the Debug Adapter server settings for the given server Id and null otherwise.
     */
    @Nullable
    public FilterItemSettings getFilterSettings(@NotNull String debugAdapterServerId) {
        return myState.myFilters.get(debugAdapterServerId);
    }

    /**
     * Register the Debug Adapter descriptor factory settings exception filter for the given factory Id.
     * @param debugAdapterServerId the Debug Adapter descriptor factory id.
     * @param settings the Debug Adapter descriptor factory settings.
     */
    public void setFilterSettings(@NotNull String debugAdapterServerId, @NotNull FilterItemSettings settings) {
        myState.myFilters.put(debugAdapterServerId, settings);
        fireStateChanged();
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
     * Notifies all registered change handlers when the state changed. A handler which fails is logged, and doesn't keep
     * the others, or the caller which changed the settings, from going on: the settings are changed already, as a
     * debug adapter which {@code DebugAdapterManager} adds, which its listeners must then be told about.
     */
    private void fireStateChanged() {
        for (Runnable handler : myChangeHandlers) {
            try {
                handler.run();
            } catch (RuntimeException e) {
                if (e instanceof ControlFlowException) {
                    throw e;
                }
                LOGGER.error("Error while notifying a change of the debug adapter server settings", e);
            }
        }
    }

    public static class ItemSettings {

        private String debugAdapterServerId;

        private String serverName;
        private String serverUrl;

        private Map<String, String> userEnvironmentVariables;
        private boolean includeSystemEnvironmentVariables = true;
        private String commandLine;
        private int connectTimeout;
        private String debugServerReadyPattern;

        // How LSP4IJ talks to the debug adapter, and the port of a socket, with the names which the settings of a
        // language server give them (#2563). Null in settings stored before, whose transport is inferred as they load
        private @Nullable UserDefinedTransport.Mode transportMode;

        private int socketPort;

        @XCollection(elementTypes = ServerMappingSettings.class)
        private List<ServerMappingSettings> mappings;

        @XCollection(elementTypes = LaunchConfiguration.class)
        private List<LaunchConfiguration> launchConfigurations;
        private String attachAddress;
        private String attachPort;
        private boolean attachStartServer;

        private String installerConfiguration;

        private String templateId;
        private boolean createdByMigration;

        // Whether the migration made the debug adapter from the own values of a run configuration without a debug
        // adapter (#2731), for one which it created. Null for another one, and for one which LSP4IJ 0.31.0 created and
        // stored without it, which is told as the settings load
        private @Nullable Boolean createdFromRunConfigurationWithoutDebugAdapter;

        // The values of the template which the debug adapter was created from, and its version, for a later update
        // from the template (#2604). Null for a debug adapter created without a template, or before LSP4IJ 0.31.0
        private DAPTemplateBase templateBase;

        // The version of its template which the user chose to ignore, until the template changes again (#2589)
        private String ignoredTemplateVersion;

        public String getServerId() {
            return debugAdapterServerId;
        }

        public void setServerId(String debugAdapterServerId) {
            this.debugAdapterServerId = debugAdapterServerId;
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

        public String getCommandLine() {
            return commandLine;
        }

        public void setCommandLine(String commandLine) {
            this.commandLine = commandLine;
        }

        public int getConnectTimeout() {
            return connectTimeout;
        }

        public void setConnectTimeout(int connectTimeout) {
            this.connectTimeout = connectTimeout;
        }

        public String getDebugServerReadyPattern() {
            return debugServerReadyPattern;
        }

        public void setDebugServerReadyPattern(String debugServerReadyPattern) {
            this.debugServerReadyPattern = debugServerReadyPattern;
        }

        /**
         * Returns the stored transport mode of the debug adapter.
         *
         * @return the transport mode, or null for a debug adapter stored before it had a transport (#2563).
         */
        public @Nullable UserDefinedTransport.Mode getTransportMode() {
            return transportMode;
        }

        public void setTransportMode(@Nullable UserDefinedTransport.Mode transportMode) {
            this.transportMode = transportMode;
        }

        public int getSocketPort() {
            return socketPort;
        }

        public void setSocketPort(int socketPort) {
            this.socketPort = socketPort;
        }

        /**
         * Returns how LSP4IJ talks to the debug adapter, from the transport mode and the socket port, or, for a debug
         * adapter stored before it had a transport, the one which its command and its ready pattern give it
         * ({@link UserDefinedDebugAdapterServerDefinition#inferTransport(String, int, String)}).
         *
         * @return how LSP4IJ talks to the debug adapter.
         */
        @Transient
        public @NotNull UserDefinedTransport getTransport() {
            return transportMode != null
                    ? UserDefinedDebugAdapterServerDefinition.toDebugAdapterTransport(transportMode, socketPort)
                    : UserDefinedDebugAdapterServerDefinition.inferTransport(commandLine, connectTimeout,
                    debugServerReadyPattern);
        }

        /**
         * Sets the transport mode and the socket port from how LSP4IJ talks to the debug adapter.
         *
         * @param transport how LSP4IJ talks to the debug adapter.
         */
        public void setTransport(@NotNull UserDefinedTransport transport) {
            var debugAdapterTransport = UserDefinedDebugAdapterServerDefinition.toDebugAdapterTransport(transport.mode(),
                    transport.port());
            this.transportMode = debugAdapterTransport.mode();
            this.socketPort = debugAdapterTransport.port();
        }

        public List<ServerMappingSettings> getMappings() {
            return mappings != null ? mappings : Collections.emptyList();
        }

        public void setMappings(List<ServerMappingSettings> mappings) {
            this.mappings = mappings;
        }

        public List<LaunchConfiguration> getLaunchConfigurations() {
            return launchConfigurations;
        }

        public void setLaunchConfigurations(List<LaunchConfiguration> launchConfigurations) {
            this.launchConfigurations = launchConfigurations;
        }

        public String getAttachAddress() {
            return attachAddress;
        }

        public void setAttachAddress(String attachAddress) {
            this.attachAddress = attachAddress;
        }

        public String getAttachPort() {
            return attachPort;
        }

        public void setAttachPort(String attachPort) {
            this.attachPort = attachPort;
        }

        public boolean isAttachStartServer() {
            return attachStartServer;
        }

        public void setAttachStartServer(boolean attachStartServer) {
            this.attachStartServer = attachStartServer;
        }

        public String getInstallerConfiguration() {
            return installerConfiguration;
        }

        public void setInstallerConfiguration(String installerConfiguration) {
            this.installerConfiguration = installerConfiguration;
        }

        /**
         * Returns the id of the template which the debug adapter was created from.
         *
         * @return the id of the template, or null if the debug adapter wasn't created from a template, or was stored
         * by an LSP4IJ before 0.31.0, which didn't store it.
         */
        public String getTemplateId() {
            return templateId;
        }

        public void setTemplateId(String templateId) {
            this.templateId = templateId;
        }

        /**
         * Returns true if the migration of the DAP run configurations of an earlier LSP4IJ created this debug adapter
         * (#2556): Debug from a file then chooses it only for a file which no other debug adapter matches (#2610).
         *
         * @return true if the migration of the DAP run configurations created this debug adapter.
         */
        @ApiStatus.Internal
        public boolean isCreatedByMigration() {
            return createdByMigration;
        }

        @ApiStatus.Internal
        public void setCreatedByMigration(boolean createdByMigration) {
            this.createdByMigration = createdByMigration;
        }

        /**
         * Returns whether the migration of the DAP run configurations of an earlier LSP4IJ made this debug adapter from
         * the own values of a run configuration without a debug adapter, rather than as a copy of a debug adapter
         * (#2731): Debug from a file then doesn't choose it.
         *
         * @return true or false for a debug adapter which the migration created, and null for another one, or for one
         * which LSP4IJ 0.31.0 stored without it, until the settings load ({@link #loadState}).
         */
        @ApiStatus.Internal
        public @Nullable Boolean getCreatedFromRunConfigurationWithoutDebugAdapter() {
            return createdFromRunConfigurationWithoutDebugAdapter;
        }

        @ApiStatus.Internal
        public void setCreatedFromRunConfigurationWithoutDebugAdapter(
                @Nullable Boolean createdFromRunConfigurationWithoutDebugAdapter) {
            this.createdFromRunConfigurationWithoutDebugAdapter = createdFromRunConfigurationWithoutDebugAdapter;
        }

        /**
         * Tells, for a debug adapter which the migration of LSP4IJ 0.31.0 created, and stored without saying from what,
         * whether it made it from a run configuration without a debug adapter: it gave such a debug adapter no
         * installer, and a copy the installer of the debug adapter which it copied. A copy of a debug adapter without an
         * installer is taken for one made from a run configuration too: Debug from a file then chooses the debug
         * adapter which it copied, whose mappings it has, and for the other files of its mappings none, as before
         * LSP4IJ 0.31.0.
         */
        void tellCreatedFromRunConfigurationWithoutDebugAdapter() {
            if (createdByMigration && createdFromRunConfigurationWithoutDebugAdapter == null) {
                createdFromRunConfigurationWithoutDebugAdapter = StringUtils.isBlank(installerConfiguration);
            }
        }

        /**
         * Returns the values of the template which the debug adapter was created from, as the template had them then,
         * and the version of the template.
         *
         * @return the base of the debug adapter, or null if it was created without a template, or by an LSP4IJ before
         * 0.31.0, which didn't store it.
         */
        public @Nullable DAPTemplateBase getTemplateBase() {
            return templateBase;
        }

        public void setTemplateBase(@Nullable DAPTemplateBase templateBase) {
            this.templateBase = templateBase;
        }

        /**
         * Returns the version of its template which the user chose to ignore for the debug adapter: no update from the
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
    }

    public static class FilterItemSettings {

        @XCollection(elementTypes = ExceptionBreakpointsFilter.class)
        private Collection<ExceptionBreakpointsFilter> exceptionBreakpointsFilters;

        @Tag("conditions")
        @XCollection
        private Map<String /* filter id */, String> exceptionBreakpointsFilterConditions = new TreeMap<>();

        public void setExceptionBreakpointsFilters(Collection<ExceptionBreakpointsFilter> exceptionBreakpointsFilters) {
            this.exceptionBreakpointsFilters = exceptionBreakpointsFilters;
        }

        public Collection<ExceptionBreakpointsFilter> getExceptionBreakpointsFilters() {
            return exceptionBreakpointsFilters;
        }

        public void setExceptionBreakpointsFilterConditions(Map<String, String> exceptionBreakpointsFilterConditions) {
            this.exceptionBreakpointsFilterConditions = exceptionBreakpointsFilterConditions;
        }

        public Map<String, String> getExceptionBreakpointsFilterConditions() {
            return exceptionBreakpointsFilterConditions;
        }

        /**
         * Returns a copy of these settings as they are stored, which shares no filter with them: the Exception
         * Breakpoints tab of a debug session changes the filters which it shows in place.
         *
         * @return a copy of these settings.
         */
        @ApiStatus.Internal
        public @NotNull FilterItemSettings copy() {
            var copy = new FilterItemSettings();
            if (exceptionBreakpointsFilters != null) {
                copy.exceptionBreakpointsFilters = exceptionBreakpointsFilters.stream()
                        .map(FilterItemSettings::copy)
                        .collect(Collectors.toCollection(ArrayList::new));
            }
            if (exceptionBreakpointsFilterConditions != null) {
                copy.exceptionBreakpointsFilterConditions = new TreeMap<>(exceptionBreakpointsFilterConditions);
            }
            return copy;
        }

        /**
         * Returns a copy of the given filter, by hand rather than through the serializer of the settings, whose filter
         * which skips the values that a filter doesn't have is an internal API of IntelliJ, which the Marketplace
         * reports (#2619).
         */
        private static @NotNull ExceptionBreakpointsFilter copy(@NotNull ExceptionBreakpointsFilter filter) {
            var copy = new ExceptionBreakpointsFilter();
            // Only the values which it has: the setters of its id and of its label refuse null, which the filter of a
            // DAP server which gave none has
            if (filter.getFilter() != null) {
                copy.setFilter(filter.getFilter());
            }
            if (filter.getLabel() != null) {
                copy.setLabel(filter.getLabel());
            }
            copy.setDescription(filter.getDescription());
            copy.setDefault_(filter.getDefault_());
            copy.setSupportsCondition(filter.getSupportsCondition());
            copy.setConditionDescription(filter.getConditionDescription());
            return copy;
        }
    }

    public static class MyState {
        @Tag("state")
        @XCollection
        public Map<String /* server id */, ItemSettings> myState = new TreeMap<>();

        @Tag("filters")
        @XCollection
        public Map<String /* server id */, FilterItemSettings> myFilters= new TreeMap<>();

        MyState() {
        }
    }
}
