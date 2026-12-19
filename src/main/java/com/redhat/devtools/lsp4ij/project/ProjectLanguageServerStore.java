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
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition.CommandLineAndTransport;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The store of the language servers which a project shares in {@code .lsp4ij/lsp/} (#2588): their folders keep their
 * settings, which {@link ProjectLanguageServers} writes, and {@link ProjectServerConfigurations} their configurations.
 * The values which belong to this machine, the values of the inputs of a command and whether its installer ran, are kept
 * in memory for the session of the IDE, until #2588 part D keeps them in the workspace of the project: the installer of
 * a language server which a teammate shared checks it once in each session, and installs it if the check fails.
 */
@ApiStatus.Internal
public final class ProjectLanguageServerStore implements UserDefinedLanguageServerStore {

    private final @NotNull ProjectLanguageServers servers;
    private final @NotNull InMemoryLocalValues localValues = new InMemoryLocalValues();

    ProjectLanguageServerStore(@NotNull ProjectLanguageServers servers) {
        this.servers = servers;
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
            return settings;
        }
    }

    /**
     * Returns the settings of the given model, as the settings of the IDE would store the language server, without
     * environment variables, which a project doesn't share until #2588 part D.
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
     * The values of the language servers of the project which belong to this machine, in memory for the session of the
     * IDE (#2588, Q2), which never reach the folders of the project nor the settings of the IDE. A language server which
     * the project doesn't have gets none, as from the store of the IDE. They are kept by the registration of the
     * language server, not by its id: one registered with the id of another which was unregistered has none of the
     * values of that one, also those which a task of that one, as its installer, set after it was unregistered. Those of
     * a language server which a load of {@code .lsp4ij} unregistered as its folder was gone, as by a checkout of another
     * branch, are kept for the session, by its id and its folder, until a language server of that id and folder
     * registers, as once the branch is checked out again, which takes them.
     */
    private final class InMemoryLocalValues implements ServerLocalValues {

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
            if (values != null || installDone) {
                keptOfGone.put(GoneServer.of(definition), new KeptValues(values != null ? values : Map.of(),
                        installDone ? LocalCommand.of(definition) : null));
            } else {
                keptOfGone.remove(GoneServer.of(definition));
            }
        }

        /**
         * Gives the given language server, which was just registered, the values kept for its id and its folder: the
         * values of its inputs, and its installed flag, which goes with the command and the transport which it used,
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
            if (!kept.inputValues().isEmpty()) {
                inputValues.put(definition, kept.inputValues());
            }
            if (kept.installedWith() != null && kept.installedWith().giveBack(definition)) {
                installsDone.add(definition);
            }
            return kept.inputValues();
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
     * A language server whose folder was gone, by its id and its folder.
     */
    private record GoneServer(@NotNull String serverId, @NotNull Path folder) {

        static @NotNull GoneServer of(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
            return new GoneServer(definition.getId(), definition.getFolder());
        }
    }

    /**
     * The values of this machine of a language server whose folder was gone.
     *
     * @param inputValues   the values of its inputs.
     * @param installedWith the command and the transport which its installed flag goes with, or null if it hadn't the
     *                      flag.
     */
    private record KeptValues(@NotNull Map<String, String> inputValues,
                              @Nullable LocalCommand installedWith) {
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
