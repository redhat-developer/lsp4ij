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
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.launching.ServerLocalValues;
import com.redhat.devtools.lsp4ij.launching.UserDefinedInputSettings;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerStore;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateBase;
import com.redhat.devtools.lsp4ij.project.ProjectServerLocalValues.ServerValues;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition.CommandLineAndTransport;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The store of the language servers which a project shares in {@code .lsp4ij/lsp/} (#2588): their folders keep their
 * settings, which {@link ProjectLanguageServers} writes, and {@link ProjectServerConfigurations} their configurations.
 * The values which belong to this machine, the environment variables of a language server, the values of the inputs of
 * its command and whether its installer ran, never reach its folder: the workspace of the project keeps them
 * ({@link ProjectServerLocalValues}, #2815), so that the installer of a language server which a teammate shared checks
 * it once on this machine, and installs it if the check fails.
 */
@ApiStatus.Internal
public final class ProjectLanguageServerStore implements UserDefinedLanguageServerStore {

    private final @NotNull ProjectLanguageServers servers;
    private final @NotNull InMemoryLocalValues localValues = new InMemoryLocalValues();

    ProjectLanguageServerStore(@NotNull ProjectLanguageServers servers) {
        this.servers = servers;
        // Before a language server registers, which takes the values which the workspace has for its id and folder
        ProjectServerLocalValues.getInstance(servers.getProject())
                .attach(ProjectServerLocalValues.Kind.LANGUAGE_SERVER, localValues, localValues::load);
    }

    /**
     * Gives the workspace of the project the values of this machine of the given language servers, which are those of
     * the project as it closes, and of those whose folders were gone, which a save of the workspace after it keeps.
     *
     * @param registered the language servers of the project as it closes.
     */
    void detachLocalValues(@NotNull Collection<ProjectUserDefinedLanguageServerDefinition> registered) {
        ProjectServerLocalValues.getInstance(servers.getProject()).detach(ProjectServerLocalValues.Kind.LANGUAGE_SERVER,
                localValues, localValues.valuesToSave(registered));
    }

    /**
     * Returns the settings of the given language server, as {@link #toItemSettings(ProjectUserDefinedLanguageServerDefinition)}
     * gives them, without the values which belong to this machine, which {@link #localValues()} has. They are a copy: a
     * change of their fields changes nothing, as the folder of a language server changes only when
     * {@link ProjectLanguageServers} writes it.
     */
    @Override
    public @Nullable UserDefinedLanguageServerItemSettings getItemSettings(@NotNull String serverId) {
        var definition = servers.getServerDefinition(serverId);
        return definition != null ? toItemSettings(definition) : null;
    }

    @Override
    public @NotNull ProjectServerConfigurations getConfigurations() {
        return servers.getConfigurations();
    }

    @Override
    public void setCommandLine(@NotNull String serverId,
                               @Nullable String commandLine,
                               @NotNull UserDefinedTransport transport) {
        // For the language server of the id now, rather than whichever has it once the write runs
        var definition = servers.getServerDefinition(serverId);
        if (definition != null) {
            setCommandLine(definition, commandLine, transport);
        }
    }

    @Override
    public void setCommandLine(@NotNull UserDefinedLanguageServerDefinition definition,
                               @Nullable String commandLine,
                               @NotNull UserDefinedTransport transport) {
        if (!(definition instanceof ProjectUserDefinedLanguageServerDefinition projectServer)) {
            return;
        }
        if (!transport.equals(projectServer.getModel().transport())) {
            // The folder has one transport, which all OSes share, and which the command of another OS may need: the
            // language server keeps the command and the transport of the installer on this machine, as it has them
            notifyTransportKept(projectServer);
            return;
        }
        // The command of this machine, which goes under the key of its OS, and leaves the default of the others, and
        // the transport of the folder, which the write never changes. Unless the language server no longer has them
        // once the write runs, as when the user applied another command before it, which the write would replace
        servers.writeLater(projectServer, model -> model.toBuilder().command(commandLine).build(),
                new CommandLineAndTransport(commandLine, transport));
    }

    /**
     * Returns true if the folder of the given language server has its command and its transport, or if this machine
     * keeps them as their transport isn't the one of the folder, which the folder can't take; and false while an
     * installer's write of them is pending, or after it failed, as for a read-only file.
     */
    @Override
    public boolean hasCommandLineOf(@NotNull UserDefinedLanguageServerDefinition definition) {
        if (!(definition instanceof ProjectUserDefinedLanguageServerDefinition projectServer)) {
            return false;
        }
        // Under the lock which the installer takes to set them, so that the model and the transport go together
        synchronized (projectServer) {
            return projectServer.hasStoredCommandLine()
                    || !projectServer.getTransport().equals(projectServer.getModel().transport());
        }
    }

    /**
     * Tells that the installer of the given language server set a command which needs another transport than the one of
     * its folder, which all OSes share, so that the language server uses them on this machine only.
     */
    static void notifyTransportKept(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
        Notifications.Bus.notify(new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                definition.getDisplayName(),
                LanguageServerBundle.message("language.server.project.installer.transport.kept",
                        StringUtil.escapeXmlEntities(definition.getDisplayName()),
                        StringUtil.escapeXmlEntities(String.valueOf(definition.getFolder().getFileName()))),
                NotificationType.WARNING), definition.getProject());
    }

    @Override
    public void setTemplateBase(@NotNull String serverId, @Nullable LanguageServerTemplateBase templateBase) {
        var definition = servers.getServerDefinition(serverId);
        if (definition != null) {
            servers.writeLater(definition, model -> model.toBuilder().templateBase(templateBase).build(),
                    ProjectLanguageServers.CommandLine.KEPT);
        }
    }

    @Override
    public void setIgnoredTemplateVersion(@NotNull String serverId, @Nullable String version) {
        var definition = servers.getServerDefinition(serverId);
        if (definition != null) {
            servers.writeLater(definition, model -> model.toBuilder().ignoredTemplateVersion(version).build(),
                    ProjectLanguageServers.CommandLine.KEPT);
        }
    }

    @Override
    public @NotNull ServerLocalValues localValues() {
        return localValues;
    }

    /**
     * Returns the values of the given language server which belong to this machine, which its installer reads and sets
     * by its id: none once it is no longer registered, and those of its registration only, which another language
     * server of its id, registered since, doesn't share, as when its folder was reloaded while its installer ran.
     */
    @Override
    public @NotNull ServerLocalValues localValuesOf(@NotNull UserDefinedLanguageServerDefinition definition) {
        return definition instanceof ProjectUserDefinedLanguageServerDefinition projectServer
                ? localValues.of(projectServer)
                : localValues;
    }

    /**
     * Forgets the values of the given language server which belong to this machine, as it was unregistered.
     *
     * @param definition the language server.
     */
    void forgetLocalValues(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
        localValues.forget(definition);
    }

    /**
     * Keeps the values of the given language server which belong to this machine for the session of the IDE, by its id
     * and its folder, as it was unregistered once its folder was gone, as by a checkout of another branch: the language
     * server of that id and folder which registers next takes them ({@link #giveBackLocalValues}).
     *
     * @param definition the language server.
     */
    void keepLocalValues(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
        localValues.keep(definition);
    }

    /**
     * Gives the given language server, which was just registered, the values of this machine which were kept for its
     * id and its folder ({@link #keepLocalValues}), if any: the values of its inputs, and its installed flag, if its
     * folder has the command and the transport which the flag goes with, or, for those which an installer set on this
     * machine only, which come back with it, still has those which it had then.
     *
     * @param definition the language server.
     * @return the values of its inputs, which are none if none were kept.
     */
    @NotNull
    Map<String, String> giveBackLocalValues(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
        return localValues.giveBack(definition);
    }

    /**
     * Returns the settings of the given language server: those of its model, with the command and the transport which
     * it uses, which an installer may have set without its folder, as when the folder couldn't be written, or needed
     * another transport than the one of the folder. The settings page shows those, and an Apply which leaves them as
     * they are keeps them, rather than taking the command of the folder for a change. So is the name of the language
     * server, the name of its folder for a template.json without one, which an Apply which leaves it as it is doesn't
     * write: not the name which the definition shows, which the name field of the settings page sets as it is typed.
     *
     * @param definition the language server.
     * @return the settings of the language server.
     */
    static @NotNull UserDefinedLanguageServerItemSettings toItemSettings(
            @NotNull ProjectUserDefinedLanguageServerDefinition definition) {
        // Under the lock which the installer takes to set them, so that the command and the transport go together
        synchronized (definition) {
            var settings = toItemSettings(definition.getModel());
            settings.setServerName(ProjectUserDefinedLanguageServerDefinition.nameOf(definition.getModel(),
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
     * Returns the environment of the given language server on this machine, which its folder never has.
     *
     * @param definition the language server.
     * @return its environment variables, and whether it includes those of the system.
     */
    public static @NotNull EnvironmentVariablesData environmentOf(
            @NotNull UserDefinedLanguageServerDefinition definition) {
        var variables = definition.getUserEnvironmentVariables();
        return EnvironmentVariablesData.create(variables != null ? variables : Map.of(),
                definition.isIncludeSystemEnvironmentVariables());
    }

    /**
     * Sets the environment of the given language server on this machine, which its next start takes.
     *
     * @param definition  the language server.
     * @param environment its environment variables, and whether it includes those of the system.
     */
    static void setEnvironment(@NotNull UserDefinedLanguageServerDefinition definition,
                               @NotNull EnvironmentVariablesData environment) {
        definition.setUserEnvironmentVariables(Map.copyOf(environment.getEnvs()));
        definition.setIncludeSystemEnvironmentVariables(environment.isPassParentEnvs());
    }

    /**
     * Returns the settings of the given model, as the settings of the IDE would store the language server, without
     * environment variables, which its folder never has: those of this machine are the ones of the language server
     * ({@link #toItemSettings(ProjectUserDefinedLanguageServerDefinition)}).
     *
     * @param model the language server, as its folder stores it.
     * @return the settings of the language server.
     */
    static @NotNull UserDefinedLanguageServerItemSettings toItemSettings(@NotNull ProjectLanguageServerModel model) {
        var settings = new UserDefinedLanguageServerItemSettings();
        settings.setServerId(model.id());
        settings.setTemplateId(model.templateId());
        settings.setTemplateBase(model.templateBase());
        settings.setIgnoredTemplateVersion(model.ignoredTemplateVersion());
        settings.setServerName(model.name());
        settings.setServerUrl(model.url());
        settings.setIcon(model.icon());
        settings.setCommandLine(model.command());
        settings.setWorkingDir(model.workingDir());
        settings.setTransport(model.transport());
        settings.setUserEnvironmentVariables(Map.of());
        settings.setIncludeSystemEnvironmentVariables(true);
        settings.setInputs(UserDefinedInputSettings.toInputSettings(model.inputs()));
        settings.setMappings(model.mappings());
        settings.setClientConfigurationContent(model.clientConfiguration());
        settings.setInstallerConfigurationContent(model.installerConfiguration());
        settings.setWorkspaceFolderStrategyConfiguration(model.workspaceFolderStrategyConfiguration());
        return settings;
    }

    /**
     * The values of the language servers of the project which belong to this machine, which never reach the folders of
     * the project nor the settings of the IDE: the values of the inputs and the installed flag, which it has, and the
     * environment, which each language server has. A language server which the project doesn't have gets none, as from
     * the store of the IDE. They are kept by the registration of the language server, not by its id: one registered with
     * the id of another which was unregistered has none of the values of that one, also those which a task of that one,
     * as its installer, set after it was unregistered. Those of a language server which a load of {@code .lsp4ij}
     * unregistered as its folder was gone, as by a checkout of another branch, are kept, by its id and the name of its
     * folder, until a language server of that id and folder registers, as once the branch is checked out again, which
     * takes them. The workspace of the project saves both, those of the language servers by the folders which they have
     * then, and gives them back as those of language servers whose folders were gone, which the language servers take
     * as they register when the project opens again (#2815).
     */
    private final class InMemoryLocalValues implements ServerLocalValues, ProjectServerLocalValues.Source {

        // By the language server, which has the equality of its identity
        private final Map<ProjectUserDefinedLanguageServerDefinition, Map<String, String>> inputValues = new ConcurrentHashMap<>();
        private final Set<ProjectUserDefinedLanguageServerDefinition> installsDone = ConcurrentHashMap.newKeySet();
        // Those of the language servers whose folders were gone, by their ids and folders, until one comes back
        private final Map<GoneServer, KeptValues> keptOfGone = new ConcurrentHashMap<>();

        @Override
        public @NotNull Map<String, String> getInputValues(@NotNull String serverId) {
            var definition = servers.getServerDefinition(serverId);
            return definition != null ? getInputValues(definition) : Map.of();
        }

        @Override
        public void setInputValues(@NotNull String serverId, @NotNull Map<String, String> values) {
            var definition = servers.getServerDefinition(serverId);
            if (definition != null) {
                setInputValues(definition, values);
            }
        }

        @Override
        public boolean isInstallAlreadyDone(@NotNull String serverId) {
            var definition = servers.getServerDefinition(serverId);
            return definition != null && isInstallAlreadyDone(definition);
        }

        @Override
        public void setInstallAlreadyDone(@NotNull String serverId, boolean installAlreadyDone) {
            var definition = servers.getServerDefinition(serverId);
            if (definition != null) {
                setInstallAlreadyDone(definition, installAlreadyDone);
            }
        }

        private @NotNull Map<String, String> getInputValues(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
            return inputValues.getOrDefault(definition, Map.of());
        }

        private void setInputValues(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                                    @NotNull Map<String, String> values) {
            if (values.isEmpty()) {
                inputValues.remove(definition);
                return;
            }
            inputValues.put(definition, Map.copyOf(values));
            if (!isRegistered(definition)) {
                // Unregistered meanwhile, which forgot its values before this one came
                inputValues.remove(definition);
            }
        }

        private boolean isInstallAlreadyDone(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
            return installsDone.contains(definition);
        }

        private void setInstallAlreadyDone(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                                           boolean installAlreadyDone) {
            if (!installAlreadyDone) {
                installsDone.remove(definition);
                return;
            }
            installsDone.add(definition);
            if (!isRegistered(definition)) {
                // Unregistered meanwhile, which forgot its values before this one came
                installsDone.remove(definition);
            }
        }

        private boolean isRegistered(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
            return servers.getServerDefinition(definition.getId()) == definition;
        }

        /**
         * Forgets the values of the given language server, which was unregistered.
         */
        void forget(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
            inputValues.remove(definition);
            installsDone.remove(definition);
            keptOfGone.remove(GoneServer.of(definition));
        }

        /**
         * Keeps the values of the given language server, which was unregistered as its folder is gone, by its id and its
         * folder.
         */
        void keep(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
            var values = inputValues.remove(definition);
            boolean installDone = installsDone.remove(definition);
            var environment = environmentOf(definition);
            if (values != null || installDone || !environment.equals(EnvironmentVariablesData.DEFAULT)) {
                keptOfGone.put(GoneServer.of(definition), new KeptValues(values != null ? values : Map.of(),
                        installDone ? LocalCommand.of(definition) : null, environment));
            } else {
                keptOfGone.remove(GoneServer.of(definition));
            }
        }

        /**
         * Gives the given language server, which was just registered, the values kept for its id and its folder: its
         * environment, the values of its inputs, and its installed flag, which goes with the command and the transport which it used,
         * those of its folder or those which an installer set on this machine only. It takes the flag if its folder has
         * that command and that transport now, or, for those of an installer, still has those which it had then, with
         * which it takes them back. A folder which has others, as one of another branch, doesn't get the flag, and the
         * installer runs again; its inputs get their values all the same.
         *
         * @return the values of its inputs.
         */
        @NotNull
        Map<String, String> giveBack(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
            var kept = keptOfGone.remove(GoneServer.of(definition));
            if (kept == null) {
                return Map.of();
            }
            setEnvironment(definition, kept.environment());
            if (!kept.inputValues().isEmpty()) {
                inputValues.put(definition, kept.inputValues());
            }
            if (kept.installedWith() != null && kept.installedWith().giveBack(definition)) {
                installsDone.add(definition);
            }
            return kept.inputValues();
        }

        /**
         * Takes the values which the workspace of the project kept, as those of language servers whose folders were
         * gone, which a language server of their id and folder takes as it registers.
         *
         * @param saved the values which the workspace kept.
         */
        void load(@NotNull List<ServerValues> saved) {
            for (var values : saved) {
                var installed = values.installed();
                var ofFolder = values.ofFolderWhenInstalled();
                keptOfGone.put(new GoneServer(values.id, values.folder), new KeptValues(values.inputs(),
                        installed != null && ofFolder != null ? new LocalCommand(installed, ofFolder) : null,
                        values.environment()));
            }
        }

        @Override
        public @NotNull List<ServerValues> valuesToSave() {
            // With the language servers and what was kept of those whose folders are gone as a registration leaves them,
            // rather than one which a save on another thread would see between the two
            return servers.withServerDefinitions(this::valuesToSave);
        }

        /**
         * Returns the values of this machine of the given language servers, by the folders which they have now, and
         * those of the language servers whose folders were gone: none of a language server which has none.
         *
         * @param registered the language servers of the project.
         * @return the values to save.
         */
        @NotNull List<ServerValues> valuesToSave(
                @NotNull Collection<ProjectUserDefinedLanguageServerDefinition> registered) {
            var saved = new ArrayList<ServerValues>();
            var registeredKeys = new HashSet<GoneServer>();
            for (var definition : registered) {
                registeredKeys.add(GoneServer.of(definition));
                var values = ServerValues.of(definition.getId(), GoneServer.folderNameOf(definition))
                        .withEnvironment(environmentOf(definition))
                        .withInputs(getInputValues(definition));
                if (isInstallAlreadyDone(definition)) {
                    var command = LocalCommand.of(definition);
                    values.withInstalled(command.installed(), command.ofFolder());
                }
                if (!values.isEmpty()) {
                    saved.add(values);
                }
            }
            keptOfGone.forEach((gone, kept) -> {
                if (registeredKeys.contains(gone)) {
                    // A language server which has this id and folder since, as once a folder which was renamed came
                    // back under its name in place, has its own values, even none, which these mustn't replace at the
                    // next load
                    return;
                }
                var values = ServerValues.of(gone.serverId(), gone.folder())
                        .withEnvironment(kept.environment())
                        .withInputs(kept.inputValues());
                if (kept.installedWith() != null) {
                    values.withInstalled(kept.installedWith().installed(), kept.installedWith().ofFolder());
                }
                if (!values.isEmpty()) {
                    saved.add(values);
                }
            });
            return saved;
        }

        /**
         * Returns the values of the given language server only, which a task of it reads and sets by its id: none once
         * it is no longer registered.
         */
        @NotNull ServerLocalValues of(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
            return new ServerLocalValues() {
                @Override
                public @NotNull Map<String, String> getInputValues(@NotNull String serverId) {
                    return isOf(serverId) ? InMemoryLocalValues.this.getInputValues(definition) : Map.of();
                }

                @Override
                public void setInputValues(@NotNull String serverId, @NotNull Map<String, String> values) {
                    if (isOf(serverId)) {
                        InMemoryLocalValues.this.setInputValues(definition, values);
                    }
                }

                @Override
                public boolean isInstallAlreadyDone(@NotNull String serverId) {
                    return isOf(serverId) && InMemoryLocalValues.this.isInstallAlreadyDone(definition);
                }

                @Override
                public void setInstallAlreadyDone(@NotNull String serverId, boolean installAlreadyDone) {
                    if (isOf(serverId)) {
                        InMemoryLocalValues.this.setInstallAlreadyDone(definition, installAlreadyDone);
                    }
                }

                private boolean isOf(@NotNull String serverId) {
                    return serverId.equals(definition.getId()) && isRegistered(definition);
                }
            };
        }
    }

    /**
     * A language server whose folder was gone, by its id and the name of its folder in {@code .lsp4ij/lsp}.
     */
    private record GoneServer(@NotNull String serverId, @NotNull String folder) {

        static @NotNull GoneServer of(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
            return new GoneServer(definition.getId(), folderNameOf(definition));
        }

        static @NotNull String folderNameOf(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
            return String.valueOf(definition.getFolder().getFileName());
        }
    }

    /**
     * The values of this machine of a language server whose folder was gone.
     *
     * @param inputValues   the values of its inputs.
     * @param installedWith the command and the transport which its installed flag goes with, or null if it hadn't the
     *                      flag.
     * @param environment   its environment variables, and whether it includes those of the system.
     */
    private record KeptValues(@NotNull Map<String, String> inputValues,
                              @Nullable LocalCommand installedWith,
                              @NotNull EnvironmentVariablesData environment) {
    }

    /**
     * The command and the transport which a language server used, which its installed flag goes with: those of its
     * folder, as those which an installer wrote there, or those which an installer set on this machine only, as ones
     * which need another transport than the one of its folder, which a write of the folder doesn't take; and those of
     * its folder then.
     *
     * @param installed the command and the transport which the language server used.
     * @param ofFolder  those of the folder.
     */
    private record LocalCommand(@NotNull CommandLineAndTransport installed,
                                @NotNull CommandLineAndTransport ofFolder) {

        /**
         * Returns the command and the transport which the given language server uses, with those of its folder.
         */
        static @NotNull LocalCommand of(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
            // Under the lock which an installer takes to set them, so that they go together with the model
            synchronized (definition) {
                var model = definition.getModel();
                return new LocalCommand(definition.getCommandLineAndTransport(),
                        new CommandLineAndTransport(model.command(), model.transport()));
            }
        }

        /**
         * Gives the given language server, which was just registered with the id and the folder of the one which had
         * them, the command and the transport which the installer set on this machine only, if its folder has those
         * which it had then, as after a checkout of another branch and back.
         *
         * @return true if the language server uses the command and the transport which its installed flag goes with:
         * those of its folder, which has them now, or those which it was given; false if its folder has others.
         */
        boolean giveBack(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
            synchronized (definition) {
                var model = definition.getModel();
                var ofFolderNow = new CommandLineAndTransport(model.command(), model.transport());
                if (ofFolderNow.equals(installed)) {
                    return true;
                }
                if (!ofFolderNow.equals(ofFolder)) {
                    return false;
                }
                definition.setCommandLine(installed.commandLine());
                definition.setTransport(installed.transport());
                return true;
            }
        }
    }
}
