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
import com.intellij.util.xmlb.annotations.Transient;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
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
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings.FilterItemSettings;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterStore;
import com.redhat.devtools.lsp4ij.installation.CommandLineUpdater;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.project.ProjectDebugAdapters;
import com.redhat.devtools.lsp4ij.settings.ServerReference;
import com.redhat.devtools.lsp4ij.settings.ServerReferenceChoices;
import com.redhat.devtools.lsp4ij.settings.ServerReferenceChoices.Kind;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.jps.model.fileTypes.FileNameMatcherFactory;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

import static com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory.DEFAULT_LAUNCH_CONFIGURATIONS;

/**
 * Debug Adapter Protocol (DAP) run configuration options.
 * <p>
 * A run configuration refers to a debug adapter of the settings, or of a plugin, by its id ({@link #getServerId()}),
 * and to a debug configuration of that debug adapter, of its debug mode, by its id
 * ({@link #getDebugConfigurationId()}). What belongs to the debug adapter, as its command or its mappings, comes from
 * the debug adapter as it is when it is read, unless the run configuration has its own value, which overrides it: a
 * plugin sets one, as its presets do, or a run configuration of an older LSP4IJ, which copied the debug adapter when it
 * was created, has one (#2556). The stored options keep their names, so that a run configuration of an older LSP4IJ,
 * and a plugin which reads or writes them, keep working.
 * <p>
 * The debug configuration and the run configuration's own DAP parameters are stored once, for its debug mode, as a
 * language server stores one command (#2559): under the names of a launch, {@code launchConfigurationId} and
 * {@code launchConfiguration}, in the Launch debug mode, and of an attach, {@code attachConfigurationId} and
 * {@code attachConfiguration}, in the Attach debug mode. A run configuration of an earlier LSP4IJ stored both: it keeps
 * those of its debug mode, and the run uses only these, as it did. The others are dropped when the migration converts
 * it, or when its editor changes its debug mode or its debug adapter
 * ({@link #keepDebugConfigurationOfDebugModeOnly()}).
 */
public class DAPRunConfigurationOptions extends DAPRunConfigurationOptionsBase implements FileOptionConfigurable, WorkingDirectoryConfigurable, AttachConfigurable, DebuggableFile, CommandLineUpdater {

    /**
     * A setting of the debug adapter which a run configuration can override with its own value, and which the editor
     * of a run configuration doesn't edit: only a plugin, or an older LSP4IJ which copied the debug adapter, sets it.
     * The DAP parameters, and the address and the port of an attach, which a run configuration can override too, are
     * edited in its editor, and aren't among them.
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
     * timeout, or a {@link DebugServerWaitStrategy#TRACE} with its debug server ready pattern. The own wait of a run
     * configuration is the three values as they are stored, which may have a value which its strategy doesn't use, as
     * the editor of an older LSP4IJ stored all three: {@link #inEffect()} gives what the run uses of them.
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

        /**
         * Returns how the client waits for a user-defined debug adapter, which stores a connect timeout and a debug
         * server ready pattern without a strategy: the connect timeout if it has one, else the pattern if it has one
         * (see {@link UserDefinedDebugAdapterServerDefinition#getDebugServerWaitStrategy()}).
         *
         * @param connectTimeout the connect timeout of the debug adapter, or 0.
         * @param readyPattern   the debug server ready pattern of the debug adapter, or null.
         * @return the wait in effect.
         */
        public static @NotNull DebugServerWait ofDebugAdapter(int connectTimeout, @Nullable String readyPattern) {
            return connectTimeout <= 0 && StringUtils.isNotBlank(readyPattern)
                    ? new DebugServerWait(DebugServerWaitStrategy.TRACE, 0, readyPattern)
                    : new DebugServerWait(DebugServerWaitStrategy.TIMEOUT, Math.max(connectTimeout, 0), "");
        }

        /**
         * Returns what the run uses of this wait: the pattern only to wait for a trace, and the connect timeout
         * otherwise.
         *
         * @return the wait in effect.
         */
        public @NotNull DebugServerWait inEffect() {
            return strategy == DebugServerWaitStrategy.TRACE
                    ? new DebugServerWait(DebugServerWaitStrategy.TRACE, 0, readyPattern)
                    : new DebugServerWait(DebugServerWaitStrategy.TIMEOUT, Math.max(connectTimeout, 0), "");
        }
    }

    /**
     * The extractor of the debug server ready pattern which it was created for: the pattern in use can come from the
     * debug adapter, which can change it at any time.
     */
    private record PatternExtractor(@NotNull String pattern, @NotNull NetworkAddressExtractor extractor) {
    }

    private volatile @Nullable PatternExtractor networkAddressExtractor;

    // A debug adapter which the editor of the run configuration created, which is added to the settings only once the
    // run configuration is applied (#2624): the copy which the dialog checks meanwhile finds it by its id. Neither
    // stored nor copied
    private volatile @Nullable UserDefinedDebugAdapterServerDefinition pendingDebugAdapter;

    // A setting whose getter gives the value of the debug adapter when the run configuration has none of its own has
    // a default which means none: null for a text, which a blank value is stored as, an empty list for the mappings,
    // and TIMEOUT and 0 for the wait. The serializer of the options writes each value which isn't the default through
    // its getter: an own value, the only one which isn't the default, is then written as it is stored, and the value of
    // the debug adapter never is. A value which a getter gives must never be set back as an own value: it would then be
    // written, and the run configuration would keep it when its debug adapter changes (#2556).

    // Configuration settings
    private final StoredProperty<String> file = string("")
            .provideDelegate(this, "file");

    private final StoredProperty<String> workingDirectory = string("")
            .provideDelegate(this, "workingDirectory");

    private final StoredProperty<String> debugMode = string(DebugMode.LAUNCH.name())
            .provideDelegate(this, "debugMode");

    // The debug configuration of the debug mode, and the own DAP parameters of the run configuration, are stored
    // under the names of their debug mode, which a plugin sets in whatever order it sets the debug mode (#2559). A
    // blank id, for the first debug configuration, which setDebugConfigurationId(String) sets, is the default empty
    // one, which isn't written, and so is the one of the debug mode which isn't used any more once it is dropped. Not
    // a normalized string, which can't be set to an empty one: the serializer reads and writes the options through
    // the setters and getters of their names, whose blank id is none, written as an empty value, as before 0.31.0, so
    // that one which an earlier LSP4IJ wrote so is stored again as it was
    private final StoredProperty<String> launchConfigurationId = this.<String>property("", ""::equals)
            .provideDelegate(this, "launchConfigurationId");

    private final StoredProperty<String> launchConfiguration = string(null)
            .provideDelegate(this, "launchConfiguration");

    private final StoredProperty<String> attachConfigurationId = this.<String>property("", ""::equals)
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

    // The name of the debug adapter when the run configuration was made to refer to it, which names it when it isn't
    // found: not an own value, which would override its name
    private final StoredProperty<String> lastKnownServerName = string(null)
            .provideDelegate(this, "lastKnownServerName");

    // The id of the template which the debug adapter was created from, when the run configuration was made to refer to
    // it, which finds it in another IDE, where its id differs (#2587): not an own value either
    private final StoredProperty<String> serverTemplateId = string(null)
            .provideDelegate(this, "serverTemplateId");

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

    // The exception breakpoint filters which the debug sessions of the run configuration chose, with their conditions:
    // not a setting of a debug adapter, whose own filters the settings of the IDE keep (#2603)
    private final StoredProperty<FilterItemSettings> exceptionFilters =
            this.<FilterItemSettings>property(null, filters -> filters == null)
                    .provideDelegate(this, "exceptionFilters");

    // The id of the debug adapter of the IDE or of a plugin which these filters were chosen with, as the run
    // configuration stores it: those of another debug adapter aren't used (#2774)
    private final StoredProperty<String> exceptionFiltersServerId = string(null)
            .provideDelegate(this, "exceptionFiltersServerId");

    // An LSP4IJ before 0.31.0 stored the run configuration with a copy of its debug adapter, and with the debug
    // configurations of both debug modes
    private static final int COPIES_DEBUG_ADAPTER = 0;

    // A nightly build of 0.31.0 stored the run configuration (#2598): it refers to its debug adapter, and may have the
    // debug configurations of both debug modes
    private static final int REFERS_TO_DEBUG_ADAPTER = 1;

    // The run configuration refers to its debug adapter, and LSP4IJ stores the debug configuration of its debug mode
    // only (#2559): its editor and the migration drop the one of the other debug mode, which only a preset of a plugin
    // may set too
    private static final int REFERS_AND_STORES_ONCE = 2;

    // REFERS_AND_STORES_ONCE once the own values of the run configuration override those of its debug adapter: in a new
    // run configuration, in one which LSP4IJ made refer to a debug adapter, and in one which the migration or its
    // editor converted. An older LSP4IJ, which stored a copy of the debug adapter, stored none, and the platform reads
    // stored options into new ones, so that it reads as COPIES_DEBUG_ADAPTER. Not "format", which the options of a
    // plugin, a subclass of these, may have
    private final StoredProperty<Integer> referenceFormat = property(COPIES_DEBUG_ADAPTER)
            .provideDelegate(this, "referenceFormat");

    // The project of the run configuration, whose workspace keeps the debug adapter which the user chose in this IDE
    // for one which several match (#2587): not stored. The platform replaces the options as it reads the stored ones,
    // and as it clones the run configuration, which gives it to them again (DAPRunConfiguration#getOptions())
    private transient volatile @Nullable Project project;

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

    /**
     * Returns the id of the debug configuration of its debug adapter which the run configuration refers to, of its
     * debug mode ({@link #getDebugMode()}), as it stores one (#2559). Its DAP parameters are those which the run sends,
     * unless the run configuration has its own ones ({@link #getDapParameters()}).
     *
     * @return the id, or an empty string for the first debug configuration of the debug mode.
     */
    public @NotNull String getDebugConfigurationId() {
        return getDebugConfigurationId(getDebugMode());
    }

    /**
     * Sets the id of the debug configuration of its debug adapter which the run configuration refers to, of its debug
     * mode ({@link #getDebugMode()}): set the debug mode first.
     *
     * @param debugConfigurationId the id, or a blank one for the first debug configuration of the debug mode.
     */
    public void setDebugConfigurationId(@Nullable String debugConfigurationId) {
        getDebugConfigurationIdProperty(getDebugMode()).setValue(this, idValue(debugConfigurationId));
    }

    /**
     * Returns the id of the debug configuration of the given debug mode which the run configuration refers to: the one
     * of its debug mode, or the one of the other debug mode, which a run configuration of an earlier LSP4IJ, or a
     * preset of a plugin, stored too.
     *
     * @param debugMode the debug mode.
     * @return the id, or an empty string if it stores none.
     */
    @ApiStatus.Internal
    public @NotNull String getDebugConfigurationId(@NotNull DebugMode debugMode) {
        // Through the getters, which the options of a plugin may override, as the DAP parameters are read
        return Objects.requireNonNullElse(
                debugMode == DebugMode.ATTACH ? getAttachConfigurationId() : getLaunchConfigurationId(), "");
    }

    private @NotNull String getStoredDebugConfigurationId(@NotNull DebugMode debugMode) {
        return Objects.requireNonNullElse(getDebugConfigurationIdProperty(debugMode).getValue(this), "");
    }

    /**
     * Makes the run configuration refer to the new ids of the debug configurations of its debug adapter, in each debug
     * mode, which the folder of a debug adapter of a project gives them as it writes them (#2588). An empty id, for
     * the first debug configuration of the debug mode, stays. The id of each debug mode is that of a debug
     * configuration of that mode, which a debug configuration of the other mode may share.
     *
     * @param configurationIds the new id of each debug configuration, by its debug mode and its old id.
     */
    void renameDebugConfigurationIds(@NotNull Map<DebugMode, Map<String, String>> configurationIds) {
        for (var debugMode : DebugMode.values()) {
            String id = getStoredDebugConfigurationId(debugMode);
            String renamed = renamedId(id, debugMode, configurationIds);
            if (renamed != null) {
                getDebugConfigurationIdProperty(debugMode).setValue(this, renamed);
            }
        }
    }

    /**
     * Returns the renames of the given ones which {@link #renameDebugConfigurationIds} would make now: those of the ids
     * which the run configuration stores, of each debug mode.
     *
     * @param configurationIds the new id of each debug configuration, by its debug mode and its old id.
     * @return the new id of each debug configuration which the run configuration refers to and which is renamed, by
     * its debug mode and its old id.
     */
    @NotNull Map<DebugMode, Map<String, String>> renamesOfDebugConfigurationIds(
            @NotNull Map<DebugMode, Map<String, String>> configurationIds) {
        Map<DebugMode, Map<String, String>> renames = new EnumMap<>(DebugMode.class);
        for (var debugMode : DebugMode.values()) {
            String id = getStoredDebugConfigurationId(debugMode);
            String renamed = renamedId(id, debugMode, configurationIds);
            if (renamed != null) {
                renames.put(debugMode, Map.of(id, renamed));
            }
        }
        return renames;
    }

    /**
     * Returns the new id which the given renames give the given stored id of the given debug mode, or null if they
     * don't rename it.
     */
    private static @Nullable String renamedId(@NotNull String id,
                                              @NotNull DebugMode debugMode,
                                              @NotNull Map<DebugMode, Map<String, String>> configurationIds) {
        String renamed = id.isEmpty() ? null : configurationIds.getOrDefault(debugMode, Map.of()).get(id);
        return renamed != null && !renamed.equals(id) ? renamed : null;
    }

    /**
     * Returns the id of a debug configuration as it is stored: a blank one as the default empty one, which isn't
     * written.
     */
    private static @NotNull String idValue(@Nullable String id) {
        return StringUtils.isBlank(id) ? "" : id;
    }

    private @NotNull StoredProperty<String> getDebugConfigurationIdProperty(@NotNull DebugMode debugMode) {
        return debugMode == DebugMode.ATTACH ? attachConfigurationId : launchConfigurationId;
    }

    private @NotNull StoredProperty<String> getOwnDapParametersProperty(@NotNull DebugMode debugMode) {
        return debugMode == DebugMode.ATTACH ? attachConfiguration : launchConfiguration;
    }

    /**
     * Returns the DAP parameters (JSON) which the run sends, of the debug mode ({@link #getDebugMode()}): the run
     * configuration's own ones if it has some, and otherwise those of the debug configuration of its debug adapter
     * which it refers to ({@link #getDebugConfigurationId()}), as they are written, with {@code ${file}} and
     * {@code ${workspaceFolder}} not filled in: the run fills them.
     *
     * @return the DAP parameters, or an empty string if the debug configuration isn't found.
     * @implNote It gives those of the debug configuration when the run configuration has none of its own: setting what
     * it gives back with {@link #setDapParameters(String)} would make them its own copy, which a later change of the
     * debug configuration doesn't reach. It reads them through {@link #getLaunchConfiguration()} and
     * {@link #getAttachConfiguration()}, which the options of a plugin may override.
     */
    public String getDapParameters() {
        // Through the getters, which the options of a plugin may override
        return getDebugMode() == DebugMode.ATTACH ? getAttachConfiguration() : getLaunchConfiguration();
    }

    /**
     * Sets the run configuration's own DAP parameters (JSON) of its debug mode ({@link #getDebugMode()}), which
     * override those of the debug configuration which it refers to: set the debug mode first. A blank value refers to
     * them again.
     *
     * @param dapParameters the DAP parameters, or a blank value for none.
     */
    public void setDapParameters(@Nullable String dapParameters) {
        getOwnDapParametersProperty(getDebugMode()).setValue(this, ownValue(dapParameters));
    }

    /**
     * Returns the run configuration's own DAP parameters of its debug mode, as they are stored.
     *
     * @return the own DAP parameters, or an empty string if it has none.
     */
    @ApiStatus.Internal
    public @NotNull String getOwnDapParameters() {
        return getOwnDapParameters(getDebugMode());
    }

    /**
     * Returns the run configuration's own DAP parameters of the given debug mode, as they are stored: those of its
     * debug mode, or those of the other debug mode, which a run configuration of an earlier LSP4IJ stored too.
     *
     * @param debugMode the debug mode.
     * @return the own DAP parameters, or an empty string if it has none.
     */
    @ApiStatus.Internal
    public @NotNull String getOwnDapParameters(@NotNull DebugMode debugMode) {
        return Objects.requireNonNullElse(getOwnDapParametersProperty(debugMode).getValue(this), "");
    }

    /**
     * Keeps the debug configuration and the own DAP parameters of the debug mode only, as the run configuration stores
     * them once (#2559): those of the other debug mode, which a run configuration of an earlier LSP4IJ, or a preset of
     * a plugin, stored too, are dropped. The run never used them, and a run configuration whose debug mode changes in
     * its editor takes the first debug configuration of its new debug mode. The editor and the migration call it when
     * they change or convert the run configuration, not as it is loaded or as LSP4IJ makes it refer to a debug adapter.
     */
    @ApiStatus.Internal
    public void keepDebugConfigurationOfDebugModeOnly() {
        DebugMode other = getDebugMode() == DebugMode.ATTACH ? DebugMode.LAUNCH : DebugMode.ATTACH;
        getDebugConfigurationIdProperty(other).setValue(this, "");
        getOwnDapParametersProperty(other).setValue(this, null);
        if (referenceFormat.getValue(this) == REFERS_TO_DEBUG_ADAPTER) {
            referenceFormat.setValue(this, REFERS_AND_STORES_ONCE);
        }
    }

    /**
     * Returns the id of the launch configuration which the run configuration stores: the one which it refers to in the
     * Launch debug mode. In the Attach debug mode, the one which it stores too, as an earlier LSP4IJ, or a preset of a
     * plugin, stored it, which the run doesn't use.
     *
     * @return the stored id, or an empty string if it stores none: in the Launch debug mode, for the first launch
     * configuration.
     * @deprecated since 0.31.0, a run configuration stores the debug configuration of its debug mode only (#2559): use
     * {@link #getDebugMode()} and {@link #getDebugConfigurationId()}.
     */
    @Deprecated(since = "0.31.0")
    public String getLaunchConfigurationId() {
        return getStoredDebugConfigurationId(DebugMode.LAUNCH);
    }

    /**
     * Sets the id of the launch configuration which the run configuration refers to in the Launch debug mode, as a
     * preset of a plugin sets it, in whatever order it sets the debug mode. In the Attach debug mode the run doesn't
     * use it: it is stored as it is set, until the editor of the run configuration changes its debug mode or its debug
     * adapter, or a conversion converts it, which drop it.
     *
     * @param launchConfigurationId the id, or a blank one for the first launch configuration.
     * @deprecated since 0.31.0, a run configuration stores the debug configuration of its debug mode only (#2559): use
     * {@link #setDebugMode(DebugMode)} and then {@link #setDebugConfigurationId(String)}.
     */
    @Deprecated(since = "0.31.0")
    public void setLaunchConfigurationId(String launchConfigurationId) {
        // None for a blank one, as before 0.31.0, which the serializer reads and writes again as it was
        this.launchConfigurationId.setValue(this, ownValue(launchConfigurationId));
    }

    /**
     * Returns the DAP parameters (JSON) of a launch: the run configuration's own ones if it has some, and otherwise the
     * ones of the launch configuration of the debug adapter which it refers to ({@link #findDebugConfiguration}), as
     * they are written, with {@code ${file}} and {@code ${workspaceFolder}} not filled in: the run fills them. In the
     * Attach debug mode, those of the launch which it stores, which the run doesn't send: its own ones, else those of
     * the launch configuration of the stored id, the first one without one.
     *
     * @return the DAP parameters of a launch, or an empty string if the launch configuration isn't found.
     * @implNote Since 0.31.0, it gives those of the debug configuration when the run configuration has none of its
     * own: setting what it gives back with {@link #setLaunchConfiguration(String)} would make them its own copy, which
     * a later change of the debug configuration doesn't reach. LSP4IJ itself reads them with
     * {@link #resolveLaunchConfiguration()}, and a run reads them through {@link #getDapParameters()}, which calls this
     * method, which the options of a plugin may override.
     * @deprecated since 0.31.0, a run configuration has the DAP parameters of its debug mode only (#2559): use
     * {@link #getDapParameters()}.
     */
    @Deprecated(since = "0.31.0")
    public String getLaunchConfiguration() {
        return resolveLaunchConfiguration();
    }

    /**
     * Returns the DAP parameters of a launch, as {@link #getLaunchConfiguration()}, for LSP4IJ itself.
     *
     * @return the DAP parameters of a launch, or an empty string if the launch configuration isn't found.
     */
    @ApiStatus.Internal
    public @NotNull String resolveLaunchConfiguration() {
        String own = launchConfiguration.getValue(this);
        return StringUtils.isNotBlank(own) ? own : getDebugConfigurationContent(DebugMode.LAUNCH);
    }

    /**
     * Sets the run configuration's own DAP parameters (JSON) of a launch, which override the ones of the launch
     * configuration which it refers to, as a preset of a plugin sets them, in whatever order it sets the debug mode. A
     * blank value refers to them again. In the Attach debug mode the run doesn't use them: they are stored as they are
     * set, until the editor of the run configuration changes its debug mode or its debug adapter, or a conversion
     * converts it, which drop them.
     *
     * @param launchConfiguration the DAP parameters of a launch.
     * @deprecated since 0.31.0, a run configuration has the DAP parameters of its debug mode only (#2559): use
     * {@link #setDebugMode(DebugMode)} and then {@link #setDapParameters(String)}.
     */
    @Deprecated(since = "0.31.0")
    public void setLaunchConfiguration(String launchConfiguration) {
        this.launchConfiguration.setValue(this, ownValue(launchConfiguration));
    }

    /**
     * Returns the id of the attach configuration which the run configuration stores: the one which it refers to in the
     * Attach debug mode. In the Launch debug mode, the one which it stores too, as an earlier LSP4IJ, or a preset of a
     * plugin, stored it, which the run doesn't use.
     *
     * @return the stored id, or an empty string if it stores none: in the Attach debug mode, for the first attach
     * configuration.
     * @deprecated since 0.31.0, a run configuration stores the debug configuration of its debug mode only (#2559): use
     * {@link #getDebugMode()} and {@link #getDebugConfigurationId()}.
     */
    @Deprecated(since = "0.31.0")
    public String getAttachConfigurationId() {
        return getStoredDebugConfigurationId(DebugMode.ATTACH);
    }

    /**
     * Sets the id of the attach configuration which the run configuration refers to in the Attach debug mode, as a
     * preset of a plugin sets it, in whatever order it sets the debug mode. In the Launch debug mode the run doesn't
     * use it: it is stored as it is set, until the editor of the run configuration changes its debug mode or its debug
     * adapter, or a conversion converts it, which drop it.
     *
     * @param attachConfigurationId the id, or a blank one for the first attach configuration.
     * @deprecated since 0.31.0, a run configuration stores the debug configuration of its debug mode only (#2559): use
     * {@link #setDebugMode(DebugMode)} and then {@link #setDebugConfigurationId(String)}.
     */
    @Deprecated(since = "0.31.0")
    public void setAttachConfigurationId(String attachConfigurationId) {
        // None for a blank one, as before 0.31.0, which the serializer reads and writes again as it was
        this.attachConfigurationId.setValue(this, ownValue(attachConfigurationId));
    }

    /**
     * Returns the DAP parameters (JSON) of an attach: the run configuration's own ones if it has some, and otherwise
     * the ones of the attach configuration of the debug adapter which it refers to ({@link #findDebugConfiguration}),
     * as they are written, with {@code ${file}} and {@code ${workspaceFolder}} not filled in: the run fills them. In
     * the Launch debug mode, those of the attach which it stores, which the run doesn't send: its own ones, else those
     * of the attach configuration of the stored id, the first one without one.
     *
     * @return the DAP parameters of an attach, or an empty string if the attach configuration isn't found.
     * @implNote Since 0.31.0, it gives those of the debug configuration when the run configuration has none of its
     * own: setting what it gives back with {@link #setAttachConfiguration(String)} would make them its own copy, which
     * a later change of the debug configuration doesn't reach. LSP4IJ itself reads them with
     * {@link #resolveAttachConfiguration()}, and a run reads them through {@link #getDapParameters()}, which calls this
     * method, which the options of a plugin may override.
     * @deprecated since 0.31.0, a run configuration has the DAP parameters of its debug mode only (#2559): use
     * {@link #getDapParameters()}.
     */
    @Deprecated(since = "0.31.0")
    public String getAttachConfiguration() {
        return resolveAttachConfiguration();
    }

    /**
     * Returns the DAP parameters of an attach, as {@link #getAttachConfiguration()}, for LSP4IJ itself.
     *
     * @return the DAP parameters of an attach, or an empty string if the attach configuration isn't found.
     */
    @ApiStatus.Internal
    public @NotNull String resolveAttachConfiguration() {
        String own = attachConfiguration.getValue(this);
        return StringUtils.isNotBlank(own) ? own : getDebugConfigurationContent(DebugMode.ATTACH);
    }

    /**
     * Sets the run configuration's own DAP parameters (JSON) of an attach, which override the ones of the attach
     * configuration which it refers to, as a preset of a plugin sets them, in whatever order it sets the debug mode. A
     * blank value refers to them again. In the Launch debug mode the run doesn't use them: they are stored as they are
     * set, until the editor of the run configuration changes its debug mode or its debug adapter, or a conversion
     * converts it, which drop them.
     *
     * @param attachConfiguration the DAP parameters of an attach.
     * @deprecated since 0.31.0, a run configuration has the DAP parameters of its debug mode only (#2559): use
     * {@link #setDebugMode(DebugMode)} and then {@link #setDapParameters(String)}.
     */
    @Deprecated(since = "0.31.0")
    public void setAttachConfiguration(String attachConfiguration) {
        this.attachConfiguration.setValue(this, ownValue(attachConfiguration));
    }

    /**
     * Returns the debug configuration of the given debug mode which the run configuration refers to, among those of its
     * debug adapter, and the default ones without a debug adapter: the one of its id
     * ({@link #getDebugConfigurationId()} for the debug mode of the run configuration, which the options of a plugin
     * may override, as its check and its editor read it, and {@link #getDebugConfigurationId(DebugMode)} for the
     * other one), and without an id the first one of that mode. The default one of a mode stands in for the debug
     * adapter when it has none of that mode, and its id is found too, as a run configuration created from a file then
     * refers to it (#2482).
     *
     * @param debugMode the debug mode.
     * @return the debug configuration, or null if none of its id is found.
     */
    @ApiStatus.Internal
    public @Nullable LaunchConfiguration findDebugConfiguration(@NotNull DebugMode debugMode) {
        String id = debugMode == getDebugMode() ? getDebugConfigurationId() : getDebugConfigurationId(debugMode);
        return findDebugConfiguration(getDebugAdapterServer(), debugMode, id);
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
        // Of the debug mode too: a launch and an attach of a debug adapter may have the same id
        return Stream.concat(configurations.stream(), DEFAULT_LAUNCH_CONFIGURATIONS.stream())
                .filter(configuration -> id.equals(configuration.getId()) && configuration.getType() == debugMode)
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

    // Mappings settings

    /**
     * Returns the mappings of the files which the debug adapter debugs: the run configuration's own ones, if it has
     * some, and otherwise the ones of its debug adapter.
     *
     * @return the run configuration's own mappings as they are stored, which a change changes as before 0.31.0, also
     * when there are none and its debug adapter has none either, or else copies of those of its debug adapter, in a
     * list which can't be changed.
     * @deprecated since 0.31.0, the mappings belong to the debug adapter which the run configuration refers to
     * ({@link #getServerId()}): a run configuration has its own ones only to override them.
     */
    @Deprecated(since = "0.31.0")
    public List<ServerMappingSettings> getServerMappings() {
        List<ServerMappingSettings> own = serverMappings.getValue(this);
        if (own != null && (!own.isEmpty() || resolveServerMappings().isEmpty())) {
            return own;
        }
        // Copies, so that a caller which changes them doesn't change the mappings of the debug adapter, and that
        // setServerMappings(getServerMappings()) doesn't share them with it
        return resolveServerMappings().stream().map(ServerMappingSettings::copy).toList();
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
        // Never a list of the debug adapter itself: as it reads stored mappings, the deserializer of the options clears
        // the list which the getter gives, when it can be changed, before it sets the stored ones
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
     * Returns the name which the debug adapter had when the run configuration was made to refer to it: when it was
     * chosen in the editor, when the run configuration was created from a file, or when the migration of #2556 made it
     * refer to it. It names the debug adapter when it isn't found, and isn't an own value, which would override the
     * name of the debug adapter.
     *
     * @return the last known name of the debug adapter, or null if none is known.
     */
    @ApiStatus.Internal
    public @Nullable String getLastKnownServerName() {
        return lastKnownServerName.getValue(this);
    }

    /**
     * Sets the name of the debug adapter which the run configuration is made to refer to
     * ({@link #getLastKnownServerName()}).
     *
     * @param lastKnownServerName the name of the debug adapter, or a blank value for none.
     */
    @ApiStatus.Internal
    public void setLastKnownServerName(@Nullable String lastKnownServerName) {
        this.lastKnownServerName.setValue(this, ownValue(lastKnownServerName));
    }

    /**
     * Returns the id of the template which the debug adapter was created from, when the run configuration was made to
     * refer to it, like its last known name: it finds the debug adapter in another IDE, where its id differs, as the
     * run configuration of a shared file does (#2587). It isn't an own value.
     *
     * @return the id of the template, or null if the debug adapter wasn't created from a template, or isn't known.
     */
    @ApiStatus.Internal
    public @Nullable String getServerTemplateId() {
        return serverTemplateId.getValue(this);
    }

    /**
     * Sets the id of the template which the debug adapter was created from ({@link #getServerTemplateId()}).
     *
     * @param serverTemplateId the id of the template, or a blank value for none.
     */
    @ApiStatus.Internal
    public void setServerTemplateId(@Nullable String serverTemplateId) {
        this.serverTemplateId.setValue(this, ownValue(serverTemplateId));
    }

    /**
     * Stores what finds the given debug adapter, which the run configuration is made to refer to, besides its id: its
     * name, which names it if it isn't found, and the id of its template, which finds it in another IDE (#2587).
     * Neither is an own value.
     *
     * @param debugAdapter the debug adapter which the run configuration refers to.
     */
    @ApiStatus.Internal
    public void rememberDebugAdapter(@NotNull DebugAdapterServerDefinition debugAdapter) {
        var reference = referenceOf(debugAdapter);
        setLastKnownServerName(reference.name());
        setServerTemplateId(reference.templateId());
    }

    /**
     * Returns how the editor and the checks of the run configuration name the debug adapter of the given id, which
     * isn't found: by its last known name and its id, or by its id alone if no name is known. The name is the last
     * known one ({@link #getLastKnownServerName()}), else the own name of a run configuration of an older LSP4IJ,
     * which copied it.
     *
     * @param serverId the id of the debug adapter.
     * @return the name of the debug adapter which isn't found.
     */
    @ApiStatus.Internal
    public @NotNull String getMissingDebugAdapterLabel(@NotNull String serverId) {
        String name = StringUtils.isNotBlank(getLastKnownServerName()) ? getLastKnownServerName() : getOwnServerName();
        return StringUtils.isNotBlank(name)
                ? DAPBundle.message("dap.settings.editor.server.nameAndId", name.trim(), serverId)
                : serverId;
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
        // Through getCommand(), which a plugin may override, as before 0.31.0
        return getRunCommand();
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
     * has one, and otherwise the one of its user-defined debug adapter.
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
     * the current one of its user-defined debug adapter, as an installer may have updated it.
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
     * Returns the command which a run starts the debug adapter with, and which the check of the run configuration
     * checks: the one of {@link #getCommand()}, which the options of a plugin may override to give it, as before
     * 0.31.0, and which otherwise gives the one of {@link #resolveCommand()}. What copies or removes the own command
     * reads the stored one instead ({@link #getOwnCommand()}).
     *
     * @return the command which starts the debug adapter, or an empty string if there is none.
     */
    @ApiStatus.Internal
    public @NotNull String getRunCommand() {
        // Through the deprecated getter, which a subclass of the options may override
        return Objects.requireNonNullElse(getCommand(), "");
    }

    /**
     * Returns how a run talks to the debug adapter which it starts with the command of its user-defined debug adapter:
     * the transport of the debug adapter (#2563). A run which starts another command, as the run configuration's own
     * one, which a plugin sets, or one which the options of a plugin give through {@link #getCommand()}, and a run of a
     * copy of the debug adapter that an older LSP4IJ stored ({@link #isCopyOfDebugAdapter()}), until it is migrated,
     * talk as they did before the transport existed: over a
     * socket to a free port for {@code ${port}} in the command, else to the port which the ready pattern finds, and
     * otherwise over the standard input and output.
     *
     * @return the transport of the debug adapter, or null if the run doesn't start the command of a user-defined debug
     * adapter.
     */
    @ApiStatus.Internal
    public @Nullable UserDefinedTransport resolveTransport() {
        if (StringUtils.isNotBlank(command.getValue(this)) || isCopyOfDebugAdapter()
                || !(getDebugAdapterServer() instanceof UserDefinedDebugAdapterServerDefinition server)) {
            return null;
        }
        // Through the getter, which the options of a plugin may override to give a command of their own
        String runCommand = getRunCommand();
        // The command and the transport of one read, which an installer sets together: the run of a command which an
        // installer replaced since takes no transport of the new one
        var launch = server.getCommandLineAndTransport();
        return runCommand.equals(Objects.requireNonNullElse(launch.commandLine(), "")) ? launch.transport() : null;
    }

    /**
     * Retrieves the current strategy used to wait for the debug server: the run configuration's own one, if it has
     * one, and otherwise the one of its user-defined debug adapter.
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
     * Set the current strategy used to wait for the debug server. {@link DebugServerWaitStrategy#TRACE}, a connect
     * timeout or a debug server ready pattern makes how the run configuration itself waits, which overrides how its
     * debug adapter is waited for: {@link DebugServerWaitStrategy#TIMEOUT} with neither is none.
     */
    public void setDebugServerWaitStrategy(@NotNull DebugServerWaitStrategy debugServerWaitStrategy) {
        this.debugServerWaitStrategy.setValue(this, debugServerWaitStrategy.name());
    }

    /**
     * Returns the timeout to use when the DAP client must connect to the DAP server, and 0 otherwise: the run
     * configuration's own one, if it has one, and otherwise the one of its user-defined debug adapter.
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
     * it has one, and otherwise the one of its user-defined debug adapter.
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
     * ({@link UserDefinedDebugAdapterServerDefinition#getDebugServerWaitStrategy()}), but no wait for a copy which an
     * older LSP4IJ stored ({@link #isCopyOfDebugAdapter()}).
     *
     * @return how the client waits for the debug adapter to be ready.
     */
    @ApiStatus.Internal
    public @NotNull DebugServerWait resolveDebugServerWait() {
        DebugServerWait own = getOwnDebugServerWait();
        if (own != null) {
            // The three values as they are stored, and not only those in effect: the serializer writes them through
            // the deprecated getters, which give these, so that a value which the strategy doesn't use, as the timeout
            // of a TRACE which an older LSP4IJ stored, is written again as it was read rather than lost
            return own;
        }
        if (isCopyOfDebugAdapter()) {
            // No wait, which an older LSP4IJ copied from the debug adapter, as one which isn't migrated, being shared,
            // still runs with, rather than the current wait of the debug adapter, for a command which may not print
            // what it waits for
            return DebugServerWait.NONE;
        }
        if (getDebugAdapterServer() instanceof UserDefinedDebugAdapterServerDefinition server) {
            return DebugServerWait.ofDebugAdapter(server.getConnectTimeout(), server.getDebugServerReadyPattern());
        }
        return DebugServerWait.NONE;
    }

    private boolean hasOwnDebugServerWait() {
        // As the serializer sees it: a stored value which isn't the default. Compared with the default by hand, as
        // StoredProperty.isEqualToDefault() is an internal API of IntelliJ, which the Marketplace reports (#2619)
        return !DebugServerWaitStrategy.TIMEOUT.name().equals(debugServerWaitStrategy.getValue(this))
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
     * the one of the attach of its user-defined debug adapter, but none for a copy which an older LSP4IJ stored
     * ({@link #isCopyOfDebugAdapter()}), which connects to the loopback addresses, as it did.
     *
     * @return the attach address, or an empty string if there is none.
     * @implNote Since 0.31.0, it gives the one of the debug adapter when the run configuration has none of its own:
     * setting what it gives back with {@link #setAttachAddress(String)} would make it its own one, which a later change
     * of the debug adapter doesn't reach. LSP4IJ itself reads it with {@link #resolveAttachAddress()}.
     */
    @Override
    public @Nullable String getAttachAddress() {
        return resolveAttachAddress();
    }

    /**
     * Returns the address which an attach connects to, as {@link #getAttachAddress()}, for LSP4IJ itself.
     *
     * @return the attach address, or an empty string if there is none.
     */
    @ApiStatus.Internal
    public @NotNull String resolveAttachAddress() {
        String own = attachAddress.getValue(this);
        if (StringUtils.isNotBlank(own)) {
            return own;
        }
        if (isCopyOfDebugAdapter()) {
            // None, with which an older LSP4IJ connected to the loopback addresses, as one which isn't migrated, being
            // shared, still connects, rather than to the current address of the debug adapter: its port is the same
            return "";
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
     * @implNote Since 0.31.0, it gives the one of the debug adapter when the run configuration has none of its own:
     * setting what it gives back with {@link #setAttachPort(String)} would make it its own one, which a later change of
     * the debug adapter doesn't reach. LSP4IJ itself reads it with {@link #resolveAttachPort()}.
     */
    @Override
    public @Nullable String getAttachPort() {
        return resolveAttachPort();
    }

    /**
     * Returns the port which an attach connects to, as {@link #getAttachPort()}, for LSP4IJ itself.
     *
     * @return the attach port, or an empty string if there is none.
     */
    @ApiStatus.Internal
    public @NotNull String resolveAttachPort() {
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
     * Returns true if an attach starts the debug adapter. The run uses the run configuration's value: its debug adapter
     * only gives it a first value, when a run configuration is created for it, or chooses it in its editor, until the
     * debug adapter has a transport (#2563).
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
     * the one of its user-defined debug adapter. A run doesn't run it as it starts, the installer of its debug adapter
     * does: only the Installer tab of a debug session whose debug adapter isn't user-defined shows it.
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
     * Sets the run configuration's own installer (JSON). A run doesn't run it as it starts, the installer of its debug
     * adapter does: only the Installer tab of a debug session whose debug adapter isn't user-defined shows it.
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
        return getNetworkAddressExtractor(resolveDebugServerWait().readyPattern());
    }

    /**
     * Returns the extractor of the address which the debug adapter prints when it is ready, for the given debug server
     * ready pattern, which the caller read with the strategy of the same wait, as a change of the settings of the debug
     * adapter may come between two reads.
     *
     * @param pattern the debug server ready pattern.
     * @return the extractor, or null if the pattern is blank.
     */
    @ApiStatus.Internal
    public @Nullable NetworkAddressExtractor getNetworkAddressExtractor(@Nullable String pattern) {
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

    // Exception breakpoints

    /**
     * Returns the exception breakpoint filters which the debug sessions of the run configuration chose, with their
     * conditions, as they are stored, for the serializer. Without a
     * debug adapter, its debug sessions keep them in the run configuration, with which they are shared, copied, renamed
     * and deleted (#2603), and so do they with a debug adapter of its project, whose folder doesn't keep them (#2588),
     * and with one of the IDE or of a plugin once the user changed them in a debug session (#2774): until then, the
     * run configuration has none, and uses those which the settings of the IDE keep under the id of its debug adapter.
     *
     * @return the exception breakpoint filters, or null if the run configuration has none.
     */
    @ApiStatus.Internal
    public @Nullable FilterItemSettings getExceptionFilters() {
        return exceptionFilters.getValue(this);
    }

    /**
     * Sets the exception breakpoint filters of the run configuration, for the serializer: see
     * {@link #getExceptionFilters()}.
     *
     * @param exceptionFilters the exception breakpoint filters, or null for none.
     */
    @ApiStatus.Internal
    public void setExceptionFilters(@Nullable FilterItemSettings exceptionFilters) {
        this.exceptionFilters.setValue(this, exceptionFilters);
    }

    /**
     * Returns the id of the debug adapter of the IDE or of a plugin which the exception breakpoint filters of the run
     * configuration were chosen with, for the serializer.
     *
     * @return the id, or null for filters chosen without a debug adapter, or with one of the project.
     */
    @ApiStatus.Internal
    public @Nullable String getExceptionFiltersServerId() {
        return exceptionFiltersServerId.getValue(this);
    }

    /**
     * Sets the id of the debug adapter which the exception breakpoint filters were chosen with, for the serializer: see
     * {@link #getExceptionFiltersServerId()}.
     *
     * @param exceptionFiltersServerId the id, or null.
     */
    @ApiStatus.Internal
    public void setExceptionFiltersServerId(@Nullable String exceptionFiltersServerId) {
        this.exceptionFiltersServerId.setValue(this, exceptionFiltersServerId);
    }

    /**
     * Returns the exception breakpoint filters which the user chose in a debug session of the run configuration with
     * the debug adapter of the IDE or of a plugin which it refers to now, or null if there are none: not those which
     * were chosen with another debug adapter, or without one (#2774).
     *
     * @return the exception breakpoint filters, or null.
     */
    @ApiStatus.Internal
    public @Nullable FilterItemSettings getExceptionFiltersOfDebugAdapter() {
        String chosenWith = getExceptionFiltersServerId();
        return chosenWith != null && chosenWith.equals(getServerId()) ? getExceptionFilters() : null;
    }

    /**
     * Keeps the exception breakpoint filters which the user chose with the debug adapter of the IDE or of a plugin
     * which the run configuration refers to: see {@link #getExceptionFiltersOfDebugAdapter()}.
     *
     * @param filters the exception breakpoint filters.
     */
    @ApiStatus.Internal
    public void setExceptionFiltersOfDebugAdapter(@NotNull FilterItemSettings filters) {
        setExceptionFilters(filters);
        // As it is stored, which another IDE, where the debug adapter has another id, compares too
        setExceptionFiltersServerId(getServerId());
    }

    /**
     * Drops the exception breakpoint filters which were chosen with a debug adapter of the IDE or of a plugin which the
     * run configuration no longer refers to, before a debug session without a debug adapter, or with one of the
     * project, uses its own.
     */
    @ApiStatus.Internal
    public void dropExceptionFiltersOfAnotherDebugAdapter() {
        String chosenWith = getExceptionFiltersServerId();
        if (chosenWith != null && !chosenWith.equals(getServerId())) {
            setExceptionFilters(null);
            setExceptionFiltersServerId(null);
        }
    }

    /**
     * Returns the exception breakpoint filters of the run configuration (see {@link #getExceptionFilters()}), which
     * it gets, without any, when a debug session asks for them first. The Exception Breakpoints tab of the session
     * changes them in place, and the run configuration writes them when the project is saved.
     *
     * @return the exception breakpoint filters of the run configuration.
     */
    @ApiStatus.Internal
    public @NotNull FilterItemSettings getOrCreateExceptionFilters() {
        var filters = exceptionFilters.getValue(this);
        if (filters == null) {
            filters = new FilterItemSettings();
            exceptionFilters.setValue(this, filters);
        }
        return filters;
    }

    /**
     * Gives the run configuration, when it has none, a copy of the exception breakpoint filters which the settings of
     * the IDE keep under the given id: its name, under which an LSP4IJ before 0.31.0 kept those of its debug sessions
     * without a debug adapter, or the id of its debug adapter of the project, under which a debug adapter of the IDE
     * of that id kept them (#2588). The settings keep them: a run configuration of the same name in another project,
     * or another run configuration which uses that debug adapter, may use them too.
     *
     * @param descriptorId the id under which the settings keep the filters.
     */
    @ApiStatus.Internal
    public void takeExceptionFiltersOf(@NotNull String descriptorId) {
        if (exceptionFilters.getValue(this) != null) {
            return;
        }
        var filters = UserDefinedDebugAdapterStore.ide().getFilterSettings(descriptorId);
        if (filters != null) {
            exceptionFilters.setValue(this, filters.copy());
        }
    }

    /**
     * Makes the exception breakpoint filters of the run configuration a copy of their own: the platform copies the
     * options of a run configuration, as for a copy of it, with a reference to the same filters, which a debug session
     * changes in place.
     */
    void unshareExceptionFilters() {
        var filters = exceptionFilters.getValue(this);
        if (filters != null) {
            exceptionFilters.setValue(this, filters.copy());
        }
    }

    // Own values

    /**
     * Returns the run configuration's own command, as it is stored.
     *
     * @return the own command, or an empty string if it has none.
     */
    @ApiStatus.Internal
    public @NotNull String getOwnCommand() {
        return Objects.requireNonNullElse(command.getValue(this), "");
    }

    /**
     * Returns how the run configuration itself waits for the debug adapter, as it is stored.
     *
     * @return the own wait, or null if it has none.
     */
    @ApiStatus.Internal
    public @Nullable DebugServerWait getOwnDebugServerWait() {
        return hasOwnDebugServerWait()
                ? new DebugServerWait(DebugServerWaitStrategy.get(debugServerWaitStrategy.getValue(this)),
                connectTimeout.getValue(this),
                Objects.requireNonNullElse(debugServerReadyPattern.getValue(this), ""))
                : null;
    }

    /**
     * Returns the run configuration's own mappings, as they are stored.
     *
     * @return the own mappings, or an empty list if it has none.
     */
    @ApiStatus.Internal
    public @NotNull List<ServerMappingSettings> getOwnServerMappings() {
        return Objects.requireNonNullElse(serverMappings.getValue(this), List.of());
    }

    /**
     * Returns the run configuration's own name of the debug adapter, as it is stored.
     *
     * @return the own name, or an empty string if it has none.
     */
    @ApiStatus.Internal
    public @NotNull String getOwnServerName() {
        return Objects.requireNonNullElse(serverName.getValue(this), "");
    }

    /**
     * Returns the run configuration's own URL of the debug adapter, as it is stored.
     *
     * @return the own URL, or an empty string if it has none.
     */
    @ApiStatus.Internal
    public @NotNull String getOwnServerUrl() {
        return Objects.requireNonNullElse(serverUrl.getValue(this), "");
    }

    /**
     * Returns the run configuration's own installer (JSON), as it is stored.
     *
     * @return the own installer, or an empty string if it has none.
     */
    @ApiStatus.Internal
    public @NotNull String getOwnInstallerConfiguration() {
        return Objects.requireNonNullElse(installerConfiguration.getValue(this), "");
    }

    /**
     * Returns the settings of the debug adapter which the run configuration overrides with its own values, but its
     * environment variables, which {@link DAPRunConfiguration#getOwnDebugAdapterFields()} adds: use that one.
     *
     * @return the settings of the debug adapter which the run configuration overrides, but its environment variables.
     */
    @NotNull EnumSet<DebugAdapterField> getOwnDebugAdapterFields() {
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
     * which {@link DAPRunConfiguration#clearOwnDebugAdapterFields()} removes too: use that one. The run configuration
     * then uses those of its debug adapter, once it is marked as one which refers to it.
     */
    void clearOwnDebugAdapterFields() {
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
     * adapter and to its debug configurations, the own values, which stay own values, without the values that they
     * refer to, and a copy of the exception breakpoint filters.
     *
     * @param target the options to copy into.
     */
    @ApiStatus.Internal
    public void copyRawTo(@NotNull DAPRunConfigurationOptions target) {
        // Each value as it is stored, a default one included: a text set to its default "" would be stored as none,
        // which isn't the default, and which the copy would then write
        // Configuration
        target.file.setValue(file);
        target.workingDirectory.setValue(workingDirectory);
        target.debugMode.setValue(debugMode);
        target.launchConfigurationId.setValue(launchConfigurationId);
        target.launchConfiguration.setValue(launchConfiguration);
        target.attachConfigurationId.setValue(attachConfigurationId);
        target.attachConfiguration.setValue(attachConfiguration);
        target.attachAddress.setValue(attachAddress);
        target.attachPort.setValue(attachPort);
        target.attachStartServer.setValue(attachStartServer);
        target.setServerTrace(getServerTrace());

        // Mappings, as copies, which the two run configurations don't share
        List<ServerMappingSettings> mappings = serverMappings.getValue(this);
        target.serverMappings.setValue(target, mappings != null
                ? new ArrayList<>(mappings.stream().map(ServerMappingSettings::copy).toList())
                : new ArrayList<>());

        // Server
        target.serverId.setValue(serverId);
        target.serverName.setValue(serverName);
        target.lastKnownServerName.setValue(lastKnownServerName);
        target.serverTemplateId.setValue(serverTemplateId);
        target.serverUrl.setValue(serverUrl);
        target.command.setValue(command);
        target.debugServerWaitStrategy.setValue(debugServerWaitStrategy);
        target.connectTimeout.setValue(connectTimeout);
        target.debugServerReadyPattern.setValue(debugServerReadyPattern);

        // Installer
        target.installerConfiguration.setValue(installerConfiguration);

        // The exception breakpoint filters, as a copy, which the two run configurations don't share
        FilterItemSettings filters = exceptionFilters.getValue(this);
        target.exceptionFilters.setValue(target, filters != null ? filters.copy() : null);
        target.exceptionFiltersServerId.setValue(exceptionFiltersServerId);

        target.referenceFormat.setValue(referenceFormat);
    }

    /**
     * Returns true if an LSP4IJ before 0.31.0 stored the run configuration, with a copy of its debug adapter: its wait
     * is the one it runs with, also when it has none, and not the one of its debug adapter, and its own mappings add to
     * those of its debug adapter rather than override them, until the migration ({@link DAPRunConfigurationMigration})
     * or its editor converts it. Without environment variables of its own, it gets those of its debug adapter, which
     * Debug from a file didn't copy. Options which the platform reads from a file without the option
     * {@code referenceFormat}, as one which a plugin writes, are such a copy too.
     *
     * @return true if the run configuration has a copy of its debug adapter.
     */
    @ApiStatus.Internal
    public boolean isCopyOfDebugAdapter() {
        return referenceFormat.getValue(this) == COPIES_DEBUG_ADAPTER;
    }

    /**
     * Returns true if the run configuration may store the debug configurations of both debug modes, as an LSP4IJ before
     * 0.31.0 and a nightly build of 0.31.0 stored them, rather than the one of its debug mode only, as LSP4IJ stores it
     * from now on (#2559).
     *
     * @return true if the run configuration may store the debug configurations of both debug modes.
     */
    @ApiStatus.Internal
    public boolean mayStoreBothDebugConfigurations() {
        return referenceFormat.getValue(this) < REFERS_AND_STORES_ONCE;
    }

    /**
     * Returns the format of the stored run configuration, for the serializer, which reads and writes the options
     * through their getters and setters: use {@link #isCopyOfDebugAdapter()}.
     *
     * @return 0 for a copy of the debug adapter, 1 for a run configuration which refers to it, as a nightly build of
     * 0.31.0 stored it, and 2 for one which refers to it and stores the debug configuration of its debug mode only.
     */
    @ApiStatus.Internal
    public int getReferenceFormat() {
        return referenceFormat.getValue(this);
    }

    /**
     * Sets the format of the stored run configuration, for the serializer: use {@link #setRefersToDebugAdapter()}.
     *
     * @param referenceFormat 0 for a copy of the debug adapter, 1 for a run configuration which refers to it, as a
     *                        nightly build of 0.31.0 stored it, and 2 for one which refers to it and stores the debug
     *                        configuration of its debug mode only.
     */
    @ApiStatus.Internal
    public void setReferenceFormat(int referenceFormat) {
        this.referenceFormat.setValue(this, referenceFormat);
    }

    /**
     * Marks the run configuration as one whose own values override those of its debug adapter: a new one, one which
     * LSP4IJ made refer to a debug adapter, as one created from a file, or one which the migration or its editor
     * converted, which the migration then doesn't convert again, so that an own value which equals the debug adapter's
     * on purpose stays. It keeps the debug configurations of both debug modes which it stores: a preset of a plugin may
     * set those of the other debug mode before it sets its debug mode, and the editor and the migration drop them when
     * they change or convert it ({@link #keepDebugConfigurationOfDebugModeOnly()}).
     */
    @ApiStatus.Internal
    public void setRefersToDebugAdapter() {
        referenceFormat.setValue(this, REFERS_AND_STORES_ONCE);
    }

    /**
     * Marks the run configuration as one which a nightly build of 0.31.0 stored: it refers to its debug adapter, and
     * may store the debug configurations of both debug modes.
     */
    @TestOnly
    public void setStoredByANightlyBuild() {
        referenceFormat.setValue(this, REFERS_TO_DEBUG_ADAPTER);
    }

    /**
     * Marks the run configuration as one which an LSP4IJ before 0.31.0 stored, with a copy of its debug adapter.
     */
    @TestOnly
    public void setCopyOfDebugAdapter() {
        referenceFormat.setValue(this, COPIES_DEBUG_ADAPTER);
    }

    /**
     * Returns the debug adapter which the run configuration refers to, and null otherwise: the one of its id, and in
     * another IDE, where a user-defined debug adapter has another id, as the one of a shared run configuration has, or
     * in this IDE once it was removed, the one which the user chose in this IDE, else the only one created from its
     * template, else the only one of its name ({@link #resolveDebugAdapter()}).
     *
     * @return the debug adapter which the run configuration refers to, or null if it refers to none, if the one of its
     * id isn't found, as one which was removed from the settings, or whose plugin isn't installed, and none stands in
     * for it, or if several do.
     */
    public @Nullable DebugAdapterServerDefinition getDebugAdapterServer() {
        return resolveDebugAdapter().server();
    }

    /**
     * Resolves the debug adapter which the run configuration refers to, as {@link ServerReference} says: by its id, and
     * in another IDE, where a user-defined debug adapter has another id, by the choice of the user in this IDE, by the
     * template which the debug adapter was created from, or by its name. The run configuration keeps the id which it
     * stores: a shared file which stored the id of this IDE would change with each commit of another IDE.
     *
     * @return what the reference of the run configuration to its debug adapter resolves to, without a server and
     * candidates if it refers to none.
     */
    @ApiStatus.Internal
    public @NotNull ServerReference.Resolution<DebugAdapterServerDefinition> resolveDebugAdapter() {
        if (!hasDebugAdapterId()) {
            // No id, or the id of NONE, which the settings editor of an older LSP4IJ stored for none
            return new ServerReference.Resolution<>(null, List.of());
        }
        var pending = pendingDebugAdapter;
        if (pending != null && pending.getId().equals(getServerId())
                && DebugAdapterManager.getInstance().getDebugAdapterServerById(pending.getId()) == null) {
            // The debug adapter which the editor created, which the settings don't have until the run configuration
            // is applied (#2624): its new id would otherwise resolve to another one of its template or its name
            return new ServerReference.Resolution<>(pending, List.of());
        }
        return resolveDebugAdapter(getServerReference(), project);
    }

    /**
     * Resolves the given reference to a debug adapter, as {@link #resolveDebugAdapter()} does, among the debug adapters
     * of the given project too, which replace those of the IDE of their ids (#2588).
     *
     * @param reference the reference to a debug adapter.
     * @param project   the project, whose workspace keeps the debug adapter which the user chose in this IDE, and which
     *                  may share debug adapters, or null if it isn't known: no choice is then read, and only the debug
     *                  adapters of the IDE and of the plugins are found.
     * @return what the reference resolves to.
     */
    @ApiStatus.Internal
    public static @NotNull ServerReference.Resolution<DebugAdapterServerDefinition> resolveDebugAdapter(
            @NotNull ServerReference reference,
            @Nullable Project project) {
        var manager = DebugAdapterManager.getInstance();
        // One state of the debug adapters of the project, so that the id and the other ways find the same ones
        var projectAdapters = ProjectDebugAdapters.getSnapshot(project);
        return reference.resolve(new ServerReference.Servers<>() {
            @Override
            public @Nullable DebugAdapterServerDefinition findById(@NotNull String id) {
                return manager.getDebugAdapterServerById(projectAdapters, id);
            }

            @Override
            public @Nullable String getChosenId(@NotNull String storedId) {
                return project != null && !project.isDisposed()
                        ? ServerReferenceChoices.getInstance(project).getChosenId(Kind.DEBUG_ADAPTER, storedId)
                        : null;
            }

            @Override
            public @NotNull Collection<DebugAdapterServerDefinition> getUserDefined() {
                return manager.getDebugAdapterServers(projectAdapters).stream()
                        .filter(UserDefinedDebugAdapterServerDefinition.class::isInstance)
                        .toList();
            }

            @Override
            public @NotNull ServerReference getReference(@NotNull DebugAdapterServerDefinition server) {
                return referenceOf(server);
            }
        });
    }

    /**
     * Returns the reference of the run configuration to its debug adapter: its id, the id of the template of the debug
     * adapter, and its last known name, else the own name of a run configuration of an older LSP4IJ, which copied it.
     *
     * @return the reference to the debug adapter.
     */
    @ApiStatus.Internal
    public @NotNull ServerReference getServerReference() {
        String name = StringUtils.isNotBlank(getLastKnownServerName()) ? getLastKnownServerName() : getOwnServerName();
        return new ServerReference(Objects.requireNonNullElse(getServerId(), ""), getServerTemplateId(),
                StringUtils.isNotBlank(name) ? name : null);
    }

    /**
     * Returns the reference which a run configuration which refers to the given debug adapter stores.
     *
     * @param debugAdapter the debug adapter.
     * @return the reference to the debug adapter.
     */
    @ApiStatus.Internal
    public static @NotNull ServerReference referenceOf(@NotNull DebugAdapterServerDefinition debugAdapter) {
        return new ServerReference(debugAdapter.getId(),
                debugAdapter instanceof UserDefinedDebugAdapterServerDefinition userDefined
                        ? userDefined.getTemplateId()
                        : null,
                debugAdapter.getDisplayName());
    }

    /**
     * Gives the options the project of their run configuration, whose workspace keeps the debug adapter which the user
     * chose in this IDE for one which several match.
     *
     * @param project the project of the run configuration.
     */
    void attachProject(@NotNull Project project) {
        if (this.project != project) {
            this.project = project;
        }
    }

    /**
     * Sets the debug adapter which the editor of the run configuration created, which it adds to the settings only
     * once the run configuration is applied (#2624): until then, a copy of the run configuration which refers to it,
     * as the one which the dialog checks while it is edited, finds it by its id. It isn't stored, and the copies of
     * these options don't have it.
     *
     * @param pendingDebugAdapter the debug adapter which isn't in the settings yet, or null for none.
     */
    @ApiStatus.Internal
    public void setPendingDebugAdapter(@Nullable UserDefinedDebugAdapterServerDefinition pendingDebugAdapter) {
        this.pendingDebugAdapter = pendingDebugAdapter;
    }

    /**
     * Returns the debug adapter which the editor of the run configuration created, which isn't in the settings yet
     * ({@link #setPendingDebugAdapter}): a copy which Copy Configuration makes of the run configuration while the
     * dialog shows it has it, which the editor of the copy adds to the settings once the copy is applied (#2624).
     *
     * @return the debug adapter which isn't in the settings yet, or null for none.
     */
    @ApiStatus.Internal
    @Transient
    public @Nullable UserDefinedDebugAdapterServerDefinition getPendingDebugAdapter() {
        return pendingDebugAdapter;
    }

    @Override
    public boolean isDebuggableFile(@NotNull VirtualFile file, @NotNull Project project) {
        List<ServerMappingSettings> own = serverMappings.getValue(this);
        if (own == null || own.isEmpty()) {
            // Without mappings of its own, the files which its debug adapter debugs, as the debug adapter decides
            // it: the factory of a plugin may reject a file which its mappings match
            var server = getDebugAdapterServer();
            return server != null && server.getFactory().isDebuggableFile(file, project);
        }
        // Match mappings?
        for (var mapping : own) {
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
                    if (StringUtils.isBlank(pattern)) {
                        // As a run configuration whose stored mappings have an empty or malformed pattern, which
                        // createMatcher refuses, as it threw while IntelliJ registered the breakpoints (#2654)
                        continue;
                    }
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
