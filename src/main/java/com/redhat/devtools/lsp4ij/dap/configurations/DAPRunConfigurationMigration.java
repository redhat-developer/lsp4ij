/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.configurations;

import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.intellij.execution.RunManager;
import com.intellij.execution.RunManagerListener;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.ide.nls.NlsMessages;
import com.intellij.lang.Language;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.components.PathMacroManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.ControlFlowException;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.startup.ProjectActivity;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.util.text.UniqueNameGenerator;
import com.redhat.devtools.lsp4ij.LSPNotificationConstants;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions.DebugAdapterField;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions.DebugServerWait;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateManager;
import com.redhat.devtools.lsp4ij.dap.settings.DebugAdapterServerListConfigurable;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import com.redhat.devtools.lsp4ij.settings.ServerReference;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import kotlin.Unit;
import kotlin.coroutines.Continuation;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.annotations.VisibleForTesting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory.DEFAULT_LAUNCH_CONFIGURATIONS;

/**
 * Migrates, once, the DAP run configurations which an LSP4IJ before 0.31.0 stored with a copy of their debug adapter,
 * so that they refer to a debug adapter of the settings instead (#2556).
 * <p>
 * A run configuration of LSP4IJ itself ({@link DAPConfigurationType}, of the class {@link DAPRunConfiguration}
 * exactly, not of a plugin), which isn't stored in a shared file, and which has its own values of the settings of its
 * debug adapter:
 * <ul>
 *     <li>with a debug adapter of a plugin, keeps them: a plugin sets them on purpose, as its presets do;</li>
 *     <li>with a user-defined debug adapter whose command, environment variables, wait and mappings equal, in effect,
 *     the run configuration's own ones, drops them. A name, a URL or an installer of its own alone, which don't change
 *     how a run debugs (a name only labels its messages), changes nothing else;</li>
 *     <li>with a user-defined debug adapter from which these differ, refers to a debug adapter of the settings which
 *     has them: an equal one, or else a copy of its debug adapter with them, which the migration creates. A command of
 *     its own which differs from the one of a debug adapter whose installer checks or installs it with
 *     {@code ${server.command}} stays its own, and the debug adapter has the command of its debug adapter: the
 *     installer checked that one before each run, which started the run configuration's own one;</li>
 *     <li>without a debug adapter, but with a command of its own, refers to a debug adapter of the settings made from
 *     its values: an equal one, or else one which the migration creates, which Debug from a file doesn't choose for
 *     other files, as none did before, since its command may be one for this run configuration only, as a plugin sets
 *     it (#2731). The id of a debug adapter of a plugin which isn't installed is kept, and so are the values: they are
 *     the plugin's own.</li>
 * </ul>
 * It keeps the debug configuration and the own DAP parameters of its debug mode only, which the run used, as a run
 * configuration stores them once (#2559): an equal debug adapter must give the same DAP parameters of its debug mode
 * only, and a debug adapter made from a run configuration without one gets those of its debug mode. It then drops its
 * own values, but the own installer of one without a debug adapter, which it keeps, unused, and its own DAP parameters,
 * address and port of an attach which equal those of the debug adapter which it refers to, as they are written, the
 * DAP parameters with the same variables. A copy without an address of an attach, which connected to the loopback
 * addresses, gets {@code localhost} when its debug adapter has another address, so that it keeps connecting there. A
 * copy runs without a wait when it has none of its own, as an older LSP4IJ copied the wait of its debug adapter, but
 * with the environment variables of its debug adapter when it has none, which Debug from a file didn't copy, and with
 * its mappings and those of its debug adapter together: it is compared with what it runs with, also a copy of a
 * user-defined debug adapter without own values. Each run configuration is converted once: a new one, one which a
 * migration converted, and a template which it leaves as it is, which new run configurations are made from, are
 * marked ({@link DAPRunConfigurationOptions#isCopyOfDebugAdapter()}), so that an own value which equals the one of its
 * debug adapter on purpose stays. Another one which it leaves as it is stays a copy, which runs as before, with the
 * debug configurations of both debug modes which it stored. An equal debug adapter is used only if it gives the run
 * configuration the DAP parameters, and the address and port of an attach, which it runs with now, and if it has the
 * installer which the run checks now. A run configuration which a nightly build of 0.31.0 stored refers to its debug
 * adapter already, with the debug configurations of both debug modes: it only keeps the one of its debug mode.
 * <p>
 * The migration runs on the EDT once the project is open, over the run configurations of the project and the template
 * of LSP4IJ, and then for each run configuration which is added, as one which is imported. A shared run configuration
 * is left as it is: the id of a user-defined debug adapter is the user's own, which the others who use the file don't
 * have. Its editor offers to convert it ({@link #convert}). A temporary run configuration is left as it is too, whether
 * the workspace stored it or it is added later (#2731): a plugin may create one through the API for a single run, with a
 * command for that run, and a debug adapter made from it would stay in the settings once the run configuration is gone,
 * and debug the files of its mappings with that command. It keeps running with its own values, as a copy, and its
 * editor offers to convert it. Once the user saves it, the migration converts it the next time the project opens, if an
 * LSP4IJ before 0.31.0 stored it: saving it doesn't add it. The debug adapters which a migration creates, the existing
 * ones which run configurations now use instead of theirs, and the run configurations which it could not convert, are
 * listed in one notification. A run configuration which can't be converted keeps its own values, and the others are
 * converted all the same.
 */
@ApiStatus.Internal
@Service(Service.Level.PROJECT)
public final class DAPRunConfigurationMigration {

    private static final Logger LOGGER = LoggerFactory.getLogger(DAPRunConfigurationMigration.class);

    // The ids of the debug configurations of a debug adapter which is created from the DAP parameters of a run
    // configuration which refers to none of its own
    private static final Map<DebugMode, String> CREATED_CONFIGURATION_IDS =
            Map.of(DebugMode.LAUNCH, "launch", DebugMode.ATTACH, "attach");

    private static final Pattern WHITESPACES = Pattern.compile("\\s+");

    // A variable, as ${file}, which the run fills in the DAP parameters as they are written, before it parses them, and
    // the start and the end of a mark of it, with a number for each variable as it is written: a variable whose dollar
    // sign is written with a JSON escape doesn't get one, as the run sends it as it is, and two which JSON reads alike,
    // as ${file} and one whose name is written with a JSON escape, get two, as the run fills only the first one
    private static final Pattern VARIABLE = Pattern.compile("\\$\\{[^}]*}");
    private static final String VARIABLE_MARK_START = "\uE000";
    private static final String VARIABLE_MARK_END = "\uE001";

    // The start of ${server.command} and ${server.command.program} in an installer
    private static final String SERVER_COMMAND_PROPERTY_START = "${" + InstallerContext.SERVER_COMMAND_PROPERTY;

    // The address of an attach with which a copy which had none connects to the loopback addresses, as it did
    private static final String LOOPBACK_ADDRESS = "localhost";

    // The debug adapters which the conversions which users asked for in the editors of run configurations created,
    // which the settings get only once one of those run configurations is applied (#2624), once for each conversion
    // which uses one: the conversion of another run configuration with the same values uses it too, rather than
    // creating an equal one, and a debug adapter which a conversion creates doesn't take the name of one of them
    private static final List<UserDefinedDebugAdapterServerDefinition> PENDING_DEBUG_ADAPTERS =
            new CopyOnWriteArrayList<>();

    /**
     * The debug adapter which a run configuration refers to once it is converted.
     *
     * @param debugAdapter       the debug adapter of the settings, or which the conversion created for them: the
     *                           migration adds it at once, and the editor of a run configuration once it is applied
     *                           ({@link #addCreatedDebugAdapter()}).
     * @param created            whether the conversion created it, or, for a conversion which the user asked for,
     *                           uses one which the conversion of another run configuration created, which the
     *                           settings don't have yet: applying the run configuration adds it.
     * @param ownValues          the own values which the run configuration had, as the log says them, without those
     *                           which may hold secrets.
     * @param exceptionFiltersId  the id under which the debug sessions of the run configuration stored their exception
     *                            breakpoint filters, which the debug adapter gets ({@link #copyExceptionFilters()}).
     * @param ownExceptionFilters the exception breakpoint filters which a run configuration without a debug adapter
     *                            keeps itself (#2603), which the debug adapter gets rather than those stored under its
     *                            name, or null.
     */
    record Conversion(@NotNull UserDefinedDebugAdapterServerDefinition debugAdapter, boolean created,
                      @NotNull String ownValues, @NotNull String exceptionFiltersId,
                      @Nullable UserDefinedDebugAdapterServerSettings.FilterItemSettings ownExceptionFilters) {

        /**
         * Adds the debug adapter which the conversion created to the settings, unless they have it already, once the
         * run configuration uses it: as its editor applies it, so that a conversion in the editor which isn't applied
         * leaves the settings as they are (#2624), and only once when it is applied again.
         */
        void addCreatedDebugAdapter() {
            var manager = DebugAdapterManager.getInstance();
            if (created && manager.getDebugAdapterServerById(debugAdapter.getId()) == null) {
                manager.addDebugAdapterServer(debugAdapter);
            }
        }

        /**
         * Keeps the debug adapter which the conversion created where the conversions which users ask for in the
         * editors of other run configurations find it while the settings don't have it (#2624): as an equal debug
         * adapter, which they then use too, and as a name which is taken. The editor of the run configuration holds it
         * while it shows the conversion, until the run configuration is applied, or the conversion dropped.
         */
        void hold() {
            if (created) {
                PENDING_DEBUG_ADAPTERS.add(debugAdapter);
            }
        }

        /**
         * Releases the debug adapter which {@link #hold()} kept, once for each time that it was held.
         */
        void release() {
            if (created) {
                PENDING_DEBUG_ADAPTERS.remove(debugAdapter);
            }
        }

        /**
         * Returns the conversion of a copy of a run configuration whose conversion in its editor isn't applied yet, as
         * Copy Configuration makes it, which refers to the debug adapter which that conversion created: the editor of
         * the copy adds it to the settings once the copy is applied, unless they have it by then (#2624).
         *
         * @param debugAdapter the debug adapter which the conversion of the copied run configuration created.
         * @return the conversion of the copy.
         */
        static @NotNull Conversion ofCopy(@NotNull UserDefinedDebugAdapterServerDefinition debugAdapter) {
            // The conversion of the copied run configuration gives the debug adapter its exception breakpoint filters,
            // and the log tells it: the copy has no own values left
            return new Conversion(debugAdapter, true, "none", debugAdapter.getId(), null);
        }

        /**
         * Gives the debug adapter the exception breakpoint filters of the debug sessions of the run configuration,
         * unless it has some, once the run configuration uses it: as the migration converts it, or as its editor
         * applies it, so that a conversion in the editor which isn't applied doesn't change the debug adapter, which
         * other run configurations may use.
         */
        void copyExceptionFilters() {
            DAPRunConfigurationMigration.copyExceptionFilters(exceptionFiltersId, ownExceptionFilters, debugAdapter);
        }
    }

    /**
     * What a migration did, with the names of the run configurations: the debug adapters which it created for them,
     * the existing debug adapters which they now use instead of the one which they referred to, or of none, and those
     * which it could not convert.
     *
     * @param created the debug adapters which the migration created, with the run configurations which use them.
     * @param reused  the existing debug adapters which run configurations now use, with those run configurations.
     * @param failed  the run configurations which the migration could not convert.
     */
    record Result(@NotNull Map<UserDefinedDebugAdapterServerDefinition, List<String>> created,
                  @NotNull Map<UserDefinedDebugAdapterServerDefinition, List<String>> reused,
                  @NotNull List<String> failed) {

        boolean isEmpty() {
            return created.isEmpty() && reused.isEmpty() && failed.isEmpty();
        }
    }

    /**
     * The settings of a debug adapter which a run configuration overrides with its own values, as a debug adapter
     * stores them: they make it a debug adapter of its own when they differ from those of its debug adapter.
     *
     * @param command                           the command, as it is written.
     * @param environmentVariables              the environment variables.
     * @param includeSystemEnvironmentVariables whether the process gets the environment of the IDE too.
     * @param connectTimeout                    the connect timeout, or 0.
     * @param debugServerReadyPattern           the debug server ready pattern, or an empty string.
     * @param mappings                          the mappings, all kinds together.
     */
    record DebugAdapterValues(@NotNull String command,
                                      @NotNull Map<String, String> environmentVariables,
                                      boolean includeSystemEnvironmentVariables,
                                      int connectTimeout,
                                      @NotNull String debugServerReadyPattern,
                                      @NotNull List<ServerMappingSettings> mappings) {

        static @NotNull DebugAdapterValues of(@NotNull UserDefinedDebugAdapterServerDefinition debugAdapter) {
            return new DebugAdapterValues(Objects.requireNonNullElse(debugAdapter.getCommandLine(), ""),
                    debugAdapter.getUserEnvironmentVariables(),
                    debugAdapter.isIncludeSystemEnvironmentVariables(),
                    debugAdapter.getConnectTimeout(),
                    Objects.requireNonNullElse(debugAdapter.getDebugServerReadyPattern(), ""),
                    Stream.concat(debugAdapter.getLanguageMappings().stream(),
                            debugAdapter.getFileTypeMappings().stream()).toList());
        }

        /**
         * Returns the values which the given run configuration runs with: its own ones, and otherwise those of the
         * given debug adapter, or none without one.
         */
        static @NotNull DebugAdapterValues of(@NotNull DAPRunConfiguration configuration,
                                              @Nullable UserDefinedDebugAdapterServerDefinition debugAdapter) {
            var options = configuration.getOptions();
            var own = configuration.getOwnDebugAdapterFields();
            var debugAdapterValues = debugAdapter != null ? of(debugAdapter) : null;
            // A copy which an older LSP4IJ stored runs without a wait when it has none, as that LSP4IJ copied the wait
            // of the debug adapter, with the command and the environment variables of its debug adapter only if it has
            // none, as Debug from a file didn't copy the environment variables, and with its mappings and those of its
            // debug adapter
            boolean copy = options.isCopyOfDebugAdapter();
            String command = own.contains(DebugAdapterField.COMMAND) ? options.getOwnCommand()
                    : debugAdapterValues != null ? debugAdapterValues.command() : "";
            EnvironmentVariablesData environment = own.contains(DebugAdapterField.ENVIRONMENT_VARIABLES)
                    ? configuration.getOwnEnvData()
                    : debugAdapterValues != null
                    ? EnvironmentVariablesData.create(debugAdapterValues.environmentVariables(),
                    debugAdapterValues.includeSystemEnvironmentVariables())
                    : EnvironmentVariablesData.DEFAULT;
            DebugServerWait ownWait = options.getOwnDebugServerWait();
            if (ownWait == null && copy) {
                ownWait = DebugServerWait.NONE;
            }
            int connectTimeout;
            String readyPattern;
            if (ownWait != null) {
                // As a debug adapter stores what the run uses: a pattern only to wait for a trace, and a timeout else
                var inEffect = ownWait.inEffect();
                connectTimeout = inEffect.connectTimeout();
                readyPattern = inEffect.readyPattern();
            } else {
                connectTimeout = debugAdapterValues != null ? debugAdapterValues.connectTimeout() : 0;
                readyPattern = debugAdapterValues != null ? debugAdapterValues.debugServerReadyPattern() : "";
            }
            List<ServerMappingSettings> mappings = own.contains(DebugAdapterField.SERVER_MAPPINGS)
                    ? copy && debugAdapterValues != null
                    // A copy ran with its own mappings and those of its debug adapter together: those of the debug
                    // adapter, and its own which they don't have
                    ? Stream.concat(debugAdapterValues.mappings().stream(), options.getOwnServerMappings().stream()
                            .filter(mapping -> !debugAdapterValues.mappings().contains(mapping))
                            .distinct())
                    .toList()
                    : options.getOwnServerMappings()
                    : debugAdapterValues != null ? debugAdapterValues.mappings() : List.of();
            return new DebugAdapterValues(command, environment.getEnvs(), environment.isPassParentEnvs(),
                    connectTimeout, readyPattern, mappings);
        }

        /**
         * Returns these values with the given command.
         */
        @NotNull DebugAdapterValues withCommand(@NotNull String command) {
            return new DebugAdapterValues(command, environmentVariables, includeSystemEnvironmentVariables,
                    connectTimeout, debugServerReadyPattern, mappings);
        }

        /**
         * Returns what the run uses of these values, which two debug adapters must have in common to be equal.
         */
        @NotNull InEffect inEffect(@NotNull Project project) {
            // As UserDefinedDebugAdapterServerDefinition#getDebugServerWaitStrategy() derives it
            var wait = DebugServerWait.ofDebugAdapter(connectTimeout, debugServerReadyPattern);
            return new InEffect(PathMacroManager.getInstance(project).collapsePath(command.trim(), true),
                    new HashMap<>(environmentVariables),
                    includeSystemEnvironmentVariables,
                    wait,
                    mappings.stream()
                            .filter(DAPRunConfigurationMigration::isInEffect)
                            .collect(Collectors.groupingBy(Function.identity(), Collectors.counting())));
        }

        /**
         * Gives these values to the given debug adapter, as the settings store them.
         */
        void applyTo(@NotNull UserDefinedDebugAdapterServerDefinition debugAdapter) {
            debugAdapter.setCommandLine(CommandUtils.collapsePathMacros(command.trim()));
            debugAdapter.setUserEnvironmentVariables(new LinkedHashMap<>(environmentVariables));
            debugAdapter.setIncludeSystemEnvironmentVariables(includeSystemEnvironmentVariables);
            debugAdapter.setConnectTimeout(connectTimeout);
            debugAdapter.setDebugServerReadyPattern(debugServerReadyPattern);
            // As the settings page splits them: by language, and by file type or file name patterns
            var copies = mappings.stream().map(ServerMappingSettings::copy).toList();
            debugAdapter.setLanguageMappings(copies.stream()
                    .filter(mapping -> !StringUtils.isEmpty(mapping.getLanguage()))
                    .collect(Collectors.toCollection(ArrayList::new)));
            debugAdapter.setFileTypeMappings(copies.stream()
                    .filter(mapping -> StringUtils.isEmpty(mapping.getLanguage())
                            && (!StringUtils.isEmpty(mapping.getFileType()) || mapping.getFileNamePatterns() != null))
                    .collect(Collectors.toCollection(ArrayList::new)));
        }
    }

    /**
     * What the run uses of the settings of a debug adapter which a run configuration can override, which two debug
     * adapters must have in common to be equal.
     *
     * @param command                           the command, with the paths of the path macros written as the macros,
     *                                          whether the storage of the run configuration expanded them or not.
     * @param environmentVariables              the environment variables.
     * @param includeSystemEnvironmentVariables whether the process gets the environment of the IDE too.
     * @param debugServerWait                   the strategy of the wait, with the only value of it which the run uses.
     * @param mappings                          the mappings in effect, in any order.
     */
    record InEffect(@NotNull String command,
                            @NotNull Map<String, String> environmentVariables,
                            boolean includeSystemEnvironmentVariables,
                            @NotNull DebugServerWait debugServerWait,
                            @NotNull Map<ServerMappingSettings, Long> mappings) {
    }

    private final @NotNull Project project;
    // The run configurations which were added since the last migration, to migrate
    private final @NotNull Queue<RunnerAndConfigurationSettings> added = new ConcurrentLinkedQueue<>();
    private final @NotNull AtomicBoolean scheduled = new AtomicBoolean();
    // Set once the project is open: the run configurations which were added before are migrated all together
    private volatile boolean started;
    private volatile boolean migrateAll;

    public DAPRunConfigurationMigration(@NotNull Project project) {
        this.project = project;
    }

    public static @NotNull DAPRunConfigurationMigration getInstance(@NotNull Project project) {
        return project.getService(DAPRunConfigurationMigration.class);
    }

    /**
     * Migrates the run configurations of the project, and the template, once the project is open.
     */
    @ApiStatus.Internal
    public static final class MigrationActivity implements ProjectActivity, DumbAware {

        @Override
        public @Nullable Object execute(@NotNull Project project, @NotNull Continuation<? super Unit> continuation) {
            getInstance(project).migrateAllLater();
            return null;
        }
    }

    /**
     * Migrates a run configuration which is added once the project is open, as one which is imported.
     */
    @ApiStatus.Internal
    public static final class AddedRunConfigurationListener implements RunManagerListener {

        private final @NotNull Project project;

        public AddedRunConfigurationListener(@NotNull Project project) {
            this.project = project;
        }

        @Override
        public void runConfigurationAdded(@NotNull RunnerAndConfigurationSettings settings) {
            // As the migration decides it once it runs, which asks again: a temporary one, as a plugin adds for one run,
            // isn't even queued
            if (isMigrated(settings)) {
                getInstance(project).migrateLater(settings);
            }
        }
    }

    /**
     * Migrates the run configurations of the project, and the template of LSP4IJ, on the EDT, once no modal dialog,
     * as the one of the run configurations, edits them.
     */
    void migrateAllLater() {
        migrateAll = true;
        started = true;
        scheduleMigration();
    }

    /**
     * Migrates the given run configuration, which was added, on the EDT. One which is added while the project opens is
     * migrated with all the others.
     */
    void migrateLater(@NotNull RunnerAndConfigurationSettings settings) {
        if (started) {
            added.add(settings);
            scheduleMigration();
        }
    }

    private void scheduleMigration() {
        if (scheduled.compareAndSet(false, true)) {
            ApplicationManager.getApplication().invokeLater(this::migrateScheduled, ModalityState.nonModal(),
                    project.getDisposed());
        }
    }

    private void migrateScheduled() {
        scheduled.set(false);
        Set<RunnerAndConfigurationSettings> toMigrate = new LinkedHashSet<>();
        var runManager = RunManager.getInstance(project);
        if (migrateAll) {
            migrateAll = false;
            toMigrate.addAll(runManager.getAllSettings());
            toMigrate.add(runManager.getConfigurationTemplate(
                    DAPConfigurationType.getInstance().getConfigurationFactories()[0]));
        }
        Set<RunnerAndConfigurationSettings> registered = null;
        RunnerAndConfigurationSettings settings;
        while ((settings = added.poll()) != null) {
            if (registered == null) {
                registered = new HashSet<>(runManager.getAllSettings());
            }
            // Only one which is still there: one which was removed since it was added, as an import may do, would
            // otherwise get a debug adapter in the settings, and be listed as converted
            if (registered.contains(settings)) {
                toMigrate.add(settings);
            }
        }
        migrate(toMigrate);
    }

    /**
     * Forgets that the project is open, and the run configurations which are added and not migrated yet, so that a test
     * which started the migration doesn't leave it running for the tests which share its project.
     */
    @TestOnly
    void reset() {
        started = false;
        migrateAll = false;
        added.clear();
    }

    /**
     * Migrates the given run configurations, and lists what it did in one notification: the debug adapters which it
     * created, the existing ones which run configurations now use instead of theirs, and the run configurations which
     * it could not convert, which keep their own values while the others are converted.
     *
     * @param settings the run configurations, of any type.
     * @return what the migration did.
     */
    @VisibleForTesting
    @NotNull Result migrate(@NotNull Collection<RunnerAndConfigurationSettings> settings) {
        var result = new Result(new LinkedHashMap<>(), new LinkedHashMap<>(), new ArrayList<>());
        for (var configurationSettings : settings) {
            if (!isMigrated(configurationSettings)) {
                continue;
            }
            var configuration = (DAPRunConfiguration) configurationSettings.getConfiguration();
            var options = configuration.getOptions();
            if (!options.isCopyOfDebugAdapter()) {
                // A new one, or one which a migration converted: its own values override its debug adapter on purpose,
                // also those which equal the debug adapter's. One which a nightly build of 0.31.0 stored keeps the
                // debug configuration of its debug mode, which the run uses, as it is stored once (#2559)
                if (options.mayStoreBothDebugConfigurations()) {
                    options.keepDebugConfigurationOfDebugModeOnly();
                }
                continue;
            }
            String name = getName(configurationSettings);
            String serverId = configuration.getServerId();
            Conversion conversion;
            try {
                conversion = convert(configuration, name, false);
            } catch (RuntimeException e) {
                if (e instanceof ControlFlowException) {
                    throw e;
                }
                LOGGER.error("The DAP run configuration '{}', of the debug adapter '{}', could not be converted to use a debug adapter of the settings: it keeps its own values (#2556)",
                        name, serverId, e);
                result.failed().add(name);
                continue;
            }
            if (conversion == null) {
                if (configurationSettings.isTemplate()) {
                    // A template doesn't run: it gives new run configurations its options, which would otherwise make
                    // them copies too
                    configuration.getOptions().setRefersToDebugAdapter();
                }
                // Else left as it is, and as an older LSP4IJ ran it, as one of a debug adapter of a plugin, whose
                // mappings its own ones add to
                continue;
            }
            conversion.copyExceptionFilters();
            logConversion(name, conversion);
            var debugAdapter = conversion.debugAdapter();
            if (conversion.created()) {
                result.created().put(debugAdapter, new ArrayList<>(List.of(name)));
            } else if (result.created().containsKey(debugAdapter)) {
                // A debug adapter which this migration created for another run configuration is listed with it
                result.created().get(debugAdapter).add(name);
            } else if (!debugAdapter.getId().equals(serverId)) {
                // An existing debug adapter, rather than the one which it referred to, or none
                result.reused().computeIfAbsent(debugAdapter, ignored -> new ArrayList<>()).add(name);
            }
        }
        if (!result.created().isEmpty()) {
            // The debug adapters are stored with the application, and the run configurations which now refer to them
            // with the project: saved at once, they are there when the run configurations are read again. Off the EDT,
            // where the save would show a modal progress
            var application = ApplicationManager.getApplication();
            application.executeOnPooledThread(application::saveSettings);
        }
        if (!result.isEmpty()) {
            notify(result);
        }
        return result;
    }

    /**
     * Logs that the given run configuration now uses a debug adapter of the settings, with the own values which it
     * had, which it no longer has: the migration logs it as it converts it, and the editor of a run configuration once
     * it is applied.
     *
     * @param name       the name of the run configuration.
     * @param conversion the conversion of the run configuration.
     */
    static void logConversion(@NotNull String name, @NotNull Conversion conversion) {
        var debugAdapter = conversion.debugAdapter();
        LOGGER.info("The DAP run configuration '{}' now uses the debug adapter '{}' ({}) of the settings{}, instead of its copy of a debug adapter (#2556). Its own values were: {}",
                name, debugAdapter.getDisplayName(), debugAdapter.getId(),
                conversion.created() ? ", created from its copy" : "", conversion.ownValues());
    }

    /**
     * Returns true if the migration converts the given run configuration: one of LSP4IJ itself, of its type and of
     * the class {@link DAPRunConfiguration} exactly, which is neither shared nor temporary. The run configurations of
     * plugins, and their subclasses, have values of their own on purpose, and so may a temporary one, which a plugin
     * creates for one run, also one which the workspace stored (#2731).
     */
    private static boolean isMigrated(@NotNull RunnerAndConfigurationSettings settings) {
        return isOfLsp4ij(settings.getConfiguration()) && !settings.isShared() && !settings.isTemporary();
    }

    /**
     * Returns true if the given run configuration is one of LSP4IJ itself, which a migration may convert: of its type,
     * and of the class {@link DAPRunConfiguration} exactly.
     *
     * @param configuration the run configuration.
     * @return true if the run configuration is one of LSP4IJ itself.
     */
    static boolean isOfLsp4ij(@NotNull RunConfiguration configuration) {
        return configuration.getClass() == DAPRunConfiguration.class
                && configuration.getType() instanceof DAPConfigurationType;
    }

    private static @NotNull String getName(@NotNull RunnerAndConfigurationSettings settings) {
        return settings.isTemplate() ? DAPBundle.message("dap.migration.template") : settings.getName();
    }

    /**
     * Returns true if {@link #convert} converts a run configuration with the given debug adapter and own values: a
     * user-defined debug adapter whose settings it overrides, or none, with a command of its own.
     *
     * @param debugAdapter the debug adapter which the run configuration refers to, or null if there is none.
     * @param ownFields    the settings of the debug adapter which the run configuration overrides.
     * @return true if the run configuration can be converted.
     */
    static boolean canConvert(@Nullable DebugAdapterServerDefinition debugAdapter,
                              @NotNull Set<DebugAdapterField> ownFields) {
        return debugAdapter instanceof UserDefinedDebugAdapterServerDefinition
                ? !ownFields.isEmpty()
                : debugAdapter == null && ownFields.contains(DebugAdapterField.COMMAND);
    }

    /**
     * Converts the given run configuration: it refers to a debug adapter of the settings, with the values which it
     * runs with, instead of having its own values. The debug adapter is the one which it refers to if its own values
     * equal its settings, else an equal one, and otherwise one which this method creates: a copy of its debug adapter
     * with its own values, or without a debug adapter, one made from them, which the migration adds to the settings
     * at once.
     *
     * @param configuration the run configuration.
     * @param name          the name of the run configuration, which a debug adapter created for it takes.
     * @param requested     true if the user asked for it in the editor of the run configuration: a debug adapter
     *                      which isn't found, as one of a plugin which isn't installed, is then replaced too, the
     *                      debug adapter which it is converted from is the one which the editor shows
     *                      ({@link #findConvertedDebugAdapter}), and a debug adapter which it creates isn't added to
     *                      the settings, which the editor does once the run configuration is applied
     *                      ({@link Conversion#addCreatedDebugAdapter()}), nor marked as created by the migration
     *                      ({@link UserDefinedDebugAdapterServerDefinition#isCreatedByMigration()}). An equal one which
     *                      such a conversion of another run configuration created is used too
     *                      ({@link Conversion#hold()}).
     * @return the debug adapter which the run configuration refers to, or null if it is left as it is: it has no own
     * values, or it refers to a debug adapter of a plugin, or without a debug adapter, it has no command of its own.
     */
    static @Nullable Conversion convert(@NotNull DAPRunConfiguration configuration,
                                        @NotNull String name,
                                        boolean requested) {
        var own = configuration.getOwnDebugAdapterFields();
        var options = configuration.getOptions();
        var debugAdapter = findConvertedDebugAdapter(options, requested);
        // A copy of a user-defined debug adapter without own values runs without its wait, as one with own values
        // does: it is compared too
        boolean copyOfUserDefined = options.isCopyOfDebugAdapter()
                && debugAdapter instanceof UserDefinedDebugAdapterServerDefinition;
        if (!canConvert(debugAdapter, own) && !copyOfUserDefined) {
            // No own values, or the debug adapter of a plugin, whose own values a plugin sets on purpose, or no debug
            // adapter and no command to make one from
            return null;
        }
        if (debugAdapter == null && !requested && options.hasDebugAdapterId()
                && !ServerReference.isUserDefinedId(options.getServerId())) {
            // The debug adapter of a plugin which isn't installed: with the plugin, it comes back with these values
            return null;
        }
        var userDefined = (UserDefinedDebugAdapterServerDefinition) debugAdapter;
        // As they are before they are removed, for the log
        String ownValues = describeOwnValues(configuration);
        String ownInstaller = options.getOwnInstallerConfiguration();
        var values = DebugAdapterValues.of(configuration, userDefined);
        // A command of its own which the installer of its debug adapter doesn't get: the installer checks and installs
        // with the command of the debug adapter, as ${server.command}, before each run, which then starts the run
        // configuration's own one. It stays its own, rather than going to a debug adapter with that installer, which
        // would check it instead
        String keptCommand = null;
        if (!requested && userDefined != null && own.contains(DebugAdapterField.COMMAND)
                && usesServerCommand(userDefined.getInstallerConfiguration())) {
            var debugAdapterValues = DebugAdapterValues.of(userDefined);
            if (!values.inEffect(configuration.getProject()).command()
                    .equals(debugAdapterValues.inEffect(configuration.getProject()).command())) {
                keptCommand = options.getOwnCommand();
                values = values.withCommand(debugAdapterValues.command());
                ownValues += " (it keeps its own command, as the installer of its debug adapter checks the command of"
                        + " the debug adapter)";
            }
        }
        var inEffect = values.inEffect(configuration.getProject());
        UserDefinedDebugAdapterServerDefinition target;
        boolean created = false;
        if (userDefined != null
                && inEffect.equals(DebugAdapterValues.of(userDefined).inEffect(configuration.getProject()))) {
            // Only a name, a URL or an installer of its own, which don't change how a run debugs, or a copy which
            // equals its debug adapter
            target = userDefined;
        } else {
            target = findEqual(configuration, inEffect, userDefined, requested);
            if (target == null) {
                target = userDefined != null
                        ? createCopy(userDefined, values, name)
                        : createFrom(configuration, values, name);
                // One which the migration creates, without the user, has the command of a run configuration of this
                // project: Debug from a file chooses it only for a file which no other debug adapter matches (#2610),
                // and one made from a run configuration without a debug adapter not at all, as its command may be one
                // for its own run, as a plugin sets it (#2731). One which the user asks for in the editor is theirs, as
                // one which New… creates
                target.setCreatedByMigration(!requested);
                target.setCreatedFromRunConfigurationWithoutDebugAdapter(!requested && userDefined == null);
                created = true;
                if (!requested) {
                    // Before the run configuration refers to it, and so that the next run configuration which the
                    // migration converts finds it as an equal one
                    DebugAdapterManager.getInstance().addDebugAdapterServer(target);
                }
            } else if (DebugAdapterManager.getInstance().getDebugAdapterServerById(target.getId()) == null) {
                // One which the conversion of another run configuration in its editor created: whichever of the two is
                // applied first adds it to the settings
                created = true;
            }
        }
        // A copy without an address connected to the loopback addresses, as an older LSP4IJ ran it
        boolean loopback = options.isCopyOfDebugAdapter() && StringUtils.isBlank(options.getOwnAttachAddress());
        referTo(configuration, target);
        if (keptCommand != null) {
            configuration.setCommand(keptCommand);
        }
        if (loopback && !isLoopback(getAttachAddress(target))) {
            // Which it keeps connecting to, rather than to the address of its debug adapter
            configuration.setAttachAddress(LOOPBACK_ADDRESS);
        }
        if (userDefined == null) {
            // Its own installer, which no run ran and which the debug adapter doesn't get, stays as it was stored, which
            // the deprecated getInstallerConfiguration() still gives
            options.setOwnInstallerConfiguration(ownInstaller);
        }
        // The debug configuration of its debug mode only, which the run used, as it stores it once (#2559): the one of
        // the other debug mode, which the run never sent, isn't compared, nor becomes a debug configuration of a debug
        // adapter made from it
        options.keepDebugConfigurationOfDebugModeOnly();
        // Last: a conversion which failed before is tried again the next time
        options.setRefersToDebugAdapter();
        // The exception breakpoint filters of its debug sessions, which the debug adapter gets once the run
        // configuration uses it: those stored under the id of the debug adapter which it used, or without one its own
        // (#2603), else those stored under its name, the id of their descriptor before it kept them
        return new Conversion(target, created, ownValues,
                userDefined != null ? userDefined.getId() : configuration.getName(),
                userDefined == null ? options.getExceptionFilters() : null);
    }

    /**
     * Returns the debug adapter which a run configuration is converted from. The migration takes the one of the id
     * which the run configuration stores, as the run found it until #2587, and none when it was removed: not one which
     * stands in for it now, created since from the same template or with the same name, which the run configuration
     * never ran with. As its documentation says of a removed debug adapter, the run configuration then gets one made
     * from its own values, without an installer, rather than a copy of the one which stands in, with its installer,
     * which would check it before each debug session, and with the exception breakpoint filters of its sessions. The
     * editor converts on request from the debug adapter which it shows, as the run finds it: the user sees which one.
     * The values which the conversion compares and copies are those which the run configuration stores, and those of
     * this debug adapter, never those which the getters of the options resolve.
     *
     * @param options   the options of the run configuration.
     * @param requested true if the user asked for the conversion in the editor of the run configuration.
     * @return the debug adapter, or null if the run configuration refers to none, or if it isn't found.
     */
    private static @Nullable DebugAdapterServerDefinition findConvertedDebugAdapter(
            @NotNull DAPRunConfigurationOptions options,
            boolean requested) {
        if (requested) {
            return options.getDebugAdapterServer();
        }
        return options.hasDebugAdapterId()
                ? DebugAdapterManager.getInstance().getDebugAdapterServerById(options.getServerId())
                : null;
    }

    /**
     * Gives the debug adapter which a run configuration now refers to the exception breakpoint filters of its debug
     * sessions, as its sessions now have the id of that debug adapter: those which the settings keep under the id of
     * the debug adapter which it used before, or, without one, those of the run configuration (#2603), else those which
     * the settings keep under its name, the id of their descriptor without a debug adapter, which a run configuration
     * takes only when it is read. Copied, not moved: the other run configurations of the debug adapter which it used,
     * or a run configuration of the same name in another project, have them too, and the run configuration keeps its
     * own, which its sessions use if it has no debug adapter again. A debug adapter which has filters already, as an
     * equal one which other runs used, keeps them.
     */
    private static void copyExceptionFilters(@NotNull String descriptorId,
                                             @Nullable UserDefinedDebugAdapterServerSettings.FilterItemSettings own,
                                             @NotNull UserDefinedDebugAdapterServerDefinition debugAdapter) {
        if (descriptorId.equals(debugAdapter.getId())) {
            return;
        }
        var settings = UserDefinedDebugAdapterServerSettings.getInstance();
        var filters = own != null ? own : settings.getFilterSettings(descriptorId);
        if (filters == null) {
            return;
        }
        if (settings.getFilterSettings(debugAdapter.getId()) != null) {
            LOGGER.info("The debug adapter '{}' ({}) keeps its exception breakpoint filters, instead of those of the run configuration which were stored under '{}' (#2556)",
                    debugAdapter.getDisplayName(), debugAdapter.getId(), descriptorId);
            return;
        }
        try {
            // A copy as the settings store it, which shares no filter with the other one, which a session changes
            settings.setFilterSettings(debugAdapter.getId(), filters.copy());
        } catch (RuntimeException e) {
            if (e instanceof ControlFlowException) {
                throw e;
            }
            // The run configuration is converted all the same: its sessions start from the default filters
            LOGGER.warn("The exception breakpoint filters stored under '{}' could not be copied to the debug adapter '{}' ({}) (#2556)",
                    descriptorId, debugAdapter.getDisplayName(), debugAdapter.getId(), e);
        }
    }

    /**
     * Returns the own values of the settings of the debug adapter of the given run configuration, as the log says them:
     * which it has, without the command, the URL and the values of its environment variables, which may hold secrets,
     * as a token, and for a copy which an older LSP4IJ stored without a wait, that it has none, which it runs with.
     */
    private static @NotNull String describeOwnValues(@NotNull DAPRunConfiguration configuration) {
        var options = configuration.getOptions();
        var own = configuration.getOwnDebugAdapterFields();
        List<String> values = new ArrayList<>();
        if (options.isCopyOfDebugAdapter() && options.getOwnDebugServerWait() == null) {
            // What a copy runs with, which it is compared with as its own
            values.add("no wait (a copy)");
        }
        if (own.contains(DebugAdapterField.COMMAND)) {
            values.add("a command");
        }
        if (own.contains(DebugAdapterField.ENVIRONMENT_VARIABLES)) {
            var envData = configuration.getOwnEnvData();
            values.add("environment variables=" + envData.getEnvs().keySet() + " (with those of the IDE: "
                    + envData.isPassParentEnvs() + ")");
        }
        var wait = options.getOwnDebugServerWait();
        if (wait != null) {
            values.add("wait=" + wait.strategy() + ", " + wait.connectTimeout() + " ms, '" + wait.readyPattern() + "'");
        }
        if (own.contains(DebugAdapterField.SERVER_MAPPINGS)) {
            values.add("mappings=" + options.getOwnServerMappings().size());
        }
        if (own.contains(DebugAdapterField.SERVER_NAME)) {
            values.add("name=" + options.getOwnServerName());
        }
        if (own.contains(DebugAdapterField.SERVER_URL)) {
            values.add("a URL");
        }
        if (own.contains(DebugAdapterField.INSTALLER_CONFIGURATION)) {
            values.add("an installer");
        }
        return values.isEmpty() ? "none" : String.join("; ", values);
    }

    /**
     * Returns a user-defined debug adapter of the settings whose values in effect are the given ones, and which gives
     * the run configuration the DAP parameters and the address and port of an attach which it runs with now. For a
     * conversion which the user asked for, also one which the conversion of another run configuration in its editor
     * created, which the settings don't have yet.
     */
    private static @Nullable UserDefinedDebugAdapterServerDefinition findEqual(
            @NotNull DAPRunConfiguration configuration,
            @NotNull InEffect inEffect,
            @Nullable UserDefinedDebugAdapterServerDefinition current,
            boolean requested) {
        Project project = configuration.getProject();
        var userDefined = DebugAdapterManager.getInstance().getDebugAdapterServers().stream()
                .filter(UserDefinedDebugAdapterServerDefinition.class::isInstance)
                .map(UserDefinedDebugAdapterServerDefinition.class::cast);
        // Never for the migration, whose run configurations would refer to a debug adapter which the settings may
        // never get
        return Stream.concat(userDefined, requested ? getPendingDebugAdapters() : Stream.empty())
                .filter(candidate -> candidate != current
                        && candidate != UserDefinedDebugAdapterServerDefinition.NONE)
                // The same one each time, whatever the order of the settings
                .sorted(Comparator.comparing(UserDefinedDebugAdapterServerDefinition::getDisplayName)
                        .thenComparing(UserDefinedDebugAdapterServerDefinition::getId))
                .filter(candidate -> inEffect.equals(DebugAdapterValues.of(candidate).inEffect(project)))
                .filter(candidate -> keepsDebugSession(configuration, current, candidate))
                .filter(candidate -> hasSameInstaller(current, candidate))
                .findFirst()
                .orElse(null);
    }

    /**
     * Returns true if the given installer of a debug adapter checks or installs it with its command, as
     * {@code ${server.command}} or {@code ${server.command.program}}: the run gives its check and its run the command
     * of the debug adapter, and its start the command which it starts, which may be the run configuration's own one.
     * One which can't be read is taken to use it if its text has it.
     */
    private static boolean usesServerCommand(@Nullable String installer) {
        if (StringUtils.isBlank(installer)) {
            return false;
        }
        try {
            JsonElement parsed = JsonParser.parseString(installer);
            if (parsed.isJsonObject()) {
                var members = parsed.getAsJsonObject();
                return Stream.of("check", "run")
                        .map(members::get)
                        .filter(Objects::nonNull)
                        .anyMatch(tasks -> tasks.toString().contains(SERVER_COMMAND_PROPERTY_START));
            }
        } catch (JsonParseException e) {
            // As its text, below
        }
        return installer.contains(SERVER_COMMAND_PROPERTY_START);
    }

    /**
     * Returns true if the given candidate has the installer of the debug adapter which the run configuration refers to,
     * which checks and installs it before each run, or none, as a run without a debug adapter checks nothing.
     */
    private static boolean hasSameInstaller(@Nullable UserDefinedDebugAdapterServerDefinition current,
                                            @NotNull UserDefinedDebugAdapterServerDefinition candidate) {
        String installer = current != null ? current.getInstallerConfiguration() : null;
        String candidateInstaller = candidate.getInstallerConfiguration();
        if (StringUtils.isBlank(installer) || StringUtils.isBlank(candidateInstaller)) {
            return StringUtils.isBlank(installer) && StringUtils.isBlank(candidateInstaller);
        }
        // In the order of their members, whatever their layout: an installer runs the first task of each object
        try {
            return JsonParser.parseString(installer).toString()
                    .equals(JsonParser.parseString(candidateInstaller).toString());
        } catch (JsonParseException e) {
            return normalizeWhitespaces(installer).equals(normalizeWhitespaces(candidateInstaller));
        }
    }

    /**
     * Returns true if the run configuration gets the same DAP parameters of its debug mode, address and port of an
     * attach, from the given candidate as from the debug adapter which it refers to, for those which it doesn't have of
     * its own.
     */
    private static boolean keepsDebugSession(@NotNull DAPRunConfiguration configuration,
                                             @Nullable UserDefinedDebugAdapterServerDefinition current,
                                             @NotNull UserDefinedDebugAdapterServerDefinition candidate) {
        var options = configuration.getOptions();
        if (StringUtils.isBlank(options.getOwnDapParameters())) {
            DebugMode debugMode = options.getDebugMode();
            String id = options.getDebugConfigurationId();
            if (!Objects.equals(
                    getContent(DAPRunConfigurationOptions.findDebugConfiguration(current, debugMode, id)),
                    getContent(DAPRunConfigurationOptions.findDebugConfiguration(candidate, debugMode, id)))) {
                return false;
            }
        }
        // A copy without an address connects to the loopback addresses, whatever the address of its debug adapter
        return (StringUtils.isNotBlank(options.getOwnAttachAddress())
                || (options.isCopyOfDebugAdapter() ? isLoopback(getAttachAddress(candidate))
                : getAttachAddress(current).equals(getAttachAddress(candidate))))
                && (StringUtils.isNotBlank(options.getOwnAttachPort())
                || getAttachPort(current).equals(getAttachPort(candidate)));
    }

    /**
     * Creates a copy of the given debug adapter with the values which the run configuration runs with, named after
     * both: the URL, the debug configurations, the attach and the installer of the debug adapter, which the run
     * configuration keeps using, and the template which the debug adapter was created from (#2604).
     */
    private static @NotNull UserDefinedDebugAdapterServerDefinition createCopy(
            @NotNull UserDefinedDebugAdapterServerDefinition debugAdapter,
            @NotNull DebugAdapterValues values,
            @NotNull String name) {
        var copy = new UserDefinedDebugAdapterServerDefinition(UUID.randomUUID().toString(),
                getUniqueName(DAPBundle.message("dap.migration.debugAdapter.copy.name", debugAdapter.getDisplayName(),
                        name)),
                "", List.of(), List.of());
        values.applyTo(copy);
        copy.setUrl(debugAdapter.getUrl());
        var launchConfigurations = debugAdapter.getLaunchConfigurations();
        copy.setLaunchConfigurations(launchConfigurations != null
                ? launchConfigurations.stream().map(DAPRunConfigurationMigration::copy)
                .collect(Collectors.toCollection(ArrayList::new))
                : null);
        copy.setAttachAddress(debugAdapter.getAttachAddress());
        copy.setAttachPort(debugAdapter.getAttachPort());
        copy.setAttachStartServer(debugAdapter.isAttachStartServer());
        copy.setInstallerConfiguration(debugAdapter.getInstallerConfiguration());
        copy.setTemplateId(debugAdapter.getTemplateId());
        return copy;
    }

    /**
     * Creates a debug adapter from the own values of a run configuration without a debug adapter, named after its own
     * name of the debug adapter, or else after the run configuration. Its own DAP parameters of its debug mode become
     * the debug configuration of the debug adapter, which the run configuration then refers to. It was created from the
     * template which its own installer names, if one of LSP4IJ, as the copy of a debug adapter created from it (#2604).
     */
    private static @NotNull UserDefinedDebugAdapterServerDefinition createFrom(
            @NotNull DAPRunConfiguration configuration,
            @NotNull DebugAdapterValues values,
            @NotNull String name) {
        var options = configuration.getOptions();
        String ownName = options.getOwnServerName();
        var created = new UserDefinedDebugAdapterServerDefinition(UUID.randomUUID().toString(),
                getUniqueName(StringUtils.isNotBlank(ownName) ? ownName.trim() : name),
                "", List.of(), List.of());
        values.applyTo(created);
        created.setUrl(StringUtils.isNotBlank(options.getOwnServerUrl()) ? options.getOwnServerUrl() : null);
        // Not its own installer, which a run without a debug adapter never ran: the debug adapter would run it before
        // each debug session, and a failing check would stop the command which ran before. Its template, which the
        // installer names, only says where the debug adapter came from
        created.setTemplateId(DAPTemplateManager.findTemplateIdOfInstaller(options.getOwnInstallerConfiguration()));
        String parameters = options.getOwnDapParameters();
        if (StringUtils.isNotBlank(parameters)) {
            DebugMode debugMode = options.getDebugMode();
            String id = options.getDebugConfigurationId();
            if (StringUtils.isBlank(id) || isDefaultConfigurationId(id)) {
                // An id of its own in the debug adapter, rather than the one of the default debug configuration,
                // which the run configuration then refers to
                id = CREATED_CONFIGURATION_IDS.get(debugMode);
                options.setDebugConfigurationId(id);
            }
            created.setLaunchConfigurations(new ArrayList<>(List.of(new LaunchConfiguration(id,
                    getConfigurationName(parameters, name), parameters, debugMode))));
        }
        return created;
    }

    /**
     * Makes the run configuration refer to the given debug adapter, without its own values of the settings of its
     * debug adapter, and without its own DAP parameters of its debug mode, address and port of an attach which equal
     * those of the debug adapter.
     */
    private static void referTo(@NotNull DAPRunConfiguration configuration,
                                @NotNull UserDefinedDebugAdapterServerDefinition debugAdapter) {
        if (!debugAdapter.getId().equals(configuration.getServerId())) {
            configuration.setServerId(debugAdapter.getId());
        }
        configuration.clearOwnDebugAdapterFields();
        var options = configuration.getOptions();
        // Which names it if it is removed later, and finds it in another IDE by its template (#2587)
        options.rememberDebugAdapter(debugAdapter);
        if (isSameText(options.getOwnAttachAddress(), debugAdapter.getAttachAddress())) {
            configuration.setAttachAddress("");
        }
        if (isSameText(options.getOwnAttachPort(), debugAdapter.getAttachPort())) {
            configuration.setAttachPort("");
        }
        String own = options.getOwnDapParameters();
        var referred = DAPRunConfigurationOptions.findDebugConfiguration(debugAdapter, options.getDebugMode(),
                options.getDebugConfigurationId());
        if (StringUtils.isNotBlank(own) && referred != null && isSameParameters(own, referred.getContent())) {
            options.setDapParameters("");
        }
    }

    /**
     * Lists what the migration did in one notification, which opens the settings of the debug adapters: those which it
     * created, the existing ones which run configurations now use, with those run configurations, and the run
     * configurations which it could not convert. It is a warning if it could not convert some.
     */
    private void notify(@NotNull Result result) {
        StringBuilder sections = new StringBuilder();
        if (!result.created().isEmpty()) {
            sections.append(DAPBundle.message("dap.migration.notification.created", toItems(result.created())));
        }
        if (!result.reused().isEmpty()) {
            sections.append(DAPBundle.message("dap.migration.notification.reused", toItems(result.reused())));
        }
        if (!result.failed().isEmpty()) {
            sections.append(DAPBundle.message("dap.migration.notification.failed", result.failed().stream()
                    .map(StringUtil::escapeXmlEntities)
                    .collect(NlsMessages.joiningAnd())));
        }
        // Only failures: none uses a debug adapter of the settings now
        boolean onlyFailed = result.created().isEmpty() && result.reused().isEmpty();
        var notification = new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                DAPBundle.message(onlyFailed ? "dap.migration.notification.title.failed"
                        : "dap.migration.notification.title"),
                onlyFailed ? sections.toString()
                        : DAPBundle.message("dap.migration.notification.content", sections.toString()),
                result.failed().isEmpty() ? NotificationType.INFORMATION : NotificationType.WARNING);
        notification.addAction(NotificationAction.createSimple(DAPBundle.message("dap.migration.notification.open"),
                () -> ShowSettingsUtil.getInstance().showSettingsDialog(project,
                        DebugAdapterServerListConfigurable.class)));
        Notifications.Bus.notify(notification, project);
    }

    /**
     * Returns the items of a list of the notification: each debug adapter, with the run configurations which use it.
     */
    private static @NotNull String toItems(@NotNull Map<UserDefinedDebugAdapterServerDefinition, List<String>> debugAdapters) {
        return debugAdapters.entrySet().stream()
                .map(entry -> DAPBundle.message("dap.migration.notification.item",
                        StringUtil.escapeXmlEntities(entry.getKey().getDisplayName()),
                        entry.getValue().stream()
                                .map(StringUtil::escapeXmlEntities)
                                .collect(NlsMessages.joiningAnd())))
                .collect(Collectors.joining());
    }

    /**
     * Returns true if the given mapping is in effect, as the settings of a debug adapter load it: one of a language,
     * or of a file type, which is registered, or one of file name patterns.
     */
    private static boolean isInEffect(@NotNull ServerMappingSettings mapping) {
        String language = mapping.getLanguage();
        if (!StringUtils.isEmpty(language)) {
            return Language.findLanguageByID(language) != null;
        }
        String fileType = mapping.getFileType();
        return (!StringUtils.isEmpty(fileType) && FileTypeManager.getInstance().findFileTypeByName(fileType) != null)
                || mapping.getFileNamePatterns() != null;
    }

    /**
     * Returns true if the given DAP parameters are the same JSON, in whatever layout and order of members, or, if
     * either isn't valid JSON, the same text, whatever its white space. Numbers are the same if they have the same
     * value, as {@code 9229} and {@code 9229.0}, which the run sends alike, but not two long integers which only a
     * double would round to the same value.
     */
    @VisibleForTesting
    static boolean isSameJson(@NotNull String json, @Nullable String other) {
        if (other == null) {
            return false;
        }
        try {
            return isSameJson(JsonParser.parseString(json), JsonParser.parseString(other));
        } catch (JsonParseException e) {
            return normalizeWhitespaces(json).equals(normalizeWhitespaces(other));
        }
    }

    /**
     * Returns true if the given JSON elements are the same: {@link JsonElement#equals} compares numbers which aren't
     * of an integral type, as those which the parser reads, as doubles.
     */
    private static boolean isSameJson(@NotNull JsonElement json, @NotNull JsonElement other) {
        if (json.isJsonObject() && other.isJsonObject()) {
            var members = json.getAsJsonObject();
            var otherMembers = other.getAsJsonObject();
            return members.keySet().equals(otherMembers.keySet())
                    && members.keySet().stream().allMatch(key -> isSameJson(members.get(key), otherMembers.get(key)));
        }
        if (json.isJsonArray() && other.isJsonArray()) {
            var elements = json.getAsJsonArray();
            var otherElements = other.getAsJsonArray();
            return elements.size() == otherElements.size()
                    && IntStream.range(0, elements.size())
                    .allMatch(index -> isSameJson(elements.get(index), otherElements.get(index)));
        }
        if (json.isJsonPrimitive() && other.isJsonPrimitive()
                && json.getAsJsonPrimitive().isNumber() && other.getAsJsonPrimitive().isNumber()) {
            try {
                return json.getAsBigDecimal().compareTo(other.getAsBigDecimal()) == 0;
            } catch (NumberFormatException e) {
                // A number which the parser reads but a BigDecimal can't hold, as 1e2147483648: the same as it is
                // written, so that the comparison never fails a conversion which has started to change the run
                // configuration
                return json.getAsString().equals(other.getAsString());
            }
        }
        return json.equals(other);
    }

    /**
     * Returns true if the given DAP parameters are the same JSON ({@link #isSameJson(String, String)}) once the run has
     * filled their variables: with the same variables, each written the same, where they are written as such, and not
     * with a JSON escape, which the run sends as it is.
     */
    @VisibleForTesting
    static boolean isSameParameters(@NotNull String parameters, @Nullable String other) {
        if (other == null) {
            return false;
        }
        // The same mark for a variable written the same in both
        Map<String, String> marks = new HashMap<>();
        return isSameJson(markVariables(parameters, marks), markVariables(other, marks));
    }

    /**
     * Returns the given DAP parameters with each variable, as it is written, replaced by its mark in the given marks,
     * which a variable which they don't have yet is added to.
     */
    private static @NotNull String markVariables(@NotNull String parameters, @NotNull Map<String, String> marks) {
        return VARIABLE.matcher(parameters).replaceAll(variable -> Matcher.quoteReplacement(marks.computeIfAbsent(
                variable.group(), ignored -> VARIABLE_MARK_START + marks.size() + VARIABLE_MARK_END)));
    }

    private static @NotNull String normalizeWhitespaces(@NotNull String text) {
        return WHITESPACES.matcher(text.trim()).replaceAll(" ");
    }

    private static boolean isSameText(@NotNull String own, @Nullable String debugAdapterValue) {
        // As they are written, which the run uses: a port with white space around it is no number
        return StringUtils.isNotBlank(own) && own.equals(debugAdapterValue);
    }

    /**
     * Returns true if the given address of an attach connects to the loopback addresses, as none does.
     */
    private static boolean isLoopback(@NotNull String address) {
        return address.isEmpty() || LOOPBACK_ADDRESS.equals(address);
    }

    /**
     * Returns the debug adapters which the conversions which users asked for in the editors of run configurations
     * created, while the settings don't have them.
     */
    private static @NotNull Stream<UserDefinedDebugAdapterServerDefinition> getPendingDebugAdapters() {
        var manager = DebugAdapterManager.getInstance();
        return PENDING_DEBUG_ADAPTERS.stream()
                .distinct()
                .filter(debugAdapter -> manager.getDebugAdapterServerById(debugAdapter.getId()) == null);
    }

    private static @NotNull String getUniqueName(@NotNull String name) {
        // Nor the name of one which the settings get once the run configuration which uses it is applied
        Set<String> names = Stream.concat(DebugAdapterManager.getInstance().getDebugAdapterServers().stream(),
                        getPendingDebugAdapters())
                .map(DebugAdapterServerDefinition::getDisplayName)
                .collect(Collectors.toSet());
        return UniqueNameGenerator.generateUniqueName(name, "", "", " (", ")", candidate -> !names.contains(candidate));
    }

    /**
     * Returns the name of a debug configuration made from the given DAP parameters: their own name, as VS Code gives
     * one to each debug configuration, or else the name of the run configuration.
     */
    private static @NotNull String getConfigurationName(@NotNull String parameters, @NotNull String name) {
        try {
            JsonElement parsed = JsonParser.parseString(parameters);
            if (parsed.isJsonObject() && parsed.getAsJsonObject().get("name") instanceof JsonElement ownName
                    && ownName.isJsonPrimitive() && ownName.getAsJsonPrimitive().isString()
                    && StringUtils.isNotBlank(ownName.getAsString())) {
                return ownName.getAsString();
            }
        } catch (JsonParseException e) {
            // DAP parameters which aren't valid JSON stay as they are, which the run reports
        }
        return name;
    }

    private static boolean isDefaultConfigurationId(@NotNull String id) {
        return DEFAULT_LAUNCH_CONFIGURATIONS.stream().anyMatch(configuration -> id.equals(configuration.getId()));
    }

    private static @NotNull LaunchConfiguration copy(@NotNull LaunchConfiguration configuration) {
        return new LaunchConfiguration(configuration.getId(), configuration.getName(),
                Objects.requireNonNullElse(configuration.getContent(), ""), configuration.getType());
    }

    private static @Nullable String getContent(@Nullable LaunchConfiguration configuration) {
        return configuration != null ? configuration.getContent() : null;
    }

    /**
     * Returns the address of an attach of the given debug adapter as the run takes it: none when it is blank, and
     * otherwise as it is written.
     */
    private static @NotNull String getAttachAddress(@Nullable UserDefinedDebugAdapterServerDefinition debugAdapter) {
        String address = debugAdapter != null ? debugAdapter.getAttachAddress() : null;
        return StringUtils.isNotBlank(address) ? address : "";
    }

    /**
     * Returns the port of an attach of the given debug adapter as the run takes it: none when it is blank, and
     * otherwise as it is written.
     */
    private static @NotNull String getAttachPort(@Nullable UserDefinedDebugAdapterServerDefinition debugAdapter) {
        String port = debugAdapter != null ? debugAdapter.getAttachPort() : null;
        return StringUtils.isNotBlank(port) ? port : "";
    }
}
