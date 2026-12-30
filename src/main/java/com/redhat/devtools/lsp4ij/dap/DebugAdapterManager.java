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
package com.redhat.devtools.lsp4ij.dap;

import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.lang.Language;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.xdebugger.breakpoints.XBreakpointType;
import com.redhat.devtools.lsp4ij.dap.breakpoints.DAPBreakpointType;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.dap.configurations.DebuggableFile;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.extension.DebugAdapterServerExtensionPointBean;
import com.redhat.devtools.lsp4ij.dap.definitions.extension.ExtensionDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterServerListener;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateManager;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings;
import com.redhat.devtools.lsp4ij.installation.ServerInstallerBase;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.project.ProjectDebugAdapters;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import com.redhat.devtools.lsp4ij.server.definition.ServerFileNamePatternMapping;
import com.redhat.devtools.lsp4ij.server.definition.ServerFileTypeMapping;
import com.redhat.devtools.lsp4ij.server.definition.ServerLanguageMapping;
import com.redhat.devtools.lsp4ij.server.definition.ServerMapping;
import com.redhat.devtools.lsp4ij.server.definition.extension.FileNamePatternMappingExtensionPointBean;
import com.redhat.devtools.lsp4ij.server.definition.extension.FileTypeMappingExtensionPointBean;
import com.redhat.devtools.lsp4ij.server.definition.extension.LanguageMappingExtensionPointBean;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

import static com.redhat.devtools.lsp4ij.dap.DAPIJUtils.isFilePath;

/**
 * This class is responsible for managing Debug Adapter Protocol (DAP) servers and configurations.
 * It provides methods to add, remove, and update server definitions, as well as checking if files are debuggable
 * within a specific project. It also supports notifications for listeners when servers are added or removed.
 */

public class DebugAdapterManager implements DebuggableFile {

    private static final Logger LOGGER = LoggerFactory.getLogger(DebugAdapterManager.class);

    public static DebugAdapterManager getInstance() {
        return ApplicationManager.getApplication().getService(DebugAdapterManager.class);
    }

    // Read from any thread, as by the run configurations which refer to a debug adapter, while the settings and the
    // migration of the run configurations change it on the EDT. In the order in which the debug adapters were added:
    // Debug from a file uses the first one whose mappings match the file, which one added later doesn't take over. A
    // debug adapter which the migration creates from another one comes after it only until a restart, and is passed
    // over for any other one which matches the file (#2610)
    private final Map<String, DebugAdapterServerDefinition> serverDefinitions =
            Collections.synchronizedMap(new LinkedHashMap<>());

    private final Collection<DebugAdapterServerListener> listeners = new CopyOnWriteArrayList<>();

    public DebugAdapterManager() {
        initialize();
    }

    /**
     * Adds a listener that will be notified when a Debug Adapter Server is added or removed.
     *
     * @param listener the listener to add
     */
    public void addDebugAdapterServerListener(@NotNull DebugAdapterServerListener listener) {
        listeners.add(listener);
    }

    /**
     * Removes a listener that was previously added.
     *
     * @param listener the listener to remove
     */
    public void removeDebugAdapterServerListener(@NotNull DebugAdapterServerListener listener) {
        listeners.remove(listener);
    }

    /**
     * Adds a new Debug Adapter Server to the manager and notifies listeners.
     *
     * @param serverDefinition the server definition to add
     */
    public void addDebugAdapterServer(@NotNull DebugAdapterServerDefinition serverDefinition) {
        if (serverDefinition instanceof ProjectUserDefinedDebugAdapterServerDefinition projectServer) {
            // Its project tells its own listeners
            ProjectDebugAdapters.getInstance(projectServer.getProject()).register(projectServer);
            return;
        }
        addDebugAdapterServerWithoutNotification(serverDefinition);
        // Notifications
        var event = new DebugAdapterServerListener.AddedEvent(Collections.singleton(serverDefinition));
        for (var listener : this.listeners) {
            try {
                listener.handleAdded(event);
            } catch (Exception e) {
                LOGGER.error("Error while adding Debug Adapter Server with id='" + serverDefinition.getId() + "'", e);
            }
        }
    }

    /**
     * Adds a new Debug Adapter Server without triggering notifications.
     *
     * @param serverDefinition the server definition to add
     */
    public void addDebugAdapterServerWithoutNotification(@NotNull DebugAdapterServerDefinition serverDefinition) {
        String debugAdapterServerId = serverDefinition.getId();
        serverDefinitions.put(debugAdapterServerId, serverDefinition);
        // Update settings
        if (serverDefinition instanceof UserDefinedDebugAdapterServerDefinition definitionFromSettings) {
            UserDefinedDebugAdapterServerSettings.ItemSettings settings = new UserDefinedDebugAdapterServerSettings.ItemSettings();
            settings.setServerId(definitionFromSettings.getId());
            settings.setServerName(definitionFromSettings.getDisplayName());
            settings.setServerUrl(definitionFromSettings.getUrl());
            settings.setUserEnvironmentVariables(definitionFromSettings.getUserEnvironmentVariables());
            settings.setIncludeSystemEnvironmentVariables(definitionFromSettings.isIncludeSystemEnvironmentVariables());
            settings.setCommandLine(definitionFromSettings.getCommandLine());
            settings.setConnectTimeout(definitionFromSettings.getConnectTimeout());
            settings.setDebugServerReadyPattern(definitionFromSettings.getDebugServerReadyPattern());
            // The one which its command and its ready pattern give a debug adapter created without one (#2563)
            settings.setTransport(definitionFromSettings.getTransport());
            List<ServerMappingSettings> newMappings = Stream.concat(definitionFromSettings.getLanguageMappings().stream(),
                            definitionFromSettings.getFileTypeMappings().stream())
                    .toList();
            settings.setMappings(newMappings);
            settings.setLaunchConfigurations(definitionFromSettings.getLaunchConfigurations());
            settings.setAttachAddress(definitionFromSettings.getAttachAddress());
            settings.setAttachPort(definitionFromSettings.getAttachPort());
            settings.setAttachStartServer(definitionFromSettings.isAttachStartServer());
            settings.setInstallerConfiguration(definitionFromSettings.getInstallerConfiguration());
            settings.setTemplateId(definitionFromSettings.getTemplateId());
            settings.setCreatedByMigration(definitionFromSettings.isCreatedByMigration());
            // Stored for each one which the migration created, also false, as one stored without it is told otherwise
            settings.setCreatedFromRunConfigurationWithoutDebugAdapter(definitionFromSettings.isCreatedByMigration()
                    ? definitionFromSettings.isCreatedFromRunConfigurationWithoutDebugAdapter()
                    : null);
            settings.setTemplateBase(definitionFromSettings.getTemplateBase());
            settings.setIgnoredTemplateVersion(definitionFromSettings.getIgnoredTemplateVersion());
            UserDefinedDebugAdapterServerSettings.getInstance().setSettings(debugAdapterServerId, settings);
        }
    }

    /**
     * Removes a Debug Adapter Server from the manager and notifies listeners.
     *
     * @param serverDefinition the server definition to remove
     */
    public void removeDebugAdapterServer(@NotNull DebugAdapterServerDefinition serverDefinition) {
        if (serverDefinition instanceof ProjectUserDefinedDebugAdapterServerDefinition projectServer) {
            // Its project forgets it, and its folder stays
            var projectAdapters = ProjectDebugAdapters.getInstanceIfCreated(projectServer.getProject());
            if (projectAdapters != null) {
                projectAdapters.unregister(projectServer);
            }
            return;
        }
        String serverId = serverDefinition.getId();
        serverDefinitions.remove(serverId);
        // Update settings
        UserDefinedDebugAdapterServerSettings.getInstance().removeSettings(serverId);
        // Notifications
        var event = new DebugAdapterServerListener.RemovedEvent(Collections.singleton(serverDefinition));
        for (var listener : this.listeners) {
            try {
                listener.handleRemoved(event);
            } catch (Exception e) {
                LOGGER.error("Error while DAP server definition is added with id='" + serverDefinition.getId() + "'", e);
            }
        }
        ServerInstallerBase.serverRemoved(serverDefinition.getServerInstaller());
    }

    /**
     * Retrieves a Debug Adapter Server by its unique identifier.
     *
     * @param serverId the identifier of the server
     * @return the Debug Adapter Server definition, or {@code null} if no such server is found
     */
    @Nullable
    public DebugAdapterServerDefinition getDebugAdapterServerById(@NotNull String serverId) {
        return serverDefinitions.get(serverId);
    }

    /**
     * Returns the debug adapter of the given id for the given project: one which the project shares (#2588), which
     * replaces the one of the IDE of its id in the project, else the one of the IDE or of a plugin.
     *
     * @param project  the project.
     * @param serverId the id of the debug adapter.
     * @return the debug adapter, or null if there is none of that id.
     */
    public @Nullable DebugAdapterServerDefinition getDebugAdapterServerById(@NotNull Project project,
                                                                            @NotNull String serverId) {
        return getDebugAdapterServerById(ProjectDebugAdapters.getSnapshot(project), serverId);
    }

    /**
     * Returns the debug adapter of the given id among the given debug adapters of a project, which one operation asks
     * several questions of, and those of the IDE and of the plugins.
     *
     * @param projectAdapters the debug adapters of a project.
     * @param serverId        the id of the debug adapter.
     * @return the debug adapter, or null if there is none of that id.
     */
    @ApiStatus.Internal
    public @Nullable DebugAdapterServerDefinition getDebugAdapterServerById(@NotNull ProjectDebugAdapters.Snapshot projectAdapters,
                                                                            @NotNull String serverId) {
        var projectServer = projectAdapters.getDebugAdapterServer(serverId);
        return projectServer != null ? projectServer : getDebugAdapterServerById(serverId);
    }

    /**
     * Retrieves all the registered Debug Adapter Servers, in the order in which they were added: those of the IDE and
     * of the plugins, without those which projects share (#2588), which {@link #getDebugAdapterServers(Project)} gives.
     *
     * @return a collection of all registered Debug Adapter Servers
     */
    public Collection<DebugAdapterServerDefinition> getDebugAdapterServers() {
        // A copy taken under the lock of the map, whose views can't be iterated while another thread changes it
        synchronized (serverDefinitions) {
            return List.copyOf(serverDefinitions.values());
        }
    }

    /**
     * Returns the debug adapters of the given project: those of the IDE and of the plugins, but those which a debug
     * adapter that the project shares replaces (#2588), and then those of the project.
     *
     * @param project the project.
     * @return the debug adapters of the project.
     */
    public @NotNull Collection<DebugAdapterServerDefinition> getDebugAdapterServers(@NotNull Project project) {
        return getDebugAdapterServers(ProjectDebugAdapters.getSnapshot(project));
    }

    /**
     * Returns the debug adapters of the IDE and of the plugins, but those which one of the given debug adapters of a
     * project replaces, and then those of the project.
     *
     * @param projectAdapters the debug adapters of a project.
     * @return the debug adapters of the project.
     */
    @ApiStatus.Internal
    public @NotNull Collection<DebugAdapterServerDefinition> getDebugAdapterServers(@NotNull ProjectDebugAdapters.Snapshot projectAdapters) {
        var servers = getDebugAdapterServers();
        return projectAdapters.isEmpty() ? servers : projectAdapters.withServersOf(servers);
    }

    /**
     * A change of a user-defined debug adapter.
     *
     * @param transport how LSP4IJ talks to the debug adapter, or null to keep the one it has (#2563).
     */
    public record UpdateDebugAdapterServerRequest(
            @NotNull UserDefinedDebugAdapterServerDefinition serverDefinition,
            @Nullable String name,
            @Nullable String url,
            @Nullable Map<String, String> userEnvironmentVariables,
            boolean includeSystemEnvironmentVariables,
            @Nullable String commandLine,
            int connectTimeout,
            @Nullable String debugServerReadyPattern,
            @NotNull List<ServerMappingSettings> languageMappings,
            @NotNull List<ServerMappingSettings> fileTypeMappings,
            @Nullable List<LaunchConfiguration> launchConfigurations,
            @Nullable String attachAddress,
            @Nullable String attachPort,
            boolean attachStartServer,
            @Nullable String installerConfiguration,
            @Nullable UserDefinedTransport transport) {

        /**
         * A request which keeps the transport of the debug adapter.
         */
        public UpdateDebugAdapterServerRequest(@NotNull UserDefinedDebugAdapterServerDefinition serverDefinition,
                                               @Nullable String name,
                                               @Nullable String url,
                                               @Nullable Map<String, String> userEnvironmentVariables,
                                               boolean includeSystemEnvironmentVariables,
                                               @Nullable String commandLine,
                                               int connectTimeout,
                                               @Nullable String debugServerReadyPattern,
                                               @NotNull List<ServerMappingSettings> languageMappings,
                                               @NotNull List<ServerMappingSettings> fileTypeMappings,
                                               @Nullable List<LaunchConfiguration> launchConfigurations,
                                               @Nullable String attachAddress,
                                               @Nullable String attachPort,
                                               boolean attachStartServer,
                                               @Nullable String installerConfiguration) {
            this(serverDefinition, name, url, userEnvironmentVariables, includeSystemEnvironmentVariables, commandLine,
                    connectTimeout, debugServerReadyPattern, languageMappings, fileTypeMappings, launchConfigurations,
                    attachAddress, attachPort, attachStartServer, installerConfiguration, null);
        }

        /**
         * A request whose attach connects to a Debug Adapter server which runs, at the attach address and port.
         */
        public UpdateDebugAdapterServerRequest(@NotNull UserDefinedDebugAdapterServerDefinition serverDefinition,
                                               @Nullable String name,
                                               @Nullable String url,
                                               @Nullable Map<String, String> userEnvironmentVariables,
                                               boolean includeSystemEnvironmentVariables,
                                               @Nullable String commandLine,
                                               int connectTimeout,
                                               @Nullable String debugServerReadyPattern,
                                               @NotNull List<ServerMappingSettings> languageMappings,
                                               @NotNull List<ServerMappingSettings> fileTypeMappings,
                                               @Nullable List<LaunchConfiguration> launchConfigurations,
                                               @Nullable String attachAddress,
                                               @Nullable String attachPort,
                                               @Nullable String installerConfiguration) {
            this(serverDefinition, name, url, userEnvironmentVariables, includeSystemEnvironmentVariables, commandLine,
                    connectTimeout, debugServerReadyPattern, languageMappings, fileTypeMappings, launchConfigurations,
                    attachAddress, attachPort, false, installerConfiguration);
        }
    }

    /**
     * Updates the server definition with new parameters.
     * <p>
     * A debug adapter which a project shares (#2588) is updated by
     * {@link ProjectDebugAdapters#update(ProjectUserDefinedDebugAdapterServerDefinition, UpdateDebugAdapterServerRequest, boolean)},
     * which writes its folder first, and changes nothing if it can't be written: null then also means that nothing was
     * written, as when the folder is read-only, or the debug adapter was removed meanwhile; or that the folder was
     * written, but the debug adapter, which was removed once it was, didn't take the change
     * ({@link ProjectDebugAdapters.WriteResult#UNREGISTERED_AFTER_WRITE}). That update returns what the write did.
     *
     * @param request the request containing the new parameters for the server definition
     * @param notify whether or not to notify listeners of the update
     * @return the update event, or {@code null} if no significant changes were made, or, for a debug adapter which a
     * project shares, if its folder wasn't written, or if the debug adapter didn't take what was written
     */
    @Nullable
    public DebugAdapterServerListener.ChangedEvent updateServerDefinition(@NotNull DebugAdapterManager.UpdateDebugAdapterServerRequest request,
                                                                          boolean notify) {
        var serverDefinition = request.serverDefinition();
        if (serverDefinition instanceof ProjectUserDefinedDebugAdapterServerDefinition projectServer) {
            // Its folder is written first, and nothing changes if it can't be
            return ProjectDebugAdapters.getInstance(projectServer.getProject()).update(projectServer, request, notify).event();
        }
        String serverId = request.serverDefinition().getId();
        serverDefinition.setName(request.name() != null ? request.name() : "");
        serverDefinition.setUrl(request.url() != null ? request.url() : "");
        serverDefinition.setCommandLine(request.commandLine());
        serverDefinition.setConnectTimeout(request.connectTimeout());
        serverDefinition.setDebugServerReadyPattern(request.debugServerReadyPattern());
        serverDefinition.setUserEnvironmentVariables(request.userEnvironmentVariables());
        serverDefinition.setIncludeSystemEnvironmentVariables(request.includeSystemEnvironmentVariables());

        serverDefinition.setLanguageMappings(request.languageMappings());
        serverDefinition.setFileTypeMappings(request.fileTypeMappings());

        serverDefinition.setLaunchConfigurations(request.launchConfigurations());
        serverDefinition.setAttachAddress(request.attachAddress());
        serverDefinition.setAttachPort(request.attachPort());
        serverDefinition.setAttachStartServer(request.attachStartServer());
        serverDefinition.setInstallerConfiguration(request.installerConfiguration());
        // Without one in the request, as from a caller from before the transport existed, the one it has, which, for a
        // debug adapter created without one, its new command and ready pattern give, as its settings store it; a new
        // command with ${port} makes it a socket on a free port, as such a command did before
        serverDefinition.setTransport(request.transport() != null
                ? request.transport()
                : UserDefinedDebugAdapterServerDefinition.forInstalledCommand(serverDefinition.getTransport(),
                request.commandLine()));
        UserDefinedTransport transport = serverDefinition.getTransport();

        List<ServerMappingSettings> mappings = Stream.concat(request.languageMappings().stream(), request.fileTypeMappings().stream()).toList();
        UserDefinedDebugAdapterServerSettings.ItemSettings settings = UserDefinedDebugAdapterServerSettings.getInstance().getSettings(serverId);
        // Not checking whether client config changed because that shouldn't result in a LanguageServerChangedEvent
        var event = computeChangedEvent(settings, request, transport);

        settings.setServerName(request.name());
        settings.setServerUrl(request.url());
        settings.setUserEnvironmentVariables(request.userEnvironmentVariables());
        settings.setIncludeSystemEnvironmentVariables(request.includeSystemEnvironmentVariables());
        settings.setCommandLine(request.commandLine());
        settings.setConnectTimeout(request.connectTimeout);
        settings.setDebugServerReadyPattern(request.debugServerReadyPattern);
        settings.setMappings(mappings);
        settings.setLaunchConfigurations(request.launchConfigurations());
        settings.setAttachAddress(request.attachAddress());
        settings.setAttachPort(request.attachPort());
        settings.setAttachStartServer(request.attachStartServer());
        settings.setInstallerConfiguration(request.installerConfiguration());
        settings.setTransport(transport);

        if (event != null && notify) {
            handleChangeEvent(event);
        }
        return event;
    }

    /**
     * Returns the change which the given request makes of a debug adapter of the given settings, as the listeners are
     * told of it, or null if it changes nothing that they are told of.
     *
     * @param before    the settings of the debug adapter before the change.
     * @param request   the new settings of the debug adapter.
     * @param transport the transport of the debug adapter after the change.
     * @return the change, or null if nothing changed.
     */
    @ApiStatus.Internal
    public static @Nullable DebugAdapterServerListener.ChangedEvent computeChangedEvent(
            @NotNull UserDefinedDebugAdapterServerSettings.ItemSettings before,
            @NotNull UpdateDebugAdapterServerRequest request,
            @NotNull UserDefinedTransport transport) {
        List<ServerMappingSettings> mappings = Stream.concat(request.languageMappings().stream(), request.fileTypeMappings().stream()).toList();
        boolean nameChanged = !Objects.equals(before.getServerName(), request.name());
        boolean userEnvironmentVariablesChanged = !Objects.equals(before.getUserEnvironmentVariables(), request.userEnvironmentVariables());
        boolean includeSystemEnvironmentVariablesChanged = before.isIncludeSystemEnvironmentVariables() != request.includeSystemEnvironmentVariables();
        boolean commandChanged = !Objects.equals(before.getCommandLine(), request.commandLine());
        boolean connectTimeoutChanged = !Objects.equals(before.getConnectTimeout(), request.connectTimeout());
        boolean debugServerReadyPatternChanged = !Objects.equals(before.getDebugServerReadyPattern(), request.debugServerReadyPattern());
        boolean mappingsChanged = !Objects.deepEquals(before.getMappings(), mappings);
        boolean launchConfigurationChanged = !Objects.equals(before.getLaunchConfigurations(), request.launchConfigurations());
        boolean attachAddressChanged = !Objects.equals(before.getAttachAddress(), request.attachAddress());
        boolean attachPortChanged = !Objects.equals(before.getAttachPort(), request.attachPort());
        boolean attachStartServerChanged = before.isAttachStartServer() != request.attachStartServer();
        boolean installerConfigurationChanged = !Objects.equals(before.getInstallerConfiguration(), request.installerConfiguration());
        boolean transportChanged = !Objects.equals(before.getTransport(), transport);

        if (nameChanged || userEnvironmentVariablesChanged || includeSystemEnvironmentVariablesChanged ||
                commandChanged || connectTimeoutChanged || debugServerReadyPatternChanged ||
                mappingsChanged || launchConfigurationChanged ||
        attachAddressChanged || attachPortChanged || attachStartServerChanged || installerConfigurationChanged
                || transportChanged) {
            return new DebugAdapterServerListener.ChangedEvent(
                    request.serverDefinition(),
                    nameChanged,
                    commandChanged,
                    userEnvironmentVariablesChanged,
                    includeSystemEnvironmentVariablesChanged,
                    connectTimeoutChanged,
                    debugServerReadyPatternChanged,
                    mappingsChanged,
                    launchConfigurationChanged,
                    attachAddressChanged,
                    attachPortChanged,
                    attachStartServerChanged,
                    installerConfigurationChanged,
                    transportChanged);
        }
        return null;
    }

    public void handleChangeEvent(DebugAdapterServerListener.ChangedEvent event) {
        if (event.serverDefinition instanceof ProjectUserDefinedDebugAdapterServerDefinition projectServer) {
            // Only its project hears of it
            var projectAdapters = ProjectDebugAdapters.getInstanceIfCreated(projectServer.getProject());
            if (projectAdapters != null && projectAdapters.getDebugAdapterServer(projectServer.getId()) == projectServer) {
                projectAdapters.fireChanged(event);
            }
            return;
        }
        if (event.changesInstallation()) {
            // The question whether to install it goes, if the debug adapter is installed now, or is a new one (#2924)
            ServerInstallerBase.checkAgainAfterChange(event.serverDefinition.getServerInstaller(), false);
        }
        for (DebugAdapterServerListener listener : this.listeners) {
            try {
                listener.handleChanged(event);
            } catch (Exception e) {
                LOGGER.error("Error while updaing user defined debug adapter descriptor factory with id='" + event.serverDefinition.getId() + "'", e);
            }
        }
    }

    @Override
    public boolean isDebuggableFile(@NotNull VirtualFile file,
                                    @NotNull Project project) {
        return isDebuggableFile(file, null, project);
    }

    public boolean isDebuggableFile(@NotNull VirtualFile file,
                                    @Nullable XBreakpointType<?, ?> breakpointType,
                                    @NotNull Project project) {
        // Search canDebug inside the server descriptors
        if (findDebugAdapterServerFor(file, breakpointType, project) != null) {
            return true;
        }

        // Search canDebug in existing DAP run configuration
        // only with DAP breakpoint type
        return breakpointType instanceof DAPBreakpointType && findExistingConfigurationFor(file, project, false) != null;
    }

    /**
     * Returns the debug adapter which debugs the given file when no run configuration names one, as Debug from a file
     * for a file without a saved run configuration: the first one whose mappings match the file, but one which the
     * migration of the DAP run configurations created as a copy of a debug adapter only when no other one matches it,
     * and never one which it made from a run configuration without a debug adapter (#2731).
     *
     * @param file    the file.
     * @param breakpointType the breakpoint type and null otherwise.
     * @param project the project.
     * @return the debug adapter for the given file and null otherwise.
     */
    @Nullable
    private DebugAdapterServerDefinition findDebugAdapterServerFor(@NotNull VirtualFile file,
                                                                   @Nullable XBreakpointType<?, ?> breakpointType,
                                                                   @NotNull Project project) {
        // A debug adapter which the migration created has the mappings of the one which it copied, and the command of a
        // run configuration of one project. After a restart, the settings load the debug adapters by id, so that it
        // may come first, and would debug the files of other projects with that command (#2610). It still debugs a
        // file which no other debug adapter matches. One which it made from a run configuration without a debug adapter
        // has the command of that run configuration, which may be one for its own run, as a plugin sets it, and no
        // debug adapter debugged the files of its mappings before: it debugs only the run configurations which refer to
        // it (#2731)
        DebugAdapterServerDefinition createdByMigration = null;
        // Those which the project shares come first, which the migration never created (#2588)
        var projectAdapters = ProjectDebugAdapters.getSnapshot(project);
        for (var serverDefinition : projectAdapters.getDebugAdapterServers()) {
            var factory = serverDefinition.getFactory();
            if (factory.isDebuggableFile(file, project) && (breakpointType == null || factory.supportsBreakpointType(breakpointType))) {
                return serverDefinition;
            }
        }
        for (var serverDefinition : getDebugAdapterServers()) {
            if (projectAdapters.isShadowed(serverDefinition)) {
                continue;
            }
            if (serverDefinition instanceof UserDefinedDebugAdapterServerDefinition userDefined
                    && userDefined.isCreatedFromRunConfigurationWithoutDebugAdapter()) {
                continue;
            }
            var factory = serverDefinition.getFactory();
            if (factory.isDebuggableFile(file, project) && (breakpointType == null || factory.supportsBreakpointType(breakpointType))) {
                if (!(serverDefinition instanceof UserDefinedDebugAdapterServerDefinition userDefined
                        && userDefined.isCreatedByMigration())) {
                    return serverDefinition;
                }
                if (createdByMigration == null) {
                    createdByMigration = serverDefinition;
                }
            }
        }
        return createdByMigration;
    }

    /**
     * Returns the existing run configuration for the given file and null otherwise.
     *
     * @param file    the file.
     * @param project the project.
     * @return the existing run configuration  for the given file and null otherwise.
     */
    private static @Nullable RunConfiguration findExistingConfigurationFor(@NotNull VirtualFile file,
                                                                 @NotNull Project project,
                                                                 boolean checkFile) {
        List<RunConfiguration> all = RunManager.getInstance(project).getAllConfigurationsList();
        for (var runConfiguration : all) {
            if (runConfiguration instanceof DAPRunConfiguration dapConfig) {
                if (dapConfig.isDebuggableFile(file, project)) {
                    if (checkFile) {
                        String existingFile = dapConfig.getResolvedFile();
                        if (!isFilePath(file, existingFile)) {
                            // One for another file, whose mappings match this one too, as those of its debug adapter:
                            // a later one may be for this file. A path written otherwise, as with a "./", is this file
                            continue;
                        }
                    }
                    return runConfiguration;
                }
            }
        }
        return null;
    }

    public boolean prepareConfiguration(@NotNull RunConfiguration configuration,
                                        @NotNull VirtualFile file,
                                        @NotNull Project project) {
        // A saved run configuration of the file uses the debug adapter which it refers to, also one which the migration
        // of the DAP run configurations created
        RunConfiguration existingConfiguration = findExistingConfigurationFor(file, project, true);
        if (existingConfiguration instanceof DAPRunConfiguration existingDapConfiguration
                && configuration instanceof DAPRunConfiguration dapConfiguration) {
            existingDapConfiguration.copyTo(dapConfiguration);
            return true;
        }
        DebugAdapterServerDefinition serverDefinition = findDebugAdapterServerFor(file, null, project);
        if (serverDefinition != null) {
            return serverDefinition
                    .getFactory()
                    .prepareConfiguration(configuration, file, project);
        }
        return false;
    }

    private void initialize() {
        // Load Debug Adapter descriptor factory from extension point
        loadFromExtensionPoint();

        // Load Debug Adapter descriptor factory from settings
        loadFromSettings();
    }

    private void loadFromExtensionPoint() {
        Map<String /* debug adapter server id */, List<ServerMapping>> mappings = new HashMap<>();

        // Load language mappings from extensions point
        for (LanguageMappingExtensionPointBean extension : LanguageMappingExtensionPointBean.EP_NAME.getExtensions()) {
            Language language = Language.findLanguageByID(extension.language);
            if (language != null) {
                String serverId = extension.serverId;
                List<ServerMapping> mappingsForServer = mappings.computeIfAbsent(serverId, k -> new ArrayList<>());
                @Nullable String languageId = extension.languageId;
                mappingsForServer.add(new ServerLanguageMapping(language, serverId, languageId, extension.getDocumentMatcher()));
            }
        }

        // Load fileType mappings from extensions point
        for (FileTypeMappingExtensionPointBean extension : FileTypeMappingExtensionPointBean.EP_NAME.getExtensions()) {
            FileType fileType = FileTypeManager.getInstance().findFileTypeByName(extension.fileType);
            if (fileType != null) {
                String serverId = extension.serverId;
                List<ServerMapping> mappingsForServer = mappings.computeIfAbsent(serverId, k -> new ArrayList<>());
                @Nullable String languageId = extension.languageId;
                mappingsForServer.add(new ServerFileTypeMapping(fileType, extension.serverId, languageId, extension.getDocumentMatcher()));
            }
        }

        // Load file name patterns mappings from extensions point
        for (FileNamePatternMappingExtensionPointBean extension : FileNamePatternMappingExtensionPointBean.EP_NAME.getExtensions()) {
            String serverId = extension.serverId;
            List<ServerMapping> mappingsForServer = mappings.computeIfAbsent(serverId, k -> new ArrayList<>());
            @Nullable String languageId = extension.languageId;
            List<String> patterns = Arrays.asList(extension.patterns.split(";"));
            mappingsForServer.add(new ServerFileNamePatternMapping(patterns, extension.serverId, languageId, extension.getDocumentMatcher()));
        }

        // Load debug adapter servers from extensions point
        for (var server : DebugAdapterServerExtensionPointBean.EP_NAME.getExtensions()) {
            String serverId = server.getId();
            if (!serverId.isEmpty()) {
                List<ServerMapping> mappingsForServer = mappings.get(serverId);
                mappings.remove(serverId);
                var serverDefinition = new ExtensionDebugAdapterServerDefinition(server, mappingsForServer != null ? mappingsForServer : Collections.emptyList());
                addDebugAdapterServerWithoutNotification(serverDefinition);
            }
        }
    }

    private void loadFromSettings() {
        try {
            for (var setting : UserDefinedDebugAdapterServerSettings.getInstance().getSettings()) {
                // Register Debug Adapter server from settings
                addDebugAdapterServerWithoutNotification(createUserDefinedServerDefinition(setting));
            }
        } catch (Exception e) {
            LOGGER.error("Error while loading user defined debug adapter server from settings", e);
        }
    }

    /**
     * Returns the definition of a user-defined debug adapter, from its settings. A debug adapter which an LSP4IJ before
     * 0.31.0 created from a template, which didn't store the id of its template, gets the one which its installer
     * names, if it is the id of a template of LSP4IJ (#2604): the debug adapter then stores it as it is registered.
     *
     * @param setting the settings of the user-defined debug adapter.
     * @return the definition of the user-defined debug adapter.
     */
    static @NotNull UserDefinedDebugAdapterServerDefinition createUserDefinedServerDefinition(
            @NotNull UserDefinedDebugAdapterServerSettings.ItemSettings setting) {
        List<ServerMappingSettings> languageMappings = new ArrayList<>();
        List<ServerMappingSettings> fileTypeMappings = new ArrayList<>();
        var mappingSettings = setting.getMappings();
        if (mappingSettings != null && !mappingSettings.isEmpty()) {
            for (var mapping : mappingSettings) {
                String mappingLanguage = mapping.getLanguage();
                if (!StringUtils.isEmpty(mappingLanguage)) {
                    Language language = Language.findLanguageByID(mappingLanguage);
                    if (language != null) {
                        languageMappings.add(mapping);
                    }
                } else {
                    boolean fileTypeMappingCreated = false;
                    String mappingFileType = mapping.getFileType();
                    if (!StringUtils.isEmpty(mappingFileType)) {
                        FileType fileType = FileTypeManager.getInstance().findFileTypeByName(mappingFileType);
                        if (fileType != null) {
                            // Register file type mapping from settings
                            fileTypeMappings.add(mapping);
                            fileTypeMappingCreated = true;
                        }
                    }
                    if (!fileTypeMappingCreated) {
                        List<String> patterns = mapping.getFileNamePatterns();
                        if (patterns != null) {
                            // Register file name patterns mapping from settings
                            fileTypeMappings.add(mapping);
                        }
                    }
                }
            }
        }

        var serverDefinition = new UserDefinedDebugAdapterServerDefinition(setting.getServerId(),
                setting.getServerName(),
                setting.getCommandLine(),
                languageMappings,
                fileTypeMappings);
        serverDefinition.setUrl(setting.getServerUrl());
        serverDefinition.setUserEnvironmentVariables(setting.getUserEnvironmentVariables());
        serverDefinition.setIncludeSystemEnvironmentVariables(setting.isIncludeSystemEnvironmentVariables());
        serverDefinition.setConnectTimeout(setting.getConnectTimeout());
        serverDefinition.setDebugServerReadyPattern(setting.getDebugServerReadyPattern());
        serverDefinition.setTransport(setting.getTransport());
        serverDefinition.setLaunchConfigurations(setting.getLaunchConfigurations());
        serverDefinition.setAttachAddress(setting.getAttachAddress());
        serverDefinition.setAttachPort(setting.getAttachPort());
        serverDefinition.setAttachStartServer(setting.isAttachStartServer());
        serverDefinition.setInstallerConfiguration(setting.getInstallerConfiguration());
        serverDefinition.setTemplateId(StringUtils.isNotBlank(setting.getTemplateId())
                ? setting.getTemplateId()
                : DAPTemplateManager.findTemplateIdOfInstaller(setting.getInstallerConfiguration()));
        serverDefinition.setCreatedByMigration(setting.isCreatedByMigration());
        serverDefinition.setCreatedFromRunConfigurationWithoutDebugAdapter(
                Boolean.TRUE.equals(setting.getCreatedFromRunConfigurationWithoutDebugAdapter()));
        serverDefinition.setTemplateBase(setting.getTemplateBase());
        serverDefinition.setIgnoredTemplateVersion(setting.getIgnoredTemplateVersion());
        return serverDefinition;
    }

}
