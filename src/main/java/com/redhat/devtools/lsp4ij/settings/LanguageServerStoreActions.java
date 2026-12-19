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
package com.redhat.devtools.lsp4ij.settings;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.text.StringUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerStore;
import com.redhat.devtools.lsp4ij.project.FolderWriteFailure;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServerModel;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServers;
import com.redhat.devtools.lsp4ij.project.ProjectServerPathCodec;
import com.redhat.devtools.lsp4ij.project.ProjectServersLoader;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.project.StoredInRow;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettings.LanguageServerDefinitionSettings;
import com.redhat.devtools.lsp4ij.settings.ui.ServerMappingsPanel;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Moves and copies a user-defined language server between the settings of the IDE and the project, which shares it in
 * {@code .lsp4ij/lsp}, and removes one of the project with its folder, as the context menu of the Language Servers
 * settings does (G21 of #2588). The language server keeps its id, so that what the IDE keeps of it by its id, as its
 * enablement and its settings of the project, goes on matching it. Each runs at once, as Add and Remove do, and asks
 * first when the change reaches others: a folder of the project which is removed is removed for everybody who uses the
 * project once the change is committed, and a language server of the IDE which is moved is gone from the other
 * projects.
 */
final class LanguageServerStoreActions {

    private LanguageServerStoreActions() {
    }

    /**
     * Copies the given language server of the IDE to the project, with its id, its configurations of all projects,
     * and the values of its inputs on this machine, but not its environment, which a project doesn't share, which the
     * user is asked about first if the copy runs with another one: its environment variables, and that it doesn't
     * include the system environment variables. The language server of the project replaces it in this project, and
     * the other projects keep it.
     *
     * @return the language server of the project, or null if it wasn't created, as the user cancelled, or its folder
     * couldn't be written, which the user is told.
     */
    static @Nullable ProjectUserDefinedLanguageServerDefinition copyToProject(
            @NotNull Project project,
            @NotNull UserDefinedLanguageServerDefinition ideServer) {
        String environment = environmentNotKept(ideServer);
        if (environment != null
                && Messages.showOkCancelDialog(project, environment,
                LanguageServerBundle.message("language.server.action.copy.to.project"),
                LanguageServerBundle.message("language.server.action.copy.to.project.ok"),
                Messages.getCancelButton(), Messages.getQuestionIcon()) != Messages.OK) {
            return null;
        }
        return createInProject(project, ideServer);
    }

    /**
     * Moves the given language server of the IDE to the project, once the user confirmed that the other projects lose
     * it: it is copied, as {@link #copyToProject} does, and then removed from the IDE, also once a listener of the
     * registration of the copy cancelled what it does, which keeps the copy, before the cancellation goes on up.
     *
     * @return the language server of the project, or null if it wasn't moved.
     */
    static @Nullable ProjectUserDefinedLanguageServerDefinition moveToProject(
            @NotNull Project project,
            @NotNull UserDefinedLanguageServerDefinition ideServer) {
        String name = ideServer.getDisplayName();
        String message = LanguageServerBundle.message("language.server.action.move.to.project.confirm", name);
        String environment = environmentNotKept(ideServer);
        if (environment != null) {
            message += "\n\n" + environment;
        }
        if (Messages.showOkCancelDialog(project, message,
                LanguageServerBundle.message("language.server.action.move.to.project"),
                LanguageServerBundle.message("language.server.action.move.to.project.ok"),
                Messages.getCancelButton(), Messages.getQuestionIcon()) != Messages.OK) {
            return null;
        }
        // None, as the action shows only for one which the project doesn't replace
        var before = ProjectLanguageServers.getInstance(project).getServerDefinition(ideServer.getId());
        ProjectUserDefinedLanguageServerDefinition created;
        try {
            created = createInProject(project, ideServer);
        } catch (RuntimeException e) {
            var after = ProjectLanguageServers.getInstance(project).getServerDefinition(ideServer.getId());
            if (after == null || after == before) {
                throw e;
            }
            // Registered, but a listener of its registration cancelled what it does: the copy stays, and the move goes
            // on, rather than become a copy
            RuntimeException failure = e;
            try {
                LanguageServersRegistry.getInstance().removeServerDefinition(project, ideServer);
            } catch (RuntimeException removeFailure) {
                failure = ProjectServersLoader.withFailure(failure, removeFailure);
            }
            throw failure;
        }
        if (created != null) {
            LanguageServersRegistry.getInstance().removeServerDefinition(project, ideServer);
        }
        return created;
    }

    /**
     * Returns what the copy in the project of the given language server of the IDE doesn't keep of its environment,
     * which a project doesn't share, for the user to confirm: its environment variables, of which the copy has none,
     * and that it doesn't include the system environment variables, which the copy includes; or null if the copy runs
     * with the environment of the language server of the IDE.
     */
    private static @Nullable String environmentNotKept(@NotNull UserDefinedLanguageServerDefinition ideServer) {
        String name = ideServer.getDisplayName();
        List<String> notKept = new ArrayList<>(2);
        if (!ideServer.getUserEnvironmentVariables().isEmpty()) {
            notKept.add(LanguageServerBundle.message("language.server.action.copy.to.project.environment", name));
        }
        if (!ideServer.isIncludeSystemEnvironmentVariables()) {
            notKept.add(LanguageServerBundle.message("language.server.action.copy.to.project.system.environment",
                    name));
        }
        return notKept.isEmpty() ? null : String.join(" ", notKept);
    }

    /**
     * Moves the given language server of the project to the IDE, once the user confirmed that its folder is removed
     * for everybody who uses the project, and chose to replace the language server of the IDE which has its id, if
     * any: the folder is deleted first, and nothing changes in the IDE until it is, so that a folder which can't be
     * deleted, as one with unsaved changes, or one which changed since the language server was loaded from it, whose
     * values the IDE would otherwise get from before the change, leaves both as they were, which the user is told. A
     * language server of the IDE with its id, its configurations, the command and the transport which it uses on this
     * machine, and the values of its inputs on this machine is added then, also once a listener of the deletion of
     * its folder, or of the removal of the language server of the project, cancelled what it does. A folder which a
     * pull deleted while the Settings showed leaves nothing to delete, and the move completes; one which a pull
     * renamed leaves both as they were, which the user is told. One whose id a language server of a plugin has can't
     * move, which the user is told.
     *
     * @return the language server of the IDE, or null if the user cancelled, or it couldn't move.
     */
    static @Nullable UserDefinedLanguageServerDefinition moveToIde(
            @NotNull Project project,
            @NotNull ProjectUserDefinedLanguageServerDefinition projectServer) {
        String name = projectServer.getDisplayName();
        String folder = StoredInRow.folderText(project, projectServer.getFolder());
        String title = LanguageServerBundle.message("language.server.action.move.to.ide");
        if (Messages.showOkCancelDialog(project,
                LanguageServerBundle.message("language.server.action.move.to.ide.confirm", name, folder),
                title,
                LanguageServerBundle.message("language.server.action.move.to.ide.ok"),
                Messages.getCancelButton(), Messages.getQuestionIcon()) != Messages.OK) {
            return null;
        }
        var registry = LanguageServersRegistry.getInstance();
        String serverId = projectServer.getId();
        var existing = registry.getServerDefinition(serverId);
        if (existing != null) {
            if (!(existing instanceof UserDefinedLanguageServerDefinition)) {
                // A language server of a plugin, which refused one of the project with its id, and refuses one of the
                // IDE too
                showFailure(project, LanguageServerBundle.message("language.server.action.move.to.ide.plugin", name,
                        existing.getDisplayName()), title);
                return null;
            }
            if (Messages.showOkCancelDialog(project,
                    LanguageServerBundle.message("language.server.action.move.to.ide.replace.confirm", name,
                            existing.getDisplayName()),
                    title,
                    LanguageServerBundle.message("language.server.action.move.to.ide.replace"),
                    Messages.getCancelButton(), Messages.getWarningIcon()) != Messages.OK) {
                return null;
            }
        }
        var model = projectServer.getModel();
        // The revision of the folder which the model was made from: the folder isn't deleted if it changed since, as by
        // a pull, which loads once the modal Settings dialog closes, rather than delete the change and give the IDE the
        // values from before it
        var revision = projectServer.getRevision();
        var store = projectServer.getStore();
        // As the project has them, before the folder is removed, which unregisters the language server and forgets them
        var projectConfigurations = store.getConfigurations().getLanguageServerSettings(serverId);
        var configurations = projectConfigurations != null ? projectConfigurations.copy() : null;
        // The command and the transport which the language server uses on this machine, as an installer set them,
        // together, under the lock of the language server, which it takes to set them, as a start reads them: never the
        // command of one with the transport of the other
        String commandLine;
        UserDefinedTransport transport;
        synchronized (projectServer) {
            commandLine = projectServer.getCommandLine();
            transport = projectServer.getTransport();
        }
        var ideServer = new UserDefinedLanguageServerDefinition(serverId, model.templateId(), name, model.url(), "",
                StringUtil.notNullize(commandLine), model.workingDir(), Map.of(), true,
                configurations != null ? configurations.getConfigurationContent() : model.configuration(),
                configurations != null ? configurations.isExpandConfiguration() : model.expandConfiguration(),
                configurations != null ? configurations.getConfigurationSchemaContent() : model.configurationSchema(),
                configurations != null ? configurations.getInitializationOptionsContent() : model.initializationOptions(),
                configurations != null ? configurations.getExperimentalContent() : model.experimental(),
                model.clientConfiguration(), model.installerConfiguration(),
                StringUtil.notNullize(model.workspaceFolderStrategyConfiguration()));
        ideServer.setTransport(transport);
        ideServer.setInputs(model.inputs());
        ideServer.setInputValues(store.localValuesOf(projectServer).getInputValues(serverId));
        ideServer.setTemplateBase(model.templateBase());
        ideServer.setIgnoredTemplateVersion(model.ignoredTemplateVersion());
        // With the mappings of a language or a file type which this IDE doesn't have, which its settings keep, in the
        // order of the tables of its page, which isn't modified then
        var mappings = ServerMappingsPanel.inTableOrder(
                Stream.concat(model.mappings().stream(), model.unresolvedMappings().stream()).toList());
        var servers = ProjectLanguageServers.getInstance(project);
        FolderWriteFailure failure;
        try {
            failure = servers.remove(projectServer, revision);
        } catch (RuntimeException e) {
            if (Files.exists(projectServer.getFolder(), LinkOption.NOFOLLOW_LINKS)) {
                // Nothing is lost while the folder is there, which the project loads again
                throw e;
            }
            // Its folder is deleted, but a listener of the deletion, or of the removal, cancelled what it does: the IDE
            // gets it all the same, before the cancellation goes on up, rather than neither keeping it, and an error of
            // its add goes first, which the cancellation would hide
            RuntimeException cancelled = e;
            try {
                addToIde(project, ideServer, existing, mappings, configurations);
            } catch (RuntimeException addFailure) {
                cancelled = ProjectServersLoader.withFailure(cancelled, addFailure);
            }
            throw cancelled;
        }
        if (failure != null) {
            String message;
            if (!failure.notPutBack().isEmpty()) {
                message = LanguageServerBundle.message("language.server.action.move.to.ide.partly", name, folder,
                        failure.withoutNotPutBack().reason(folder), String.join(", ", failure.notPutBack()));
            } else if (failure.kind() == FolderWriteFailure.Kind.CHANGED) {
                // A change which a load gives the language server once the modal Settings dialog closes, not before:
                // the user moves it again then
                message = LanguageServerBundle.message("language.server.action.move.to.ide.changed", name, folder);
            } else if (failure.kind() == FolderWriteFailure.Kind.RENAMED) {
                // A pull which renamed the folder, which the language server takes once the modal Settings dialog
                // closes: the user moves it again then
                message = LanguageServerBundle.message("language.server.action.move.to.ide.renamed", name, folder,
                        failure.detail());
            } else {
                message = LanguageServerBundle.message("language.server.action.move.to.ide.failed", name, folder,
                        failure.reason(folder));
            }
            showFailure(project, message, title);
            return null;
        }
        addToIde(project, ideServer, existing, mappings, configurations);
        return ideServer;
    }

    /**
     * Adds the given language server to the IDE, as Move to IDE does once the folder of the language server of the
     * project is deleted, in place of the given one of the IDE of its id, if any, with the given mappings, also those
     * which this IDE doesn't resolve, and the given configurations of the project.
     */
    private static void addToIde(@NotNull Project project,
                                 @NotNull UserDefinedLanguageServerDefinition ideServer,
                                 @Nullable LanguageServerDefinition existing,
                                 @NotNull List<ServerMappingSettings> mappings,
                                 @Nullable LanguageServerDefinitionSettings configurations) {
        var registry = LanguageServersRegistry.getInstance();
        String serverId = ideServer.getId();
        if (existing != null) {
            registry.removeServerDefinition(project, existing);
        }
        registry.addServerDefinition(project, ideServer, mappings);
        var settings = UserDefinedLanguageServerStore.ide().getItemSettings(serverId);
        if (settings != null) {
            // The registration stores the mappings which this IDE resolves only, as the language server takes them
            settings.setMappings(mappings);
        }
        if (configurations != null) {
            if (configurations.getConfigurationContent() == null) {
                // An update keeps a null configuration, and clears an empty one: the project has no settings.json,
                // and the language server has no configuration, rather than the one which the IDE kept
                configurations.setConfigurationContent("");
            }
            // Over those which the IDE kept of a language server of this id, as one moved to the project before
            GlobalLanguageServerSettings.getInstance().updateSettings(serverId, configurations, true);
        }
    }

    /**
     * Removes the given language server of the project, once the user confirmed that its folder is removed for
     * everybody who uses the project: the folder is deleted, and the language server is unregistered, as
     * {@link ProjectLanguageServers#remove} does. If the folder can't be deleted, the user is told why, and the
     * language server stays, and which of its files were deleted already, if the deletion stopped part of the way.
     *
     * @return true if it was removed.
     */
    static boolean removeFromProject(@NotNull Project project,
                                     @NotNull ProjectUserDefinedLanguageServerDefinition projectServer) {
        String name = projectServer.getDisplayName();
        String folder = StoredInRow.folderText(project, projectServer.getFolder());
        String title = LanguageServerBundle.message("language.server.action.remove.from.project");
        if (Messages.showOkCancelDialog(project,
                LanguageServerBundle.message("language.server.action.remove.from.project.confirm", name, folder),
                title,
                LanguageServerBundle.message("language.server.action.remove.from.project.ok"),
                Messages.getCancelButton(), Messages.getWarningIcon()) != Messages.OK) {
            return false;
        }
        var failure = ProjectLanguageServers.getInstance(project).remove(projectServer);
        if (failure != null) {
            showFailure(project, failure.notPutBack().isEmpty()
                    ? LanguageServerBundle.message("language.server.action.remove.from.project.failed", name, folder,
                    failure.reason(folder))
                    : LanguageServerBundle.message("language.server.action.remove.from.project.partly", name, folder,
                    failure.withoutNotPutBack().reason(folder), String.join(", ", failure.notPutBack())), title);
            return false;
        }
        return true;
    }

    /**
     * Creates the language server of the project which copies the given language server of the IDE, with the values
     * of its inputs on this machine, or tells the user why it couldn't be created.
     */
    private static @Nullable ProjectUserDefinedLanguageServerDefinition createInProject(
            @NotNull Project project,
            @NotNull UserDefinedLanguageServerDefinition ideServer) {
        String serverId = ideServer.getId();
        var result = ProjectLanguageServers.getInstance(project).create(modelOf(project, ideServer),
                UserDefinedLanguageServerStore.ide().localValues().getInputValues(serverId));
        if (result.failure() != null) {
            showFailure(project, LanguageServerBundle.message("language.server.action.copy.to.project.failed",
                    ideServer.getDisplayName(), result.failure().reason(StoredInRow.folderText(project,
                            result.folder()))),
                    LanguageServerBundle.message("language.server.action.copy.to.project"));
            return null;
        }
        return result.definition();
    }

    /**
     * Returns the model of the folder of the given language server of the IDE in the given project: its values, with
     * the mappings which the settings of the IDE store, also those of a language or a file type which this IDE doesn't
     * have, and the configurations of all projects which the IDE keeps for it, which the folder shares as its own, with
     * the path macros which the storage of the IDE expanded as it loaded them, as the {@code $USER_HOME$} of a
     * template, so that the folder has them as the template and its base have them (#2588).
     */
    static @NotNull ProjectLanguageServerModel modelOf(@NotNull Project project,
                                                       @NotNull UserDefinedLanguageServerDefinition ideServer) {
        String serverId = ideServer.getId();
        var builder = ProjectLanguageServerModel.of(ideServer).toBuilder();
        var item = UserDefinedLanguageServerStore.ide().getItemSettings(serverId);
        if (item != null && item.getMappings() != null) {
            builder.mappings(item.getMappings());
        }
        var configurations = GlobalLanguageServerSettings.getInstance().getLanguageServerSettings(serverId);
        if (configurations != null) {
            builder.configuration(configurations.getConfigurationContent())
                    .expandConfiguration(configurations.isExpandConfiguration())
                    .configurationSchema(configurations.getConfigurationSchemaContent())
                    .initializationOptions(configurations.getInitializationOptionsContent())
                    .experimental(configurations.getExperimentalContent());
        }
        return builder.build().withPathMacros(ProjectServerPathCodec.of(project));
    }

    private static void showFailure(@NotNull Project project, @NotNull String message, @NotNull String title) {
        Messages.showErrorDialog(project, FolderWriteFailure.asSentence(message), title);
    }
}
