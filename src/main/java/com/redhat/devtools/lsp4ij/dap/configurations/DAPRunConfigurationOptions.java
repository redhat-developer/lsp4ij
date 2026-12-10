/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This file is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.configurations;

import com.intellij.execution.util.ProgramParametersUtil;
import com.intellij.lang.Language;
import com.intellij.openapi.components.StoredProperty;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.io.OSAgnosticPathUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.DebugServerWaitStrategy;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.configurations.extractors.NetworkAddressExtractor;
import com.redhat.devtools.lsp4ij.dap.configurations.options.AttachConfigurable;
import com.redhat.devtools.lsp4ij.dap.configurations.options.FileOptionConfigurable;
import com.redhat.devtools.lsp4ij.dap.configurations.options.WorkingDirectoryConfigurable;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.installation.CommandLineUpdater;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.jps.model.fileTypes.FileNameMatcherFactory;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

import static com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory.DEFAULT_LAUNCH_CONFIGURATIONS;

/**
 * Debug Adapter Protocol (DAP) run configuration options.
 * <p>
 * A run configuration refers to a debug adapter of the settings, or of a plugin, by its id ({@link #getServerId()}),
 * and to a debug configuration of that debug adapter, for each debug mode, by its id
 * ({@link #getLaunchConfigurationId()}, {@link #getAttachConfigurationId()}). What belongs to the debug adapter, as its
 * command or its mappings, comes from the debug adapter as it is when it is read, unless the run configuration has its
 * own value, which overrides it: a plugin sets one, as its presets do, or a run configuration of an older LSP4IJ, which
 * copied the debug adapter when it was created, has one (#2556). The stored options keep their names, so that a run
 * configuration of an older LSP4IJ, and a plugin which reads or writes them, keep working.
 */
public class DAPRunConfigurationOptions extends DAPRunConfigurationOptionsBase implements FileOptionConfigurable, WorkingDirectoryConfigurable, AttachConfigurable, DebuggableFile, CommandLineUpdater {

    /**
     * A setting of the debug adapter which a run configuration can override with its own value.
     */
    @ApiStatus.Internal
    public enum DebugAdapterField {
        COMMAND,
        /**
         * The environment variables, which {@link DAPRunConfiguration} stores, and not the options.
         */
        ENVIRONMENT_VARIABLES,
        /**
         * The debug server wait strategy, with its connect timeout and its debug server ready pattern, which override
         * the debug adapter together.
         */
        DEBUG_SERVER_WAIT,
        SERVER_MAPPINGS,
        SERVER_NAME,
        SERVER_URL,
        INSTALLER_CONFIGURATION
    }

    /**
     * How the client waits for the debug adapter to be ready: a {@link DebugServerWaitStrategy#TIMEOUT} with its connect
     * timeout, or a {@link DebugServerWaitStrategy#TRACE} with its debug server ready pattern.
     *
     * @param strategy       the strategy.
     * @param connectTimeout the connect timeout in milliseconds, or 0.
     * @param readyPattern   the debug server ready pattern, or an empty string.
     */
    @ApiStatus.Internal
    public record DebugServerWait(@NotNull DebugServerWaitStrategy strategy, int connectTimeout,
                                  @NotNull String readyPattern) {

        /**
         * No connect timeout and no ready pattern, as the options store when the run configuration has no own value.
         */
        public static final DebugServerWait NONE = new DebugServerWait(DebugServerWaitStrategy.TIMEOUT, 0, "");
    }

    /**
     * The extractor of the debug server ready pattern which it was created for: the pattern in use can come from the
     * debug adapter, which can change it at any time.
     */
    private record PatternExtractor(@NotNull String pattern, @NotNull NetworkAddressExtractor extractor) {
    }

    private volatile @Nullable PatternExtractor networkAddressExtractor;

    // A setting whose getter gives the value of the debug adapter when the run configuration has none of its own is
    // null by default, and a blank value is stored as null. The serializer of the options writes each value which isn't
    // the default through its getter: an own value, the only one which isn't the default, is then written as it is
    // stored, and the value of the debug adapter never is.

    // Configuration settings
    private final StoredProperty<String> file = string("")
            .provideDelegate(this, "file");

    private final StoredProperty<String> workingDirectory = string("")
            .provideDelegate(this, "workingDirectory");

    private final StoredProperty<String> debugMode = string(DebugMode.LAUNCH.name())
            .provideDelegate(this, "debugMode");

    private final StoredProperty<String> launchConfigurationId = string("")
            .provideDelegate(this, "launchConfigurationId");

    private final StoredProperty<String> launchConfiguration = string(null)
            .provideDelegate(this, "launchConfiguration");

    private final StoredProperty<String> attachConfigurationId = string("")
            .provideDelegate(this, "attachConfigurationId");

    private final StoredProperty<String> attachConfiguration = string(null)
            .provideDelegate(this, "attachConfiguration");

    // Mappings settings
    private final StoredProperty<List<ServerMappingSettings>> serverMappings = this.<ServerMappingSettings>list()
            .provideDelegate(this, "serverMappings");

    // Server settings
    private final StoredProperty<String> serverId = string("")
            .provideDelegate(this, "serverId");

    private final StoredProperty<String> serverName = string(null)
            .provideDelegate(this, "serverName");

    private final StoredProperty<String> serverUrl = string(null)
            .provideDelegate(this, "serverUrl");

    private final StoredProperty<String> command = string(null)
            .provideDelegate(this, "command");

    private final StoredProperty<String> debugServerWaitStrategy = string(DebugServerWaitStrategy.TIMEOUT.name())
            .provideDelegate(this, "debugServerWaitStrategy");

    private final StoredProperty<Integer> connectTimeout = property(0)
            .provideDelegate(this, "connectTimeout");

    private final StoredProperty<String> debugServerReadyPattern = string(null)
            .provideDelegate(this, "debugServerReadyPattern");

    private final StoredProperty<String> attachAddress = string(null)
            .provideDelegate(this, "attachAddress");

    private final StoredProperty<String> attachPort = string(null)
            .provideDelegate(this, "attachPort");

    private final StoredProperty<Boolean> attachStartServer = property(false)
            .provideDelegate(this, "attachStartServer");

    // Installer settings
    private final StoredProperty<String> installerConfiguration = string(null)
            .provideDelegate(this, "installerConfiguration");

    // Configuration settings

    @Override
    @Nullable
    public String getWorkingDirectory() {
        return workingDirectory.getValue(this);
    }

    @Override
    public void setWorkingDirectory(@Nullable String workingDirectory) {
        this.workingDirectory.setValue(this, workingDirectory);
    }

    @Override
    @Nullable
    public String getFile() {
        return file.getValue(this);
    }

    @Override
    public void setFile(@Nullable String file) {
        this.file.setValue(this, file);
    }

    /**
     * Returns the working directory to run with: {@link #getWorkingDirectory()} with IntelliJ's macros expanded, as
     * {@code $PROJECT_DIR$}, as for the command, a leading {@code ~} expanded to the user's home directory, and a
     * relative path resolved against the project's directory. An absolute path, or one which starts with a separator,
     * stays as it is. {@link #getWorkingDirectory()} keeps the text as it is stored, which the settings editor shows.
     *
     * @param project the project, whose directory a relative path is resolved against, and whose macros are expanded,
     *                or null if it isn't known: a relative path and a macro then stay as they are.
     * @return the working directory to run with, or null or blank if none is set.
     */
    public @Nullable String getResolvedWorkingDirectory(@Nullable Project project) {
        return resolvePath(expandMacros(getWorkingDirectory(), project), project != null ? project.getBasePath() : null);
    }

    /**
     * Returns the file to run with: {@link #getFile()} with a leading {@code ~} expanded to the user's home directory,
     * and a relative path resolved against the working directory to run with
     * ({@link #getResolvedWorkingDirectory(Project)}) when one is set, as the Debug Adapter, which runs in it, resolves
     * the path, and otherwise against the project's directory. An absolute path, or one which starts with a
     * separator, stays as it is. {@link #getFile()} keeps the text as it is stored, which the settings editor shows.
     *
     * @param project the project, whose directory a relative working directory, or without a working directory a
     *                relative path, is resolved against, or null if it isn't known: a relative path then stays as it
     *                is without a working directory, and relative to a relative working directory.
     * @return the file to run with, or null or blank if none is set.
     */
    public @Nullable String getResolvedFile(@Nullable Project project) {
        String projectDirectory = project != null ? project.getBasePath() : null;
        return resolvePath(getFile(), getFileDirectory(expandMacros(getWorkingDirectory(), project), projectDirectory));
    }

    /**
     * Returns the given path with IntelliJ's macros expanded, as {@code $PROJECT_DIR$} or {@code $USER_HOME$}, as the
     * command of a debug adapter has them (#2560).
     *
     * @param path    the path as it is stored, or null.
     * @param project the project, or null if it isn't known: the path then stays as it is.
     * @return the path with its macros expanded, or the given path if it has none.
     */
    public static @Nullable String expandMacros(@Nullable String path, @Nullable Project project) {
        if (path == null || project == null || path.indexOf('$') < 0) {
            return path;
        }
        return ProgramParametersUtil.expandPathAndMacros(path, null, project);
    }

    /**
     * Returns the directory which a relative file is relative to: the given working directory, with a leading
     * {@code ~} expanded and a relative path resolved against the project's directory, when one is set, and otherwise
     * the project's directory.
     *
     * @param workingDirectory the working directory, with its macros expanded ({@link #expandMacros}), or null.
     * @param projectDirectory the project's directory, or null if it isn't known.
     * @return the directory which a relative file is relative to, or null if there is none.
     */
    public static @Nullable String getFileDirectory(@Nullable String workingDirectory,
                                                    @Nullable String projectDirectory) {
        String resolvedWorkingDirectory = resolvePath(workingDirectory, projectDirectory);
        return StringUtils.isNotBlank(resolvedWorkingDirectory) ? resolvedWorkingDirectory : projectDirectory;
    }

    /**
     * Returns the given path to run with: an absolute path as it is, and otherwise a leading {@code ~} expanded to the
     * user's home directory and a relative path resolved against the given directory, normalized. A path which starts
     * with a separator stays as it is too: on Windows, where {@code /working/directory} has no drive and so isn't
     * absolute, it names a directory from the root of the current drive, as the Debug Adapter got it before.
     *
     * @param path      the path as it is stored, or null.
     * @param directory the directory which a relative path is relative to, or null if there is none: a relative path
     *                  then stays as it is.
     * @return the path to run with, or the given one if it is null or blank, or isn't a path of this system.
     */
    public static @Nullable String resolvePath(@Nullable String path, @Nullable String directory) {
        if (path == null || StringUtils.isBlank(path) || FileUtil.isAbsolute(path)
                || path.charAt(0) == '/' || path.charAt(0) == '\\') {
            return path;
        }
        try {
            Path resolved = Path.of(expandUserHome(path));
            if (!resolved.isAbsolute()) {
                if (directory == null) {
                    return path;
                }
                resolved = Path.of(directory).resolve(resolved);
            }
            return resolved.normalize().toString();
        } catch (InvalidPathException e) {
            return path;
        }
    }

    /**
     * Returns the given path with a leading {@code ~} expanded to the user's home directory: {@code ~} alone, or
     * followed by a separator, {@code /} or {@code \}. Any other path, such as {@code ~user/file}, stays as it is. This
     * is {@code OSAgnosticPathUtil.expandUserHome}, which replaces the {@code FileUtil.expandUserHome} that IntelliJ
     * 2025.3 schedules for removal.
     *
     * @param path the path.
     * @return the path with a leading {@code ~} expanded, or the given path.
     */
    static @NotNull String expandUserHome(@NotNull String path) {
        return OSAgnosticPathUtil.expandUserHome(path);
    }

    public DebugMode getDebugMode() {
        return DebugMode.get(debugMode.getValue(this));
    }

    public void setDebugMode(DebugMode debugMode) {
        this.debugMode.setValue(this, debugMode.name());
    }

    public String getLaunchConfigurationId() {
        return launchConfigurationId.getValue(this);
    }

    public void setLaunchConfigurationId(String launchConfigurationId) {
        this.launchConfigurationId.setValue(this, launchConfigurationId);
    }

    /**
     * Returns the DAP parameters (JSON) of a launch: the run configuration's own ones if it has some, and otherwise the
     * ones of the launch configuration of the debug adapter which it refers to ({@link #findDebugConfiguration}), as
     * they are written, with {@code ${file}} and {@code ${workspaceFolder}} not filled in: the run fills them.
     *
     * @return the DAP parameters of a launch, or an empty string if the launch configuration isn't found.
     */
    public String getLaunchConfiguration() {
        String own = launchConfiguration.getValue(this);
        return StringUtils.isNotBlank(own) ? own : getDebugConfigurationContent(DebugMode.LAUNCH);
    }

    /**
     * Sets the run configuration's own DAP parameters (JSON) of a launch, which override the ones of the launch
     * configuration which it refers to. A blank value refers to them again.
     *
     * @param launchConfiguration the DAP parameters of a launch.
     */
    public void setLaunchConfiguration(String launchConfiguration) {
        this.launchConfiguration.setValue(this, ownValue(launchConfiguration));
    }

    public String getAttachConfigurationId() {
        return attachConfigurationId.getValue(this);
    }

    public void setAttachConfigurationId(String attachConfigurationId) {
        this.attachConfigurationId.setValue(this, attachConfigurationId);
    }

    /**
     * Returns the DAP parameters (JSON) of an attach: the run configuration's own ones if it has some, and otherwise
     * the ones of the attach configuration of the debug adapter which it refers to ({@link #findDebugConfiguration}),
     * as they are written, with {@code ${file}} and {@code ${workspaceFolder}} not filled in: the run fills them.
     *
     * @return the DAP parameters of an attach, or an empty string if the attach configuration isn't found.
     */
    public String getAttachConfiguration() {
        String own = attachConfiguration.getValue(this);
        return StringUtils.isNotBlank(own) ? own : getDebugConfigurationContent(DebugMode.ATTACH);
    }

    /**
     * Sets the run configuration's own DAP parameters (JSON) of an attach, which override the ones of the attach
     * configuration which it refers to. A blank value refers to them again.
     *
     * @param attachConfiguration the DAP parameters of an attach.
     */
    public void setAttachConfiguration(String attachConfiguration) {
        this.attachConfiguration.setValue(this, ownValue(attachConfiguration));
    }

    /**
     * Returns the run configuration's own DAP parameters of a launch, as they are stored.
     *
     * @return the own DAP parameters of a launch, or an empty string if it has none.
     */
    @ApiStatus.Internal
    public @NotNull String getOwnLaunchConfiguration() {
        return Objects.requireNonNullElse(launchConfiguration.getValue(this), "");
    }

    /**
     * Returns the run configuration's own DAP parameters of an attach, as they are stored.
     *
     * @return the own DAP parameters of an attach, or an empty string if it has none.
     */
    @ApiStatus.Internal
    public @NotNull String getOwnAttachConfiguration() {
        return Objects.requireNonNullElse(attachConfiguration.getValue(this), "");
    }

    /**
     * Returns the debug configuration of the given debug mode which the run configuration refers to, among those of its
     * debug adapter, and the default ones without a debug adapter: the one of its id
     * ({@link #getLaunchConfigurationId()} or {@link #getAttachConfigurationId()}), and without an id the first one of
     * that mode. The default one of a mode stands in for the debug adapter when it has none of that mode, and its id is
     * found too, as a run configuration created from a file then refers to it (#2482).
     *
     * @param debugMode the debug mode.
     * @return the debug configuration, or null if none of its id is found.
     */
    @ApiStatus.Internal
    public @Nullable LaunchConfiguration findDebugConfiguration(@NotNull DebugMode debugMode) {
        return findDebugConfiguration(getDebugAdapterServer(), debugMode,
                debugMode == DebugMode.ATTACH ? getAttachConfigurationId() : getLaunchConfigurationId());
    }

    /**
     * Returns the debug configuration of the given debug mode and id among those of the given debug adapter, as
     * {@link #findDebugConfiguration(DebugMode)} finds the one which a run configuration refers to, for the editor of a
     * run configuration, which shows it before it is applied.
     *
     * @param server    the debug adapter, or null if there is none, or if it isn't found.
     * @param debugMode the debug mode.
     * @param id        the id of the debug configuration, or a blank one for the first one of the debug mode.
     * @return the debug configuration, or null if none of its id is found.
     */
    @ApiStatus.Internal
    public static @Nullable LaunchConfiguration findDebugConfiguration(@Nullable DebugAdapterServerDefinition server,
                                                                       @NotNull DebugMode debugMode,
                                                                       @Nullable String id) {
        List<LaunchConfiguration> configurations = server != null
                ? Objects.requireNonNullElse(server.getFactory().getLaunchConfigurations(), List.of())
                : DEFAULT_LAUNCH_CONFIGURATIONS;
        if (StringUtils.isBlank(id)) {
            LaunchConfiguration first = findFirst(configurations, debugMode);
            return first != null ? first : findFirst(DEFAULT_LAUNCH_CONFIGURATIONS, debugMode);
        }
        return Stream.concat(configurations.stream(), DEFAULT_LAUNCH_CONFIGURATIONS.stream())
                .filter(configuration -> id.equals(configuration.getId()))
                .findFirst()
                .orElse(null);
    }

    private static @Nullable LaunchConfiguration findFirst(@NotNull List<LaunchConfiguration> configurations,
                                                           @NotNull DebugMode debugMode) {
        return debugMode == DebugMode.ATTACH
                ? LaunchConfiguration.findAttachConfiguration(configurations)
                : LaunchConfiguration.findLaunchConfiguration(configurations);
    }

    private @NotNull String getDebugConfigurationContent(@NotNull DebugMode debugMode) {
        LaunchConfiguration configuration = findDebugConfiguration(debugMode);
        return configuration != null ? Objects.requireNonNullElse(configuration.getContent(), "") : "";
    }

    /**
     * Returns the DAP launch/attach parameters according the debugging type.
     *
     * @return the DAP launch/attach parameters according the debugging type.
     */
    public String getDapParameters() {
        return getDebugMode() == DebugMode.ATTACH ? getAttachConfiguration() : getLaunchConfiguration();
    }

    // Mappings settings

    /**
     * Returns the mappings of the files which the debug adapter debugs: the run configuration's own ones, if it has
     * some, and otherwise the ones of its debug adapter.
     *
     * @return the mappings.
     * @deprecated since 0.31.0, the mappings belong to the debug adapter which the run configuration refers to
     * ({@link #getServerId()}): a run configuration has its own ones only to override them.
     */
    @Deprecated(since = "0.31.0")
    public List<ServerMappingSettings> getServerMappings() {
        return resolveServerMappings();
    }

    /**
     * Sets the run configuration's own mappings, which override the ones of its debug adapter. No mappings refer to
     * the ones of the debug adapter again.
     *
     * @param serverMappings the mappings.
     */
    public void setServerMappings(List<ServerMappingSettings> serverMappings) {
        this.serverMappings.setValue(this, serverMappings);
    }

    /**
     * Returns the mappings to use: the run configuration's own ones if it has some, and otherwise those of its debug
     * adapter, the language mappings and then the file type mappings of a user-defined one.
     *
     * @return the mappings to use.
     */
    @ApiStatus.Internal
    public @NotNull List<ServerMappingSettings> resolveServerMappings() {
        List<ServerMappingSettings> own = serverMappings.getValue(this);
        if (own != null && !own.isEmpty()) {
            return own;
        }
        var server = getDebugAdapterServer();
        if (server instanceof UserDefinedDebugAdapterServerDefinition userDefinedServer) {
            return Stream.concat(userDefinedServer.getLanguageMappings().stream(),
                    userDefinedServer.getFileTypeMappings().stream()).toList();
        }
        return server != null ? server.getMappingSettings() : List.of();
    }

    // Server settings

    public String getServerId() {
        return serverId.getValue(this);
    }

    public void setServerId(String serverId) {
        this.serverId.setValue(this, serverId);
    }

    /**
     * Returns true if the run configuration refers to a debug adapter: its id is set, and isn't the one of
     * {@link UserDefinedDebugAdapterServerDefinition#NONE}, which the settings editor of an older LSP4IJ stored for
     * none. The debug adapter of that id may not be found ({@link #getDebugAdapterServer()}).
     *
     * @return true if the run configuration refers to a debug adapter.
     */
    @ApiStatus.Internal
    public boolean hasDebugAdapterId() {
        return isDebugAdapterId(getServerId());
    }

    /**
     * Returns true if the given id, as a run configuration stores it, names a debug adapter: it is set, and isn't the
     * one of {@link UserDefinedDebugAdapterServerDefinition#NONE}, which the settings editor of an older LSP4IJ stored
     * for none.
     *
     * @param serverId the id of the debug adapter, as it is stored.
     * @return true if the id names a debug adapter, which may not be found.
     */
    @ApiStatus.Internal
    public static boolean isDebugAdapterId(@Nullable String serverId) {
        return StringUtils.isNotBlank(serverId) && !UserDefinedDebugAdapterServerDefinition.NONE.getId().equals(serverId);
    }

    /**
     * Returns the name of the debug adapter: the run configuration's own one, if it has one, and otherwise the one of
     * its debug adapter.
     *
     * @return the name of the debug adapter, or an empty string if there is none.
     * @deprecated since 0.31.0, the name belongs to the debug adapter which the run configuration refers to
     * ({@link #getServerId()}): a run configuration has its own one only to override it.
     */
    @Deprecated(since = "0.31.0")
    public String getServerName() {
        return resolveServerName();
    }

    public void setServerName(String serverName) {
        this.serverName.setValue(this, ownValue(serverName));
    }

    /**
     * Returns the name of the debug adapter to show: the run configuration's own one if it has one, and otherwise the
     * one of its debug adapter.
     *
     * @return the name of the debug adapter, or an empty string if there is none.
     */
    @ApiStatus.Internal
    public @NotNull String resolveServerName() {
        String own = serverName.getValue(this);
        if (StringUtils.isNotBlank(own)) {
            return own;
        }
        var server = getDebugAdapterServer();
        return server != null ? server.getName() : "";
    }

    /**
     * Returns the URL of the debug adapter: the run configuration's own one, if it has one, and otherwise the one of
     * its user-defined debug adapter.
     *
     * @return the URL of the debug adapter, or an empty string if there is none.
     * @deprecated since 0.31.0, the URL belongs to the debug adapter which the run configuration refers to
     * ({@link #getServerId()}): a run configuration has its own one only to override it.
     */
    @Deprecated(since = "0.31.0")
    public String getServerUrl() {
        return resolveServerUrl();
    }

    public void setServerUrl(String serverUrl) {
        this.serverUrl.setValue(this, ownValue(serverUrl));
    }

    /**
     * Returns the URL of the debug adapter: the run configuration's own one if it has one, and otherwise the one of its
     * user-defined debug adapter.
     *
     * @return the URL of the debug adapter, or an empty string if there is none.
     */
    @ApiStatus.Internal
    public @NotNull String resolveServerUrl() {
        String own = serverUrl.getValue(this);
        if (StringUtils.isNotBlank(own)) {
            return own;
        }
        return getDebugAdapterServer() instanceof UserDefinedDebugAdapterServerDefinition server
                ? Objects.requireNonNullElse(server.getUrl(), "")
                : "";
    }

    /**
     * Returns the command which starts the debug adapter, as {@link #getCommand()}.
     *
     * @return the command which starts the debug adapter.
     * @deprecated since 0.31.0, the command belongs to the debug adapter which the run configuration refers to
     * ({@link #getServerId()}): a run configuration has its own one only to override it.
     */
    @Override
    @Deprecated(since = "0.31.0")
    public String getCommandLine() {
        return resolveCommand();
    }

    /**
     * Sets the run configuration's own command, which overrides the one of its debug adapter, as
     * {@link #setCommand(String)}.
     *
     * @param commandLine the command.
     */
    @Override
    public void setCommandLine(String commandLine) {
        setCommand(commandLine);
    }

    /**
     * Returns the command to execute to start the Debug Adapter Protocol server: the run configuration's own one, if it
     * has one, and otherwise the one of its debug adapter.
     *
     * <p>
     * ex : node path/to/js-debug/src/dapDebugServer.js ${port}
     * </p>
     *
     * @return the command to execute to start the Debug Adapter Protocol server.
     * @deprecated since 0.31.0, the command belongs to the debug adapter which the run configuration refers to
     * ({@link #getServerId()}): a run configuration has its own one only to override it.
     */
    @Deprecated(since = "0.31.0")
    public String getCommand() {
        return resolveCommand();
    }

    /**
     * Set the run configuration's own command to execute to start the Debug Adapter Protocol server, which overrides
     * the one of its debug adapter. A blank command refers to the one of the debug adapter again.
     *
     * <p>
     * ex : node path/to/js-debug/src/dapDebugServer.js ${port}
     * </p>
     *
     * @param command the command to execute to start the Debug Adapter Protocol server.
     */
    public void setCommand(String command) {
        this.command.setValue(this, ownValue(command));
    }

    /**
     * Returns the command which starts the debug adapter: the run configuration's own one if it has one, and otherwise
     * the current one of its debug adapter, as an installer may have updated it.
     *
     * @return the command which starts the debug adapter, or an empty string if there is none.
     */
    @ApiStatus.Internal
    public @NotNull String resolveCommand() {
        String own = command.getValue(this);
        if (StringUtils.isNotBlank(own)) {
            return own;
        }
        return getDebugAdapterServer() instanceof CommandLineUpdater server
                ? Objects.requireNonNullElse(server.getCommandLine(), "")
                : "";
    }

    /**
     * Retrieves the current strategy used to wait for the debug server: the run configuration's own one, if it has
     * one, and otherwise the one of its debug adapter.
     *
     * @return the current {@link DebugServerWaitStrategy} instance.
     * @deprecated since 0.31.0, how to wait for the debug server belongs to the debug adapter which the run
     * configuration refers to ({@link #getServerId()}): a run configuration has its own one only to override it.
     */
    @Deprecated(since = "0.31.0")
    public DebugServerWaitStrategy getDebugServerWaitStrategy() {
        return resolveDebugServerWait().strategy();
    }

    /**
     * Set the current strategy used to wait for the debug server. With a connect timeout or a debug server ready
     * pattern, it overrides how the debug adapter is waited for.
     */
    public void setDebugServerWaitStrategy(@NotNull DebugServerWaitStrategy debugServerWaitStrategy) {
        this.debugServerWaitStrategy.setValue(this, debugServerWaitStrategy.name());
    }

    /**
     * Returns the timeout to use when the DAP client must connect to the DAP server, and 0 otherwise: the run
     * configuration's own one, if it has one, and otherwise the one of its debug adapter.
     *
     * @return the timeout to use when the DAP client must connect to the DAP server, and 0 otherwise.
     * @deprecated since 0.31.0, how to wait for the debug server belongs to the debug adapter which the run
     * configuration refers to ({@link #getServerId()}): a run configuration has its own one only to override it.
     */
    @Deprecated(since = "0.31.0")
    public int getConnectTimeout() {
        return resolveDebugServerWait().connectTimeout();
    }

    /**
     * Set the timeout to use when the DAP client must connect to the DAP server, and 0 otherwise.
     *
     * @param connectTimeout the timeout.
     */
    public void setConnectTimeout(int connectTimeout) {
        this.connectTimeout.setValue(this, connectTimeout);
    }

    /**
     * Returns the pattern of the trace which says that the debug server is ready: the run configuration's own one, if
     * it has one, and otherwise the one of its debug adapter.
     *
     * @return the debug server ready pattern, or an empty string if there is none.
     * @deprecated since 0.31.0, how to wait for the debug server belongs to the debug adapter which the run
     * configuration refers to ({@link #getServerId()}): a run configuration has its own one only to override it.
     */
    @Deprecated(since = "0.31.0")
    public String getDebugServerReadyPattern() {
        return resolveDebugServerWait().readyPattern();
    }

    public void setDebugServerReadyPattern(String debugServerReadyPattern) {
        this.debugServerReadyPattern.setValue(this, ownValue(debugServerReadyPattern));
    }

    /**
     * Returns how the client waits for the debug adapter to be ready. The strategy, the connect timeout and the ready
     * pattern override the debug adapter together: the run configuration's own ones if any of them isn't the default,
     * and otherwise the ones of its user-defined debug adapter
     * ({@link UserDefinedDebugAdapterServerDefinition#getDebugServerWaitStrategy()}).
     *
     * @return how the client waits for the debug adapter to be ready.
     */
    @ApiStatus.Internal
    public @NotNull DebugServerWait resolveDebugServerWait() {
        if (hasOwnDebugServerWait()) {
            return new DebugServerWait(DebugServerWaitStrategy.get(debugServerWaitStrategy.getValue(this)),
                    connectTimeout.getValue(this),
                    Objects.requireNonNullElse(debugServerReadyPattern.getValue(this), ""));
        }
        if (getDebugAdapterServer() instanceof UserDefinedDebugAdapterServerDefinition server) {
            return server.getDebugServerWaitStrategy() == DebugServerWaitStrategy.TRACE
                    ? new DebugServerWait(DebugServerWaitStrategy.TRACE, 0, server.getDebugServerReadyPattern())
                    : new DebugServerWait(DebugServerWaitStrategy.TIMEOUT, Math.max(server.getConnectTimeout(), 0), "");
        }
        return DebugServerWait.NONE;
    }

    private boolean hasOwnDebugServerWait() {
        // As the serializer sees it: a stored value which isn't the default
        return !debugServerWaitStrategy.isEqualToDefault()
                || connectTimeout.getValue(this) != 0
                || StringUtils.isNotBlank(debugServerReadyPattern.getValue(this));
    }

    /**
     * Returns the given value as an own value is stored: null if it is blank, which refers to the value of the debug
     * adapter.
     */
    private static @Nullable String ownValue(@Nullable String value) {
        return StringUtils.isBlank(value) ? null : value;
    }

    /**
     * Returns the address which an attach connects to: the run configuration's own one if it has one, and otherwise
     * the one of the attach of its user-defined debug adapter.
     *
     * @return the attach address, or an empty string if there is none.
     */
    @Override
    public @Nullable String getAttachAddress() {
        String own = attachAddress.getValue(this);
        if (StringUtils.isNotBlank(own)) {
            return own;
        }
        return getDebugAdapterServer() instanceof UserDefinedDebugAdapterServerDefinition server
                && StringUtils.isNotBlank(server.getAttachAddress())
                ? server.getAttachAddress()
                : "";
    }

    @Override
    public void setAttachAddress(@Nullable String attachAddress) {
        this.attachAddress.setValue(this, ownValue(attachAddress));
    }

    /**
     * Returns the port which an attach connects to: the run configuration's own one if it has one, and otherwise the
     * one of the attach of its user-defined debug adapter.
     *
     * @return the attach port, or an empty string if there is none.
     */
    @Override
    public @Nullable String getAttachPort() {
        String own = attachPort.getValue(this);
        if (StringUtils.isNotBlank(own)) {
            return own;
        }
        return getDebugAdapterServer() instanceof UserDefinedDebugAdapterServerDefinition server
                && StringUtils.isNotBlank(server.getAttachPort())
                ? server.getAttachPort()
                : "";
    }

    @Override
    public void setAttachPort(@Nullable String attachPort) {
        this.attachPort.setValue(this, ownValue(attachPort));
    }

    /**
     * Returns the run configuration's own attach address, as it is stored.
     *
     * @return the own attach address, or an empty string if it has none.
     */
    @ApiStatus.Internal
    public @NotNull String getOwnAttachAddress() {
        return Objects.requireNonNullElse(attachAddress.getValue(this), "");
    }

    /**
     * Returns the run configuration's own attach port, as it is stored.
     *
     * @return the own attach port, or an empty string if it has none.
     */
    @ApiStatus.Internal
    public @NotNull String getOwnAttachPort() {
        return Objects.requireNonNullElse(attachPort.getValue(this), "");
    }

    /**
     * Returns true if an attach starts the debug adapter. The run configuration has it, and not its debug adapter, which
     * gives it only to a run configuration which is created for it, until the debug adapter has a transport (#2563).
     *
     * @return true if an attach starts the debug adapter.
     */
    @Override
    public boolean isAttachStartServer() {
        return attachStartServer.getValue(this);
    }

    @Override
    public void setAttachStartServer(boolean attachStartServer) {
        this.attachStartServer.setValue(this, attachStartServer);
    }

    // Installer settings

    /**
     * Returns the installer (JSON) of the debug adapter: the run configuration's own one, if it has one, and otherwise
     * the one of its user-defined debug adapter. No run uses it: the installer of the debug adapter runs.
     *
     * @return the installer, or an empty string if there is none.
     * @deprecated since 0.31.0, the installer belongs to the debug adapter which the run configuration refers to
     * ({@link #getServerId()}), and the run configuration's own one will be removed (#2565).
     */
    @Deprecated(since = "0.31.0", forRemoval = true)
    public String getInstallerConfiguration() {
        return resolveInstallerConfiguration();
    }

    /**
     * Sets the run configuration's own installer (JSON). No run uses it: the installer of the debug adapter runs.
     *
     * @param installerConfiguration the installer.
     * @deprecated since 0.31.0, the installer belongs to the debug adapter which the run configuration refers to
     * ({@link #getServerId()}), and the run configuration's own one will be removed (#2565).
     */
    @Deprecated(since = "0.31.0", forRemoval = true)
    public void setInstallerConfiguration(String installerConfiguration) {
        setOwnInstallerConfiguration(installerConfiguration);
    }

    /**
     * Sets the run configuration's own installer (JSON), as {@link #setInstallerConfiguration(String)} does, for
     * LSP4IJ itself, which doesn't call the API which it deprecates. A blank value removes it.
     *
     * @param installerConfiguration the installer, or a blank value.
     */
    @ApiStatus.Internal
    public void setOwnInstallerConfiguration(@Nullable String installerConfiguration) {
        this.installerConfiguration.setValue(this, ownValue(installerConfiguration));
    }

    /**
     * Returns the installer (JSON) of the debug adapter: the run configuration's own one if it has one, and otherwise
     * the one of its user-defined debug adapter.
     *
     * @return the installer, or an empty string if there is none.
     */
    @ApiStatus.Internal
    public @NotNull String resolveInstallerConfiguration() {
        String own = installerConfiguration.getValue(this);
        if (StringUtils.isNotBlank(own)) {
            return own;
        }
        return getDebugAdapterServer() instanceof UserDefinedDebugAdapterServerDefinition server
                ? Objects.requireNonNullElse(server.getInstallerConfiguration(), "")
                : "";
    }

    /**
     * Returns the extractor of the address which the debug adapter prints when it is ready, for the debug server ready
     * pattern in use ({@link #resolveDebugServerWait()}).
     *
     * @return the extractor, or null if there is no debug server ready pattern.
     */
    public @Nullable NetworkAddressExtractor getNetworkAddressExtractor() {
        String pattern = resolveDebugServerWait().readyPattern();
        if (StringUtils.isBlank(pattern)) {
            return null;
        }
        PatternExtractor cached = networkAddressExtractor;
        if (cached != null && cached.pattern().equals(pattern)) {
            return cached.extractor();
        }
        var extractor = new NetworkAddressExtractor(pattern);
        networkAddressExtractor = new PatternExtractor(pattern, extractor);
        return extractor;
    }

    // Own values

    /**
     * Returns the settings of the debug adapter which the run configuration overrides with its own values, but its
     * environment variables, which {@link DAPRunConfiguration#getOwnDebugAdapterFields()} adds.
     *
     * @return the settings of the debug adapter which the run configuration overrides.
     */
    @ApiStatus.Internal
    public @NotNull EnumSet<DebugAdapterField> getOwnDebugAdapterFields() {
        var fields = EnumSet.noneOf(DebugAdapterField.class);
        if (StringUtils.isNotBlank(command.getValue(this))) {
            fields.add(DebugAdapterField.COMMAND);
        }
        if (hasOwnDebugServerWait()) {
            fields.add(DebugAdapterField.DEBUG_SERVER_WAIT);
        }
        List<ServerMappingSettings> mappings = serverMappings.getValue(this);
        if (mappings != null && !mappings.isEmpty()) {
            fields.add(DebugAdapterField.SERVER_MAPPINGS);
        }
        if (StringUtils.isNotBlank(serverName.getValue(this))) {
            fields.add(DebugAdapterField.SERVER_NAME);
        }
        if (StringUtils.isNotBlank(serverUrl.getValue(this))) {
            fields.add(DebugAdapterField.SERVER_URL);
        }
        if (StringUtils.isNotBlank(installerConfiguration.getValue(this))) {
            fields.add(DebugAdapterField.INSTALLER_CONFIGURATION);
        }
        return fields;
    }

    /**
     * Removes the run configuration's own values of the settings of the debug adapter, but its environment variables,
     * which {@link DAPRunConfiguration#clearOwnDebugAdapterFields()} removes too: it then uses those of its debug
     * adapter.
     */
    @ApiStatus.Internal
    public void clearOwnDebugAdapterFields() {
        setCommand("");
        setDebugServerWaitStrategy(DebugServerWait.NONE.strategy());
        setConnectTimeout(DebugServerWait.NONE.connectTimeout());
        setDebugServerReadyPattern(DebugServerWait.NONE.readyPattern());
        setServerMappings(new ArrayList<>());
        setServerName("");
        setServerUrl("");
        setOwnInstallerConfiguration("");
    }

    /**
     * Copies the stored values of these options into the given ones, as they are stored: the references to the debug
     * adapter and to its debug configurations, and the own values, which stay own values, without the values that they
     * refer to.
     *
     * @param target the options to copy into.
     */
    @ApiStatus.Internal
    public void copyRawTo(@NotNull DAPRunConfigurationOptions target) {
        // Configuration
        target.file.setValue(target, file.getValue(this));
        target.workingDirectory.setValue(target, workingDirectory.getValue(this));
        target.debugMode.setValue(target, debugMode.getValue(this));
        target.launchConfigurationId.setValue(target, launchConfigurationId.getValue(this));
        target.launchConfiguration.setValue(target, launchConfiguration.getValue(this));
        target.attachConfigurationId.setValue(target, attachConfigurationId.getValue(this));
        target.attachConfiguration.setValue(target, attachConfiguration.getValue(this));
        target.attachAddress.setValue(target, attachAddress.getValue(this));
        target.attachPort.setValue(target, attachPort.getValue(this));
        target.attachStartServer.setValue(target, attachStartServer.getValue(this));
        target.setServerTrace(getServerTrace());

        // Mappings, as copies, which the two run configurations don't share
        List<ServerMappingSettings> mappings = serverMappings.getValue(this);
        target.serverMappings.setValue(target, mappings != null
                ? new ArrayList<>(mappings.stream().map(ServerMappingSettings::copy).toList())
                : new ArrayList<>());

        // Server
        target.serverId.setValue(target, serverId.getValue(this));
        target.serverName.setValue(target, serverName.getValue(this));
        target.serverUrl.setValue(target, serverUrl.getValue(this));
        target.command.setValue(target, command.getValue(this));
        target.debugServerWaitStrategy.setValue(target, debugServerWaitStrategy.getValue(this));
        target.connectTimeout.setValue(target, connectTimeout.getValue(this));
        target.debugServerReadyPattern.setValue(target, debugServerReadyPattern.getValue(this));

        // Installer
        target.installerConfiguration.setValue(target, installerConfiguration.getValue(this));
    }

    /**
     * Returns the debug adapter which the run configuration refers to, and null otherwise.
     *
     * @return the debug adapter which the run configuration refers to, or null if it refers to none, or if the one of
     * its id isn't found, as one which was removed from the settings, or whose plugin isn't installed.
     */
    public @Nullable DebugAdapterServerDefinition getDebugAdapterServer() {
        if (!hasDebugAdapterId()) {
            // No id, or the id of NONE, which the settings editor of an older LSP4IJ stored for none
            return null;
        }
        return DebugAdapterManager.getInstance().getDebugAdapterServerById(getServerId());
    }

    @Override
    public boolean isDebuggableFile(@NotNull VirtualFile file, @NotNull Project project) {
        // Match mappings?
        for (var mapping : resolveServerMappings()) {
            // Match file type?
            String fileType = mapping.getFileType();
            if (StringUtils.isNotBlank(fileType)) {
                if (fileType.equals(file.getFileType().getName())) {
                    return true;
                }
            }
            // Match file name patterns?
            if (mapping.getFileNamePatterns() != null) {
                for (var pattern : mapping.getFileNamePatterns()) {
                    var p = FileNameMatcherFactory.getInstance().createMatcher(pattern);
                    if (p.acceptsCharSequence(file.getName())) {
                        return true;
                    }
                }
            }
            // Match language?
            String language = mapping.getLanguage();
            if (StringUtils.isNotBlank(language)) {
                Language fileLanguage = LSPIJUtils.getFileLanguage(file, project);
                if (fileLanguage != null && language.equals(fileLanguage.getID())) {
                    return true;
                }
            }
        }
        return false;
    }

}
