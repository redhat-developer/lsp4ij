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
package com.redhat.devtools.lsp4ij.dap.settings;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.text.StringUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.project.FolderWriteFailure;
import com.redhat.devtools.lsp4ij.project.ProjectDebugAdapterModel;
import com.redhat.devtools.lsp4ij.project.ProjectDebugAdapters;
import com.redhat.devtools.lsp4ij.project.ProjectServerPathCodec;
import com.redhat.devtools.lsp4ij.project.ProjectServersLoader;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.project.StoredInRow;
import com.redhat.devtools.lsp4ij.settings.ui.ServerMappingsPanel;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Moves and copies a user-defined debug adapter between the settings of the IDE and the project, which shares it in
 * {@code .lsp4ij/dap}, and removes one of the project with its folder, as the context menu of the Debug Adapter
 * Protocol settings does (G21 of #2588), as for a language server. The debug adapter keeps its id, so that the run
 * configurations which refer to it go on finding it, and its debug configurations keep theirs, which they select. Each
 * runs at once, as Add and Remove do, and asks first when the change reaches others: a folder of the project which is
 * removed is removed for everybody who uses the project once the change is committed, and a debug adapter of the IDE
 * which is moved is gone from the other projects.
 */
final class DebugAdapterStoreActions {

    private DebugAdapterStoreActions() {
    }

    /**
     * Copies the given debug adapter of the IDE to the project, with its id and its debug configurations, but not its
     * environment, which a project doesn't share, which the user is asked about first if the copy runs with another
     * one: its environment variables, and that it doesn't include the system environment variables. The debug adapter
     * of the project replaces it in this project, and the other projects keep it.
     *
     * @return the debug adapter of the project, or null if it wasn't created, as the user cancelled, or its folder
     * couldn't be written, which the user is told.
     */
    static @Nullable ProjectUserDefinedDebugAdapterServerDefinition copyToProject(
            @NotNull Project project,
            @NotNull UserDefinedDebugAdapterServerDefinition ideAdapter) {
        String environment = environmentNotKept(ideAdapter);
        if (environment != null
                && Messages.showOkCancelDialog(project, environment,
                LanguageServerBundle.message("language.server.action.copy.to.project"),
                LanguageServerBundle.message("language.server.action.copy.to.project.ok"),
                Messages.getCancelButton(), Messages.getQuestionIcon()) != Messages.OK) {
            return null;
        }
        return createInProject(project, ideAdapter);
    }

    /**
     * Moves the given debug adapter of the IDE to the project, once the user confirmed that the other projects lose
     * it: it is copied, as {@link #copyToProject} does, and then removed from the IDE, also once a listener of the
     * registration of the copy cancelled what it does, which keeps the copy, before the cancellation goes on up.
     *
     * @return the debug adapter of the project, or null if it wasn't moved.
     */
    static @Nullable ProjectUserDefinedDebugAdapterServerDefinition moveToProject(
            @NotNull Project project,
            @NotNull UserDefinedDebugAdapterServerDefinition ideAdapter) {
        String name = ideAdapter.getDisplayName();
        String message = DAPBundle.message("debug.adapter.action.move.to.project.confirm", name);
        String environment = environmentNotKept(ideAdapter);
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
        var before = ProjectDebugAdapters.getInstance(project).getDebugAdapterServer(ideAdapter.getId());
        ProjectUserDefinedDebugAdapterServerDefinition created;
        try {
            created = createInProject(project, ideAdapter);
        } catch (RuntimeException e) {
            var after = ProjectDebugAdapters.getInstance(project).getDebugAdapterServer(ideAdapter.getId());
            if (after == null || after == before) {
                throw e;
            }
            // Registered, but a listener of its registration cancelled what it does: the copy stays, and the move goes
            // on, rather than become a copy
            RuntimeException failure = e;
            try {
                DebugAdapterManager.getInstance().removeDebugAdapterServer(ideAdapter);
            } catch (RuntimeException removeFailure) {
                failure = ProjectServersLoader.withFailure(failure, removeFailure);
            }
            throw failure;
        }
        if (created != null) {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(ideAdapter);
        }
        return created;
    }

    /**
     * Returns what the copy in the project of the given debug adapter of the IDE doesn't keep of its environment, which
     * a project doesn't share, for the user to confirm: its environment variables, of which the copy has none, and
     * that it doesn't include the system environment variables, which the copy includes; or null if the copy runs with
     * the environment of the debug adapter of the IDE.
     */
    private static @Nullable String environmentNotKept(@NotNull UserDefinedDebugAdapterServerDefinition ideAdapter) {
        String name = ideAdapter.getDisplayName();
        List<String> notKept = new ArrayList<>(2);
        if (!ideAdapter.getUserEnvironmentVariables().isEmpty()) {
            notKept.add(LanguageServerBundle.message("language.server.action.copy.to.project.environment", name));
        }
        if (!ideAdapter.isIncludeSystemEnvironmentVariables()) {
            notKept.add(LanguageServerBundle.message("language.server.action.copy.to.project.system.environment",
                    name));
        }
        return notKept.isEmpty() ? null : String.join(" ", notKept);
    }

    /**
     * Moves the given debug adapter of the project to the IDE, once the user confirmed that its folder is removed for
     * everybody who uses the project, and chose to replace the debug adapter of the IDE which has its id, if any: the
     * folder is deleted first, and nothing changes in the IDE until it is, so that a folder which can't be deleted, as
     * one with unsaved changes, or one which changed since the debug adapter was loaded from it, whose values the IDE
     * would otherwise get from before the change, leaves both as they were, which the user is told. A debug adapter of
     * the IDE with its id, its debug configurations of their ids, which the run configurations keep, and the command
     * which it runs on this machine is added then, also once a listener of the removal of the debug adapter of the
     * project cancelled what it does. When it replaces the debug adapter of the IDE which it is a copy of, the debug
     * configurations which the copy gave new ids take back the ids of the IDE, which the run configurations of other
     * projects still select, and those of this project take them back too; so does a copy of one which Move to Project
     * removed from the IDE, in the same session of the IDE. A folder which a pull deleted while the Settings showed
     * leaves nothing to delete, and the move completes; one which a pull renamed leaves both as they were, which the
     * user is told. One whose id a debug adapter of a plugin has can't move, which the user is told.
     *
     * @return the debug adapter of the IDE, or null if the user cancelled, or it couldn't move.
     */
    static @Nullable UserDefinedDebugAdapterServerDefinition moveToIde(
            @NotNull Project project,
            @NotNull ProjectUserDefinedDebugAdapterServerDefinition projectAdapter) {
        String name = projectAdapter.getDisplayName();
        String folder = StoredInRow.folderText(project, projectAdapter.getFolder());
        String title = LanguageServerBundle.message("language.server.action.move.to.ide");
        if (Messages.showOkCancelDialog(project,
                LanguageServerBundle.message("language.server.action.move.to.ide.confirm", name, folder),
                title,
                LanguageServerBundle.message("language.server.action.move.to.ide.ok"),
                Messages.getCancelButton(), Messages.getQuestionIcon()) != Messages.OK) {
            return null;
        }
        var manager = DebugAdapterManager.getInstance();
        String serverId = projectAdapter.getId();
        var existing = manager.getDebugAdapterServerById(serverId);
        if (existing != null) {
            if (!(existing instanceof UserDefinedDebugAdapterServerDefinition)) {
                // A debug adapter of a plugin, which refused one of the project with its id, and refuses one of the IDE
                // too
                showFailure(project, DAPBundle.message("debug.adapter.action.move.to.ide.plugin", name,
                        existing.getDisplayName()), title);
                return null;
            }
            if (Messages.showOkCancelDialog(project,
                    DAPBundle.message("debug.adapter.action.move.to.ide.replace.confirm", name,
                            existing.getDisplayName()),
                    title,
                    LanguageServerBundle.message("language.server.action.move.to.ide.replace"),
                    Messages.getCancelButton(), Messages.getWarningIcon()) != Messages.OK) {
                return null;
            }
        }
        var adapters = ProjectDebugAdapters.getInstance(project);
        // The debug configurations which a copy of the debug adapter of the IDE gave new ids take back those of the
        // IDE, which the run configurations of other projects still select, also once Move to Project removed it
        Map<DebugMode, Map<String, String>> idsOfTheIde = adapters.idsOfTheIde(projectAdapter, existing);
        // As the project has it, before the folder is removed, which unregisters it
        var ideAdapter = ideAdapterOf(projectAdapter, idsOfTheIde);
        // The revision of the folder which its model was made from: the folder isn't deleted if it changed since, as
        // by a pull, which loads once the modal Settings dialog closes, rather than delete the change and give the IDE
        // the values from before it
        var revision = projectAdapter.getRevision();
        // The run configurations of this project take back the ids of the IDE, and keep the others of the project,
        // which the debug adapter of the IDE has
        FolderWriteFailure failure;
        try {
            failure = adapters.remove(projectAdapter, !idsOfTheIde.isEmpty(), revision);
        } catch (RuntimeException e) {
            if (Files.exists(projectAdapter.getFolder(), LinkOption.NOFOLLOW_LINKS)) {
                // Nothing is lost while the folder is there, which the project loads again
                throw e;
            }
            // Its folder is deleted, but a listener of the deletion, or of the removal, cancelled what it does: the IDE
            // gets it all the same, before the cancellation goes on up, rather than neither keeping it, and an error of
            // its add goes first, which the cancellation would hide
            RuntimeException cancelled = e;
            try {
                addToIde(adapters, existing, ideAdapter, idsOfTheIde);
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
                // A change which a load gives the debug adapter once the modal Settings dialog closes, not before: the
                // user moves it again then
                message = LanguageServerBundle.message("language.server.action.move.to.ide.changed", name, folder);
            } else if (failure.kind() == FolderWriteFailure.Kind.RENAMED) {
                // A pull which renamed the folder, which the debug adapter takes once the modal Settings dialog closes:
                // the user moves it again then
                message = LanguageServerBundle.message("language.server.action.move.to.ide.renamed", name, folder,
                        failure.detail());
            } else {
                message = LanguageServerBundle.message("language.server.action.move.to.ide.failed", name, folder,
                        failure.reason(folder));
            }
            showFailure(project, message, title);
            return null;
        }
        addToIde(adapters, existing, ideAdapter, idsOfTheIde);
        return ideAdapter;
    }

    /**
     * Adds the given debug adapter to the IDE, as Move to IDE does once the folder of the debug adapter of the project
     * is deleted, in place of the given one of the IDE of its id, if any. Without one, as once Move to Project removed
     * the debug adapter of the IDE which the debug adapter of the project is a copy of, the run configurations of the
     * project, which the removal of the copy didn't rename, take back the given ids of the IDE, which its debug
     * configurations took back.
     */
    private static void addToIde(@NotNull ProjectDebugAdapters adapters,
                                 @Nullable DebugAdapterServerDefinition existing,
                                 @NotNull UserDefinedDebugAdapterServerDefinition ideAdapter,
                                 @NotNull Map<DebugMode, Map<String, String>> idsOfTheIde) {
        var manager = DebugAdapterManager.getInstance();
        if (existing != null) {
            manager.removeDebugAdapterServer(existing);
        }
        manager.addDebugAdapterServer(ideAdapter);
        if (existing == null) {
            adapters.renameRunConfigurationsToTheIde(ideAdapter, idsOfTheIde);
        }
    }

    /**
     * Removes the given debug adapter of the project, once the user confirmed that its folder is removed for everybody
     * who uses the project: the folder is deleted, and the debug adapter is unregistered, as
     * {@link ProjectDebugAdapters#remove} does. If the folder can't be deleted, the user is told why, and the debug
     * adapter stays, and which of its files were deleted already, if the deletion stopped part of the way.
     *
     * @return true if it was removed.
     */
    static boolean removeFromProject(@NotNull Project project,
                                     @NotNull ProjectUserDefinedDebugAdapterServerDefinition projectAdapter) {
        String name = projectAdapter.getDisplayName();
        String folder = StoredInRow.folderText(project, projectAdapter.getFolder());
        String title = LanguageServerBundle.message("language.server.action.remove.from.project");
        if (Messages.showOkCancelDialog(project,
                LanguageServerBundle.message("language.server.action.remove.from.project.confirm", name, folder),
                title,
                LanguageServerBundle.message("language.server.action.remove.from.project.ok"),
                Messages.getCancelButton(), Messages.getWarningIcon()) != Messages.OK) {
            return false;
        }
        var failure = ProjectDebugAdapters.getInstance(project).remove(projectAdapter);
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
     * Creates the debug adapter of the project which copies the given debug adapter of the IDE, or tells the user why
     * it couldn't be created. Its folder has the path macros which the storage of the IDE expanded as it loaded the
     * debug adapter, as the {@code $USER_HOME$} of the installer of a template, as the template and its base have them
     * (#2588).
     */
    private static @Nullable ProjectUserDefinedDebugAdapterServerDefinition createInProject(
            @NotNull Project project,
            @NotNull UserDefinedDebugAdapterServerDefinition ideAdapter) {
        var result = ProjectDebugAdapters.getInstance(project).create(
                ProjectDebugAdapterModel.of(ideAdapter).withPathMacros(ProjectServerPathCodec.of(project)));
        if (result.failure() != null) {
            showFailure(project, LanguageServerBundle.message("language.server.action.copy.to.project.failed",
                    ideAdapter.getDisplayName(), result.failure().reason(StoredInRow.folderText(project,
                            result.folder()))),
                    LanguageServerBundle.message("language.server.action.copy.to.project"));
            return null;
        }
        return result.definition();
    }

    /**
     * Returns the debug adapter of the IDE which has the values of the given debug adapter of the project: the command
     * and the transport which it runs with on this machine, as an installer set them, and the mappings of its folder,
     * also those of a language or a file type which this IDE doesn't have, which the settings of the IDE keep.
     */
    private static @NotNull UserDefinedDebugAdapterServerDefinition ideAdapterOf(
            @NotNull ProjectUserDefinedDebugAdapterServerDefinition projectAdapter,
            @NotNull Map<DebugMode, Map<String, String>> idsOfTheIde) {
        var model = projectAdapter.getModel();
        List<ServerMappingSettings> languageMappings = new ArrayList<>();
        List<ServerMappingSettings> fileTypeMappings = new ArrayList<>();
        // In the order of the tables of its page, which the settings of the IDE store them in, so that the page isn't
        // modified
        for (var mapping : ServerMappingsPanel.inTableOrder(
                Stream.concat(model.mappings().stream(), model.unresolvedMappings().stream()).toList())) {
            (StringUtil.isEmpty(mapping.getLanguage()) ? fileTypeMappings : languageMappings).add(mapping.copy());
        }
        // Together, under the lock which an installer takes to set them: never the command of one with the transport of
        // the other
        var launch = projectAdapter.getCommandLineAndTransport();
        var ideAdapter = new UserDefinedDebugAdapterServerDefinition(projectAdapter.getId(),
                projectAdapter.getDisplayName(), StringUtil.notNullize(launch.commandLine()),
                languageMappings, fileTypeMappings);
        ideAdapter.setUrl(model.url());
        ideAdapter.setTransport(launch.transport());
        ideAdapter.setConnectTimeout(model.connectTimeout());
        ideAdapter.setDebugServerReadyPattern(model.debugServerReadyPattern());
        // Copies of those of the folder, with their ids, which the run configurations select, or the ids of the IDE
        // which they took the place of, in a list which the settings page of the IDE may change
        ideAdapter.setLaunchConfigurations(model.launchConfigurations().stream()
                .map(configuration -> new LaunchConfiguration(
                        idsOfTheIde.getOrDefault(configuration.getType(), Map.of())
                                .getOrDefault(configuration.getId(), configuration.getId()),
                        configuration.getName(), configuration.getContent(), configuration.getType()))
                .collect(Collectors.toCollection(ArrayList::new)));
        ideAdapter.setAttachAddress(model.attachAddress());
        ideAdapter.setAttachPort(model.attachPort());
        ideAdapter.setAttachStartServer(model.attachStartServer());
        ideAdapter.setInstallerConfiguration(model.installerConfiguration());
        ideAdapter.setTemplateId(model.templateId());
        ideAdapter.setTemplateBase(model.templateBase());
        ideAdapter.setIgnoredTemplateVersion(model.ignoredTemplateVersion());
        return ideAdapter;
    }

    private static void showFailure(@NotNull Project project, @NotNull String message, @NotNull String title) {
        Messages.showErrorDialog(project, FolderWriteFailure.asSentence(message), title);
    }
}
