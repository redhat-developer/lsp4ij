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
     * Forgets the values of the given language server which belong to this machine, as it was unregistered.
     *
     * @param serverId the id of the language server.
     */
    void forgetLocalValues(@NotNull String serverId) {
        localValues.forget(serverId);
    }

    /**
     * Returns the settings of the given language server: those of its model, with the command and the transport which
     * it uses, which an installer may have set without its folder, as when the folder couldn't be written, or needed
     * another transport than the one of the folder. The settings page shows those, and an Apply which leaves them as
     * they are keeps them, rather than taking the command of the folder for a change.
     *
     * @param definition the language server.
     * @return the settings of the language server.
     */
    static @NotNull UserDefinedLanguageServerItemSettings toItemSettings(
            @NotNull ProjectUserDefinedLanguageServerDefinition definition) {
        // Under the lock which the installer takes to set them, so that the command and the transport go together
        synchronized (definition) {
            var settings = toItemSettings(definition.getModel());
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
     * the project doesn't have gets none, as from the store of the IDE.
     */
    private final class InMemoryLocalValues implements ServerLocalValues {

        private final Map<String, Map<String, String>> inputValues = new ConcurrentHashMap<>();
        private final Set<String> installsDone = ConcurrentHashMap.newKeySet();

        @Override
        public @NotNull Map<String, String> getInputValues(@NotNull String serverId) {
            return inputValues.getOrDefault(serverId, Map.of());
        }

        @Override
        public void setInputValues(@NotNull String serverId, @NotNull Map<String, String> values) {
            if (values.isEmpty() || servers.getServerDefinition(serverId) == null) {
                inputValues.remove(serverId);
            } else {
                inputValues.put(serverId, Map.copyOf(values));
            }
        }

        /**
         * Forgets the values of the given language server, which was unregistered.
         */
        void forget(@NotNull String serverId) {
            inputValues.remove(serverId);
            installsDone.remove(serverId);
        }

        @Override
        public boolean isInstallAlreadyDone(@NotNull String serverId) {
            return installsDone.contains(serverId);
        }

        @Override
        public void setInstallAlreadyDone(@NotNull String serverId, boolean installAlreadyDone) {
            if (installAlreadyDone && servers.getServerDefinition(serverId) != null) {
                installsDone.add(serverId);
            } else {
                installsDone.remove(serverId);
            }
        }
    }
}
