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

import com.intellij.ide.trustedProjects.TrustedProjects;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.concurrency.ThreadingAssertions;
import com.redhat.devtools.lsp4ij.LSPNotificationConstants;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry.UpdateServerDefinitionRequest;
import com.redhat.devtools.lsp4ij.installation.ServerInstallerBase;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener.LanguageServerAddedEvent;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener.LanguageServerChangedEvent;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener.LanguageServerRemovedEvent;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerFileAssociation;
import com.redhat.devtools.lsp4ij.server.definition.ServerMapping;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition.CommandLineAndTransport;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import com.redhat.devtools.lsp4ij.templates.TemplateUpdate;
import com.redhat.devtools.lsp4ij.templates.TemplateUpdates;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;

import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.CLIENT_SETTINGS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.EXPERIMENTAL_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.INITIALIZATION_OPTIONS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.SETTINGS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.SETTINGS_SCHEMA_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.WORKSPACE_FOLDER_SETTINGS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.templates.ServerMappingSettings.toServerMappings;
import static com.redhat.devtools.lsp4ij.templates.ServerTemplate.INSTALLER_FILE_NAME;

/**
 * The user-defined language servers which a project shares in its folders {@code .lsp4ij/lsp/<name>/} (#2588), which
 * serve the files of that project only. {@link LanguageServersRegistry} gives them with the language servers of the IDE
 * and of the plugins to the methods which take a project, as {@link LanguageServersRegistry#getServerDefinitions(Project)},
 * and the methods without a project give none of them.
 * <p>
 * A language server of the project with the id of a language server of the IDE replaces it in this project only: the
 * language server of the IDE is shadowed, and the other projects keep it. One with the id of a language server of a
 * plugin is refused, as the client and the features of that one are code, which a folder can't give.
 * <p>
 * The changes tell the listeners of this project only, with the events of {@link LanguageServerDefinitionListener},
 * which the listeners of {@link LanguageServersRegistry} don't get: a language server which is shadowed is removed in
 * this project, and added again once the language server of the project goes.
 */
@Service(Service.Level.PROJECT)
@ApiStatus.Internal
public final class ProjectLanguageServers implements Disposable {

    private static final Logger LOGGER = LoggerFactory.getLogger(ProjectLanguageServers.class);

    /**
     * The language servers of a project, by their id in the order of their registration, and the file associations of
     * each, also all together in that order, which a change replaces as a whole, so that a reader of any thread sees all
     * of one state. A reader which asks several questions of one operation asks them of one snapshot, so that it never
     * sees a language server of the IDE and the language server of the project which replaces it together.
     */
    @ApiStatus.Internal
    public static final class Snapshot {

        private static final Snapshot EMPTY = new Snapshot(Map.of(), Map.of());

        private final @NotNull Map<String, ProjectUserDefinedLanguageServerDefinition> byId;
        private final @NotNull Map<String, List<LanguageServerFileAssociation>> associationsById;
        private final @NotNull List<LanguageServerFileAssociation> associations;

        private Snapshot(@NotNull Map<String, ProjectUserDefinedLanguageServerDefinition> byId,
                         @NotNull Map<String, List<LanguageServerFileAssociation>> associationsById) {
            this.byId = Collections.unmodifiableMap(byId);
            this.associationsById = Collections.unmodifiableMap(associationsById);
            // In the order of the language servers, as the registry orders the file associations of its own
            this.associations = byId.keySet().stream()
                    .flatMap(id -> associationsById.getOrDefault(id, List.of()).stream())
                    .toList();
        }

        private @NotNull Snapshot with(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                                       @NotNull List<LanguageServerFileAssociation> associationsOfDefinition) {
            Map<String, ProjectUserDefinedLanguageServerDefinition> definitions = new LinkedHashMap<>(byId);
            definitions.put(definition.getId(), definition);
            Map<String, List<LanguageServerFileAssociation>> associations = new LinkedHashMap<>(associationsById);
            associations.put(definition.getId(), associationsOfDefinition);
            return new Snapshot(definitions, associations);
        }

        private @NotNull Snapshot without(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
            Map<String, ProjectUserDefinedLanguageServerDefinition> definitions = new LinkedHashMap<>(byId);
            definitions.remove(definition.getId());
            Map<String, List<LanguageServerFileAssociation>> associations = new LinkedHashMap<>(associationsById);
            associations.remove(definition.getId());
            return new Snapshot(definitions, associations);
        }

        /**
         * Returns true if the project has no language server.
         *
         * @return true if the project has no language server.
         */
        public boolean isEmpty() {
            return byId.isEmpty();
        }

        /**
         * Returns the language server of the project with the given id.
         *
         * @param serverId the id of the language server.
         * @return the language server, or null if the project has none of that id.
         */
        public @Nullable ProjectUserDefinedLanguageServerDefinition getServerDefinition(@NotNull String serverId) {
            return byId.get(serverId);
        }

        /**
         * Returns the language servers of the project, in the order of their registration.
         *
         * @return the language servers of the project.
         */
        public @NotNull Collection<ProjectUserDefinedLanguageServerDefinition> getServerDefinitions() {
            return byId.values();
        }

        /**
         * Returns the file associations of the language servers of the project, in the order of their registration.
         *
         * @return the file associations.
         */
        public @NotNull List<LanguageServerFileAssociation> getFileAssociations() {
            return associations;
        }

        /**
         * Returns true if the given language server is shadowed in the project: it isn't one of the project, and the
         * project has one of its id.
         *
         * @param definition a language server.
         * @return true if the language server is shadowed, and false otherwise.
         */
        public boolean isShadowed(@NotNull LanguageServerDefinition definition) {
            return !(definition instanceof ProjectUserDefinedLanguageServerDefinition)
                    && byId.containsKey(definition.getId());
        }

        /**
         * Returns the given language servers of the IDE and of the plugins but those which a language server of the
         * project replaces, and then the language servers of the project.
         *
         * @param servers the language servers of the IDE and of the plugins.
         * @return the language servers of the project.
         */
        public @NotNull List<LanguageServerDefinition> withServersOf(@NotNull Collection<LanguageServerDefinition> servers) {
            List<LanguageServerDefinition> definitions = new ArrayList<>(servers.size() + byId.size());
            for (var definition : servers) {
                if (!isShadowed(definition)) {
                    definitions.add(definition);
                }
            }
            definitions.addAll(byId.values());
            return Collections.unmodifiableList(definitions);
        }

        /**
         * Returns the given file associations of the IDE and of the plugins but those of a language server which a
         * language server of the project replaces, and then the file associations of the language servers of the
         * project.
         *
         * @param fileAssociations the file associations of the IDE and of the plugins.
         * @return the file associations of the project.
         */
        public @NotNull List<LanguageServerFileAssociation> withFileAssociationsOf(
                @NotNull List<LanguageServerFileAssociation> fileAssociations) {
            List<LanguageServerFileAssociation> all = new ArrayList<>(fileAssociations.size() + associations.size());
            for (var association : fileAssociations) {
                if (!isShadowed(association.getServerDefinition())) {
                    all.add(association);
                }
            }
            all.addAll(associations);
            return Collections.unmodifiableList(all);
        }

        /**
         * Returns the place of the first file association of the given language server among those of the project, or
         * -1.
         *
         * @param definition a language server of the project.
         * @return the place of its first file association, or -1 if it has none.
         */
        public int getMappingOrder(@NotNull LanguageServerDefinition definition) {
            for (int i = 0; i < associations.size(); i++) {
                if (associations.get(i).getServerDefinition() == definition) {
                    return i;
                }
            }
            return -1;
        }
    }

    /**
     * What a write of the folder of a language server of the project did.
     */
    public enum WriteResult {
        /**
         * The folder was written, and the language server has the new model.
         */
        WRITTEN,
        /**
         * Nothing was written, as a file or a directory of the folder can't be, or as the project is closed.
         */
        FAILED,
        /**
         * The language server was unregistered or replaced by another one of its id, before the write, as when its
         * folder was removed while its settings were open, or meanwhile, as while a dialog asked to check out a file of
         * the VCS, or the project closed: nothing was written, and the language server, which is gone, doesn't change.
         */
        UNREGISTERED,
        /**
         * The folder was written, but the language server was unregistered once it was, as by a listener of the
         * command of the write or of the configurations, or the project closed: the language server, which is gone,
         * doesn't take the new model, nor the values of the inputs of this machine.
         */
        UNREGISTERED_AFTER_WRITE
    }

    /**
     * What an update of a language server of the project did.
     *
     * @param write the write of its folder.
     * @param event the change, which the listeners of the project are told of, or null if nothing changed, or if the
     *              language server didn't change, as {@link #write()} says.
     * @param failure why the folder wasn't written, for a {@link WriteResult#FAILED} write, and null otherwise.
     * @param revision the revision of the folder which the write wrote, which the language server has now, for a
     *                 {@link WriteResult#WRITTEN} write, and null otherwise: the page of its settings writes against it
     *                 next.
     */
    public record UpdateResult(@NotNull WriteResult write,
                               @Nullable LanguageServerChangedEvent event,
                               @Nullable FolderWriteFailure failure,
                               @Nullable FolderRevision revision) {

        public UpdateResult {
            // A caller which tells the user why a write failed has a failure for each one which did
            if ((failure != null) != (write == WriteResult.FAILED)) {
                throw new IllegalArgumentException(write == WriteResult.FAILED
                        ? "A failed write has a failure"
                        : "Only a failed write has a failure, not a " + write + " one");
            }
            // The page of the settings writes against the revision which its Apply wrote next
            if ((revision != null) != (write == WriteResult.WRITTEN)) {
                throw new IllegalArgumentException(write == WriteResult.WRITTEN
                        ? "A write which wrote the folder has the revision which it wrote"
                        : "Only a write which wrote the folder has a revision, not a " + write + " one");
            }
        }

        /**
         * Creates the result of an update which wrote no revision of the folder.
         *
         * @param write   the write of its folder.
         * @param event   the change, or null.
         * @param failure why the folder wasn't written, for a {@link WriteResult#FAILED} write, and null otherwise.
         */
        public UpdateResult(@NotNull WriteResult write,
                            @Nullable LanguageServerChangedEvent event,
                            @Nullable FolderWriteFailure failure) {
            this(write, event, failure, null);
        }

        /**
         * Creates the result of an update whose write neither failed nor wrote the folder.
         *
         * @param write the write of its folder.
         * @param event the change, or null.
         * @throws IllegalArgumentException for a {@link WriteResult#FAILED} write, which has a failure, and for a
         *                                  {@link WriteResult#WRITTEN} one, which has the revision which it wrote.
         */
        public UpdateResult(@NotNull WriteResult write, @Nullable LanguageServerChangedEvent event) {
            this(write, event, null);
        }
    }

    private final @NotNull Project project;
    private final @NotNull ProjectServerConfigurations configurations;
    private final @NotNull ProjectLanguageServerStore store;
    private final List<LanguageServerDefinitionListener> listeners = new CopyOnWriteArrayList<>();
    // The changes take the lock, and tell the listeners once they leave it; the readers take none
    private final Object lock = new Object();
    private volatile @NotNull Snapshot snapshot = Snapshot.EMPTY;
    // Set once the project closes, under the lock: a later change does nothing
    private boolean disposed;
    // The registrations of registerTogether, whose listeners it tells once the languages of all of them are updated;
    // null outside of it. On the event dispatch thread, as the registrations
    private @Nullable List<Registered> registeredTogether;
    // True while the last update of the languages for a change of this project didn't complete, as one which was
    // cancelled once the change was made, which the next registerTogether tries again. On the event dispatch thread
    private boolean languagesOutdated;
    // Runs once a reload made a language server take its new model, which a test makes fail
    private volatile @Nullable Runnable reloadTestHook;
    // The steps of the reload of each language server which failed, or were cancelled, once it took its new model,
    // which its next reload runs again. On the event dispatch thread, as the reloads
    private final Map<ProjectUserDefinedLanguageServerDefinition, Set<ReloadStep>> unfinishedSteps = new HashMap<>();
    // Tells of the language servers whose template a later LSP4IJ improved, once after each load (G23 of #2588)
    private final @NotNull ProjectTemplateUpdates templateUpdates;

    public ProjectLanguageServers(@NotNull Project project) {
        this.project = project;
        this.configurations = new ProjectServerConfigurations(project);
        this.store = new ProjectLanguageServerStore(this);
        this.templateUpdates = new ProjectTemplateUpdates(project, LanguageServerTemplateManager::getInstance,
                () -> !snapshot.isEmpty(), () -> TemplateUpdates.findOutdatedLanguageServers(project));
    }

    public static @NotNull ProjectLanguageServers getInstance(@NotNull Project project) {
        return project.getService(ProjectLanguageServers.class);
    }

    /**
     * Returns the language servers of the given project, if it has any yet: a project whose language servers were never
     * asked for has none, and the default project or a disposed one never has any.
     *
     * @param project the project.
     * @return the language servers of the project, or null if it has none.
     */
    public static @Nullable ProjectLanguageServers getInstanceIfCreated(@NotNull Project project) {
        if (project.isDefault() || project.isDisposed()) {
            return null;
        }
        return project.getServiceIfCreated(ProjectLanguageServers.class);
    }

    /**
     * Returns the language servers of the given project as they are now, which several questions of one operation ask:
     * none for a project whose language servers were never asked for, for the default project and for a disposed one.
     *
     * @param project the project.
     * @return the language servers of the project.
     */
    public static @NotNull Snapshot getSnapshot(@NotNull Project project) {
        var servers = getInstanceIfCreated(project);
        return servers != null ? servers.getSnapshot() : Snapshot.EMPTY;
    }

    public @NotNull Project getProject() {
        return project;
    }

    public @NotNull ProjectLanguageServerStore getStore() {
        return store;
    }

    public @NotNull ProjectServerConfigurations getConfigurations() {
        return configurations;
    }

    /**
     * Returns the language server of the project with the given id.
     *
     * @param serverId the id of the language server.
     * @return the language server, or null if the project has none of that id.
     */
    public @Nullable ProjectUserDefinedLanguageServerDefinition getServerDefinition(@NotNull String serverId) {
        return snapshot.getServerDefinition(serverId);
    }

    /**
     * Returns the language servers of the project as they are now, which several questions of one operation ask.
     *
     * @return the language servers of the project.
     */
    public @NotNull Snapshot getSnapshot() {
        return snapshot;
    }

    /**
     * Returns the language servers of the project, in the order of their registration.
     *
     * @return the language servers of the project.
     */
    public @NotNull Collection<ProjectUserDefinedLanguageServerDefinition> getServerDefinitions() {
        return snapshot.getServerDefinitions();
    }

    /**
     * Returns what the given function makes of the language servers of the project, under the lock of their
     * registration, which also moves the values of this machine which the store keeps of a language server whose folder
     * is gone (#2815): the function sees both as one registration leaves them, as a save of the workspace, which can run
     * on another thread, needs.
     *
     * @param function the function, which must not register or unregister a language server.
     * @param <T>      what it returns.
     * @return what it returns.
     */
    <T> T withServerDefinitions(@NotNull Function<Collection<ProjectUserDefinedLanguageServerDefinition>, T> function) {
        synchronized (lock) {
            return function.apply(snapshot.getServerDefinitions());
        }
    }

    /**
     * Returns the file associations of the language servers of the project, in the order of their registration.
     *
     * @return the file associations.
     */
    public @NotNull List<LanguageServerFileAssociation> getFileAssociations() {
        return snapshot.getFileAssociations();
    }

    /**
     * Returns true if the given language server is shadowed in this project: it isn't one of the project, and the
     * project has one of its id.
     *
     * @param definition a language server.
     * @return true if the language server is shadowed, and false otherwise.
     */
    public boolean isShadowed(@NotNull LanguageServerDefinition definition) {
        return snapshot.isShadowed(definition);
    }

    /**
     * Registers the language server of the given model, which the given folder stores, as {@link #register(ProjectUserDefinedLanguageServerDefinition)}
     * does.
     *
     * @param model  the language server, as its folder stores it.
     * @param folder the folder of the language server.
     * @return the language server, or null if it is refused.
     */
    public @Nullable ProjectUserDefinedLanguageServerDefinition register(@NotNull ProjectLanguageServerModel model,
                                                                         @NotNull Path folder) {
        var definition = new ProjectUserDefinedLanguageServerDefinition(project, model, folder);
        return register(definition) ? definition : null;
    }

    /**
     * Registers the language server of the given model, which was read from the given revision of the given folder, as
     * {@link #register(ProjectUserDefinedLanguageServerDefinition, FolderRevision)} does.
     *
     * @param model    the language server, as its folder stores it.
     * @param folder   the folder of the language server.
     * @param revision the revision of the folder which the model was read from.
     * @return the language server, or null if it is refused.
     */
    public @Nullable ProjectUserDefinedLanguageServerDefinition register(@NotNull ProjectLanguageServerModel model,
                                                                         @NotNull Path folder,
                                                                         @NotNull FolderRevision revision) {
        var definition = new ProjectUserDefinedLanguageServerDefinition(project, model, folder);
        return register(definition, revision) ? definition : null;
    }

    /**
     * Registers the given language server of this project, as
     * {@link #register(ProjectUserDefinedLanguageServerDefinition, FolderRevision)} does, with the revision of its
     * folder as it is now on disk, which its model is taken to be made from. Only for a language server whose folder
     * the caller just wrote, which has the files of its model then: a model which the caller read from the folder before
     * would be paired with what the folder has now, and a change made in between would be written over. A language
     * server whose folder is missing registers with the revision of a missing folder, but only until the next load of
     * the changes of {@code .lsp4ij} of a trusted project, which unregisters a language server whose folder is gone: a
     * caller which creates one, as for a language server which the user creates, writes its folder in the same turn of
     * the event dispatch thread. A caller which read the model from the folder gives the revision which it read it
     * from ({@link FolderRevision#of}) to {@link #register(ProjectUserDefinedLanguageServerDefinition, FolderRevision)}.
     * A folder which can't be read refuses the language server, which the log tells, rather than pair its model with a
     * revision which the folder may not have, against which each write would fail.
     *
     * @param definition the language server.
     * @return true if it is registered, and false if it is refused, if its folder can't be read, if the project has a
     * language server of its id, or if the project is closed.
     */
    public boolean register(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
        FolderRevision revision;
        try {
            revision = FolderRevision.readFromDisk(definition.getFolder(), FolderRevision.Format.LANGUAGE_SERVER);
        } catch (IOException e) {
            LOGGER.warn("The language server '{}' isn't registered: its folder '{}' can't be read", definition.getId(),
                    definition.getFolder(), e);
            // As the callers of the IDE, which don't know of the folders of a project, don't tell
            Notifications.Bus.notify(new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                    definition.getDisplayName(),
                    LanguageServerBundle.message("language.server.project.folder.unreadable",
                            StringUtil.escapeXmlEntities(definition.getDisplayName()),
                            StringUtil.escapeXmlEntities(String.valueOf(definition.getFolder().getFileName())),
                            StringUtil.escapeXmlEntities(FolderWriteFailure.describe(e))),
                    NotificationType.WARNING), project);
            return false;
        }
        return register(definition, revision);
    }

    /**
     * Registers the given language server of this project, without writing its folder: it starts for the open files of
     * this project which it serves, as when a plugin is installed without a restart. A language server of the IDE with
     * its id is removed from this project first, and one of a plugin refuses it, which a notification tells. Once the
     * project is closed, nothing is registered. On the event dispatch thread, as the listeners change the views of the
     * language servers.
     *
     * @param definition the language server.
     * @param revision   the revision of its folder which its model was read from, which its writes are made against.
     * @return true if it is registered, and false if it is refused, if the project has a language server of its id, or if
     * the project is closed.
     */
    public boolean register(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                            @NotNull FolderRevision revision) {
        return register(definition, revision, Map.of(), null);
    }

    /**
     * Registers the given language server of this project, as {@link #register(ProjectUserDefinedLanguageServerDefinition,
     * FolderRevision)} does, with the given values of its inputs on this machine, which it has before the listeners are
     * told of it, as one which starts for an open file starts with them, and with the given environment on this machine.
     *
     * @param inputValues the values of its inputs, or none to take those which were kept for its id and its folder.
     * @param environment its environment, or null to take the one which was kept for its id and its folder.
     */
    private boolean register(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                             @NotNull FolderRevision revision,
                             @NotNull Map<String, String> inputValues,
                             @Nullable EnvironmentVariablesData environment) {
        ThreadingAssertions.assertEventDispatchThread();
        if (definition.getProject() != project) {
            throw new IllegalArgumentException("The language server '" + definition.getId() + "' is one of the project '"
                    + definition.getProject().getName() + "', not of '" + project.getName() + "'");
        }
        String serverId = definition.getId();
        var registry = LanguageServersRegistry.getInstance();
        var shadowed = registry.getServerDefinition(serverId);
        if (shadowed != null && !(shadowed instanceof UserDefinedLanguageServerDefinition)) {
            notifyRefused(definition, shadowed);
            return false;
        }
        synchronized (lock) {
            if (disposed) {
                LOGGER.debug("The project '{}' is closed: '{}' isn't registered", project.getName(), serverId);
                return false;
            }
            if (snapshot.getServerDefinition(serverId) != null) {
                LOGGER.warn("The project '{}' has a language server of the id '{}' already: '{}' isn't registered",
                        project.getName(), serverId, definition.getDisplayName());
                return false;
            }
            // Before anything is stored: a mapping which fails registers nothing, rather than a language server without
            // its events
            var associations = associationsOf(definition);
            definition.setRevision(revision);
            configurations.put(definition.getModel());
            snapshot = snapshot.with(definition, associations);
            // Those of the language server of its id and folder which went with its folder, as by a checkout of
            // another branch, which come back with it, and none otherwise
            var keptInputValues = store.giveBackLocalValues(definition);
            if (environment != null) {
                // The one which it was created with, as a copy of a language server of the IDE has the one of the IDE
                ProjectLanguageServerStore.setEnvironment(definition, environment);
            }
            if (inputValues.isEmpty()) {
                definition.setInputValues(keptInputValues);
            } else {
                // Those which it was created with, as a copy of a language server of the IDE has those of the IDE
                store.localValuesOf(definition).setInputValues(serverId, inputValues);
                definition.setInputValues(inputValues);
            }
        }
        // Not once it is unregistered, as by a listener of an event told before, whose removal told the listeners
        // already: they would show a language server which isn't registered
        Runnable tellListeners = () -> ProjectServersLoader.runEach(
                () -> {
                    if (shadowed != null && isRegistered(definition)) {
                        fire(listener -> listener.handleRemoved(new LanguageServerRemovedEvent(project,
                                List.of(shadowed))));
                    }
                },
                () -> {
                    if (isRegistered(definition)) {
                        fire(listener -> listener.handleAdded(new LanguageServerAddedEvent(project,
                                List.of(definition))));
                    }
                });
        var together = registeredTogether;
        if (together != null) {
            // Once registerTogether has updated the languages of all of its registrations
            together.add(new Registered(serverId, tellListeners));
            return true;
        }
        try {
            updateLanguages(List.of(serverId));
        } finally {
            // Also once the update is cancelled: the language server is registered
            tellListeners.run();
        }
        // Not once a listener unregistered it, as the caller would take it for registered, as Move to Project, which
        // then removes the language server of the IDE
        return isRegistered(definition);
    }

    /**
     * Returns true if the given language server is the one of its id of this project.
     */
    private boolean isRegistered(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
        return snapshot.getServerDefinition(definition.getId()) == definition;
    }

    /**
     * Runs the given registrations, of {@link #register}, as one, as the load of the folders of the project does: the
     * languages of the language servers of the open projects are updated once, after the last one, rather than once for
     * each, which goes through the file associations of all of them, and the listeners are then told of each, in the
     * order of the registrations, as they are when they register one by one. A registration which fails or is refused
     * changes nothing, as outside of it, and those before it are told all the same, also if an error ends the given
     * registrations, or if the update of the languages is cancelled, whose cancellation goes on up once they are told.
     * A language server which a listener unregisters before it is told, as one told of another language server may,
     * isn't told. The languages are updated also when nothing registers, if an update before didn't complete, as one
     * which was cancelled once its language servers were registered, unregistered or updated: the next load of the
     * folders of the project, which registers them together, tries it again. On the event dispatch thread, as
     * {@link #register}.
     *
     * @param registrations the registrations.
     */
    public void registerTogether(@NotNull Runnable registrations) {
        ThreadingAssertions.assertEventDispatchThread();
        if (registeredTogether != null) {
            registrations.run();
            return;
        }
        List<Registered> registered = new ArrayList<>();
        registeredTogether = registered;
        Throwable failure = null;
        try {
            registrations.run();
        } catch (RuntimeException | Error e) {
            failure = e;
        } finally {
            registeredTogether = null;
        }
        if (!registered.isEmpty() || languagesOutdated) {
            try {
                updateLanguages(registered.stream().map(Registered::serverId).toList());
            } catch (RuntimeException e) {
                // A cancellation, which goes on up once the listeners are told, unless an error of the registrations,
                // as a bug, does: the cancellation mustn't hide it
                if (failure == null) {
                    failure = e;
                } else {
                    ProjectServersLoader.suppress(failure, e);
                }
            }
            try {
                // Also once the update is cancelled, or a listener cancelled what it does: they are registered
                ProjectServersLoader.runEach(registered.stream()
                        .map(Registered::tellListeners)
                        .toArray(Runnable[]::new));
            } catch (RuntimeException e) {
                // A listener which cancelled what it does, whose cancellation goes on up, unless an error of the
                // registrations does
                if (failure == null) {
                    failure = e;
                } else {
                    ProjectServersLoader.suppress(failure, e);
                }
            }
        }
        if (failure instanceof RuntimeException e) {
            throw e;
        }
        if (failure instanceof Error e) {
            throw e;
        }
    }

    /**
     * A registration of {@link #registerTogether}, whose listeners aren't told yet.
     *
     * @param serverId      the id of the language server.
     * @param tellListeners tells the listeners of this project that it was registered.
     */
    private record Registered(@NotNull String serverId, @NotNull Runnable tellListeners) {
    }

    /**
     * Updates the file associations and the languages of the language servers of the open projects in the registry, as
     * the given language servers of this project were just registered.
     */
    private void updateLanguages(@NotNull List<String> serverIds) {
        try {
            projectServersChanged();
        } catch (RuntimeException e) {
            if (ProjectServersLoader.isCancellation(e)) {
                throw e;
            }
            // A bug of LSP4IJ, logged as one, which leaves the language servers registered, and their listeners are told
            // all the same: the snapshot of this project has them, which is what the registry takes its file
            // associations from at each update, so the next update, as of the next language server which registers or
            // unregisters in any open project, or the next load of the folders of this project, gives them what this one
            // failed to give. Taking them back would need the same update, which just failed, and would stop language
            // servers whose folders are fine. Until then, this project matches their files, but a reader which doesn't
            // know the project, as the factory of the view provider of a file, may not, and LSP4IJ may give no inlay
            // hints or usages to a language which no other language server has
            LOGGER.error("Couldn't update the languages of the language servers of the project '{}' for {}",
                    project.getName(), serverIds, e);
        }
    }

    /**
     * Updates the file associations and the languages of the language servers of the open projects in the registry, as
     * the language servers of this project changed. Until an update completes, the languages are outdated, and the next
     * {@link #registerTogether} updates them again: one which is cancelled, or fails, once the change is made, as the
     * change stays, and nothing else of this project would update them.
     */
    private void projectServersChanged() {
        languagesOutdated = true;
        LanguageServersRegistry.getInstance().projectServersChanged();
        languagesOutdated = false;
    }

    /**
     * What the creation of a language server of the project did.
     *
     * @param definition the language server, which is registered, or null if it isn't.
     * @param failure    why it isn't: its folder couldn't be written, or the project has a language server of its id
     *                   since, or a plugin has one, which refuses it, or the project closed; null if it is registered.
     * @param folder     the folder which it got, or would have got.
     */
    public record CreateResult(@Nullable ProjectUserDefinedLanguageServerDefinition definition,
                               @Nullable FolderWriteFailure failure,
                               @NotNull Path folder) {
    }

    /**
     * Creates a language server of this project, which the project shares in {@code .lsp4ij/lsp}, as the New Language
     * Server dialog does for one which the user stores in the project (G19 of #2588), and Copy to Project for one of
     * the IDE (G21): its folder is written, under a name of its own which the name of the language server gives, in
     * one command, which the local history keeps, and the language server is registered with the revision which was
     * written, without waiting for the watcher of {@code .lsp4ij}, which doesn't load the write of LSP4IJ again, and
     * with the given values of its inputs on this machine, which the folder doesn't share, before the listeners hear of
     * it. An id which the project has since, as by a pull while a dialog asked the user, or which a language server of
     * a plugin has, is told as a failure, before anything is written; a language server which isn't registered after
     * all has its folder deleted again, so that the next try doesn't get another one. On the event dispatch thread, of
     * a trusted project which can share language servers.
     *
     * @param model       the language server.
     * @param inputValues the values of its inputs on this machine.
     * @return the language server, or why it wasn't created.
     */
    public @NotNull CreateResult create(@NotNull ProjectLanguageServerModel model,
                                        @NotNull Map<String, String> inputValues) {
        return create(model, inputValues, EnvironmentVariablesData.DEFAULT);
    }

    /**
     * Creates a language server of this project, as {@link #create(ProjectLanguageServerModel, Map)} does, with the
     * given environment on this machine, which its folder doesn't share either: the workspace of the project keeps it
     * (#2815).
     *
     * @param model       the language server.
     * @param inputValues the values of its inputs on this machine.
     * @param environment its environment variables on this machine, and whether it includes those of the system.
     * @return the language server, or why it wasn't created.
     */
    public @NotNull CreateResult create(@NotNull ProjectLanguageServerModel model,
                                        @NotNull Map<String, String> inputValues,
                                        @NotNull EnvironmentVariablesData environment) {
        ThreadingAssertions.assertEventDispatchThread();
        Path projectFolder = ProjectServersLoader.getFolder(project);
        if (projectFolder == null) {
            // The dialogs and the actions which create one offer none then
            throw new IllegalStateException("The project '" + project.getName() + "' can't store language servers");
        }
        Path folders = projectFolder.resolve(ProjectServersLoader.LANGUAGE_SERVERS_FOLDER);
        if (isDisposed()) {
            return new CreateResult(null, closed().failure(), folders);
        }
        if (!TrustedProjects.isProjectTrusted(project)) {
            throw new IllegalStateException("The project '" + project.getName() + "' can't store language servers");
        }
        var taken = whyTaken(model.id());
        if (taken != null) {
            return new CreateResult(null, taken, folders);
        }
        Path folderPath = folders;
        FolderRevision written;
        try {
            folderPath = ProjectServerFolders.newFolder(folders, model.name());
            String name = ProjectUserDefinedLanguageServerDefinition.nameOf(model, folderPath);
            // Against a missing folder: a folder of that name which another process created meanwhile fails the
            // write as changed, rather than being written over
            written = writeFolder(folderPath, model, name, LanguageServerFolderWriter.forProject(project),
                    WrittenFiles.OF_MODEL, () -> !isDisposed(), FolderRevision.MISSING);
        } catch (IOException | RuntimeException e) {
            FolderWriteFailure.rethrowIfCancellation(e);
            return new CreateResult(null, ProjectServerFolders.failureOf(e, LOGGER,
                    "the language server '" + model.id() + "'", folderPath), folderPath);
        }
        if (written == null) {
            // The project closed before the command of the write ran
            return new CreateResult(null, closed().failure(), folderPath);
        }
        var definition = new ProjectUserDefinedLanguageServerDefinition(project, model, folderPath);
        FolderWriteFailure notRegistered;
        try {
            if (register(definition, written, inputValues, environment)) {
                return new CreateResult(definition, null, folderPath);
            }
            notRegistered = isDisposed() ? closed().failure() : Objects.requireNonNullElseGet(whyTaken(model.id()),
                    () -> new FolderWriteFailure(FolderWriteFailure.Kind.OTHER,
                            LanguageServerBundle.message("language.server.project.create.not.registered"), List.of()));
        } catch (RuntimeException e) {
            if (isRegistered(definition)) {
                // Registered, as a listener cancelled what it does: the language server stays, with its folder
                throw e;
            }
            deleteCreated(definition);
            FolderWriteFailure.rethrowIfCancellation(e);
            LOGGER.error("Couldn't register the language server '{}' of the folder '{}'", model.id(), folderPath, e);
            return new CreateResult(null, new FolderWriteFailure(FolderWriteFailure.Kind.OTHER,
                    FolderWriteFailure.describe(e), List.of()), folderPath);
        }
        deleteCreated(definition);
        return new CreateResult(null, notRegistered, folderPath);
    }

    /**
     * Returns why a language server of the given id can't be created in this project: it has one of that id, or a
     * language server of a plugin has it, which refuses it; null if it can be.
     */
    private @Nullable FolderWriteFailure whyTaken(@NotNull String serverId) {
        var existing = getServerDefinition(serverId);
        var pluginServer = LanguageServersRegistry.getInstance().getServerDefinition(serverId);
        if (existing == null && (pluginServer == null || pluginServer instanceof UserDefinedLanguageServerDefinition)) {
            return null;
        }
        return new FolderWriteFailure(FolderWriteFailure.Kind.OTHER, existing != null
                ? LanguageServerBundle.message("language.server.project.create.taken", existing.getDisplayName())
                : LanguageServerBundle.message("language.server.project.create.plugin", pluginServer.getDisplayName()),
                List.of());
    }

    /**
     * Deletes the folder of the given language server, which {@link #create} wrote, but which isn't registered: the
     * next try gets the folder of its name again, rather than another one. One which can't be deleted is logged.
     */
    private void deleteCreated(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
        try {
            ProjectServerFolders.delete(project, definition.getFolder(),
                    LanguageServerBundle.message("language.server.project.remove.command",
                            definition.getDisplayName()), store);
        } catch (IOException | RuntimeException e) {
            FolderWriteFailure.rethrowIfCancellation(e);
            LOGGER.warn("Couldn't delete the folder '{}' of the language server '{}', which isn't registered",
                    definition.getFolder(), definition.getId(), e);
        }
    }

    /**
     * Removes the given language server from this project, as the user does in the settings (G21 of #2588): its
     * folder is deleted, in one command, which the local history keeps, and the language server is unregistered then,
     * as {@link #unregister(ProjectUserDefinedLanguageServerDefinition)} does. If the folder can't be deleted, as a
     * file which the VCS locks can't be checked out, or has unsaved changes, the language server stays, and the result
     * tells why.
     *
     * @param definition the language server.
     * @return why its folder couldn't be deleted, or null if it was, and the language server is unregistered.
     */
    public @Nullable FolderWriteFailure remove(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
        return remove(definition, null);
    }

    /**
     * Removes the given language server from this project, as {@link #remove(ProjectUserDefinedLanguageServerDefinition)}
     * does, only if its folder still has the given revision, as Move to IDE, which gives the IDE the values of the
     * model which was made from it: a folder which changed since, as by a pull, which loads once the modal Settings
     * dialog closes, isn't deleted, and the result tells that it changed, rather than delete a change which the IDE
     * wouldn't get. The listeners hear of the removal once the folder is deleted, and one which cancels what it does
     * cancels the caller then, with the language server unregistered. A folder which is gone already, against a
     * revision, as a pull deleted it while the modal Settings dialog held its load, has nothing left to delete: the
     * language server is unregistered, unless another folder has its id now, as the pull renamed its folder, which
     * fails as {@link FolderWriteFailure.Kind#RENAMED} ({@link ProjectServerFolders#failureOfRemoval}). A language
     * server which is no longer the one of its id of this project, at the start or in the command of the deletion, as
     * one which a listener replaced with another one of the same folder, deletes nothing, as its folder changed.
     *
     * @param definition the language server.
     * @param revision   the revision which its folder must have, or null to delete the folder as it is.
     * @return why its folder couldn't be deleted, or null if it was, and the language server is unregistered.
     */
    @ApiStatus.Internal
    public @Nullable FolderWriteFailure remove(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                                               @Nullable FolderRevision revision) {
        ThreadingAssertions.assertEventDispatchThread();
        if (isDisposed()) {
            return closed().failure();
        }
        String server = "the language server '" + definition.getId() + "'";
        // Without a revision, the deletion completes for a folder which is gone, as one which a pull renamed (#2961)
        boolean missing = false;
        try {
            if (!isRegistered(definition)) {
                // Its folder is another one's, or none's
                throw FolderWriteException.of(FolderWriteFailure.Kind.CHANGED,
                        "The language server '" + definition.getId() + "' isn't registered");
            }
            missing = !ProjectServerFolders.delete(project, definition.getFolder(), revision,
                    FolderRevision.Format.LANGUAGE_SERVER, () -> isRegistered(definition),
                    LanguageServerBundle.message("language.server.project.remove.command",
                            definition.getDisplayName()), store);
        } catch (IOException | RuntimeException e) {
            FolderWriteFailure.rethrowIfCancellation(e);
            var failure = ProjectServerFolders.failureOfRemoval(project, e, LOGGER, server, definition.getFolder(),
                    definition.getId(), FolderRevision.Format.LANGUAGE_SERVER);
            if (failure != null) {
                return failure;
            }
        }
        if (missing) {
            var failure = ProjectServerFolders.failureOfMissing(project, LOGGER, server, definition.getFolder(),
                    definition.getId(), FolderRevision.Format.LANGUAGE_SERVER);
            if (failure != null) {
                return failure;
            }
        }
        if (isRegistered(definition)) {
            unregister(definition);
        }
        return null;
    }

    /**
     * Unregisters the given language server of this project, without deleting its folder: its language servers stop,
     * and the language server of the IDE which it shadowed comes back in this project. Its values of this machine, as
     * the values of its inputs and its installed flag, are forgotten. Once the project is closed, its language servers
     * are gone already. On the event dispatch thread, as {@link #register}.
     *
     * @param definition the language server.
     */
    public void unregister(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
        unregister(definition, false);
    }

    /**
     * Unregisters the given language server of this project, whose folder is gone, as by a checkout of another branch,
     * a stash or a rebase, as {@link #unregister(ProjectUserDefinedLanguageServerDefinition)} does, but its values of
     * this machine are kept, by its id and its folder, and the workspace of the project saves them: a language server
     * of that id and folder which registers later, as once the branch is checked out again, takes them. On the event dispatch thread,
     * as {@link #register}.
     *
     * @param definition the language server.
     */
    void unregisterGone(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
        unregister(definition, true);
    }

    private void unregister(@NotNull ProjectUserDefinedLanguageServerDefinition definition, boolean gone) {
        ThreadingAssertions.assertEventDispatchThread();
        String serverId = definition.getId();
        synchronized (lock) {
            if (disposed) {
                LOGGER.debug("The project '{}' is closed: '{}' is unregistered already", project.getName(), serverId);
                return;
            }
            if (snapshot.getServerDefinition(serverId) != definition) {
                return;
            }
            snapshot = snapshot.without(definition);
            configurations.remove(serverId);
            if (gone) {
                store.keepLocalValues(definition);
            } else {
                store.forgetLocalValues(definition);
            }
        }
        unfinishedSteps.remove(definition);
        definition.removeAssociations();
        try {
            projectServersChanged();
        } catch (RuntimeException e) {
            if (ProjectServersLoader.isCancellation(e)) {
                throw e;
            }
            // The language server is unregistered: the listeners, which stop its language servers, are told all the
            // same
            LOGGER.error("Couldn't update the languages of the language servers of the project '{}' without '{}'",
                    project.getName(), serverId, e);
        } finally {
            // Also once the update is cancelled, which the next load of the folders of the project tries again: the
            // language server is unregistered, and its language servers must stop. Each one, also once a listener
            // cancelled what it does
            ProjectServersLoader.runEach(
                    () -> fire(listener -> listener.handleRemoved(new LanguageServerRemovedEvent(project,
                            List.of(definition)))),
                    () -> ServerInstallerBase.serverRemoved(definition.getServerInstaller()),
                    () -> {
                        var unshadowed = LanguageServersRegistry.getInstance().getServerDefinition(serverId);
                        if (unshadowed != null) {
                            fire(listener -> listener.handleAdded(new LanguageServerAddedEvent(project,
                                    List.of(unshadowed))));
                        }
                    },
                    // Disposes the client features that gave its workspace folder strategy
                    definition::resetWorkspaceFolderStrategy);
        }
    }

    /**
     * Unregisters the language server of this project which has the id of the given language server of a plugin,
     * installed without a restart once this project had registered it, as {@link #unregister} does: a project can't
     * replace the language server of a plugin, which {@link #register} refuses, and the same notification tells so. On
     * the event dispatch thread, as {@link #register}.
     *
     * @param pluginServer the language server of a plugin which was just added.
     */
    public void unregisterReplacing(@NotNull LanguageServerDefinition pluginServer) {
        var definition = getServerDefinition(pluginServer.getId());
        if (definition != null) {
            unregister(definition);
            notifyRefused(definition, pluginServer);
        }
    }

    /**
     * Updates the given language server with the settings of the given request, as the settings of a language server of
     * the IDE update it ({@link LanguageServersRegistry#updateServerDefinition}): its folder is written first, and
     * nothing changes if it can't be. A project shares no environment variables: those of the request are the ones of
     * this machine, which the language server takes once its folder is written, and the workspace of the project keeps
     * (#2815), as the values of the inputs of the command. The configurations of the language server are
     * written as {@link #getConfigurations()} has them, which the settings of the language server store there first, as
     * {@code LanguageServerView} does; if the folder can't be written, they go back to those of the folder. Once the
     * project is closed, nothing changes. The folder is written against the revision which the model of the language
     * server was made from ({@link ProjectUserDefinedLanguageServerDefinition#getRevision}): nothing is written if the
     * folder no longer has it. On the event dispatch thread, as {@link #write}, and without the lock of the
     * language server, which its installer takes from its own thread: the write can ask to check out a file of the VCS
     * in a dialog, and takes the write lock. A notification tells why the folder couldn't be written.
     *
     * @param definition the language server.
     * @param request    the new settings of the language server.
     * @param notify     true to tell the listeners of this project of the change.
     * @return what the update did, with the change, if any.
     */
    public @NotNull UpdateResult update(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                                        @NotNull UpdateServerDefinitionRequest request,
                                        boolean notify) {
        return notifyIfFailed(definition, applyRequest(definition, request, definition.getInputValues(),
                keepsCommandLine(definition, request), null, notify), false);
    }

    /**
     * Updates the given language server as {@link #update(ProjectUserDefinedLanguageServerDefinition, UpdateServerDefinitionRequest, boolean)}
     * does, for the page of its settings, with the values of the inputs which the language server had when the request
     * took its own: a value which an installer set since wins over the one of the request, as the settings page of a
     * language server of the IDE merges it under the lock of the language server, which this update can't hold during
     * its write. The same goes for the command and the transport: those of an installer set since stay, unless the
     * request changed them. The page tells the user why the folder couldn't be written in its dialog: no notification
     * tells it too. The listeners of this project aren't told of the change, which the page tells. The folder is
     * written against the given revision, the one which the form of the page shows: if the folder no longer has it, as
     * when a file of the folder was changed since, nothing is written, and the write fails as
     * {@link FolderWriteFailure.Kind#CHANGED} or {@link FolderWriteFailure.Kind#DELETED}, with the revision which it
     * found instead, rather than write the settings of the page over a change which the page doesn't show.
     *
     * @param definition          the language server.
     * @param request             the new settings of the language server.
     * @param inputValuesBaseline the values of the inputs of the language server when the request took its own.
     * @param keepsCommandLine    true if the request left the command and the transport as the language server used
     *                            them when the request took its own ({@link #keepsCommandLine}).
     * @param folderBaseline      the revision of the folder which the page writes against: the one which the model of
     *                            the language server was made from when the page was loaded, the one which the page
     *                            wrote last ({@link UpdateResult#revision()}), or the one which the last write found
     *                            instead ({@link FolderWriteFailure#found()}), which the user was told of; or null for
     *                            the one of the model of the language server.
     * @return what the update did, with the change, if any, or why the folder couldn't be written.
     */
    public @NotNull UpdateResult updateFromPage(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                                                @NotNull UpdateServerDefinitionRequest request,
                                                @NotNull Map<String, String> inputValuesBaseline,
                                                boolean keepsCommandLine,
                                                @Nullable FolderRevision folderBaseline) {
        return applyRequest(definition, request, inputValuesBaseline, keepsCommandLine, folderBaseline, false);
    }

    private @NotNull UpdateResult applyRequest(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                                               @NotNull UpdateServerDefinitionRequest request,
                                               @NotNull Map<String, String> inputValuesBaseline,
                                               boolean keepsCommandLine,
                                               @Nullable FolderRevision folderBaseline,
                                               boolean notify) {
        ThreadingAssertions.assertEventDispatchThread();
        if (isDisposed()) {
            LOGGER.debug("The project '{}' is closed: '{}' isn't updated", project.getName(), definition.getId());
            return closed();
        }
        String serverId = definition.getId();
        var model = definition.getModel();
        Map<String, String> inputValues = request.inputValues() != null
                ? request.inputValues()
                : store.localValues().getInputValues(serverId);
        // A request which left the command and the transport as they were keeps those which the language server uses
        // now, which an installer may have set since, on this machine only, and the folder keeps its own. Otherwise it
        // changes them, which restarts the language server
        var newModel = model.toBuilder()
                // A name which the page shows as the language server has it, which is the name of its folder if its
                // template.json has none, stays out of the folder then
                .name(Objects.equals(request.name(), ProjectUserDefinedLanguageServerDefinition.nameOf(model,
                        definition.getFolder())) ? model.name() : request.name())
                .url(request.url())
                .icon(request.icon() != null ? request.icon() : model.icon())
                .command(keepsCommandLine ? model.command() : request.commandLine())
                .workingDir(request.workingDir())
                .transport(keepsCommandLine ? model.transport() : request.transport())
                .mappings(request.mappings())
                .clientConfiguration(request.clientConfigurationContent())
                .installerConfiguration(request.installerConfigurationContent())
                .workspaceFolderStrategyConfiguration(request.workspaceFolderStrategyConfiguration());
        // The configurations which the settings stored, which the folder keeps too: otherwise the write would tell the
        // configurations of the folder, which it has still, and the settings would lose their edits
        var stored = configurations.getLanguageServerSettings(serverId);
        if (stored != null) {
            newModel.configuration(stored.getConfigurationContent())
                    .expandConfiguration(stored.isExpandConfiguration())
                    .configurationSchema(stored.getConfigurationSchemaContent())
                    .initializationOptions(stored.getInitializationOptionsContent())
                    .experimental(stored.getExperimentalContent());
        }
        var written = write(definition, newModel.build(), keepsCommandLine ? CommandLine.KEPT : CommandLine.OF_MODEL,
                folderBaseline);
        if (written.write() == WriteResult.FAILED && getServerDefinition(serverId) == definition) {
            // Nothing changes: the configurations go back to those of the folder, which their listeners are told of,
            // unless another language server replaced this one during the write, whose configurations they are now
            configurations.update(definition.getModel());
        }
        if (written.write() != WriteResult.WRITTEN) {
            return written;
        }
        if (getServerDefinition(serverId) != definition) {
            // Replaced by a listener of the write, as of the configurations: the values of this machine, which go by
            // the id, are those of the language server which replaced it now
            return new UpdateResult(WriteResult.UNREGISTERED_AFTER_WRITE, null);
        }
        Map<String, String> storedInputValues = new LinkedHashMap<>(inputValues);
        boolean inputValuesChanged;
        // Under the lock which the installer takes to set a value, which is then the one of the language server
        synchronized (definition) {
            var liveInputValues = definition.getInputValues();
            Set<String> ids = new LinkedHashSet<>(liveInputValues.keySet());
            ids.addAll(inputValuesBaseline.keySet());
            for (String id : ids) {
                if (!Objects.equals(liveInputValues.get(id), inputValuesBaseline.get(id))) {
                    if (liveInputValues.containsKey(id)) {
                        storedInputValues.put(id, liveInputValues.get(id));
                    } else {
                        storedInputValues.remove(id);
                    }
                }
            }
            store.localValues().setInputValues(serverId, storedInputValues);
            definition.setInputValues(storedInputValues);
            // Against the values which the language server had then: one which an installer set during the write,
            // which the language server keeps, isn't a change of the update
            inputValuesChanged = !liveInputValues.equals(definition.getInputValues());
        }
        // The environment of this machine, which the workspace of the project keeps, and never the folder (#2815): a
        // request without environment variables, as one which doesn't show them, keeps those which it has
        var environmentBefore = ProjectLanguageServerStore.environmentOf(definition);
        var environment = request.userEnvironmentVariables() != null
                ? EnvironmentVariablesData.create(request.userEnvironmentVariables(),
                request.includeSystemEnvironmentVariables())
                : environmentBefore;
        ProjectLanguageServerStore.setEnvironment(definition, environment);
        boolean environmentVariablesChanged = !environmentBefore.getEnvs().equals(environment.getEnvs());
        boolean includeSystemEnvironmentVariablesChanged =
                environmentBefore.isPassParentEnvs() != environment.isPassParentEnvs();
        // The strategy reads its configuration from the settings
        definition.resetWorkspaceFolderStrategy();
        // The change which the language server took, rather than the one which the request asked
        var event = inputValuesChanged || environmentVariablesChanged || includeSystemEnvironmentVariablesChanged
                ? withLocalChanges(definition, written.event(), inputValuesChanged, environmentVariablesChanged,
                includeSystemEnvironmentVariablesChanged)
                : written.event();
        if (event != null && notify) {
            fireChanged(event);
        }
        return new UpdateResult(WriteResult.WRITTEN, event, null, written.revision());
    }

    /**
     * Returns true if the given request leaves the command and the transport of the given language server as it uses
     * them, which the settings page shows: an update of the request then keeps those which the language server uses
     * when it runs, which an installer may set in between, from its own thread. Taken under the lock of the language
     * server, which the installer takes to set them, together with the other values of the request.
     *
     * @param definition the language server.
     * @param request    the new settings of the language server.
     * @return true if the request leaves the command and the transport as they are.
     */
    @ApiStatus.Internal
    public static boolean keepsCommandLine(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                                           @NotNull UpdateServerDefinitionRequest request) {
        var current = ProjectLanguageServerStore.toItemSettings(definition);
        return Objects.equals(request.commandLine(), current.getCommandLine())
                && request.transport().equals(current.getTransport());
    }

    /**
     * Writes the given model of the given language server of this project to its folder, and makes it the model of the
     * language server, on the event dispatch thread. The files are written in one command, which the undo of the IDE
     * and its local history keep, through their document when an editor has one. A file which the VCS locks is checked
     * out first; if it can't be, or if a file or a directory which would change is read-only, nothing changes, the
     * documents included, and a notification tells why. A write which fails part way, as on a full disk, puts back what
     * it changed before, and the notification names the files which it couldn't. The folder is written against the
     * revision which the model of the language server was made from: nothing is written if the folder no longer has
     * it, which the notification tells too. The configurations of the model which changed are told to the listeners of
     * {@link #getConfigurations()}, as the language client of the language server. The listeners of this project aren't
     * told of the other changes. Once the project is closed, nothing is written.
     *
     * @param definition the language server.
     * @param model      the new model of the language server.
     * @return what the write did.
     */
    public @NotNull WriteResult write(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                                      @NotNull ProjectLanguageServerModel model) {
        return notifyIfFailed(definition, write(definition, model, CommandLine.OF_MODEL, null), false).write();
    }

    /**
     * Writes the id of the given language server to its folder, as a copy of the folder of another language server
     * which loaded with the id of its name (G7 of #2588), and nothing else: only the id and the template id of its
     * {@code template.json} change ({@link LanguageServerFolderWriter#writeId}), not the other files which a write of
     * its model would change. As {@link #write(ProjectUserDefinedLanguageServerDefinition, ProjectLanguageServerModel)},
     * nothing is written if the language server is no longer registered, or if its folder no longer has the revision
     * which its model was made from, and a notification tells why the folder couldn't be written. The language server
     * keeps its command and its transport.
     *
     * @param definition the language server.
     * @return what the write did.
     */
    public @NotNull WriteResult writeId(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
        return notifyIfFailed(definition, write(definition, definition.getModel(), CommandLine.KEPT, null, null,
                WrittenFiles.ID), false).write();
    }

    /**
     * Writes the model which the given change makes of the current one of the given language server, for its update
     * from its template (#2589): its values, its base and the version of the template which the team ignores, which
     * the files of its folder and of its {@code base/} have, in one command, as
     * {@link #write(ProjectUserDefinedLanguageServerDefinition, ProjectLanguageServerModel)} writes them, against the
     * given revision. The language server keeps its command and its transport, which no update changes. Once written,
     * the listeners of this project are told of the change, as of an update of its settings. A language server which
     * was unregistered once its folder was written, as by a listener of the write, doesn't change, and its folder has
     * the update, which the language server of its next load takes. No notification tells why the folder couldn't be
     * written: the update tells it, as it tells of the other values which it can't save.
     *
     * @param definition the language server.
     * @param change     the change of its model.
     * @param baseline   the revision of the folder which the update was made against, which its action took as it
     *                   began, or null for the one which the model of the language server was made from: a folder
     *                   which changed since, as by a pull, isn't written over.
     * @throws TemplateUpdate.NotSavedException if nothing was written, as the folder can't be, or the language server
     *                                          was unregistered before the write, with why, as the user reads it
     *                                          after the name of what failed, as "its files can't be written"; or if the
     *                                          write failed part of the way, and couldn't put back what it changed.
     */
    public void writeFromTemplate(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                                  @NotNull UnaryOperator<ProjectLanguageServerModel> change,
                                  @Nullable FolderRevision baseline) {
        ThreadingAssertions.assertEventDispatchThread();
        var result = getServerDefinition(definition.getId()) == definition
                ? write(definition, change.apply(definition.getModel()), CommandLine.KEPT, baseline)
                : new UpdateResult(WriteResult.UNREGISTERED, null);
        tellOrThrowIfNotSaved(definition, result);
    }

    /**
     * Writes the given version of the template which the team ignores into the {@code template.json} of the folder of
     * the given language server, for Ignore this version of its update from its template (#2589), and nothing else:
     * only the value of its {@code ignoredTemplateVersion} changes
     * ({@link LanguageServerFolderWriter#writeIgnoredTemplateVersion}), not the other files which a write of its model
     * would change. The write is made against the revision which the model of the language server was made from, and
     * fails, as {@link #writeFromTemplate} does, if the folder changed since, as by a pull which the IDE hasn't loaded
     * yet.
     *
     * @param definition the language server.
     * @param version    the version which the team ignores, or null for none.
     * @throws TemplateUpdate.NotSavedException as {@link #writeFromTemplate}: if nothing was written, with why, or if
     *                                          the write failed part of the way.
     */
    public void writeIgnoredTemplateVersion(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                                            @Nullable String version) {
        ThreadingAssertions.assertEventDispatchThread();
        var result = getServerDefinition(definition.getId()) == definition
                ? write(definition, definition.getModel().toBuilder().ignoredTemplateVersion(version).build(),
                CommandLine.KEPT, null, null, WrittenFiles.IGNORED_TEMPLATE_VERSION)
                : new UpdateResult(WriteResult.UNREGISTERED, null);
        tellOrThrowIfNotSaved(definition, result);
    }

    /**
     * Tells the listeners of this project of the change of the given write of the update of the given language server
     * from its template, or throws why nothing was written, as the update tells it.
     */
    private void tellOrThrowIfNotSaved(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                                       @NotNull UpdateResult result) {
        switch (result.write()) {
            case WRITTEN -> {
                if (result.event() != null) {
                    fireChanged(result.event());
                }
            }
            case FAILED -> {
                var failure = Objects.requireNonNull(result.failure());
                throw new TemplateUpdate.NotSavedException(
                        failure.reason(StoredInRow.folderText(project, definition.getFolder())),
                        !failure.notPutBack().isEmpty(),
                        isRefreshing(result) ? retry -> writeOnceRefreshed(definition, retry) : null);
            }
            // Removed or replaced before the write, as while a dialog asked to check out a file: nothing was written
            case UNREGISTERED -> throw new TemplateUpdate.NotSavedException(
                    LanguageServerBundle.message("template.update.removed"));
            // Written, but unregistered once it was: the folder has the update
            case UNREGISTERED_AFTER_WRITE -> {
            }
        }
    }

    private @NotNull UpdateResult write(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                                       @NotNull ProjectLanguageServerModel model,
                                       @NotNull CommandLine commandLine,
                                       @Nullable FolderRevision baseline) {
        // The command and the transport which the language server uses as the write begins: it takes those of the model
        // only if it uses them still once the folder is written, as an installer which sets others in between, as while
        // a dialog asks to check out a file, writes them next
        return write(definition, model, commandLine,
                commandLine == CommandLine.KEPT ? null : definition.getCommandLineAndTransport(), baseline,
                WrittenFiles.OF_MODEL);
    }

    /**
     * Writes the given model of the given language server as
     * {@link #write(ProjectUserDefinedLanguageServerDefinition, ProjectLanguageServerModel)} does, where the language
     * server takes the command and the transport of the model only if it still uses the given ones once the folder is
     * written.
     *
     * @param replaced the command and the transport which the model replaces, or null to keep those which the language
     *                 server uses ({@link CommandLine#KEPT}); for the command of an installer
     *                 ({@link CommandLine#OF_THIS_OS}), those which it set, which are written only if the language
     *                 server still uses them as the write runs.
     * @param baseline the revision of the folder which the model was made against, which the page of the settings
     *                 gives, or null for the one which the model of the language server was made from.
     * @param files    the files of the folder which the write changes: those of the model, or only its id
     *                 ({@link #writeId}), or only the version of its template which the team ignores
     *                 ({@link #writeIgnoredTemplateVersion}); the other files of the folder stay as they are.
     * @return what the write did, with the change which the language server took and the revision which it wrote, or
     * why the folder couldn't be written, which the caller tells the user.
     */
    private @NotNull UpdateResult write(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                                       @NotNull ProjectLanguageServerModel model,
                                       @NotNull CommandLine commandLine,
                                       @Nullable CommandLineAndTransport replaced,
                                       @Nullable FolderRevision baseline,
                                       @NotNull WrittenFiles files) {
        ThreadingAssertions.assertEventDispatchThread();
        if (isDisposed()) {
            LOGGER.debug("The project '{}' is closed: the folder of '{}' isn't written", project.getName(),
                    definition.getId());
            return closed();
        }
        if (getServerDefinition(definition.getId()) != definition) {
            // Unregistered or replaced before the write, as when its folder was removed while its settings were open:
            // nothing is written, as the folder is no longer its own
            LOGGER.debug("The language server '{}' isn't registered in the project '{}': its folder isn't written",
                    definition.getId(), project.getName());
            return new UpdateResult(WriteResult.UNREGISTERED, null);
        }
        // Before the folder changes, which the language server could otherwise not take (setModel)
        if (!model.id().equals(definition.getId())) {
            throw new IllegalArgumentException("The model of '" + model.id() + "' isn't one of '"
                    + definition.getId() + "'");
        }
        // Not the folder as it is now: a change which another process made to it since, which the model doesn't have,
        // would be written over
        var against = baseline != null ? baseline : definition.getRevision();
        if (against == null) {
            // A registered language server has the revision of its folder (register)
            throw new IllegalStateException("The language server '" + definition.getId()
                    + "' has no revision of its folder '" + definition.getFolder() + "'");
        }
        var writer = LanguageServerFolderWriter.forProject(project);
        // Asked again in the command of the write, once a dialog which asks to check out a file has let other events
        // run: the folder of a language server which replaced this one isn't this write's. Nor is the command of an
        // installer which set another one since, which the language server uses on this machine, as one which needs
        // another transport than that of the folder: that command stays, and the folder as it is
        BooleanSupplier current = () -> getServerDefinition(definition.getId()) == definition
                && (commandLine != CommandLine.OF_THIS_OS
                || Objects.equals(replaced, definition.getCommandLineAndTransport()));
        FolderRevision written;
        try {
            written = writeFolder(definition.getFolder(), model, definition.getDisplayName(),
                    commandLine == CommandLine.OF_THIS_OS ? writer.withCommandOfThisOs() : writer, files, current,
                    against);
        } catch (IOException | RuntimeException e) {
            // The write put back what it changed: a runtime error, as of a document which a plugin made read-only,
            // fails it as an error of the file system does, which the user is told, rather than the caller's Apply or
            // task
            FolderWriteFailure.rethrowIfCancellation(e);
            if (isDisposed()) {
                LOGGER.debug("The project '{}' closed: the folder of '{}' isn't written", project.getName(),
                        definition.getId());
                return closed();
            }
            return new UpdateResult(WriteResult.FAILED, null, ProjectServerFolders.failureOf(e, LOGGER,
                    "the language server '" + definition.getId() + "'", definition.getFolder()));
        }
        if (written == null) {
            // Nothing was written, as the language server was replaced by then, or, for the command of an installer,
            // uses another one, which it keeps, and whose own write, if the folder can take it, comes next
            return new UpdateResult(WriteResult.UNREGISTERED, null);
        }
        boolean mappingsChanged = !definition.getModel().mappings().equals(model.mappings());
        LanguageServerChangedEvent event;
        synchronized (lock) {
            if (disposed || snapshot.getServerDefinition(definition.getId()) != definition) {
                // Closed or unregistered once the folder was written, as by a listener of its command: only the folder
                // changes
                return new UpdateResult(WriteResult.UNREGISTERED_AFTER_WRITE, null);
            }
            // Under the lock which an installer takes to set the command, so that the change is the one of the model
            // alone: the command which an installer set during the write, which the language server keeps, isn't
            synchronized (definition) {
                var before = ProjectLanguageServerStore.toItemSettings(definition);
                definition.setModel(model, replaced, written, commandLine == CommandLine.OF_THIS_OS ? against : null);
                event = changeOf(definition, before, ProjectLanguageServerStore.toItemSettings(definition));
            }
            if (mappingsChanged) {
                definition.removeAssociations();
                snapshot = snapshot.with(definition, associationsOf(definition));
            }
        }
        RuntimeException cancellation = null;
        try {
            if (mappingsChanged) {
                projectServersChanged();
            }
        } catch (RuntimeException e) {
            // The next load of the folders of the project updates the languages again (languagesOutdated)
            if (ProjectServersLoader.isCancellation(e)) {
                cancellation = e;
            } else {
                // A bug, as of a plugin, once the language server took what the write wrote: the write is done, whose
                // revision the caller takes
                LOGGER.error("The languages of the language servers of the project '{}' couldn't be updated once the "
                        + "folder of '{}' was written: the next load of its folders updates them", project.getName(),
                        definition.getId(), e);
            }
        } finally {
            configurations.update(model);
        }
        if (cancellation != null) {
            // The language server has the model, but the caller, which would tell the listeners of the change, doesn't
            // get it: they are told here, so that its running language servers don't keep the values from before
            if (event != null && isRegistered(definition)) {
                try {
                    fireChanged(event);
                } catch (RuntimeException e) {
                    cancellation = ProjectServersLoader.withFailure(cancellation, e);
                }
            }
            throw cancellation;
        }
        return new UpdateResult(WriteResult.WRITTEN, event, null, written);
    }

    /**
     * Returns the change of the given language server from the given settings to the others, as the listeners are told
     * of it, or null if nothing changed that they are told of. The values of the inputs of its command don't change.
     * Its template is one, which the settings of the language servers find it by, as the settings of the IDE never
     * change it.
     */
    private @Nullable LanguageServerChangedEvent changeOf(
            @NotNull ProjectUserDefinedLanguageServerDefinition definition,
            @NotNull UserDefinedLanguageServerItemSettings before,
            @NotNull UserDefinedLanguageServerItemSettings after) {
        var inputValues = definition.getInputValues();
        var request = new UpdateServerDefinitionRequest(project, definition, after.getServerName(),
                after.getServerUrl(), after.getCommandLine(), after.getWorkingDir(),
                after.getUserEnvironmentVariables(), after.isIncludeSystemEnvironmentVariables(), after.getMappings(),
                after.getClientConfigurationContent(), after.getInstallerConfigurationContent(),
                after.getWorkspaceFolderStrategyConfiguration(), after.getTransport(), inputValues,
                StringUtil.notNullize(after.getIcon()));
        var event = LanguageServersRegistry.computeChangedEvent(before, inputValues, request, inputValues);
        if (Objects.equals(before.getTemplateId(), after.getTemplateId())) {
            return event;
        }
        return new LanguageServerChangedEvent(
                LanguageServerDefinitionListener.LanguageServerDefinitionEvent.UpdatedBy.USER, project, definition,
                event != null && event.nameChanged, event != null && event.commandChanged,
                event != null && event.workingDirChanged, event != null && event.userEnvironmentVariablesChanged,
                event != null && event.includeSystemEnvironmentVariablesChanged,
                event != null && event.mappingsChanged,
                event != null && event.clientConfigurationContentChanged,
                event != null && event.installerConfigurationContentChanged,
                event != null && event.workspaceFolderStrategyConfigurationChanged, true);
    }

    /**
     * Returns the given change of the given language server, or none, with a change of its command, as the values of
     * the inputs of its command changed: one whose command takes other values is started again, as one with another
     * command is.
     */
    private @NotNull LanguageServerChangedEvent withCommandChanged(
            @NotNull ProjectUserDefinedLanguageServerDefinition definition,
            @Nullable LanguageServerChangedEvent event) {
        return withLocalChanges(definition, event, true, false, false);
    }

    /**
     * Returns the given change of the given language server, with the changes of its values of this machine, which its
     * folder doesn't have: the values of the inputs of its command, as a change of its command, and its environment.
     */
    private @NotNull LanguageServerChangedEvent withLocalChanges(
            @NotNull ProjectUserDefinedLanguageServerDefinition definition,
            @Nullable LanguageServerChangedEvent event,
            boolean commandChanged,
            boolean environmentVariablesChanged,
            boolean includeSystemEnvironmentVariablesChanged) {
        return new LanguageServerChangedEvent(
                LanguageServerDefinitionListener.LanguageServerDefinitionEvent.UpdatedBy.USER, project, definition,
                event != null && event.nameChanged, commandChanged || event != null && event.commandChanged,
                event != null && event.workingDirChanged,
                environmentVariablesChanged || event != null && event.userEnvironmentVariablesChanged,
                includeSystemEnvironmentVariablesChanged
                        || event != null && event.includeSystemEnvironmentVariablesChanged,
                event != null && event.mappingsChanged,
                event != null && event.clientConfigurationContentChanged,
                event != null && event.installerConfigurationContentChanged,
                event != null && event.workspaceFolderStrategyConfigurationChanged,
                event != null && event.templateIdChanged);
    }

    /**
     * Takes the given model, which the folder of the given language server has now, as after a pull, or once an edit of
     * one of its files is saved in the IDE (G16 of #2588): the language server is updated in place, as an update of its
     * settings updates it, so that it keeps its identity, the values of its inputs and its installed flag on this
     * machine, and the listeners of this project hear of one change, with the flags of an update of its settings
     * ({@link LanguageServersRegistry#computeChangedEvent}), which start its language servers again in the same cases.
     * A change of the declarations of its inputs changes its command. Its configurations go to
     * {@link #getConfigurations()}, whose listeners send {@code workspace/didChangeConfiguration}, or start the language
     * server again for its initialization options. The command and the transport which an installer set on this machine
     * stay, unless those of the folder changed. Nothing is written. On the event dispatch thread, as {@link #register}.
     * <p>
     * What can fail before the language server takes the model, as the file associations of new mappings, or the change
     * which the listeners hear of, fails the reload, which changes nothing then. Once it took the model, what follows,
     * as the update of the languages of the language servers, goes on if a step fails, and the listeners hear of the
     * change all the same, so that the language server starts again with a new command, unless it was unregistered
     * meanwhile, whose removal they heard of: the first failure is thrown then, a bug rather than a cancellation, as
     * the cause of a {@link ProjectServersLoader.PartlyLoadedException}, which the loader tells. The steps which failed,
     * or were cancelled, run again at the next reload of the language server, also if its folder didn't change since,
     * which tells their failure again until they succeed.
     * <p>
     * The language server takes the revision of the folder which the model was read from with it, as the next write of
     * its folder is made against it: a write after a pull keeps what the pull changed, and one after a change which
     * came since the read fails, rather than write over it. Only that revision, which the read of the model gave, as a
     * revision read again would have what changed since, and the model wouldn't.
     *
     * @param definition the language server.
     * @param read       what its folder stores now, of its id.
     * @param revision   the revision of its folder which {@code read} was made from.
     * @param folder     its folder, which another name may have now.
     * @return the change, which the listeners of this project heard of, or null if nothing changed which they hear of,
     * or if the language server is no longer registered, or the project is closed.
     */
    @Nullable
    LanguageServerChangedEvent reload(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                                      @NotNull ProjectLanguageServerModel read,
                                      @NotNull FolderRevision revision,
                                      @NotNull Path folder) {
        ThreadingAssertions.assertEventDispatchThread();
        String serverId = definition.getId();
        if (!read.id().equals(serverId)) {
            throw new IllegalArgumentException("The model of '" + read.id() + "' isn't one of '" + serverId + "'");
        }
        // Those of the reload before which didn't complete, which stay until they run: a reload which fails before
        // the language server takes its model, as for mappings which fail, runs none
        Set<ReloadStep> steps = EnumSet.noneOf(ReloadStep.class);
        var unfinished = unfinishedSteps.get(definition);
        if (unfinished != null) {
            steps.addAll(unfinished);
        }
        if (revision.equals(definition.getRevision()) && folder.equals(definition.getFolder())) {
            // The folder is as the model was made from, as one whose files were saved without a change, one which this
            // project wrote, or another folder which changed
            runSteps(definition, steps);
            return null;
        }
        var previous = definition.getModel();
        var model = asWritten(previous, definition.getRevision(), read);
        // Or only the texts of its files changed, not what they give, as once a file was formatted: the language server
        // only takes the revision, which the next write is made against
        boolean changed = !previous.equals(model) || !folder.equals(definition.getFolder());
        // Those of an installer of this machine stay, unless the folder has others now, which the team shares
        boolean commandOfFolderChanged = !Objects.equals(previous.command(), model.command())
                || !previous.transport().equals(model.transport());
        boolean mappingsChanged = !previous.mappings().equals(model.mappings());
        // Before anything changes, as for a registration: mappings which fail change nothing. Only resolved, as the file
        // associations register the language ids of their mappings on the language server, which the removal of its
        // former ones would take back
        var mappings = mappingsChanged ? toServerMappings(serverId, model.mappings()) : null;
        LanguageServerChangedEvent event;
        // The one place where the language server takes what its folder has now: the model and the revision of the
        // folder which it was made from, together
        synchronized (lock) {
            if (disposed || snapshot.getServerDefinition(serverId) != definition) {
                return null;
            }
            // A model which didn't change stays the same one
            var taken = changed ? model : previous;
            // Under the lock which an installer takes to set the command, as for a write, whose change it is then: the
            // name is the one which the language server shows, which its folder gives it if it has none
            synchronized (definition) {
                var before = ProjectLanguageServerStore.toItemSettings(definition);
                before.setServerName(definition.getDisplayName());
                // What the language server has once it takes the model, before it takes it: a change which can't be
                // computed changes nothing, rather than leave a language server whose listeners never hear of its new
                // model, which the next reload, of the same revision, wouldn't tell them either
                var after = ProjectLanguageServerStore.toItemSettings(taken);
                after.setServerName(ProjectUserDefinedLanguageServerDefinition.nameOf(taken, folder));
                // The environment of this machine, which the folder never has, doesn't change with it (#2815): a change
                // which would say so would restart the language server for a change of its configuration alone
                after.setUserEnvironmentVariables(before.getUserEnvironmentVariables());
                after.setIncludeSystemEnvironmentVariables(before.isIncludeSystemEnvironmentVariables());
                if (!commandOfFolderChanged) {
                    after.setCommandLine(definition.getCommandLine());
                    after.setTransport(definition.getTransport());
                }
                event = changeOf(definition, before, after);
                if (event == null && (!folder.equals(definition.getFolder())
                        || !Objects.equals(before.getServerUrl(), after.getServerUrl()))) {
                    // A change which starts nothing again, for the pages which show it (#2774)
                    event = new LanguageServerChangedEvent(
                            LanguageServerDefinitionListener.LanguageServerDefinitionEvent.UpdatedBy.USER, project,
                            definition, false, false, false, false, false, false, false, false, false);
                }
                definition.setFolder(folder);
                // The command and the transport which its installed flag goes with, which those of the folder replace
                var installedWith = definition.getCommandLineAndTransport();
                // Not a write of an installer, whose revision a page of the settings no longer takes then
                definition.setModel(taken, commandOfFolderChanged ? installedWith : null, revision, null);
                if (commandOfFolderChanged && !installedWith.equals(definition.getCommandLineAndTransport())) {
                    // Others, which the installer installs again, as the command of another version: the flag stays
                    // only for the same ones, as the command of an installer which the team now shares
                    store.localValues().setInstallAlreadyDone(serverId, false);
                }
            }
            if (mappings != null) {
                definition.removeAssociations();
                snapshot = snapshot.with(definition, fileAssociationsOf(definition, mappings));
            }
        }
        if (!changed) {
            runSteps(definition, steps);
            return null;
        }
        if (!previous.inputs().equals(model.inputs())) {
            // The command takes the values of other inputs, or other defaults of them, as with other values
            event = withCommandChanged(definition, event);
        }
        // The language server has the model now: each step goes on after one which fails
        if (mappings != null) {
            steps.add(ReloadStep.LANGUAGES);
        }
        if (!Objects.equals(previous.workspaceFolderStrategyConfiguration(), model.workspaceFolderStrategyConfiguration())) {
            steps.add(ReloadStep.WORKSPACE_FOLDER_STRATEGY);
        }
        steps.add(ReloadStep.CONFIGURATIONS);
        steps.add(ReloadStep.TEST_HOOK);
        RuntimeException failure = null;
        try {
            failure = runStepsOf(definition, steps);
        } finally {
            // Not once it is unregistered, as by a listener of an event told before, whose removal told the listeners
            // already, as for a registration
            if (event != null && isRegistered(definition)) {
                try {
                    fireChanged(event);
                } catch (RuntimeException e) {
                    // A listener's cancellation, which the failure of a step, a bug, goes before
                    failure = ProjectServersLoader.withFailure(failure, e);
                }
            }
        }
        throwIfFailed(failure);
        return event;
    }

    /**
     * A step of a reload, once the language server took its new model, which runs again at its next reload if it
     * fails, or is cancelled.
     */
    private enum ReloadStep {
        /**
         * The update of the languages of the language servers, for new mappings.
         */
        LANGUAGES,
        /**
         * The reset of the workspace folder strategy, which reads its configuration from the language server.
         */
        WORKSPACE_FOLDER_STRATEGY,
        /**
         * The update of the configurations of the language server, which its listeners send to it, or which start it
         * again.
         */
        CONFIGURATIONS,
        /**
         * The hook of a test, which makes a step fail.
         */
        TEST_HOOK
    }

    /**
     * Runs the given steps of a reload of the given language server, which took its model, and throws the failure, as
     * {@link #runStepsOf} returns it.
     */
    private void runSteps(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                          @NotNull Set<ReloadStep> steps) {
        throwIfFailed(runStepsOf(definition, steps));
    }

    /**
     * Runs the given steps of a reload of the given language server, which took its model, each one after one which
     * fails, and keeps those which fail, or are cancelled, for its next reload, while it is registered. Each step does
     * what the language server has now, so that one which runs again at a later reload does what that one needs.
     *
     * @return the first failure, a bug rather than a cancellation, which the others are suppressed in, or null.
     */
    private @Nullable RuntimeException runStepsOf(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                                                  @NotNull Set<ReloadStep> steps) {
        RuntimeException failure = null;
        Set<ReloadStep> failed = EnumSet.noneOf(ReloadStep.class);
        for (var step : steps) {
            try {
                switch (step) {
                    case LANGUAGES -> projectServersChanged();
                    case WORKSPACE_FOLDER_STRATEGY -> definition.resetWorkspaceFolderStrategy();
                    case CONFIGURATIONS -> configurations.update(definition.getModel());
                    case TEST_HOOK -> {
                        var hook = reloadTestHook;
                        if (hook != null) {
                            hook.run();
                        }
                    }
                }
            } catch (RuntimeException e) {
                failed.add(step);
                failure = ProjectServersLoader.withFailure(failure, e);
            }
        }
        if (failed.isEmpty() || !isRegistered(definition)) {
            unfinishedSteps.remove(definition);
        } else {
            unfinishedSteps.put(definition, failed);
        }
        return failure;
    }

    /**
     * Throws the given failure of a step of a reload, if any: a cancellation as it is, and an error as the cause of a
     * {@link ProjectServersLoader.PartlyLoadedException}, which the loader tells.
     */
    private static void throwIfFailed(@Nullable RuntimeException failure) {
        if (failure != null) {
            throw ProjectServersLoader.isCancellation(failure)
                    ? failure
                    : new ProjectServersLoader.PartlyLoadedException(failure);
        }
    }

    /**
     * Sets what runs once a reload made a language server take its new model, which a test makes fail, as a step of
     * the reload which fails then.
     *
     * @param hook the hook, or null for none.
     */
    @TestOnly
    void setReloadTestHook(@Nullable Runnable hook) {
        reloadTestHook = hook;
    }

    /**
     * Returns the given model which a folder has now, with the empty texts of the given one which it had where the folder
     * has {@code {}}, as a write of an empty one gives it, and read as {@code {}} already in the given revision which
     * that model was made from: a language server whose folder was written, and which loads again, as once a teammate
     * changed another file of the folder, then doesn't take them as a change, which would start it again for its
     * initialization options. A file with {@code {}} which a pull added gives its value, as the load of the project reads
     * it, unless the folder read so without it, as for settings.json, whose text is {@code {}} when it is missing
     * ({@link LanguageServerTemplateManager#createLsTemplate}).
     */
    private static @NotNull ProjectLanguageServerModel asWritten(@NotNull ProjectLanguageServerModel previous,
                                                                 @NotNull FolderRevision previousRevision,
                                                                 @NotNull ProjectLanguageServerModel read) {
        var previousFiles = previousRevision.files();
        return read.toBuilder()
                .configuration(asWritten(previous.configuration(), previousFiles.get(SETTINGS_FILE_NAME), true,
                        read.configuration()))
                .configurationSchema(asWritten(previous.configurationSchema(),
                        previousFiles.get(SETTINGS_SCHEMA_FILE_NAME), false, read.configurationSchema()))
                .initializationOptions(asWritten(previous.initializationOptions(),
                        previousFiles.get(INITIALIZATION_OPTIONS_FILE_NAME), true, read.initializationOptions()))
                .experimental(asWritten(previous.experimental(), previousFiles.get(EXPERIMENTAL_FILE_NAME), true,
                        read.experimental()))
                .clientConfiguration(asWritten(previous.clientConfiguration(),
                        previousFiles.get(CLIENT_SETTINGS_FILE_NAME), true, read.clientConfiguration()))
                .installerConfiguration(asWritten(previous.installerConfiguration(),
                        previousFiles.get(INSTALLER_FILE_NAME), false, read.installerConfiguration()))
                .workspaceFolderStrategyConfiguration(asWritten(previous.workspaceFolderStrategyConfiguration(),
                        previousFiles.get(WORKSPACE_FOLDER_SETTINGS_FILE_NAME), false,
                        read.workspaceFolderStrategyConfiguration()))
                .build();
    }

    /**
     * Returns the given empty text which the model had, if the folder has {@code {}} for it now, and had so in the
     * revision which that model was made from, or the text which the folder has now.
     *
     * @param previous       the text of the model.
     * @param previousFile   the file of the revision which the model was made from, or null if it had none.
     * @param missingIsEmpty true if the folder reads {@code {}} for the file when it has none.
     * @param read           the text which the folder has now.
     */
    private static @Nullable String asWritten(@Nullable String previous,
                                              @Nullable String previousFile,
                                              boolean missingIsEmpty,
                                              @Nullable String read) {
        boolean wasEmpty = previousFile != null ? isEmptyObject(previousFile) : missingIsEmpty;
        return StringUtils.isBlank(previous) && wasEmpty && isEmptyObject(read) ? previous : read;
    }

    private static boolean isEmptyObject(@Nullable String text) {
        return text != null && "{}".equals(text.strip());
    }

    /**
     * Writes the model which the given change makes of the current one of the given language server, later, on the
     * event dispatch thread, outside of the caller's locks: an installer sets the command of the language server from
     * the thread of its task, under the lock of the language server. Nothing is written if the language server is no
     * longer registered by then, also not into the folder of another one which replaced it with the same id.
     *
     * @param definition  the language server.
     * @param change      the change of its model.
     * @param commandLine where the command of the model goes: {@link CommandLine#KEPT} for a change which leaves the
     *                    command as it is; the command of an installer goes through the other {@code writeLater}.
     */
    void writeLater(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                    @NotNull UnaryOperator<ProjectLanguageServerModel> change,
                    @NotNull CommandLine commandLine) {
        ApplicationManager.getApplication().invokeLater(() -> writeNow(definition, change, commandLine, true),
                project.getDisposed());
    }

    /**
     * Writes the model which the given change makes of the current one of the given language server, if it is still
     * registered. A folder which has the revision of the model on disk, which the VFS hasn't read yet, as after a
     * change made outside of the IDE and undone, is written again once the VFS has read it, once.
     */
    private void writeNow(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                          @NotNull UnaryOperator<ProjectLanguageServerModel> change,
                          @NotNull CommandLine commandLine,
                          boolean mayRetry) {
        if (getServerDefinition(definition.getId()) != definition) {
            return;
        }
        var result = write(definition, change.apply(definition.getModel()), commandLine, null);
        if (mayRetry && isRefreshing(result)) {
            writeOnceRefreshed(definition, () -> writeNow(definition, change, commandLine, false));
            return;
        }
        notifyIfFailed(definition, result, false);
    }

    /**
     * Writes the model which the given change makes of the current one of the given language server later, as
     * {@link #writeLater(ProjectUserDefinedLanguageServerDefinition, UnaryOperator, CommandLine)} does, under the key
     * of this OS, if the language server still uses the given command and transport then, which an installer set, and
     * as the write runs: not once the user applied others, or the installer set others, whose write comes next, or
     * which the language server keeps on this machine as their transport isn't that of the folder. Nor if the folder
     * has another transport by then, which the command doesn't take: the language server keeps them on this machine,
     * and the user is told, as when the folder had another transport already ({@link ProjectLanguageServerStore}).
     *
     * @param definition the language server.
     * @param change     the change of its model.
     * @param installed  the command and the transport which the installer set.
     */
    void writeLater(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                    @NotNull UnaryOperator<ProjectLanguageServerModel> change,
                    @NotNull CommandLineAndTransport installed) {
        ApplicationManager.getApplication().invokeLater(() -> writeInstalledNow(definition, change, installed, true),
                project.getDisposed());
    }

    /**
     * Writes the command of an installer as
     * {@link #writeLater(ProjectUserDefinedLanguageServerDefinition, UnaryOperator, CommandLineAndTransport)} does,
     * now, and once more once the VFS has read the folder, if it hadn't read the revision of the model on disk.
     */
    private void writeInstalledNow(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                                   @NotNull UnaryOperator<ProjectLanguageServerModel> change,
                                   @NotNull CommandLineAndTransport installed,
                                   boolean mayRetry) {
        // One sample, under the lock which the installer takes to set them, which the write then replaces: another
        // command which the installer sets in between isn't taken for this one
        if (getServerDefinition(definition.getId()) != definition
                || !installed.equals(definition.getCommandLineAndTransport())) {
            return;
        }
        var model = change.apply(definition.getModel());
        // The transport of the folder, which all OSes share, may have changed since the installer set its command, as
        // by an Apply which wrote another one while the installer ran
        if (!installed.transport().equals(model.transport())) {
            ProjectLanguageServerStore.notifyTransportKept(definition);
            return;
        }
        var result = write(definition, model, CommandLine.OF_THIS_OS, installed, null, WrittenFiles.OF_MODEL);
        if (mayRetry && isRefreshing(result)) {
            writeOnceRefreshed(definition, () -> writeInstalledNow(definition, change, installed, false));
            return;
        }
        notifyIfFailed(definition, result, true);
    }

    private static boolean isRefreshing(@NotNull UpdateResult result) {
        return result.failure() != null && result.failure().kind() == FolderWriteFailure.Kind.REFRESHING;
    }

    /**
     * Runs the given write of the folder of the given language server again once the VFS has read the folder, which
     * has the revision of the model on disk: the VFS then has it too, and the write writes.
     */
    private void writeOnceRefreshed(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                                    @NotNull Runnable write) {
        ProjectServerFolders.refreshThen(definition.getFolder(),
                () -> ApplicationManager.getApplication().invokeLater(write, project.getDisposed()));
    }

    /**
     * Where the command of a model which is written goes, and whether the language server takes it with its transport.
     */
    @ApiStatus.Internal
    enum CommandLine {
        /**
         * Written where the folder has it, as under the key of this OS if it has one, and taken by the language server.
         */
        OF_MODEL,
        /**
         * The command of an installer, which is the one of this machine: written under the key of this OS, and taken
         * by the language server.
         */
        OF_THIS_OS,
        /**
         * The command and the transport of the folder, which the model has, and which the folder keeps; the language
         * server keeps those which it uses, which an installer may have set on this machine only.
         */
        KEPT
    }

    /**
     * The files of the folder which a write changes.
     */
    private enum WrittenFiles {
        /**
         * Those of the model, its base included: a file which the model doesn't have is deleted, as the files of
         * {@code base/} for a model without a base.
         */
        OF_MODEL,
        /**
         * The id and the template id of {@code template.json} only ({@link #writeId}).
         */
        ID,
        /**
         * The version of the template which the team ignores, in {@code template.json}, only
         * ({@link #writeIgnoredTemplateVersion}).
         */
        IGNORED_TEMPLATE_VERSION
    }

    private boolean isDisposed() {
        synchronized (lock) {
            return disposed;
        }
    }

    /**
     * Returns the result of a write once the project is closed, which writes nothing.
     */
    private @NotNull UpdateResult closed() {
        return new UpdateResult(WriteResult.FAILED, null,
                FolderWriteFailure.of(FolderWriteException.projectClosed(project)));
    }

    /**
     * Tells the user why the folder of the given language server couldn't be written, for a write which no dialog
     * tells of, unless the project is closed.
     *
     * @param ofInstaller true for the write of the command which an installer set.
     * @return the given result.
     */
    private @NotNull UpdateResult notifyIfFailed(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                                                 @NotNull UpdateResult result,
                                                 boolean ofInstaller) {
        if (result.failure() != null && !isDisposed()) {
            ProjectServerFolders.notifyWriteFailed(project, definition.getDisplayName(), definition.getFolder(),
                    result.failure(), ofInstaller);
        }
        return result;
    }

    /**
     * Writes the given files of the folder of the given model, unless the write is no longer current as its command
     * runs.
     *
     * @return the revision which was written, as the write wrote it, rather than read again, as a change made since,
     * which the model doesn't have, would be taken for one which it has; or null if nothing was written, as the write
     * was no longer current.
     */
    private @Nullable FolderRevision writeFolder(@NotNull Path folderPath,
                                                 @NotNull ProjectLanguageServerModel model,
                                                 @NotNull String name,
                                                 @NotNull LanguageServerFolderWriter writer,
                                                 @NotNull WrittenFiles files,
                                                 @NotNull BooleanSupplier current,
                                                 @NotNull FolderRevision baseline) throws IOException {
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath);
        // Against the revision which the model was made from: the write fails if the folder no longer has it, rather
        // than write over a change which the model doesn't have.
        // From the files, not from what the user typed in an editor and didn't save: a file which would change while it
        // has unsaved changes isn't written (FolderWriteFailure.Kind.UNSAVED)
        var existing = new LanguageServerFolderContent(baseline.files());
        var content = switch (files) {
            case OF_MODEL -> writer.write(model, existing);
            case ID -> writer.writeId(model, existing);
            case IGNORED_TEMPLATE_VERSION -> writer.writeIgnoredTemplateVersion(model, existing);
        };
        boolean written = ProjectServerFolders.write(project, folderPath, folder, baseline,
                FolderRevision.Format.LANGUAGE_SERVER, content, current,
                () -> LanguageServerFolderContent.read(folder).files(),
                LanguageServerBundle.message("language.server.project.write.command", name), store);
        return written ? baseline.written(content.files(), content.deletions()) : null;
    }

    /**
     * Tells, in this project, of the language servers of this project whose template a later LSP4IJ improved (#2589),
     * once a load of the folders of the project registered them: each load checks them once, as one may bring a
     * language server whose template changed, or the update of a teammate, after which the language server is no
     * longer told of. On the event dispatch thread, as the load.
     */
    void checkTemplateUpdates() {
        templateUpdates.check();
    }

    /**
     * Returns the last check of {@link #checkTemplateUpdates}, which completes with the notifications which it showed.
     *
     * @return the last check.
     */
    @TestOnly
    @NotNull CompletableFuture<List<Notification>> getTemplateCheck() {
        return templateUpdates.getLastCheck();
    }

    /**
     * Tells the listeners of this project of the given change of one of its language servers, which a caller of
     * {@link #update} without notification tells later.
     *
     * @param event the change.
     */
    public void fireChanged(@NotNull LanguageServerChangedEvent event) {
        if (event.changesInstallation()) {
            // Before the listeners, which restart the language servers whose installer doesn't start them (#2924)
            ServerInstallerBase.checkAgainAfterChange(event.serverDefinition.getServerInstaller(), true);
        }
        fire(listener -> listener.handleChanged(event));
    }

    /**
     * Adds a listener of the language servers of this project, which hears of the language servers of the IDE that a
     * language server of the project shadows, or no longer shadows, too. It is removed when the project closes.
     *
     * @param listener the listener.
     */
    public void addLanguageServerDefinitionListener(@NotNull LanguageServerDefinitionListener listener) {
        listeners.add(listener);
    }

    public void removeLanguageServerDefinitionListener(@NotNull LanguageServerDefinitionListener listener) {
        listeners.remove(listener);
    }

    /**
     * Returns the place of the first file association of the given language server among those of the project, or -1.
     *
     * @param definition a language server of this project.
     * @return the place of its first file association, or -1 if it has none.
     */
    public int getMappingOrder(@NotNull LanguageServerDefinition definition) {
        return snapshot.getMappingOrder(definition);
    }

    @Override
    public void dispose() {
        Snapshot closed;
        synchronized (lock) {
            disposed = true;
            closed = snapshot;
            snapshot = Snapshot.EMPTY;
        }
        // The values of this machine of the language servers which the project had, which a save of its workspace after
        // it keeps
        store.detachLocalValues(closed.getServerDefinitions());
        listeners.clear();
        if (closed.isEmpty()) {
            return;
        }
        for (var definition : closed.getServerDefinitions()) {
            definition.removeAssociations();
            definition.resetWorkspaceFolderStrategy();
        }
        // The languages of the closed project are no longer those of a language server
        var registry = ApplicationManager.getApplication().getServiceIfCreated(LanguageServersRegistry.class);
        if (registry != null) {
            registry.projectServersChanged();
        }
    }

    private @NotNull List<LanguageServerFileAssociation> associationsOf(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
        return associationsOf(definition, definition.getModel().mappings());
    }

    private @NotNull List<LanguageServerFileAssociation> associationsOf(
            @NotNull ProjectUserDefinedLanguageServerDefinition definition,
            @NotNull List<ServerMappingSettings> mappings) {
        return fileAssociationsOf(definition, toServerMappings(definition.getId(), mappings));
    }

    /**
     * Returns the file associations of the given mappings of the given language server, whose language ids it takes.
     */
    private static @NotNull List<LanguageServerFileAssociation> fileAssociationsOf(
            @NotNull ProjectUserDefinedLanguageServerDefinition definition,
            @NotNull List<ServerMapping> mappings) {
        var registry = LanguageServersRegistry.getInstance();
        return mappings.stream()
                .map(mapping -> registry.createFileAssociation(definition, mapping))
                .filter(Objects::nonNull)
                .toList();
    }

    /**
     * Tells each listener of this project of the given event, also after one which fails, whose error is logged as a
     * bug, and also in a load which is cancelled, as the change which they hear of is made: they are told outside of its
     * cancellation. A listener which cancels what it does goes on up, once the others heard of the change.
     */
    private void fire(@NotNull Consumer<LanguageServerDefinitionListener> event) {
        ProgressManager.getInstance().executeNonCancelableSection(() -> {
            RuntimeException cancellation = null;
            for (var listener : listeners) {
                try {
                    event.accept(listener);
                } catch (ProcessCanceledException e) {
                    cancellation = ProjectServersLoader.withFailure(cancellation, e);
                } catch (Exception e) {
                    LOGGER.error("Error while telling a listener of the language servers of the project '{}'",
                            project.getName(), e);
                }
            }
            if (cancellation != null) {
                throw cancellation;
            }
        });
    }

    private void notifyRefused(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                               @NotNull LanguageServerDefinition pluginServer) {
        LOGGER.warn("The language server '{}' of the project '{}' isn't registered: its id '{}' is the one of the "
                        + "language server '{}' of a plugin", definition.getDisplayName(), project.getName(),
                definition.getId(), pluginServer.getDisplayName());
        Notifications.Bus.notify(new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                definition.getDisplayName(),
                refusalText(definition.getDisplayName(), definition.getFolder(), pluginServer),
                NotificationType.WARNING), project);
    }

    /**
     * Returns the text which tells why the language server of the given model, which the given folder stores, would be
     * refused, as a language server of a plugin has its id, which a project can't replace, or null if no such one has
     * it. The loader tells it as the problem of the folder, once, until the folder has another id, rather than as each
     * load of the changes of {@code .lsp4ij} registers it again.
     *
     * @param model  the language server, as its folder stores it.
     * @param folder the folder of the language server.
     * @return the text, or null.
     */
    @Nullable
    String refusalOf(@NotNull ProjectLanguageServerModel model, @NotNull Path folder) {
        var pluginServer = LanguageServersRegistry.getInstance().getServerDefinition(model.id());
        if (pluginServer == null || pluginServer instanceof UserDefinedLanguageServerDefinition) {
            return null;
        }
        return refusalText(ProjectUserDefinedLanguageServerDefinition.nameOf(model, folder), folder, pluginServer);
    }

    private static @NotNull String refusalText(@NotNull String name,
                                               @NotNull Path folder,
                                               @NotNull LanguageServerDefinition pluginServer) {
        return LanguageServerBundle.message("language.server.project.plugin.id.refused",
                StringUtil.escapeXmlEntities(name),
                StringUtil.escapeXmlEntities(String.valueOf(folder.getFileName())),
                StringUtil.escapeXmlEntities(pluginServer.getDisplayName()));
    }
}
