/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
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
package com.redhat.devtools.lsp4ij.project;

import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.util.text.StringUtil;
import com.redhat.devtools.lsp4ij.LSPNotificationConstants;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition.CommandLineAndTransport;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateBase;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings.FilterItemSettings;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings.ItemSettings;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterStore;
import com.redhat.devtools.lsp4ij.project.ProjectServerLocalValues.ServerValues;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The store of the debug adapters which a project shares in {@code .lsp4ij/dap/} (#2588): their folders keep their
 * settings, which {@link ProjectDebugAdapters} writes. The environment of a debug adapter belongs to this machine,
 * and never reaches its folder: the workspace of the project keeps it ({@link ProjectServerLocalValues}, #2815). Its
 * installer checks the installation once in each session of the IDE, whatever the store, and the run configurations
 * which use it keep the exception breakpoint filters of their debug sessions (G24 of #2588).
 */
@ApiStatus.Internal
public final class ProjectDebugAdapterStore implements UserDefinedDebugAdapterStore {

    private final @NotNull ProjectDebugAdapters adapters;

    private final @NotNull LocalEnvironments localEnvironments = new LocalEnvironments();

    ProjectDebugAdapterStore(@NotNull ProjectDebugAdapters adapters) {
        this.adapters = adapters;
        // Before a debug adapter registers, which takes the environment which the workspace has for its id and folder
        ProjectServerLocalValues.getInstance(adapters.getProject())
                .attach(ProjectServerLocalValues.Kind.DEBUG_ADAPTER, localEnvironments, localEnvironments::load);
    }

    /**
     * Gives the workspace of the project the environments of the given debug adapters, which are those of the project as
     * it closes, and of those whose folders were gone, which a save of the workspace after it keeps.
     *
     * @param registered the debug adapters of the project as it closes.
     */
    void detachLocalValues(@NotNull Collection<ProjectUserDefinedDebugAdapterServerDefinition> registered) {
        ProjectServerLocalValues.getInstance(adapters.getProject()).detach(ProjectServerLocalValues.Kind.DEBUG_ADAPTER,
                localEnvironments, localEnvironments.valuesToSave(registered));
    }

    /**
     * Keeps the environment of the given debug adapter, which was unregistered as its folder is gone, as by a checkout
     * of another branch, by its id and the name of its folder: the debug adapter of that id and folder which registers
     * next takes it ({@link #giveBackEnvironment}).
     *
     * @param definition the debug adapter.
     */
    void keepEnvironment(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition) {
        localEnvironments.keep(definition);
    }

    /**
     * Forgets the environment which was kept for the id and the folder of the given debug adapter, as it was removed.
     *
     * @param definition the debug adapter.
     */
    void forgetEnvironment(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition) {
        localEnvironments.forget(definition);
    }

    /**
     * Gives the given debug adapter, which was just registered, the environment which was kept for its id and its
     * folder ({@link #keepEnvironment}), if any.
     *
     * @param definition the debug adapter.
     */
    void giveBackEnvironment(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition) {
        localEnvironments.giveBack(definition);
    }

    /**
     * Returns the environment of the given debug adapter on this machine, which its folder never has.
     *
     * @param definition the debug adapter.
     * @return its environment variables, and whether it includes those of the system.
     */
    public static @NotNull EnvironmentVariablesData environmentOf(
            @NotNull UserDefinedDebugAdapterServerDefinition definition) {
        var variables = definition.getUserEnvironmentVariables();
        return EnvironmentVariablesData.create(variables != null ? variables : Map.of(),
                definition.isIncludeSystemEnvironmentVariables());
    }

    /**
     * Sets the environment of the given debug adapter on this machine, which its next start takes.
     *
     * @param definition  the debug adapter.
     * @param environment its environment variables, and whether it includes those of the system.
     */
    static void setEnvironment(@NotNull UserDefinedDebugAdapterServerDefinition definition,
                               @NotNull EnvironmentVariablesData environment) {
        definition.setUserEnvironmentVariables(Map.copyOf(environment.getEnvs()));
        definition.setIncludeSystemEnvironmentVariables(environment.isPassParentEnvs());
    }

    /**
     * Returns the settings of the given debug adapter, as {@link #toItemSettings(ProjectUserDefinedDebugAdapterServerDefinition)}
     * gives them. They are a copy: a change of their fields changes nothing, as the folder of a debug adapter changes
     * only when {@link ProjectDebugAdapters} writes it.
     */
    @Override
    public @Nullable ItemSettings getItemSettings(@NotNull String serverId) {
        var definition = adapters.getDebugAdapterServer(serverId);
        return definition != null ? toItemSettings(definition) : null;
    }

    @Override
    public void setCommandLine(@NotNull String serverId,
                               @Nullable String commandLine,
                               @NotNull UserDefinedTransport transport) {
        // For the debug adapter of the id now, rather than whichever has it once the write runs
        var definition = adapters.getDebugAdapterServer(serverId);
        if (definition != null) {
            setCommandLine(definition, commandLine, transport);
        }
    }

    @Override
    public void setCommandLine(@NotNull UserDefinedDebugAdapterServerDefinition definition,
                               @Nullable String commandLine,
                               @NotNull UserDefinedTransport transport) {
        if (!(definition instanceof ProjectUserDefinedDebugAdapterServerDefinition projectAdapter)) {
            return;
        }
        if (!transport.equals(projectAdapter.getModel().transport())) {
            // The folder has one transport, which all OSes share, and which the command of another OS may need: the
            // debug adapter keeps the command and the transport of the installer on this machine, as it has them
            notifyTransportKept(projectAdapter);
            return;
        }
        // Checked again as the write runs, with the model and the folder of then (ProjectDebugAdapters#writeLater)
        // The command of this machine, which goes under the key of its OS, and leaves the default of the others, and
        // the transport of the folder, which the write never changes. Unless the debug adapter no longer has them once
        // the write runs, as when the user applied another command before it, which the write would replace
        adapters.writeLater(projectAdapter, model -> model.toBuilder().command(commandLine).build(),
                new CommandLineAndTransport(commandLine, transport));
    }

    /**
     * Returns true if the folder of the given debug adapter has its command and its transport, or if this machine keeps
     * them as their transport isn't the one of the folder, which the folder can't take, nor a command which would need
     * another socket in the folder; and false while an installer's write of them is pending, or after it failed, as for
     * a read-only file.
     */
    @Override
    public boolean hasCommandLineOf(@NotNull UserDefinedDebugAdapterServerDefinition definition) {
        if (!(definition instanceof ProjectUserDefinedDebugAdapterServerDefinition projectAdapter)) {
            return false;
        }
        // Under the lock which the installer takes to set them, so that the model and the transport go together
        synchronized (projectAdapter) {
            return projectAdapter.hasStoredCommandLine()
                    || !projectAdapter.getTransport().equals(projectAdapter.getModel().transport())
                    || !folderKeepsSocket(projectAdapter, projectAdapter.getModel().toBuilder()
                    .command(projectAdapter.getCommandLine()).build());
        }
    }

    /**
     * Returns true if the folder of the given debug adapter can take the given model, of the command of an installer,
     * without a change of its socket, which all OSes share ({@link DebugAdapterFolderWriter#keepsSocket}), as the
     * folder was when the model of the debug adapter was read from it.
     *
     * @param definition the debug adapter.
     * @param model      its model, with the command of the installer.
     * @return true if the folder can take the command, with the socket which it has.
     */
    static boolean folderKeepsSocket(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                                     @NotNull ProjectDebugAdapterModel model) {
        var revision = definition.getRevision();
        try {
            return revision != null && DebugAdapterFolderWriter.keepsSocket(model, revision.files());
        } catch (IOException e) {
            // A template.json which isn't a JSON object, which the write would refuse as well
            return true;
        }
    }

    /**
     * Tells that the installer of the given debug adapter set a command which needs another transport than the one of
     * its folder, which all OSes share, so that the debug adapter uses them on this machine only.
     */
    static void notifyTransportKept(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition) {
        Notifications.Bus.notify(new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                definition.getDisplayName(),
                DAPBundle.message("dap.project.installer.transport.kept",
                        StringUtil.escapeXmlEntities(definition.getDisplayName()),
                        StringUtil.escapeXmlEntities(String.valueOf(definition.getFolder().getFileName()))),
                NotificationType.WARNING), definition.getProject());
    }

    @Override
    public void setTemplateBase(@NotNull String serverId, @Nullable DAPTemplateBase templateBase) {
        var definition = adapters.getDebugAdapterServer(serverId);
        if (definition != null) {
            adapters.writeLater(definition, model -> model.toBuilder().templateBase(templateBase).build(),
                    ProjectDebugAdapters.CommandLine.KEPT);
        }
    }

    @Override
    public void setIgnoredTemplateVersion(@NotNull String serverId, @Nullable String version) {
        var definition = adapters.getDebugAdapterServer(serverId);
        if (definition != null) {
            adapters.writeLater(definition, model -> model.toBuilder().ignoredTemplateVersion(version).build(),
                    ProjectDebugAdapters.CommandLine.KEPT);
        }
    }

    /**
     * Returns null: the run configurations which use a debug adapter of a project keep the exception breakpoint filters
     * of their debug sessions, which they share with it (G24 of #2588).
     */
    @Override
    public @Nullable FilterItemSettings getFilterSettings(@NotNull String id) {
        return null;
    }

    /**
     * Returns the settings of the given debug adapter: those of its model, with the command and the transport which it
     * uses, which an installer may have set without its folder, as when the folder couldn't be written, or needed
     * another transport than the one of the folder. The settings page shows those, and an Apply which leaves them as
     * they are keeps them, rather than taking the command of the folder for a change. So is the name of the debug
     * adapter, the name of its folder for a template.json without one, which an Apply which leaves it as it is doesn't
     * write: not the name which the definition shows, which the name field of the settings page sets as it is typed.
     *
     * @param definition the debug adapter.
     * @return the settings of the debug adapter.
     */
    static @NotNull ItemSettings toItemSettings(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition) {
        // Under the lock which the installer takes to set them, so that the command and the transport go together
        synchronized (definition) {
            var settings = toItemSettings(definition.getModel());
            settings.setServerName(ProjectUserDefinedDebugAdapterServerDefinition.nameOf(definition.getModel(),
                    definition.getFolder()));
            settings.setCommandLine(definition.getCommandLine());
            settings.setTransport(definition.getTransport());
            var environment = environmentOf(definition);
            settings.setUserEnvironmentVariables(environment.getEnvs());
            settings.setIncludeSystemEnvironmentVariables(environment.isPassParentEnvs());
            return settings;
        }
    }

    /**
     * Returns the settings of the given model, as the settings of the IDE would store the debug adapter, without
     * environment variables, which its folder never has: those of this machine are the ones of the debug adapter
     * ({@link #toItemSettings(ProjectUserDefinedDebugAdapterServerDefinition)}).
     *
     * @param model the debug adapter, as its folder stores it.
     * @return the settings of the debug adapter.
     */
    static @NotNull ItemSettings toItemSettings(@NotNull ProjectDebugAdapterModel model) {
        var settings = new ItemSettings();
        settings.setServerId(model.id());
        settings.setServerName(model.name());
        settings.setServerUrl(model.url());
        settings.setTemplateId(model.templateId());
        settings.setTemplateBase(model.templateBase());
        settings.setIgnoredTemplateVersion(model.ignoredTemplateVersion());
        settings.setUserEnvironmentVariables(Map.of());
        settings.setIncludeSystemEnvironmentVariables(true);
        settings.setCommandLine(model.command());
        settings.setTransport(model.transport());
        settings.setConnectTimeout(model.connectTimeout());
        settings.setDebugServerReadyPattern(model.debugServerReadyPattern());
        settings.setMappings(ProjectUserDefinedDebugAdapterServerDefinition.mappingsOf(model));
        settings.setLaunchConfigurations(model.launchConfigurations());
        settings.setAttachAddress(model.attachAddress());
        settings.setAttachPort(model.attachPort());
        settings.setAttachStartServer(model.attachStartServer());
        settings.setInstallerConfiguration(model.installerConfiguration());
        return settings;
    }

    /**
     * The environments of the debug adapters of the project, which each debug adapter has, and those of the debug
     * adapters which a load of {@code .lsp4ij} unregistered as their folders were gone, as by a checkout of another
     * branch, by their ids and the names of their folders, until a debug adapter of that id and folder registers, which
     * takes it. The workspace of the project saves both, and gives them back as those of debug adapters whose folders
     * were gone, which the debug adapters take as they register when the project opens again (#2815).
     */
    private final class LocalEnvironments implements ProjectServerLocalValues.Source {

        private final Map<GoneAdapter, EnvironmentVariablesData> keptOfGone = new ConcurrentHashMap<>();

        void load(@NotNull List<ServerValues> saved) {
            for (var values : saved) {
                keptOfGone.put(new GoneAdapter(values.id, values.folder), values.environment());
            }
        }

        void keep(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition) {
            var environment = environmentOf(definition);
            if (environment.equals(EnvironmentVariablesData.DEFAULT)) {
                keptOfGone.remove(GoneAdapter.of(definition));
            } else {
                keptOfGone.put(GoneAdapter.of(definition), environment);
            }
        }

        void forget(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition) {
            keptOfGone.remove(GoneAdapter.of(definition));
        }

        void giveBack(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition) {
            var kept = keptOfGone.remove(GoneAdapter.of(definition));
            if (kept != null) {
                setEnvironment(definition, kept);
            }
        }

        @Override
        public @NotNull List<ServerValues> valuesToSave() {
            // With the debug adapters and what was kept of those whose folders are gone as a registration leaves them,
            // rather than one which a save on another thread would see between the two
            return adapters.withDebugAdapterServers(this::valuesToSave);
        }

        @NotNull List<ServerValues> valuesToSave(
                @NotNull Collection<ProjectUserDefinedDebugAdapterServerDefinition> registered) {
            var saved = new ArrayList<ServerValues>();
            var registeredKeys = new HashSet<GoneAdapter>();
            for (var definition : registered) {
                registeredKeys.add(GoneAdapter.of(definition));
                var values = ServerValues.of(definition.getId(), GoneAdapter.folderNameOf(definition))
                        .withEnvironment(environmentOf(definition));
                if (!values.isEmpty()) {
                    saved.add(values);
                }
            }
            keptOfGone.forEach((gone, environment) -> {
                if (registeredKeys.contains(gone)) {
                    // A debug adapter which has this id and folder since has its own environment, even the default one,
                    // which this mustn't replace at the next load
                    return;
                }
                var values = ServerValues.of(gone.serverId(), gone.folder()).withEnvironment(environment);
                if (!values.isEmpty()) {
                    saved.add(values);
                }
            });
            return saved;
        }
    }

    /**
     * A debug adapter whose folder was gone, by its id and the name of its folder in {@code .lsp4ij/dap}.
     */
    private record GoneAdapter(@NotNull String serverId, @NotNull String folder) {

        static @NotNull GoneAdapter of(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition) {
            return new GoneAdapter(definition.getId(), folderNameOf(definition));
        }

        static @NotNull String folderNameOf(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition) {
            return String.valueOf(definition.getFolder().getFileName());
        }
    }
}
