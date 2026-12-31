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

import com.intellij.execution.RunManager;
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
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.concurrency.ThreadingAssertions;
import com.redhat.devtools.lsp4ij.LSPNotificationConstants;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager.UpdateDebugAdapterServerRequest;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition.CommandLineAndTransport;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterServerListener;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterServerListener.AddedEvent;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterServerListener.ChangedEvent;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterServerListener.RemovedEvent;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateManager;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings;
import com.redhat.devtools.lsp4ij.installation.ServerInstallerBase;
import com.redhat.devtools.lsp4ij.templates.TemplateUpdate;
import com.redhat.devtools.lsp4ij.templates.TemplateUpdates;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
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
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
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
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * The user-defined debug adapters which a project shares in its folders {@code .lsp4ij/dap/<name>/} (#2588), which
 * debug the files and the run configurations of that project only. {@link DebugAdapterManager} gives them with the
 * debug adapters of the IDE and of the plugins to the methods which take a project, as
 * {@link DebugAdapterManager#getDebugAdapterServers(Project)}, and the methods without a project give none of them.
 * <p>
 * A debug adapter of the project with the id of a debug adapter of the IDE replaces it in this project only: the debug
 * adapter of the IDE is shadowed, and the other projects keep it. One with the id of a debug adapter of a plugin is
 * refused, as the factory of that one is code, which a folder can't give.
 * <p>
 * The changes tell the listeners of this project only, with the events of {@link DebugAdapterServerListener}, which
 * the listeners of {@link DebugAdapterManager} don't get: a debug adapter which is shadowed is removed in this project,
 * and added again once the debug adapter of the project goes.
 */
@Service(Service.Level.PROJECT)
@ApiStatus.Internal
public final class ProjectDebugAdapters implements Disposable {

    private static final Logger LOGGER = LoggerFactory.getLogger(ProjectDebugAdapters.class);

    /**
     * The debug adapters of a project, by their id in the order of their registration, which a change replaces as a
     * whole, so that a reader of any thread sees all of one state. A reader which asks several questions of one
     * operation asks them of one snapshot, so that it never sees a debug adapter of the IDE and the debug adapter of the
     * project which replaces it together.
     */
    @ApiStatus.Internal
    public static final class Snapshot {

        // A map which takes a null key, as those of the other snapshots: a debug adapter of the IDE whose settings have
        // no id, as in a file edited by hand, has a null id, which every check of the debug adapters for a file asks
        // the snapshot about (isShadowed)
        private static final Snapshot EMPTY = new Snapshot(Collections.emptyMap());

        private final @NotNull Map<String, ProjectUserDefinedDebugAdapterServerDefinition> byId;

        private Snapshot(@NotNull Map<String, ProjectUserDefinedDebugAdapterServerDefinition> byId) {
            this.byId = Collections.unmodifiableMap(byId);
        }

        private @NotNull Snapshot with(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition) {
            Map<String, ProjectUserDefinedDebugAdapterServerDefinition> definitions = new LinkedHashMap<>(byId);
            definitions.put(definition.getId(), definition);
            return new Snapshot(definitions);
        }

        private @NotNull Snapshot without(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition) {
            Map<String, ProjectUserDefinedDebugAdapterServerDefinition> definitions = new LinkedHashMap<>(byId);
            definitions.remove(definition.getId());
            return new Snapshot(definitions);
        }

        /**
         * Returns true if the project has no debug adapter.
         *
         * @return true if the project has no debug adapter.
         */
        public boolean isEmpty() {
            return byId.isEmpty();
        }

        /**
         * Returns the debug adapter of the project with the given id.
         *
         * @param serverId the id of the debug adapter.
         * @return the debug adapter, or null if the project has none of that id.
         */
        public @Nullable ProjectUserDefinedDebugAdapterServerDefinition getDebugAdapterServer(@NotNull String serverId) {
            return byId.get(serverId);
        }

        /**
         * Returns the debug adapters of the project, in the order of their registration.
         *
         * @return the debug adapters of the project.
         */
        public @NotNull Collection<ProjectUserDefinedDebugAdapterServerDefinition> getDebugAdapterServers() {
            return byId.values();
        }

        /**
         * Returns true if the given debug adapter is shadowed in the project: it isn't one of the project, and the
         * project has one of its id.
         *
         * @param definition a debug adapter.
         * @return true if the debug adapter is shadowed, and false otherwise.
         */
        public boolean isShadowed(@NotNull DebugAdapterServerDefinition definition) {
            return !(definition instanceof ProjectUserDefinedDebugAdapterServerDefinition)
                    && byId.containsKey(definition.getId());
        }

        /**
         * Returns the given debug adapters of the IDE and of the plugins but those which a debug adapter of the project
         * replaces, and then the debug adapters of the project.
         *
         * @param servers the debug adapters of the IDE and of the plugins.
         * @return the debug adapters of the project.
         */
        public @NotNull List<DebugAdapterServerDefinition> withServersOf(
                @NotNull Collection<DebugAdapterServerDefinition> servers) {
            List<DebugAdapterServerDefinition> definitions = new ArrayList<>(servers.size() + byId.size());
            for (var definition : servers) {
                if (!isShadowed(definition)) {
                    definitions.add(definition);
                }
            }
            definitions.addAll(byId.values());
            return Collections.unmodifiableList(definitions);
        }
    }

    /**
     * What a write of the folder of a debug adapter of the project did.
     */
    public enum WriteResult {
        /**
         * The folder was written, and the debug adapter has the new model.
         */
        WRITTEN,
        /**
         * Nothing was written, as a file or a directory of the folder can't be, or as the project is closed.
         */
        FAILED,
        /**
         * The debug adapter was unregistered or replaced by another one of its id, before the write, as when its folder
         * was removed while its settings were open, or meanwhile, as while a dialog asked to check out a file of the
         * VCS, or the project closed: nothing was written, and the debug adapter, which is gone, doesn't change.
         */
        UNREGISTERED,
        /**
         * The folder was written, but the debug adapter was unregistered once it was, as by a listener of the command
         * of the write, or the project closed: the debug adapter, which is gone, doesn't take the new model.
         */
        UNREGISTERED_AFTER_WRITE
    }

    /**
     * What an update of a debug adapter of the project did.
     *
     * @param write the write of its folder.
     * @param event the change, which the listeners of the project are told of, or null if nothing changed, or if the
     *              debug adapter didn't change, as {@link #write()} says.
     * @param failure why the folder wasn't written, for a {@link WriteResult#FAILED} write, and null otherwise.
     * @param revision the revision of the folder which the write wrote, which the debug adapter has now, for a
     *                 {@link WriteResult#WRITTEN} write, and null otherwise: the page of its settings writes against it
     *                 next.
     */
    public record UpdateResult(@NotNull WriteResult write,
                               @Nullable ChangedEvent event,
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
                            @Nullable ChangedEvent event,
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
        public UpdateResult(@NotNull WriteResult write, @Nullable ChangedEvent event) {
            this(write, event, null);
        }
    }

    private final @NotNull Project project;
    private final @NotNull ProjectDebugAdapterStore store;
    // Tells of the debug adapters whose template a later LSP4IJ improved, once after each load (G23 of #2588)
    private final @NotNull ProjectTemplateUpdates templateUpdates;
    private final List<DebugAdapterServerListener> listeners = new CopyOnWriteArrayList<>();
    private final List<DebugConfigurationIdsListener> debugConfigurationIdsListeners = new CopyOnWriteArrayList<>();

    /**
     * Told of the new ids which a write of the folder of a debug adapter of the project gave its debug configurations,
     * which the run configurations of the project follow already: the editor of a run configuration, which edits a
     * copy of it which the project doesn't have, follows them too, or it would refer to the old ids once it is applied.
     */
    @FunctionalInterface
    public interface DebugConfigurationIdsListener {

        /**
         * Tells of the new ids of the debug configurations of the given debug adapter: one of the project, or one of
         * the IDE whose ids the run configurations take back once the copy of it which the project had is gone.
         *
         * @param definition       the debug adapter.
         * @param configurationIds the new id of each debug configuration, by its debug mode and its old id.
         */
        void debugConfigurationIdsRenamed(@NotNull DebugAdapterServerDefinition definition,
                                          @NotNull Map<DebugMode, Map<String, String>> configurationIds);
    }
    // The changes take the lock, and tell the listeners once they leave it; the readers take none
    private final Object lock = new Object();
    private volatile @NotNull Snapshot snapshot = Snapshot.EMPTY;
    // Set once the project closes, under the lock: a later change does nothing
    private boolean disposed;
    // Runs once a reload made a debug adapter take its new model, which a test makes fail
    private volatile @Nullable Runnable reloadTestHook;
    // The steps of the reload of each debug adapter which failed, or were cancelled, once it took its new model, by
    // what they do, which its next reload runs again. On the event dispatch thread, as the reloads
    private final Map<ProjectUserDefinedDebugAdapterServerDefinition, Map<Object, Runnable>> unfinishedSteps =
            new HashMap<>();
    // The new ids which a copy of a debug adapter of the IDE in the project, as by Copy to Project, gave the debug
    // configurations which it copied, by their debug mode and their ids in the IDE, by the id of the debug adapter: the
    // run configurations, which followed them, take back the ids of the debug adapter of the IDE once the copy goes, as
    // by Remove, or a pull or a branch without it, and the new ids again once it comes back in this session. On the
    // event dispatch thread
    private final Map<String, Map<DebugMode, Map<String, String>>> copiedConfigurationIds = new HashMap<>();

    public ProjectDebugAdapters(@NotNull Project project) {
        this.project = project;
        this.store = new ProjectDebugAdapterStore(this);
        this.templateUpdates = new ProjectTemplateUpdates(project, DAPTemplateManager::getInstance,
                () -> !snapshot.getDebugAdapterServers().isEmpty(),
                () -> TemplateUpdates.findOutdatedDebugAdapters(project));
    }

    public static @NotNull ProjectDebugAdapters getInstance(@NotNull Project project) {
        return project.getService(ProjectDebugAdapters.class);
    }

    /**
     * Returns the debug adapters of the given project, if it has any yet: a project whose debug adapters were never
     * asked for has none, and the default project or a disposed one never has any.
     *
     * @param project the project.
     * @return the debug adapters of the project, or null if it has none.
     */
    public static @Nullable ProjectDebugAdapters getInstanceIfCreated(@NotNull Project project) {
        if (project.isDefault() || project.isDisposed()) {
            return null;
        }
        return project.getServiceIfCreated(ProjectDebugAdapters.class);
    }

    /**
     * Returns the debug adapters of the given project as they are now, which several questions of one operation ask:
     * none for a project whose debug adapters were never asked for, for the default project and for a disposed one.
     *
     * @param project the project, or null for none.
     * @return the debug adapters of the project.
     */
    public static @NotNull Snapshot getSnapshot(@Nullable Project project) {
        var adapters = project != null ? getInstanceIfCreated(project) : null;
        return adapters != null ? adapters.getSnapshot() : Snapshot.EMPTY;
    }

    public @NotNull Project getProject() {
        return project;
    }

    public @NotNull ProjectDebugAdapterStore getStore() {
        return store;
    }

    /**
     * Returns the debug adapter of the project with the given id.
     *
     * @param serverId the id of the debug adapter.
     * @return the debug adapter, or null if the project has none of that id.
     */
    public @Nullable ProjectUserDefinedDebugAdapterServerDefinition getDebugAdapterServer(@NotNull String serverId) {
        return snapshot.getDebugAdapterServer(serverId);
    }

    /**
     * Returns the debug adapters of the project as they are now, which several questions of one operation ask.
     *
     * @return the debug adapters of the project.
     */
    public @NotNull Snapshot getSnapshot() {
        return snapshot;
    }

    /**
     * Returns the debug adapters of the project, in the order of their registration.
     *
     * @return the debug adapters of the project.
     */
    public @NotNull Collection<ProjectUserDefinedDebugAdapterServerDefinition> getDebugAdapterServers() {
        return snapshot.getDebugAdapterServers();
    }

    /**
     * Returns what the given function makes of the debug adapters of the project, under the lock of their registration,
     * which also moves the environment of this machine which the store keeps of a debug adapter whose folder is gone
     * (#2815): the function sees both as one registration leaves them, as a save of the workspace, which can run on
     * another thread, needs.
     *
     * @param function the function, which must not register or unregister a debug adapter.
     * @param <T>      what it returns.
     * @return what it returns.
     */
    <T> T withDebugAdapterServers(
            @NotNull Function<Collection<ProjectUserDefinedDebugAdapterServerDefinition>, T> function) {
        synchronized (lock) {
            return function.apply(snapshot.getDebugAdapterServers());
        }
    }

    /**
     * Registers the debug adapter of the given model, which the given folder stores, as
     * {@link #register(ProjectUserDefinedDebugAdapterServerDefinition)} does.
     *
     * @param model  the debug adapter, as its folder stores it.
     * @param folder the folder of the debug adapter.
     * @return the debug adapter, or null if it is refused.
     */
    public @Nullable ProjectUserDefinedDebugAdapterServerDefinition register(@NotNull ProjectDebugAdapterModel model,
                                                                             @NotNull Path folder) {
        var definition = new ProjectUserDefinedDebugAdapterServerDefinition(project, model, folder);
        return register(definition) ? definition : null;
    }

    /**
     * Registers the debug adapter of the given model, which was read from the given revision of the given folder, as
     * {@link #register(ProjectUserDefinedDebugAdapterServerDefinition, FolderRevision)} does.
     *
     * @param model    the debug adapter, as its folder stores it.
     * @param folder   the folder of the debug adapter.
     * @param revision the revision of the folder which the model was read from.
     * @return the debug adapter, or null if it is refused.
     */
    public @Nullable ProjectUserDefinedDebugAdapterServerDefinition register(@NotNull ProjectDebugAdapterModel model,
                                                                             @NotNull Path folder,
                                                                             @NotNull FolderRevision revision) {
        var definition = new ProjectUserDefinedDebugAdapterServerDefinition(project, model, folder);
        return register(definition, revision) ? definition : null;
    }

    /**
     * Registers the given debug adapter of this project, as
     * {@link #register(ProjectUserDefinedDebugAdapterServerDefinition, FolderRevision)} does, with the revision of its
     * folder as it is now on disk, which its model is taken to be made from. Only for a debug adapter whose folder the
     * caller just wrote, which has the files of its model then, or whose folder is missing, as one which the user
     * creates: a model which the caller read from the folder before would be paired with what the folder has now, and a
     * change made in between would be written over. A caller which read the model from the folder gives the revision
     * which it read it from ({@link FolderRevision#of}) to
     * {@link #register(ProjectUserDefinedDebugAdapterServerDefinition, FolderRevision)}. A folder which can't be read
     * refuses the debug adapter, which the log tells, rather than pair its model with a revision which the folder may
     * not have, against which each write would fail.
     *
     * @param definition the debug adapter.
     * @return true if it is registered, and false if it is refused, if its folder can't be read, if the project has a
     * debug adapter of its id, or if the project is closed.
     */
    public boolean register(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition) {
        FolderRevision revision;
        try {
            revision = FolderRevision.readFromDisk(definition.getFolder(), FolderRevision.Format.DEBUG_ADAPTER);
        } catch (IOException e) {
            LOGGER.warn("The debug adapter '{}' isn't registered: its folder '{}' can't be read", definition.getId(),
                    definition.getFolder(), e);
            // As the callers of the IDE, which don't know of the folders of a project, don't tell
            Notifications.Bus.notify(new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                    definition.getDisplayName(),
                    DAPBundle.message("dap.project.folder.unreadable",
                            StringUtil.escapeXmlEntities(definition.getDisplayName()),
                            StringUtil.escapeXmlEntities(String.valueOf(definition.getFolder().getFileName())),
                            StringUtil.escapeXmlEntities(FolderWriteFailure.describe(e))),
                    NotificationType.WARNING), project);
            return false;
        }
        return register(definition, revision);
    }

    /**
     * Registers the given debug adapter of this project, without writing its folder: the run configurations of this
     * project which refer to its id use it, and Debug from a file of this project uses it before the debug adapters of
     * the IDE. A debug adapter of the IDE with its id is removed from this project first, and one of a plugin refuses
     * it, which a notification tells. Once the project is closed, nothing is registered. On the event dispatch thread,
     * as the listeners change the views of the debug adapters.
     *
     * @param definition the debug adapter.
     * @param revision   the revision of its folder which its model was read from, which its writes are made against.
     * @return true if it is registered, and false if it is refused, if the project has a debug adapter of its id, or if
     * the project is closed.
     */
    public boolean register(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                            @NotNull FolderRevision revision) {
        return register(definition, revision, null);
    }

    /**
     * Registers the given debug adapter of this project, as {@link #register(ProjectUserDefinedDebugAdapterServerDefinition,
     * FolderRevision)} does, with the given environment on this machine, which it has before the listeners are told of
     * it.
     *
     * @param environment its environment, or null to take the one which was kept for its id and its folder.
     */
    private boolean register(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                             @NotNull FolderRevision revision,
                             @Nullable EnvironmentVariablesData environment) {
        ThreadingAssertions.assertEventDispatchThread();
        if (definition.getProject() != project) {
            throw new IllegalArgumentException("The debug adapter '" + definition.getId() + "' is one of the project '"
                    + definition.getProject().getName() + "', not of '" + project.getName() + "'");
        }
        String serverId = definition.getId();
        var shadowed = DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId);
        if (shadowed != null && !(shadowed instanceof UserDefinedDebugAdapterServerDefinition)) {
            notifyRefused(definition, shadowed);
            return false;
        }
        synchronized (lock) {
            if (disposed) {
                LOGGER.debug("The project '{}' is closed: '{}' isn't registered", project.getName(), serverId);
                return false;
            }
            if (snapshot.getDebugAdapterServer(serverId) != null) {
                LOGGER.warn("The project '{}' has a debug adapter of the id '{}' already: '{}' isn't registered",
                        project.getName(), serverId, definition.getDisplayName());
                return false;
            }
            definition.setRevision(revision);
            snapshot = snapshot.with(definition);
            // The one of the debug adapter of its id and folder which went with its folder, as by a checkout of another
            // branch, which comes back with it, unless it was created with one, as a copy of a debug adapter of the IDE
            store.giveBackEnvironment(definition);
            if (environment != null) {
                ProjectDebugAdapterStore.setEnvironment(definition, environment);
            }
        }
        // Each one, also once a listener cancelled what it does
        ProjectServersLoader.runEach(
                () -> {
                    if (shadowed != null) {
                        fire(listener -> listener.handleRemoved(new RemovedEvent(List.of(shadowed))));
                    }
                },
                () -> fire(listener -> listener.handleAdded(new AddedEvent(List.of(definition)))),
                () -> {
                    // A copy of a debug adapter of the IDE which came back, as with a branch which has it
                    var copied = copiedConfigurationIds.get(serverId);
                    var restored = copied != null && shadowed != null
                            ? restorable(copied, shadowed, definition)
                            : Map.<DebugMode, Map<String, String>>of();
                    if (!restored.isEmpty()) {
                        renameDebugConfigurationIds(definition, restored);
                    }
                });
        // Not once a listener unregistered it, as the caller would take it for registered, as Move to Project, which
        // then removes the debug adapter of the IDE
        return getDebugAdapterServer(serverId) == definition;
    }

    /**
     * Unregisters the given debug adapter of this project, without deleting its folder: the debug adapter of the IDE
     * which it shadowed comes back in this project. Once the project is closed, its debug adapters are gone already. On
     * the event dispatch thread, as {@link #register}.
     *
     * @param definition the debug adapter.
     */
    public void unregister(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition) {
        unregister(definition, false);
    }

    /**
     * Unregisters the given debug adapter of this project, whose folder is gone, as by a checkout of another branch, a
     * stash or a rebase, as {@link #unregister(ProjectUserDefinedDebugAdapterServerDefinition)} does, but its
     * environment on this machine is kept, by its id and its folder, and the workspace of the project saves it: a debug
     * adapter of that id and folder which registers later, as once the branch is checked out again, takes it. On the
     * event dispatch thread, as {@link #register}.
     *
     * @param definition the debug adapter.
     */
    void unregisterGone(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition) {
        unregister(definition, true);
    }

    private void unregister(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition, boolean gone) {
        ThreadingAssertions.assertEventDispatchThread();
        String serverId = definition.getId();
        synchronized (lock) {
            if (disposed) {
                LOGGER.debug("The project '{}' is closed: '{}' is unregistered already", project.getName(), serverId);
                return;
            }
            if (snapshot.getDebugAdapterServer(serverId) != definition) {
                return;
            }
            snapshot = snapshot.without(definition);
            if (gone) {
                store.keepEnvironment(definition);
            } else {
                store.forgetEnvironment(definition);
            }
        }
        unfinishedSteps.remove(definition);
        var unshadowed = DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId);
        // Each one, also once a listener cancelled what it does
        ProjectServersLoader.runEach(
                () -> fire(listener -> listener.handleRemoved(new RemovedEvent(List.of(definition)))),
                () -> ServerInstallerBase.serverRemoved(definition.getServerInstaller()),
                () -> {
                    if (unshadowed != null) {
                        fire(listener -> listener.handleAdded(new AddedEvent(List.of(unshadowed))));
                    }
                },
                () -> {
                    // The run configurations which followed a copy of the debug adapter of the IDE take back its ids,
                    // those which it still has
                    var copied = copiedConfigurationIds.get(serverId);
                    var restored = copied != null && unshadowed != null
                            ? restorable(copied, unshadowed, definition)
                            : Map.<DebugMode, Map<String, String>>of();
                    if (!restored.isEmpty()) {
                        renameRunConfigurations(unshadowed, inverseOf(restored));
                    }
                });
    }

    /**
     * Returns those of the given new ids which a copy of a debug adapter of the IDE gave its debug configurations whose
     * old ids the given debug adapter of the IDE still has, if any, and whose new ids the given copy has: those which
     * the run configurations which followed the copy take back once it goes, and again once it comes back. One which
     * either lacks, as a debug configuration which a pull deleted from the copy, leaves the others. Without a debug
     * adapter of the IDE, as once Move to Project removed it, those which the copy has.
     */
    private static @NotNull Map<DebugMode, Map<String, String>> restorable(
            @NotNull Map<DebugMode, Map<String, String>> copied,
            @Nullable DebugAdapterServerDefinition ideAdapter,
            @NotNull DebugAdapterServerDefinition copy) {
        Set<String> oldIds = ideAdapter != null ? configurationIdsOf(ideAdapter) : null;
        Set<String> newIds = configurationIdsOf(copy);
        Map<DebugMode, Map<String, String>> restorable = new EnumMap<>(DebugMode.class);
        copied.forEach((debugMode, renames) -> renames.forEach((id, newId) -> {
            if ((oldIds == null || oldIds.contains(id)) && newIds.contains(newId)) {
                restorable.computeIfAbsent(debugMode, mode -> new LinkedHashMap<>()).put(id, newId);
            }
        }));
        return restorable;
    }

    /**
     * Returns the ids of the given debug adapter of the IDE which the debug configurations of the given copy of it in
     * this project took the place of, and which both still have, by their debug mode and their id in the copy: Move to
     * IDE of the copy, which replaces the debug adapter of the IDE, gives its debug configurations those ids back, which
     * the run configurations of other projects still select, and the run configurations of this project take them back
     * once the copy goes ({@link #remove(ProjectUserDefinedDebugAdapterServerDefinition, boolean, FolderRevision)}, renaming back).
     * Also once the debug adapter of the IDE is gone, as Move to Project removed it, whose copy gave the debug
     * configurations the ids which the run configurations of other projects still select ({@code ideAdapter} null):
     * the run configurations of this project take them back once the debug adapter of the IDE is added
     * ({@link #renameRunConfigurationsToTheIde}). None if this project made no copy of it in this IDE session, or if an
     * id of the IDE is the id of another debug configuration of the copy of the same debug mode, which keeps the ids of
     * the copy then: a Launch and an Attach debug configuration may have the same id.
     *
     * @param copy       the debug adapter of this project.
     * @param ideAdapter the debug adapter of the IDE which it replaces, or null if the IDE has none of its id.
     * @return the id of the IDE of each debug configuration, by its debug mode and its id in the copy.
     */
    @ApiStatus.Internal
    public @NotNull Map<DebugMode, Map<String, String>> idsOfTheIde(
            @NotNull ProjectUserDefinedDebugAdapterServerDefinition copy,
            @Nullable DebugAdapterServerDefinition ideAdapter) {
        var copied = copiedConfigurationIds.get(copy.getId());
        if (copied == null) {
            return Map.of();
        }
        var idsOfTheIde = inverseOf(restorable(copied, ideAdapter, copy));
        Set<String> ids = new HashSet<>();
        for (var configuration : copy.getLaunchConfigurations()) {
            String id = idsOfTheIde.getOrDefault(configuration.getType(), Map.of())
                    .getOrDefault(configuration.getId(), configuration.getId());
            if (!ids.add(configuration.getType() + "/" + id)) {
                return Map.of();
            }
        }
        return idsOfTheIde;
    }

    /**
     * Makes the run configurations of this project which use the given debug adapter of the IDE, which Move to IDE
     * added in place of the copy of it which this project had, once the debug adapter of the IDE which the copy was
     * made of was gone, as Move to Project removed it, select its debug configurations by the given ids of the IDE,
     * which the debug adapter took back ({@link #idsOfTheIde}), and tells the listeners of the new ids.
     *
     * @param ideAdapter  the debug adapter of the IDE.
     * @param idsOfTheIde the id of the IDE of each debug configuration, by its debug mode and its id in the copy.
     */
    @ApiStatus.Internal
    public void renameRunConfigurationsToTheIde(@NotNull DebugAdapterServerDefinition ideAdapter,
                                                @NotNull Map<DebugMode, Map<String, String>> idsOfTheIde) {
        ThreadingAssertions.assertEventDispatchThread();
        if (!idsOfTheIde.isEmpty()) {
            renameRunConfigurations(ideAdapter, idsOfTheIde);
        }
    }

    /**
     * Returns the ids of the debug configurations of the given debug adapter: none for one which isn't user-defined.
     */
    private static @NotNull Set<String> configurationIdsOf(@NotNull DebugAdapterServerDefinition definition) {
        return definition instanceof UserDefinedDebugAdapterServerDefinition userDefined
                ? userDefined.getLaunchConfigurations().stream()
                .map(LaunchConfiguration::getId)
                .collect(Collectors.toSet())
                : Set.of();
    }

    /**
     * Has the new ids which a copy of the debug adapter of the IDE gave its debug configurations follow the given
     * renames of the debug configurations of the given copy, as a reload or a write of its folder renamed their files:
     * the run configurations, which follow the renames, take back the ids of the IDE from those once the copy goes, as
     * from the ids of the copy before. One whose debug configuration the copy no longer has, as a write of its page or
     * a pull deleted its file, goes: a debug configuration which takes the name of its file later, as a new one which
     * gets {@code launch.json} once it is free, isn't the one which had the id of the IDE.
     *
     * @param definition the debug adapter, with its debug configurations after the renames.
     * @param renamed    the new id of each debug configuration, by its debug mode and its old id.
     */
    private void followCopiedIds(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                                 @NotNull Map<DebugMode, Map<String, String>> renamed) {
        copiedConfigurationIds.computeIfPresent(definition.getId(), (id, copied) -> {
            Map<DebugMode, Map<String, String>> followed = new EnumMap<>(DebugMode.class);
            copied.forEach((debugMode, renames) -> {
                var renamesOfTheMode = renamed.getOrDefault(debugMode, Map.of());
                var idsOfTheMode = idsOf(definition.getLaunchConfigurations(), debugMode);
                Map<String, String> newIds = new LinkedHashMap<>();
                renames.forEach((ideId, newId) -> {
                    String followedId = renamesOfTheMode.getOrDefault(newId, newId);
                    if (idsOfTheMode.contains(followedId)) {
                        newIds.put(ideId, followedId);
                    }
                });
                if (!newIds.isEmpty()) {
                    followed.put(debugMode, newIds);
                }
            });
            // None left: the copy has none of the debug configurations which it copied
            return followed.isEmpty() ? null : followed;
        });
    }

    /**
     * Returns the given renames of debug configurations the other way round: each new id gives its old id back.
     */
    private static @NotNull Map<DebugMode, Map<String, String>> inverseOf(
            @NotNull Map<DebugMode, Map<String, String>> configurationIds) {
        Map<DebugMode, Map<String, String>> inverse = new EnumMap<>(DebugMode.class);
        configurationIds.forEach((debugMode, renames) -> renames.forEach((id, newId) ->
                inverse.computeIfAbsent(debugMode, mode -> new LinkedHashMap<>()).put(newId, id)));
        return inverse;
    }

    /**
     * Makes the run configurations of this project which use the given debug adapter of the IDE refer to the given ids
     * of its debug configurations, and tells the listeners of the new ids, also after one which fails, which the log
     * tells: they refer to it by its id, which the next run, or the editor, shows as a debug configuration it lacks.
     */
    private void renameRunConfigurations(@NotNull DebugAdapterServerDefinition definition,
                                         @NotNull Map<DebugMode, Map<String, String>> configurationIds) {
        RuntimeException failure = null;
        for (var configuration : RunManager.getInstance(project).getAllConfigurationsList()) {
            if (configuration instanceof DAPRunConfiguration dapConfiguration) {
                try {
                    dapConfiguration.renameDebugConfigurationIds(definition, configurationIds);
                } catch (RuntimeException e) {
                    failure = ProjectServersLoader.withFailure(failure, e);
                }
            }
        }
        try {
            tellDebugConfigurationIdsListeners(definition, configurationIds);
        } catch (RuntimeException e) {
            failure = ProjectServersLoader.withFailure(failure, e);
        }
        if (failure != null) {
            throw failure;
        }
    }

    /**
     * What the creation of a debug adapter of the project did.
     *
     * @param definition the debug adapter, which is registered, or null if it isn't.
     * @param failure    why it isn't: its folder couldn't be written, the project has a debug adapter of its id, or one
     *                   of a plugin has it, or the project closed; null if it is registered.
     * @param folder     its folder, or the folder of the debug adapters of the project, if it failed before it had one.
     */
    public record CreateResult(@Nullable ProjectUserDefinedDebugAdapterServerDefinition definition,
                               @Nullable FolderWriteFailure failure,
                               @NotNull Path folder) {
    }

    /**
     * Creates a debug adapter of this project, which the project shares in {@code .lsp4ij/dap}, as the New Debug Adapter
     * Server dialog does for one which the user stores in the project (G19 of #2588), and Copy to Project for one of the
     * IDE (G21): its folder is written, under a name of its own which the name of the debug adapter gives, in one
     * command, which the local history keeps, and the debug adapter is registered with the revision which was written,
     * without waiting for the watcher of {@code .lsp4ij}, which doesn't load the write of LSP4IJ again. Its debug
     * configurations get the names of their files as their ids, as a load of the folder gives them, which the run
     * configurations of this project which selected them by their former ids then select them by, until the debug
     * adapter goes, as by Remove, which gives them back the ids of the debug adapter of the IDE, if it still has them.
     * An id which the project has, or a debug adapter of a plugin, as one which a pull added while the user confirmed,
     * writes nothing; a debug adapter which can't be registered once its folder is written, as the project closed,
     * deletes the folder again. On the event dispatch thread, of a trusted project which can share debug adapters.
     *
     * @param model the debug adapter.
     * @return the debug adapter, or why it couldn't be created.
     */
    public @NotNull CreateResult create(@NotNull ProjectDebugAdapterModel model) {
        return create(model, EnvironmentVariablesData.DEFAULT);
    }

    /**
     * Creates a debug adapter of this project, as {@link #create(ProjectDebugAdapterModel)} does, with the given
     * environment on this machine, which its folder doesn't share: the workspace of the project keeps it (#2815).
     *
     * @param model       the debug adapter.
     * @param environment its environment variables on this machine, and whether it includes those of the system.
     * @return the debug adapter, or why it couldn't be created.
     */
    public @NotNull CreateResult create(@NotNull ProjectDebugAdapterModel model,
                                        @NotNull EnvironmentVariablesData environment) {
        ThreadingAssertions.assertEventDispatchThread();
        Path projectFolder = ProjectServersLoader.getFolder(project);
        if (projectFolder == null) {
            // The dialogs and the actions which create one offer none then
            throw new IllegalStateException("The project '" + project.getName() + "' can't store debug adapters");
        }
        Path folders = projectFolder.resolve(ProjectServersLoader.DEBUG_ADAPTERS_FOLDER);
        if (isDisposed()) {
            return new CreateResult(null, closed().failure(), folders);
        }
        if (!TrustedProjects.isProjectTrusted(project)) {
            throw new IllegalStateException("The project '" + project.getName() + "' can't store debug adapters");
        }
        var taken = whyTaken(model.id());
        if (taken != null) {
            return new CreateResult(null, taken, folders);
        }
        Path folderPath = folders;
        DebugAdapterFolderWriter.Result result;
        try {
            folderPath = ProjectServerFolders.newFolder(folders, model.name());
            String name = ProjectUserDefinedDebugAdapterServerDefinition.nameOf(model, folderPath);
            // Against a missing folder: a folder of that name which another process created meanwhile fails the
            // write as changed, rather than being written over
            result = writeFolder(folderPath, model, name, DebugAdapterFolderWriter.forProject(project),
                    WrittenFiles.OF_MODEL, () -> !isDisposed(), FolderRevision.MISSING);
        } catch (IOException | RuntimeException e) {
            FolderWriteFailure.rethrowIfCancellation(e);
            return new CreateResult(null, ProjectServerFolders.failureOf(e, LOGGER,
                    "the debug adapter '" + model.id() + "'", folderPath), folderPath);
        }
        if (result == null) {
            // The project closed before the command of the write ran
            return new CreateResult(null, closed().failure(), folderPath);
        }
        var written = FolderRevision.MISSING.written(result.content().files(), result.content().deletions());
        var definition = new ProjectUserDefinedDebugAdapterServerDefinition(project,
                withConfigurationIds(model, result.configurationFileNames()), folderPath);
        // Those of an earlier copy of this id, which this one replaces
        copiedConfigurationIds.remove(model.id());
        boolean registered;
        try {
            registered = register(definition, written, environment);
        } catch (RuntimeException e) {
            if (getDebugAdapterServer(model.id()) != definition) {
                deleteCreated(definition);
                FolderWriteFailure.rethrowIfCancellation(e);
                LOGGER.error("Couldn't register the debug adapter '{}' of the folder '{}'", model.id(), folderPath, e);
                return new CreateResult(null, new FolderWriteFailure(FolderWriteFailure.Kind.OTHER,
                        FolderWriteFailure.describe(e), List.of()), folderPath);
            }
            // Registered, as a listener cancelled what it does: the debug adapter stays, with its folder, which the
            // run configurations follow all the same, before the cancellation goes on up, and an error of theirs goes
            // first, which the cancellation would hide
            RuntimeException failure = e;
            try {
                followCreated(definition, result.configurationIds());
            } catch (RuntimeException followFailure) {
                failure = ProjectServersLoader.withFailure(failure, followFailure);
            }
            throw failure;
        }
        if (registered) {
            followCreated(definition, result.configurationIds());
            return new CreateResult(definition, null, folderPath);
        }
        var notRegistered = isDisposed() ? closed().failure() : Objects.requireNonNullElseGet(whyTaken(model.id()),
                () -> new FolderWriteFailure(FolderWriteFailure.Kind.OTHER,
                        DAPBundle.message("dap.project.create.not.registered"), List.of()));
        deleteCreated(definition);
        return new CreateResult(null, notRegistered, folderPath);
    }

    /**
     * Has the run configurations of this project which used the debug adapter of the IDE of the id of the given debug
     * adapter, which {@link #create} registered, and which now replaces it, as Copy to Project and Move to Project do,
     * select its debug configurations by their new ids, which the given ids of its write gave them, and keeps those of
     * a copy of a debug adapter of the IDE, which the run configurations follow until it goes.
     */
    private void followCreated(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                               @NotNull Map<DebugMode, Map<String, String>> configurationIds) {
        var renames = withoutUnchanged(configurationIds);
        if (!renames.isEmpty() && DebugAdapterManager.getInstance().getDebugAdapterServerById(definition.getId())
                instanceof UserDefinedDebugAdapterServerDefinition) {
            copiedConfigurationIds.put(definition.getId(), renames);
        }
        renameDebugConfigurationIds(definition, configurationIds);
    }

    /**
     * Returns why a debug adapter of the given id can't be created in this project: it has one of that id, or a debug
     * adapter of a plugin has it, which refuses it; null if it can be.
     */
    private @Nullable FolderWriteFailure whyTaken(@NotNull String serverId) {
        var existing = getDebugAdapterServer(serverId);
        var pluginAdapter = DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId);
        if (existing == null && (pluginAdapter == null || pluginAdapter instanceof UserDefinedDebugAdapterServerDefinition)) {
            return null;
        }
        return new FolderWriteFailure(FolderWriteFailure.Kind.OTHER, existing != null
                ? DAPBundle.message("dap.project.create.taken", existing.getDisplayName())
                : DAPBundle.message("dap.project.create.plugin", pluginAdapter.getDisplayName()),
                List.of());
    }

    /**
     * Deletes the folder of the given debug adapter, which {@link #create} wrote, but which isn't registered: the next
     * try gets the folder of its name again, rather than another one. One which can't be deleted is logged.
     */
    private void deleteCreated(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition) {
        try {
            ProjectServerFolders.delete(project, definition.getFolder(),
                    DAPBundle.message("dap.project.remove.command", definition.getDisplayName()), store);
        } catch (IOException | RuntimeException e) {
            FolderWriteFailure.rethrowIfCancellation(e);
            LOGGER.warn("Couldn't delete the folder '{}' of the debug adapter '{}', which isn't registered",
                    definition.getFolder(), definition.getId(), e);
        }
    }

    /**
     * Removes the given debug adapter of this project: its folder is deleted, in one command, which the local history
     * keeps, and it is unregistered, without waiting for the watcher of {@code .lsp4ij}, which doesn't load the delete
     * of LSP4IJ. As Remove of the settings does (G21 of #2588): the run configurations which followed the copy of a
     * debug adapter of the IDE take back its ids. On the event dispatch thread.
     *
     * @param definition the debug adapter.
     * @return why its folder couldn't be deleted, in which case it stays registered, or null if it was.
     */
    public @Nullable FolderWriteFailure remove(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition) {
        return remove(definition, true, null);
    }

    /**
     * Removes the given debug adapter of this project, as {@link #remove(ProjectUserDefinedDebugAdapterServerDefinition)}
     * does, for Move to IDE too, whose debug adapter of the IDE has the ids of the debug configurations of the project,
     * which the run configurations keep then, and the values of the model which was made from the given revision of
     * the folder: a folder which changed since, as by a pull, which loads once the modal Settings dialog closes, isn't
     * deleted, and the result tells that it changed, rather than delete a change which the IDE wouldn't get. The
     * listeners hear of the removal once the folder is deleted, and one which cancels what it does cancels the caller
     * then, with the debug adapter unregistered. A folder which is gone already, against a revision, as a pull deleted
     * it while the modal Settings dialog held its load, has nothing left to delete: the debug adapter is removed,
     * unless another folder has its id now, as the pull renamed its folder, which fails as
     * {@link FolderWriteFailure.Kind#RENAMED} ({@link ProjectServerFolders#failureOfRemoval}). A debug adapter which is
     * no longer the one of its id of this project, at the start or in the command of the deletion, as one which a
     * listener replaced with another one of the same folder, deletes nothing, as its folder changed.
     *
     * @param definition the debug adapter.
     * @param renameBack true if the run configurations which followed the copy of a debug adapter of the IDE take back
     *                   its ids, false if they keep those of the project.
     * @param revision   the revision which its folder must have
     *                   ({@link ProjectUserDefinedDebugAdapterServerDefinition#getRevision}), or null to delete the
     *                   folder as it is.
     * @return why its folder couldn't be deleted, in which case it stays registered, or null if it was.
     */
    @ApiStatus.Internal
    public @Nullable FolderWriteFailure remove(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                                               boolean renameBack,
                                               @Nullable FolderRevision revision) {
        ThreadingAssertions.assertEventDispatchThread();
        if (isDisposed()) {
            return closed().failure();
        }
        String server = "the debug adapter '" + definition.getId() + "'";
        // Without a revision, the deletion completes for a folder which is gone, as one which a pull renamed (#2961)
        boolean missing = false;
        BooleanSupplier owned = () -> getDebugAdapterServer(definition.getId()) == definition;
        try {
            if (!owned.getAsBoolean()) {
                // Its folder is another one's, or none's
                throw FolderWriteException.of(FolderWriteFailure.Kind.CHANGED,
                        "The debug adapter '" + definition.getId() + "' isn't registered");
            }
            missing = !ProjectServerFolders.delete(project, definition.getFolder(), revision,
                    FolderRevision.Format.DEBUG_ADAPTER, owned,
                    DAPBundle.message("dap.project.remove.command", definition.getDisplayName()), store);
        } catch (IOException | RuntimeException e) {
            FolderWriteFailure.rethrowIfCancellation(e);
            var failure = ProjectServerFolders.failureOfRemoval(project, e, LOGGER, server, definition.getFolder(),
                    definition.getId(), FolderRevision.Format.DEBUG_ADAPTER);
            if (failure != null) {
                return failure;
            }
        }
        if (missing) {
            var failure = ProjectServerFolders.failureOfMissing(project, LOGGER, server, definition.getFolder(),
                    definition.getId(), FolderRevision.Format.DEBUG_ADAPTER);
            if (failure != null) {
                return failure;
            }
        }
        if (!renameBack) {
            copiedConfigurationIds.remove(definition.getId());
        }
        if (owned.getAsBoolean()) {
            unregister(definition);
        }
        return null;
    }

    /**
     * Updates the given debug adapter with the settings of the given request, as the settings of a debug adapter of the
     * IDE update it ({@link DebugAdapterManager#updateServerDefinition}): its folder is written first, and nothing
     * changes if it can't be. A project shares no environment variables: those of the request are the ones of this
     * machine, which the debug adapter takes once its folder is written, and the workspace of the project keeps
     * (#2815). A request without debug configurations keeps those of the debug adapter. The folder is written against the revision
     * which the model of the debug adapter was made from
     * ({@link ProjectUserDefinedDebugAdapterServerDefinition#getRevision}): nothing is written if the folder no longer
     * has it. Once the project is closed, nothing changes. On the event dispatch thread, as {@link #write}, and without
     * the lock of the debug adapter, which its installer takes from its own thread: the write can ask to check out a
     * file of the VCS in a dialog, and takes the write lock.
     *
     * A notification tells why the folder couldn't be written.
     *
     * @param definition the debug adapter.
     * @param request    the new settings of the debug adapter.
     * @param notify     true to tell the listeners of this project of the change.
     * @return what the update did, with the change, if any.
     */
    public @NotNull UpdateResult update(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                                        @NotNull UpdateDebugAdapterServerRequest request,
                                        boolean notify) {
        return notifyIfFailed(definition, applyRequest(definition, request, null, notify), false);
    }

    /**
     * Updates the given debug adapter with the settings of the given request, as
     * {@link #update(ProjectUserDefinedDebugAdapterServerDefinition, UpdateDebugAdapterServerRequest, boolean)} does,
     * for the page of its settings, which tells the user why its folder couldn't be written in its dialog: no
     * notification tells it too. The listeners of this project aren't told of the change, which the page tells. The
     * folder is written against the given revision, the one which the form of the page shows: if the folder no longer
     * has it, as when a debug configuration was added to it since, nothing is written, and the write fails as
     * {@link FolderWriteFailure.Kind#CHANGED} or {@link FolderWriteFailure.Kind#DELETED}, with the revision which it
     * found instead, rather than write the settings of the page over a change which the page doesn't show.
     *
     * @param definition the debug adapter.
     * @param request    the new settings of the debug adapter.
     * @param baseline   the revision of the folder which the page writes against: the one which the model of the debug
     *                   adapter was made from when the page was loaded, the one which the page wrote last
     *                   ({@link UpdateResult#revision()}), or the one which the last write found instead
     *                   ({@link FolderWriteFailure#found()}), which the user was told of; or null for the one of the
     *                   model of the debug adapter.
     * @return what the update did, with the change, if any, or why the folder couldn't be written.
     */
    public @NotNull UpdateResult updateFromPage(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                                                @NotNull UpdateDebugAdapterServerRequest request,
                                                @Nullable FolderRevision baseline) {
        return applyRequest(definition, request, baseline, false);
    }

    private @NotNull UpdateResult applyRequest(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                                               @NotNull UpdateDebugAdapterServerRequest request,
                                               @Nullable FolderRevision baseline,
                                               boolean notify) {
        ThreadingAssertions.assertEventDispatchThread();
        if (isDisposed()) {
            LOGGER.debug("The project '{}' is closed: '{}' isn't updated", project.getName(), definition.getId());
            return closed();
        }
        var model = definition.getModel();
        // With the command and the transport which the debug adapter uses, which the page shows: a request which leaves
        // them as they are keeps them, and the folder its own, as an installer may have set them on this machine only
        var shown = ProjectDebugAdapterStore.toItemSettings(definition);
        // As the settings of the IDE take it: one which the new command and ready pattern give, without one
        UserDefinedTransport transport = request.transport() != null
                ? request.transport()
                : UserDefinedDebugAdapterServerDefinition.forInstalledCommand(definition.getTransport(),
                request.commandLine());
        boolean keepsCommandLine = Objects.equals(request.commandLine(), shown.getCommandLine())
                && transport.equals(shown.getTransport());
        List<LaunchConfiguration> launchConfigurations = request.launchConfigurations() != null
                ? request.launchConfigurations()
                : model.launchConfigurations();
        var newModel = model.toBuilder()
                // A name which the page shows as the debug adapter has it, which is the name of its folder if its
                // template.json has none, stays out of the folder then
                .name(Objects.equals(request.name(), shown.getServerName()) ? model.name() : request.name())
                .url(request.url())
                .command(keepsCommandLine ? model.command() : request.commandLine())
                .transport(keepsCommandLine ? model.transport() : transport)
                .connectTimeout(request.connectTimeout())
                .debugServerReadyPattern(request.debugServerReadyPattern())
                .mappings(Stream.concat(request.languageMappings().stream(), request.fileTypeMappings().stream()).toList())
                .launchConfigurations(launchConfigurations)
                .attachAddress(request.attachAddress())
                .attachPort(request.attachPort())
                .attachStartServer(request.attachStartServer())
                .installerConfiguration(request.installerConfiguration())
                .build();
        // The environment of this machine, which the workspace of the project keeps, and never the folder (#2815),
        // which the next debug session takes: a request without environment variables keeps those which it has
        var environment = request.userEnvironmentVariables() != null
                ? EnvironmentVariablesData.create(request.userEnvironmentVariables(),
                request.includeSystemEnvironmentVariables())
                : null;
        var written = write(definition, newModel, keepsCommandLine ? CommandLine.KEPT : CommandLine.OF_MODEL,
                baseline, environment);
        // The change which the debug adapter took, rather than the one which the request asked: a command which an
        // installer set during the write, which the debug adapter keeps, isn't one of the update
        if (written.event() != null && notify) {
            fireChanged(written.event());
        }
        return written;
    }

    /**
     * Writes the given model of the given debug adapter of this project to its folder, and makes it the model of the
     * debug adapter, on the event dispatch thread. The files are written in one command, which the undo of the IDE and
     * its local history keep, through their document when an editor has one. A file which the VCS locks is checked out
     * first; if it can't be, or if a file or a directory which would change is read-only, nothing changes, the
     * documents included, and a notification tells why. A write which fails part way, as on a full disk, puts back what
     * it changed before, and the notification names the files which it couldn't. The folder is written against the
     * revision which the model of the debug adapter was made from: nothing is written if the folder no longer has it,
     * which the notification tells too. A debug configuration takes the name of its file as its id:
     * the run configurations of this project which use the debug adapter and refer to the old id refer to the new one.
     * The listeners of this project aren't told of the change. Once the project is closed, nothing is written.
     *
     * @param definition the debug adapter.
     * @param model      the new model of the debug adapter.
     * @return what the write did.
     */
    public @NotNull WriteResult write(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                                      @NotNull ProjectDebugAdapterModel model) {
        return notifyIfFailed(definition, write(definition, model, CommandLine.OF_MODEL, null), false).write();
    }

    /**
     * Writes the id of the given debug adapter to its folder, as a copy of the folder of another debug adapter which
     * loaded with the id of its name (G7 of #2588), and nothing else: only the id and the template id of its
     * {@code template.json} change ({@link DebugAdapterFolderWriter#writeId}), not the other files which a write of its
     * model would change. As {@link #write(ProjectUserDefinedDebugAdapterServerDefinition, ProjectDebugAdapterModel)},
     * nothing is written if the debug adapter is no longer registered, or if its folder no longer has the revision
     * which its model was made from, and a notification tells why the folder couldn't be written. The debug adapter
     * keeps its command and its transport.
     *
     * @param definition the debug adapter.
     * @return what the write did.
     */
    public @NotNull WriteResult writeId(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition) {
        return notifyIfFailed(definition, write(definition, definition.getModel(), CommandLine.KEPT, null, null,
                WrittenFiles.ID, null), false).write();
    }

    /**
     * Writes the model which the given change makes of the current one of the given debug adapter, for its update
     * from its template (#2589): its values, its base and the version of the template which the team ignores, which
     * the files of its folder and of its {@code base/} have, in one command, as
     * {@link #write(ProjectUserDefinedDebugAdapterServerDefinition, ProjectDebugAdapterModel)} writes them, the run
     * configurations which follow a renamed debug configuration included, against the given revision. The debug adapter
     * keeps its command and its transport, which no update changes. Once written, the listeners of this project are
     * told of the change, as of an update of its settings. A debug adapter which was unregistered once its folder was
     * written, as by a listener of the write, doesn't change, and its folder has the update, which the debug adapter of
     * its next load takes. No notification tells why the folder couldn't be written: the update tells it, as it tells
     * of the other values which it can't save.
     *
     * @param definition the debug adapter.
     * @param change     the change of its model.
     * @param baseline   the revision of the folder which the update was made against, which its action took as it
     *                   began, or null for the one which the model of the debug adapter was made from: a folder which
     *                   changed since, as by a pull, isn't written over.
     * @throws TemplateUpdate.NotSavedException if nothing was written, as the folder can't be, or the debug adapter was
     *                                          unregistered before the write, with why, as the user reads it after the
     *                                          name of what failed, as "its files can't be written"; or if the write
     *                                          failed part of the way, and couldn't put back what it changed.
     */
    public void writeFromTemplate(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                                  @NotNull UnaryOperator<ProjectDebugAdapterModel> change,
                                  @Nullable FolderRevision baseline) {
        ThreadingAssertions.assertEventDispatchThread();
        var result = getDebugAdapterServer(definition.getId()) == definition
                ? write(definition, change.apply(definition.getModel()), CommandLine.KEPT, baseline)
                : new UpdateResult(WriteResult.UNREGISTERED, null);
        tellOrThrowIfNotSaved(definition, result);
    }

    /**
     * Writes the given version of the template which the team ignores into the {@code template.json} of the folder of
     * the given debug adapter, for Ignore this version of its update from its template (#2589), and nothing else: only
     * the value of its {@code ignoredTemplateVersion} changes
     * ({@link DebugAdapterFolderWriter#writeIgnoredTemplateVersion}), not the other files which a write of its model
     * would change. The write is made against the revision which the model of the debug adapter was made from, and
     * fails, as {@link #writeFromTemplate} does, if the folder changed since, as by a pull which the IDE hasn't loaded
     * yet.
     *
     * @param definition the debug adapter.
     * @param version    the version which the team ignores, or null for none.
     * @throws TemplateUpdate.NotSavedException as {@link #writeFromTemplate}: if nothing was written, with why, or if
     *                                          the write failed part of the way.
     */
    public void writeIgnoredTemplateVersion(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                                            @Nullable String version) {
        ThreadingAssertions.assertEventDispatchThread();
        var result = getDebugAdapterServer(definition.getId()) == definition
                ? write(definition, definition.getModel().toBuilder().ignoredTemplateVersion(version).build(),
                CommandLine.KEPT, null, null, WrittenFiles.IGNORED_TEMPLATE_VERSION, null)
                : new UpdateResult(WriteResult.UNREGISTERED, null);
        tellOrThrowIfNotSaved(definition, result);
    }

    /**
     * Tells the listeners of this project of the change of the given write of the update of the given debug adapter
     * from its template, or throws why nothing was written, as the update tells it.
     */
    private void tellOrThrowIfNotSaved(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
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

    private @NotNull UpdateResult write(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                                       @NotNull ProjectDebugAdapterModel model,
                                       @NotNull CommandLine commandLine,
                                       @Nullable FolderRevision baseline) {
        return write(definition, model, commandLine, baseline, null);
    }

    /**
     * Writes the given model of the given debug adapter, and gives it the given environment of this machine, if any,
     * once the folder is written, which the change which the write tells has: an environment which isn't written, as
     * the folder couldn't be, isn't taken either.
     */
    private @NotNull UpdateResult write(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                                       @NotNull ProjectDebugAdapterModel model,
                                       @NotNull CommandLine commandLine,
                                       @Nullable FolderRevision baseline,
                                       @Nullable EnvironmentVariablesData environment) {
        // The command and the transport which the debug adapter uses as the write begins: it takes those of the model
        // only if it uses them still once the folder is written, as an installer which sets others in between, as while
        // a dialog asks to check out a file, writes them next
        return write(definition, model, commandLine,
                commandLine == CommandLine.KEPT ? null : definition.getCommandLineAndTransport(), baseline,
                WrittenFiles.OF_MODEL, environment);
    }

    /**
     * Writes the given model of the given debug adapter as
     * {@link #write(ProjectUserDefinedDebugAdapterServerDefinition, ProjectDebugAdapterModel)} does, where the debug
     * adapter takes the command and the transport of the model only if it still uses the given ones once the folder is
     * written.
     *
     * @param replaced the command and the transport which the model replaces, or null to keep those which the debug
     *                 adapter uses ({@link CommandLine#KEPT}); for the command of an installer
     *                 ({@link CommandLine#OF_THIS_OS}), those which it set, which are written only if the debug adapter
     *                 still uses them as the write runs.
     * @param baseline the revision of the folder which the model was made against, which the page of the settings
     *                 gives, or null for the one which the model of the debug adapter was made from.
     * @param files    the files of the folder which the write changes: those of the model, or only its id
     *                 ({@link #writeId}), or only the version of its template which the team ignores
     *                 ({@link #writeIgnoredTemplateVersion}); the other files of the folder stay as they are.
     * @return what the write did, with the change which the debug adapter took and the revision which it wrote, or why
     * the folder couldn't be written, which the caller tells the user.
     */
    private @NotNull UpdateResult write(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                                       @NotNull ProjectDebugAdapterModel model,
                                       @NotNull CommandLine commandLine,
                                       @Nullable CommandLineAndTransport replaced,
                                       @Nullable FolderRevision baseline,
                                       @NotNull WrittenFiles files,
                                       @Nullable EnvironmentVariablesData environment) {
        ThreadingAssertions.assertEventDispatchThread();
        if (isDisposed()) {
            LOGGER.debug("The project '{}' is closed: the folder of '{}' isn't written", project.getName(),
                    definition.getId());
            return closed();
        }
        if (getDebugAdapterServer(definition.getId()) != definition) {
            // Unregistered or replaced before the write, as when its folder was removed while its settings were open:
            // nothing is written, as the folder is no longer its own
            LOGGER.debug("The debug adapter '{}' isn't registered in the project '{}': its folder isn't written",
                    definition.getId(), project.getName());
            return new UpdateResult(WriteResult.UNREGISTERED, null);
        }
        // Before the folder changes, which the debug adapter could otherwise not take (setModel)
        if (!model.id().equals(definition.getId())) {
            throw new IllegalArgumentException("The model of '" + model.id() + "' isn't one of '"
                    + definition.getId() + "'");
        }
        // Not the folder as it is now: a debug configuration which another process added to it since, which the model
        // doesn't have, would be deleted
        var against = baseline != null ? baseline : definition.getRevision();
        if (against == null) {
            // A registered debug adapter has the revision of its folder (register)
            throw new IllegalStateException("The debug adapter '" + definition.getId()
                    + "' has no revision of its folder '" + definition.getFolder() + "'");
        }
        var writer = DebugAdapterFolderWriter.forProject(project);
        // Asked again in the command of the write, once a dialog which asks to check out a file has let other events
        // run: the folder of a debug adapter which replaced this one isn't this write's. Nor is the command of an
        // installer which set another one since, which the debug adapter uses on this machine, as one which needs
        // another transport than that of the folder: that command stays, and the folder as it is
        BooleanSupplier current = () -> getDebugAdapterServer(definition.getId()) == definition
                && (commandLine != CommandLine.OF_THIS_OS
                || Objects.equals(replaced, definition.getCommandLineAndTransport()));
        DebugAdapterFolderWriter.Result result;
        try {
            result = writeFolder(definition.getFolder(), model, definition.getDisplayName(),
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
                    "the debug adapter '" + definition.getId() + "'", definition.getFolder()));
        }
        if (result == null) {
            // Nothing was written, as the debug adapter was replaced by then, or, for the command of an installer,
            // uses another one, which it keeps, and whose own write, if the folder can take it, comes next
            return new UpdateResult(WriteResult.UNREGISTERED, null);
        }
        // As the write wrote it, rather than read again, as a change made since, which the model doesn't have, would be
        // taken for one which it has
        var written = against.written(result.content().files(), result.content().deletions());
        ChangedEvent event;
        synchronized (lock) {
            if (disposed || snapshot.getDebugAdapterServer(definition.getId()) != definition) {
                // Closed or unregistered once the folder was written, as by a listener of its command: only the folder
                // changes
                return new UpdateResult(WriteResult.UNREGISTERED_AFTER_WRITE, null);
            }
            // Under the lock which an installer takes to set the command, so that the change is the one of the model
            // alone: the command which an installer set during the write, which the debug adapter keeps, isn't
            synchronized (definition) {
                var before = ProjectDebugAdapterStore.toItemSettings(definition);
                definition.setModel(withConfigurationIds(model, result.configurationFileNames()), replaced, written,
                        commandLine == CommandLine.OF_THIS_OS ? against : null);
                if (environment != null) {
                    ProjectDebugAdapterStore.setEnvironment(definition, environment);
                }
                event = changeOf(definition, before, ProjectDebugAdapterStore.toItemSettings(definition));
            }
        }
        followCopiedIds(definition, result.configurationIds());
        try {
            renameDebugConfigurationIds(definition, result.configurationIds());
        } catch (RuntimeException e) {
            // A bug, as of a run configuration which a plugin keeps, once the debug adapter took what the write wrote:
            // the write is done, whose revision the caller takes, and the run configurations which weren't renamed
            // stay for the next reload, which renames them
            if (ProjectServersLoader.isCancellation(e)) {
                // The debug adapter has the model, but the caller, which would tell the listeners of the change,
                // doesn't get it: they are told here
                if (event != null && getDebugAdapterServer(definition.getId()) == definition) {
                    try {
                        fireChanged(event);
                    } catch (RuntimeException failure) {
                        throw ProjectServersLoader.withFailure(e, failure);
                    }
                }
                throw e;
            }
            LOGGER.error("The run configurations of the debug adapter '{}' of the project '{}' couldn't all follow "
                    + "the renamed files of its debug configurations: they follow them at its next reload",
                    definition.getId(), project.getName(), e);
        }
        return new UpdateResult(WriteResult.WRITTEN, event, null, written);
    }

    /**
     * Returns the change of the given debug adapter from the given settings to the others, as the listeners are told of
     * it, or null if nothing changed that they are told of.
     */
    private static @Nullable ChangedEvent changeOf(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                                                   @NotNull UserDefinedDebugAdapterServerSettings.ItemSettings before,
                                                   @NotNull UserDefinedDebugAdapterServerSettings.ItemSettings after) {
        // The model copies its debug configurations, which are the same if their values are
        var configurations = sameConfigurations(before.getLaunchConfigurations(), after.getLaunchConfigurations())
                ? before.getLaunchConfigurations()
                : after.getLaunchConfigurations();
        // The mappings of the settings, which the request would have split into those of languages and of file types,
        // in the same order
        var request = new UpdateDebugAdapterServerRequest(definition, after.getServerName(), after.getServerUrl(),
                after.getUserEnvironmentVariables(), after.isIncludeSystemEnvironmentVariables(),
                after.getCommandLine(), after.getConnectTimeout(), after.getDebugServerReadyPattern(),
                after.getMappings(), List.of(), configurations, after.getAttachAddress(), after.getAttachPort(),
                after.isAttachStartServer(), after.getInstallerConfiguration(), after.getTransport());
        return DebugAdapterManager.computeChangedEvent(before, request, after.getTransport());
    }

    /**
     * Returns the given debug configurations which a folder has now, or the given ones of the debug adapter if the
     * folder stores the same: a write adds the name of each debug configuration to its JSON, and formats it, which the
     * debug adapter doesn't take, so that a load of the folder which it wrote changes nothing.
     */
    private static @NotNull List<LaunchConfiguration> asWritten(@NotNull List<LaunchConfiguration> previous,
                                                                @NotNull List<LaunchConfiguration> read) {
        if (previous.size() != read.size()) {
            return read;
        }
        boolean same = IntStream.range(0, previous.size()).allMatch(i -> {
            var configuration = previous.get(i);
            var stored = read.get(i);
            return Objects.equals(configuration.getId(), stored.getId())
                    && Objects.equals(configuration.getName(), stored.getName())
                    && configuration.getType() == stored.getType()
                    && DebugAdapterFolderWriter.storesTheSame(configuration, stored.getContent());
        });
        return same ? previous : read;
    }

    private static boolean sameConfigurations(@Nullable List<LaunchConfiguration> configurations,
                                              @Nullable List<LaunchConfiguration> others) {
        if (configurations == null || others == null || configurations.size() != others.size()) {
            return configurations == others;
        }
        return IntStream.range(0, configurations.size()).allMatch(i -> {
            var configuration = configurations.get(i);
            var other = others.get(i);
            return Objects.equals(configuration.getId(), other.getId())
                    && Objects.equals(configuration.getName(), other.getName())
                    && Objects.equals(configuration.getContent(), other.getContent())
                    && configuration.getType() == other.getType();
        });
    }

    /**
     * Takes the given model, which the folder of the given debug adapter has now, as after a pull, after the undo of a
     * write of its folder, or once an edit of one of its files is saved in the IDE (G16 of #2588): the debug adapter is
     * updated in place, as an update of its settings updates it, so that the run configurations which use it keep it,
     * and its debug sessions go on, and the listeners of this project hear of one change, with the flags of an update
     * of its settings ({@link DebugAdapterManager#computeChangedEvent}). A debug configuration whose file has another
     * name now, the one name of its debug mode which the debug adapter didn't have, keeps the run configurations which
     * refer to it by its id, the name of its file, as a write of the folder keeps them. Debug configurations which the
     * folder stores as the debug adapter has them, as after a write of its own, which adds their names, stay as they
     * are. The command and the transport which an installer set on this machine stay, unless those of the folder
     * changed. Nothing is written. On the event dispatch thread, as {@link #register}.
     * <p>
     * What can fail before the debug adapter takes the model, as the change which the listeners hear of, fails the
     * reload, which changes nothing then. Once the debug adapter took the model, what follows, as the run
     * configurations which follow a renamed file, goes on if a step fails, and the listeners hear of the change all the
     * same, unless it was unregistered meanwhile, whose removal they heard of: the first failure is thrown then, a bug
     * rather than a cancellation, as the cause of a {@link ProjectServersLoader.PartlyLoadedException}, which the
     * loader tells. The steps which failed, or were cancelled, run again at the next reload of the debug adapter, also
     * if its folder didn't change since, which tells their failure again until they succeed: the run configurations
     * which a rename didn't rename then follow their debug configurations to the ids which they have once the renames
     * which came since.
     * <p>
     * The debug adapter takes the revision of the folder which the model was read from with it, as the next write of
     * its folder is made against it: a write after a pull keeps what the pull changed, and one after a change which
     * came since the read fails, rather than write over it. Only that revision, which the read of the model gave, as a
     * revision read again would have what changed since, and the model wouldn't.
     *
     * @param definition the debug adapter.
     * @param read       what its folder stores now, of its id.
     * @param revision   the revision of its folder which {@code read} was made from.
     * @param folder     its folder, which another name may have now.
     * @return the change, which the listeners of this project heard of, or null if nothing changed which they hear of,
     * or if the debug adapter is no longer registered, or the project is closed.
     */
    @Nullable
    ChangedEvent reload(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                        @NotNull ProjectDebugAdapterModel read,
                        @NotNull FolderRevision revision,
                        @NotNull Path folder) {
        ThreadingAssertions.assertEventDispatchThread();
        String serverId = definition.getId();
        if (!read.id().equals(serverId)) {
            throw new IllegalArgumentException("The model of '" + read.id() + "' isn't one of '" + serverId + "'");
        }
        // Those of the reload before which didn't complete, which stay until they run: a reload which fails before
        // the debug adapter takes its model runs none
        Map<Object, Runnable> steps = new LinkedHashMap<>();
        var unfinished = unfinishedSteps.get(definition);
        if (unfinished != null) {
            steps.putAll(unfinished);
        }
        if (revision.equals(definition.getRevision()) && folder.equals(definition.getFolder())) {
            // The folder is as the model was made from, as one whose files were saved without a change, one which this
            // project wrote, or another folder which changed
            runSteps(definition, steps);
            return null;
        }
        var previous = definition.getModel();
        var model = read.toBuilder()
                .launchConfigurations(asWritten(previous.launchConfigurations(), read.launchConfigurations()))
                .build();
        // Or only the texts of its files changed, not what they give, as once a file was formatted: the debug adapter
        // only takes the revision, which the next write is made against. The debug configurations are compared by
        // their values, which have no equality of their own
        boolean changed = !sameConfigurations(previous.launchConfigurations(), model.launchConfigurations())
                || !folder.equals(definition.getFolder())
                || !previous.toBuilder().launchConfigurations(List.of()).build()
                .equals(model.toBuilder().launchConfigurations(List.of()).build());
        // Those of an installer of this machine stay, unless the folder has others now, which the team shares
        boolean commandOfFolderChanged = !Objects.equals(previous.command(), model.command())
                || !previous.transport().equals(model.transport());
        // Before anything changes
        var renamed = renamedDebugConfigurations(previous.launchConfigurations(), model.launchConfigurations());
        ChangedEvent event;
        // The one place where the debug adapter takes what its folder has now: the model and the revision of the
        // folder which it was made from, together
        synchronized (lock) {
            if (disposed || snapshot.getDebugAdapterServer(serverId) != definition) {
                return null;
            }
            // A model which didn't change stays the same one
            var taken = changed ? model : previous;
            // Under the lock which an installer takes to set the command, as for a write, whose change it is then
            synchronized (definition) {
                var before = ProjectDebugAdapterStore.toItemSettings(definition);
                // What the debug adapter has once it takes the model, before it takes it: a change which can't be
                // computed changes nothing, rather than leave a debug adapter whose listeners never hear of its new
                // model, which the next reload, of the same revision, wouldn't tell them either
                var after = ProjectDebugAdapterStore.toItemSettings(taken);
                after.setServerName(ProjectUserDefinedDebugAdapterServerDefinition.nameOf(taken, folder));
                // The environment of this machine, which the folder never has, doesn't change with it (#2815)
                after.setUserEnvironmentVariables(before.getUserEnvironmentVariables());
                after.setIncludeSystemEnvironmentVariables(before.isIncludeSystemEnvironmentVariables());
                if (commandOfFolderChanged) {
                    after.setCommandLine(ProjectUserDefinedDebugAdapterServerDefinition.commandOf(taken));
                } else {
                    after.setCommandLine(definition.getCommandLine());
                    after.setTransport(definition.getTransport());
                }
                event = changeOf(definition, before, after);
                if (event == null && (!folder.equals(definition.getFolder())
                        || !Objects.equals(before.getServerUrl(), after.getServerUrl()))) {
                    // A change of nothing which a run uses, for the pages which show it (#2774)
                    event = new ChangedEvent(definition, false, false, false, false, false, false, false, false,
                            false, false, false, false, false);
                }
                definition.setFolder(folder);
                // Not a write of an installer, whose revision a page of the settings no longer takes then
                definition.setModel(taken, commandOfFolderChanged ? definition.getCommandLineAndTransport() : null,
                        revision, null);
            }
        }
        if (!changed) {
            runSteps(definition, steps);
            return null;
        }
        // The debug adapter has the model now: each step goes on after one which fails, and the listeners hear of the
        // change all the same. The ids which a copy gave follow its files, also those which the pull deleted
        followCopiedIds(definition, renamed);
        if (!renamed.isEmpty()) {
            steps.put(ReloadStep.RENAMES, renamesAfter(steps.get(ReloadStep.RENAMES), definition, renamed));
        }
        steps.put(ReloadStep.TEST_HOOK, () -> {
            var hook = reloadTestHook;
            if (hook != null) {
                hook.run();
            }
        });
        RuntimeException failure = null;
        try {
            failure = runStepsOf(definition, steps);
        } finally {
            // Not once it is unregistered, as by a listener of an event told before, whose removal told the listeners
            // already
            if (event != null && snapshot.getDebugAdapterServer(serverId) == definition) {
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
     * The steps of a reload, by what they do, which runs each of them once, also those of a reload before which didn't
     * complete.
     */
    private enum ReloadStep {
        // Renames the run configurations which refer to the debug configurations whose files were renamed
        RENAMES,
        // Runs the hook of a test
        TEST_HOOK
    }

    /**
     * Renames the run configurations of this project which refer to the debug configurations of a debug adapter whose
     * files were renamed, each one by the ids which it refers to, as a step of its reloads, which runs again for those
     * which it didn't rename, until it renames them: the others, which it renamed, or which came since, refer to the
     * ids which the debug configurations have, which a new one may have taken, and aren't renamed again. On the event
     * dispatch thread, as the reloads.
     */
    private static final class Renames implements Runnable {

        private final @NotNull Project project;
        private final @NotNull ProjectUserDefinedDebugAdapterServerDefinition definition;
        // The new id of each debug configuration, by its debug mode and the old id which a run configuration refers
        // to, by the run configuration, of those which it didn't rename yet
        private final @NotNull Map<DAPRunConfiguration, Map<DebugMode, Map<String, String>>> unrenamed;

        private Renames(@NotNull Project project,
                        @NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                        @NotNull Map<DAPRunConfiguration, Map<DebugMode, Map<String, String>>> unrenamed) {
            this.project = project;
            this.definition = definition;
            this.unrenamed = unrenamed;
        }

        /**
         * Renames each run configuration which this step didn't rename yet, also after one which fails, and keeps
         * those which fail, or are cancelled; one which the project no longer has goes.
         *
         * @throws RuntimeException the first failure, a bug rather than a cancellation, which the others are suppressed
         *                          in.
         */
        @Override
        public void run() {
            var configurations = RunManager.getInstance(project).getAllConfigurationsList();
            unrenamed.keySet().removeIf(configuration -> !configurations.contains(configuration));
            RuntimeException failure = null;
            for (var iterator = unrenamed.entrySet().iterator(); iterator.hasNext(); ) {
                var configuration = iterator.next();
                try {
                    configuration.getKey().renameDebugConfigurationIds(definition, configuration.getValue());
                    iterator.remove();
                } catch (RuntimeException e) {
                    failure = ProjectServersLoader.withFailure(failure, e);
                }
            }
            if (failure != null) {
                throw failure;
            }
        }

        /**
         * Returns true if this step renamed each run configuration.
         */
        boolean isDone() {
            return unrenamed.isEmpty();
        }
    }

    /**
     * Returns the step which renames the run configurations of the given debug adapter after the given renames of its
     * debug configurations, as a reload or a write renamed their files, and after those of the given step, which didn't
     * complete, if any: a run configuration which it didn't rename yet, which refers to an id which a debug
     * configuration had before both, follows it to its new id, rather than to the id which the step would have given
     * it, which the debug configuration may no longer have, and to none if it has the id again. The others follow the
     * given renames only, as they refer to the ids which the debug configurations had before them.
     */
    private @NotNull Renames renamesAfter(@Nullable Runnable unfinished,
                                          @NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                                          @NotNull Map<DebugMode, Map<String, String>> renamed) {
        Map<DAPRunConfiguration, Map<DebugMode, Map<String, String>>> before = unfinished instanceof Renames step
                ? step.unrenamed
                : Map.of();
        Map<DAPRunConfiguration, Map<DebugMode, Map<String, String>>> unrenamed = new LinkedHashMap<>();
        for (var configuration : RunManager.getInstance(project).getAllConfigurationsList()) {
            if (configuration instanceof DAPRunConfiguration dapConfiguration) {
                var ids = before.get(dapConfiguration);
                // Only those of the debug configurations which it refers to now: a step which runs again doesn't rename
                // one which the user chose for it since, as one of an id which a pull renamed, which another took
                var renames = dapConfiguration.getRenamesOfDebugConfigurationIds(definition,
                        withoutUnchanged(ids != null ? followedBy(ids, renamed) : renamed));
                if (!renames.isEmpty()) {
                    unrenamed.put(dapConfiguration, renames);
                }
            }
        }
        return new Renames(project, definition, unrenamed);
    }

    /**
     * Returns the given new ids of debug configurations without those which are their old ids.
     */
    private static @NotNull Map<DebugMode, Map<String, String>> withoutUnchanged(
            @NotNull Map<DebugMode, Map<String, String>> ids) {
        Map<DebugMode, Map<String, String>> changed = new EnumMap<>(DebugMode.class);
        ids.forEach((debugMode, newIds) -> newIds.forEach((id, newId) -> {
            if (!id.equals(newId)) {
                changed.computeIfAbsent(debugMode, mode -> new LinkedHashMap<>()).put(id, newId);
            }
        }));
        return changed;
    }

    /**
     * Returns the given new ids of debug configurations, followed by the others: an old id of the first gives the new
     * id which the others give its new id, or its new id if they don't rename it, and the old ids of the others which
     * the first don't have give their new ids.
     *
     * @param first  the new id of each debug configuration, by its debug mode and its old id.
     * @param others the new id of each debug configuration after those, by its debug mode and its old id.
     * @return the new ids of both, by debug mode and old id.
     */
    @ApiStatus.Internal
    public static @NotNull Map<DebugMode, Map<String, String>> followedBy(
            @NotNull Map<DebugMode, Map<String, String>> first,
            @NotNull Map<DebugMode, Map<String, String>> others) {
        Map<DebugMode, Map<String, String>> ids = new EnumMap<>(DebugMode.class);
        for (var debugMode : DebugMode.values()) {
            var then = others.getOrDefault(debugMode, Map.of());
            Map<String, String> both = new LinkedHashMap<>();
            first.getOrDefault(debugMode, Map.of()).forEach((id, newId) -> both.put(id, then.getOrDefault(newId, newId)));
            then.forEach(both::putIfAbsent);
            if (!both.isEmpty()) {
                ids.put(debugMode, both);
            }
        }
        return ids;
    }

    /**
     * Runs the given steps of a reload of the given debug adapter, which took its model, and throws the failure, as
     * {@link #runStepsOf} returns it.
     */
    private void runSteps(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                          @NotNull Map<Object, Runnable> steps) {
        throwIfFailed(runStepsOf(definition, steps));
    }

    /**
     * Runs the given steps of a reload of the given debug adapter, which took its model, by what they do, each one after
     * one which fails, and keeps those which fail, or are cancelled, for its next reload, while it is registered: the
     * run configurations which follow the renamed files of its debug configurations, which the step didn't rename, are
     * renamed then.
     *
     * @return the first failure, a bug rather than a cancellation, which the others are suppressed in, or null.
     */
    private @Nullable RuntimeException runStepsOf(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                                                  @NotNull Map<Object, Runnable> steps) {
        RuntimeException failure = null;
        Map<Object, Runnable> failed = new LinkedHashMap<>();
        for (var step : steps.entrySet()) {
            try {
                step.getValue().run();
            } catch (RuntimeException e) {
                failed.put(step.getKey(), step.getValue());
                failure = ProjectServersLoader.withFailure(failure, e);
            }
        }
        if (failed.isEmpty() || snapshot.getDebugAdapterServer(definition.getId()) != definition) {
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
     * Sets what runs once a reload made a debug adapter take its new model, which a test makes fail, as a step of the
     * reload which fails then.
     *
     * @param hook the hook, or null for none.
     */
    @TestOnly
    void setReloadTestHook(@Nullable Runnable hook) {
        reloadTestHook = hook;
    }

    /**
     * Returns the new id of each of the given debug configurations whose id, the name of its file, is no longer one of
     * the given new ones, by its debug mode and its id: the id of the one new debug configuration of the same debug
     * mode and name, as after the undo of a write which gave it another file, or after a teammate renamed its file. One
     * whose name several new ones have, or none, has no new id.
     *
     * @param configurations the debug configurations of the debug adapter before.
     * @param others         the debug configurations of the debug adapter now.
     * @return the new ids, by their debug mode and their old ids.
     */
    static @NotNull Map<DebugMode, Map<String, String>> renamedDebugConfigurations(
            @NotNull List<LaunchConfiguration> configurations,
            @NotNull List<LaunchConfiguration> others) {
        Map<DebugMode, Map<String, String>> renamed = new EnumMap<>(DebugMode.class);
        for (var debugMode : DebugMode.values()) {
            Set<String> ids = idsOf(configurations, debugMode);
            Set<String> newIds = idsOf(others, debugMode);
            // The new debug configurations of the debug mode, by their names
            Map<String, List<String>> added = new HashMap<>();
            others.stream()
                    .filter(configuration -> configuration.getType() == debugMode && !ids.contains(configuration.getId()))
                    .forEach(configuration -> added.computeIfAbsent(Objects.requireNonNullElse(configuration.getName(), ""),
                            name -> new ArrayList<>()).add(configuration.getId()));
            // The debug configurations which are gone, by their names
            Map<String, List<String>> gone = new HashMap<>();
            configurations.stream()
                    .filter(configuration -> configuration.getType() == debugMode && !newIds.contains(configuration.getId()))
                    .forEach(configuration -> gone.computeIfAbsent(Objects.requireNonNullElse(configuration.getName(), ""),
                            name -> new ArrayList<>()).add(configuration.getId()));
            gone.forEach((name, goneIds) -> {
                var addedIds = added.getOrDefault(name, List.of());
                if (goneIds.size() == 1 && addedIds.size() == 1) {
                    renamed.computeIfAbsent(debugMode, mode -> new LinkedHashMap<>()).put(goneIds.get(0), addedIds.get(0));
                }
            });
        }
        return renamed;
    }

    private static @NotNull Set<String> idsOf(@NotNull List<LaunchConfiguration> configurations,
                                              @NotNull DebugMode debugMode) {
        return configurations.stream()
                .filter(configuration -> configuration.getType() == debugMode)
                .map(LaunchConfiguration::getId)
                .collect(Collectors.toSet());
    }

    /**
     * Writes the model which the given change makes of the current one of the given debug adapter, later, on the event
     * dispatch thread, outside of the caller's locks: an installer sets the command of the debug adapter from the
     * thread of its task, under the lock of the debug adapter. Nothing is written if the debug adapter is no longer
     * registered by then, also not into the folder of another one which replaced it with the same id.
     *
     * @param definition  the debug adapter.
     * @param change      the change of its model.
     * @param commandLine where the command of the model goes: {@link CommandLine#KEPT} for a change which leaves the
     *                    command as it is; the command of an installer goes through the other {@code writeLater}.
     */
    void writeLater(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                    @NotNull UnaryOperator<ProjectDebugAdapterModel> change,
                    @NotNull CommandLine commandLine) {
        ApplicationManager.getApplication().invokeLater(() -> writeNow(definition, change, commandLine, true),
                project.getDisposed());
    }

    /**
     * Writes the model which the given change makes of the current one of the given debug adapter, if it is still
     * registered. A folder which has the revision of the model on disk, which the VFS hasn't read yet, as after a
     * change made outside of the IDE and undone, is written again once the VFS has read it, once.
     */
    private void writeNow(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                          @NotNull UnaryOperator<ProjectDebugAdapterModel> change,
                          @NotNull CommandLine commandLine,
                          boolean mayRetry) {
        if (getDebugAdapterServer(definition.getId()) != definition) {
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
     * Writes the model which the given change makes of the current one of the given debug adapter later, as
     * {@link #writeLater(ProjectUserDefinedDebugAdapterServerDefinition, UnaryOperator, CommandLine)} does, under the key
     * of this OS, if the debug adapter still uses the given command and transport then, which an installer set, and
     * as the write runs: not once the user applied others, or the installer set others, whose write comes next, or
     * which the debug adapter keeps on this machine as their transport isn't that of the folder. Nor if the folder has
     * another transport by then, which the command doesn't take: the debug adapter keeps them on this machine, and the
     * user is told, as when the folder had another transport already ({@link ProjectDebugAdapterStore}).
     *
     * @param definition the debug adapter.
     * @param change     the change of its model.
     * @param installed  the command and the transport which the installer set.
     */
    void writeLater(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                    @NotNull UnaryOperator<ProjectDebugAdapterModel> change,
                    @NotNull CommandLineAndTransport installed) {
        ApplicationManager.getApplication().invokeLater(() -> writeInstalledNow(definition, change, installed, true),
                project.getDisposed());
    }

    /**
     * Writes the command of an installer as
     * {@link #writeLater(ProjectUserDefinedDebugAdapterServerDefinition, UnaryOperator, CommandLineAndTransport)} does,
     * now, and once more once the VFS has read the folder, if it hadn't read the revision of the model on disk.
     */
    private void writeInstalledNow(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                                   @NotNull UnaryOperator<ProjectDebugAdapterModel> change,
                                   @NotNull CommandLineAndTransport installed,
                                   boolean mayRetry) {
        // One sample, under the lock which the installer takes to set them, which the write then replaces: another
        // command which the installer sets in between isn't taken for this one
        if (getDebugAdapterServer(definition.getId()) != definition
                || !installed.equals(definition.getCommandLineAndTransport())) {
            return;
        }
        var model = change.apply(definition.getModel());
        // The transport of the folder, which all OSes share, may have changed since the installer set its command, as
        // by an Apply which wrote another one while the installer ran. Nor can the folder take a command which doesn't
        // give the transport of the folder without a socket which it doesn't have, which the default command of the
        // other OSes would take
        if (!installed.transport().equals(model.transport())
                || !ProjectDebugAdapterStore.folderKeepsSocket(definition, model)) {
            ProjectDebugAdapterStore.notifyTransportKept(definition);
            return;
        }
        var result = write(definition, model, CommandLine.OF_THIS_OS, installed, null, WrittenFiles.OF_MODEL, null);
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
     * Runs the given write of the folder of the given debug adapter again once the VFS has read the folder, which has
     * the revision of the model on disk: the VFS then has it too, and the write writes.
     */
    private void writeOnceRefreshed(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                                    @NotNull Runnable write) {
        ProjectServerFolders.refreshThen(definition.getFolder(),
                () -> ApplicationManager.getApplication().invokeLater(write, project.getDisposed()));
    }

    /**
     * Where the command of a model which is written goes, and whether the debug adapter takes it with its transport.
     */
    @ApiStatus.Internal
    enum CommandLine {
        /**
         * Written where the folder has it, as under the key of this OS if it has one, and taken by the debug adapter.
         */
        OF_MODEL,
        /**
         * The command of an installer, which is the one of this machine: written under the key of this OS, and taken
         * by the debug adapter.
         */
        OF_THIS_OS,
        /**
         * The command and the transport of the folder, which the model has, and which the folder keeps; the debug
         * adapter keeps those which it uses, which an installer may have set on this machine only.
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
     * Tells the user why the folder of the given debug adapter couldn't be written, for a write which no dialog tells
     * of, unless the project is closed.
     *
     * @param ofInstaller true for the write of the command which an installer set.
     * @return the given result.
     */
    private @NotNull UpdateResult notifyIfFailed(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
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
     * @return what was written, or null if nothing was, as the write was no longer current.
     */
    private @Nullable DebugAdapterFolderWriter.Result writeFolder(@NotNull Path folderPath,
                                                                  @NotNull ProjectDebugAdapterModel model,
                                                                  @NotNull String name,
                                                                  @NotNull DebugAdapterFolderWriter writer,
                                                                  @NotNull WrittenFiles files,
                                                                  @NotNull BooleanSupplier current,
                                                                  @NotNull FolderRevision baseline)
            throws IOException {
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath);
        // Against the revision which the model was made from: the write fails if the folder no longer has it, rather
        // than write over a change which the model doesn't have, or delete a debug configuration which it doesn't have.
        // From the files, not from what the user typed in an editor and didn't save: a file which would change while it
        // has unsaved changes isn't written (FolderWriteFailure.Kind.UNSAVED)
        var onDisk = new DebugAdapterFolderContent(baseline.files());
        DebugAdapterFolderWriter.Result result;
        try {
            result = switch (files) {
                case OF_MODEL -> writer.write(model, onDisk);
                case ID -> writer.writeId(model, onDisk);
                case IGNORED_TEMPLATE_VERSION -> writer.writeIgnoredTemplateVersion(model, onDisk);
            };
        } catch (DebugAdapterFolderWriter.NotAJsonObjectException e) {
            // A debug configuration which isn't a JSON object, which a folder can't keep, as the reader would refuse it:
            // the page refuses it first (DebugAdapterServerView#checkFields)
            var invalid = FolderWriteException.of(FolderWriteFailure.Kind.OTHER, FolderWriteFailure.describe(e));
            invalid.initCause(e);
            throw invalid;
        }
        var content = result.content();
        boolean written = ProjectServerFolders.write(project, folderPath, folder, baseline,
                FolderRevision.Format.DEBUG_ADAPTER,
                new LanguageServerFolderContent(content.files(), content.deletions()), current,
                () -> DebugAdapterFolderContent.read(folder).files(),
                DAPBundle.message("dap.project.write.command", name), store);
        return written ? result : null;
    }

    /**
     * Returns the given model with the given names of the files of its debug configurations as their ids, which they
     * read back with: the next write then keeps their files.
     */
    private static @NotNull ProjectDebugAdapterModel withConfigurationIds(@NotNull ProjectDebugAdapterModel model,
                                                                          @NotNull List<String> fileNames) {
        var configurations = model.launchConfigurations();
        if (IntStream.range(0, configurations.size()).allMatch(i -> fileNames.get(i).equals(configurations.get(i).getId()))) {
            return model;
        }
        return model.toBuilder()
                .launchConfigurations(IntStream.range(0, configurations.size())
                        .mapToObj(i -> {
                            var configuration = configurations.get(i);
                            return new LaunchConfiguration(fileNames.get(i), configuration.getName(),
                                    configuration.getContent(), configuration.getType());
                        })
                        .toList())
                .build();
    }

    /**
     * Makes the run configurations of this project which use the given debug adapter refer to the new ids of its debug
     * configurations, as a write renamed their files, which they refer to by their old ids, and those which the step of
     * a reload before didn't rename follow the renames of both ({@link #renamesAfter}). Those which fail stay for the
     * next reload, as its step.
     */
    private void renameDebugConfigurationIds(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                                             @NotNull Map<DebugMode, Map<String, String>> configurationIds) {
        var unfinished = unfinishedSteps.get(definition);
        var before = unfinished != null ? unfinished.get(ReloadStep.RENAMES) : null;
        if (before == null && withoutUnchanged(configurationIds).isEmpty()) {
            return;
        }
        var renames = renamesAfter(before, definition, configurationIds);
        RuntimeException failure = null;
        try {
            renames.run();
        } catch (RuntimeException e) {
            failure = e;
        } finally {
            if (!renames.isDone() && snapshot.getDebugAdapterServer(definition.getId()) == definition) {
                unfinishedSteps.computeIfAbsent(definition, unused -> new LinkedHashMap<>())
                        .put(ReloadStep.RENAMES, renames);
            } else if (unfinished != null) {
                unfinished.remove(ReloadStep.RENAMES);
                if (unfinished.isEmpty()) {
                    unfinishedSteps.remove(definition);
                }
            }
        }
        // Also once a run configuration failed to follow, which the step runs again for, without telling them again:
        // the folder and the debug adapter have the new ids, which an open editor would otherwise give back their old
        // ones as it is applied
        try {
            tellDebugConfigurationIdsListeners(definition, configurationIds);
        } catch (RuntimeException e) {
            failure = ProjectServersLoader.withFailure(failure, e);
        }
        if (failure != null) {
            throw failure;
        }
    }

    /**
     * Tells the listeners of the given new ids of the debug configurations of the given debug adapter, also after one
     * which fails, which the log tells; a cancellation goes on up, once each listener was told.
     */
    private void tellDebugConfigurationIdsListeners(@NotNull DebugAdapterServerDefinition definition,
                                                    @NotNull Map<DebugMode, Map<String, String>> configurationIds) {
        RuntimeException cancellation = null;
        for (var listener : debugConfigurationIdsListeners) {
            try {
                listener.debugConfigurationIdsRenamed(definition, configurationIds);
            } catch (Exception e) {
                try {
                    FolderWriteFailure.rethrowIfCancellation(e);
                } catch (RuntimeException cancelled) {
                    if (cancellation == null) {
                        cancellation = cancelled;
                    }
                    continue;
                }
                LOGGER.error("Error while telling a listener of the new ids of the debug configurations of '{}'",
                        definition.getId(), e);
            }
        }
        if (cancellation != null) {
            throw cancellation;
        }
    }

    /**
     * Adds a listener of the new ids which a write of the folder of a debug adapter of the project gives its debug
     * configurations, until the given parent is disposed.
     *
     * @param listener the listener.
     * @param parent   the disposable which removes the listener once it is disposed.
     */
    public void addDebugConfigurationIdsListener(@NotNull DebugConfigurationIdsListener listener,
                                                 @NotNull Disposable parent) {
        debugConfigurationIdsListeners.add(listener);
        Disposer.register(parent, () -> debugConfigurationIdsListeners.remove(listener));
    }

    /**
     * Tells, in this project, of the debug adapters of this project whose template a later LSP4IJ improved (#2589),
     * once a load of the folders of the project registered them: each load checks them once, as one may bring a debug
     * adapter whose template changed, or the update of a teammate, after which the debug adapter is no longer told of.
     * On the event dispatch thread, as the load.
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
     * Tells the listeners of this project of the given change of one of its debug adapters, which a caller of
     * {@link #update} without notification tells later.
     *
     * @param event the change.
     */
    public void fireChanged(@NotNull ChangedEvent event) {
        if (event.changesInstallation()) {
            // The question whether to install it goes, if the debug adapter is installed now, or is a new one (#2924)
            ServerInstallerBase.checkAgainAfterChange(event.serverDefinition.getServerInstaller(), false);
        }
        fire(listener -> listener.handleChanged(event));
    }

    /**
     * Adds a listener of the debug adapters of this project, which hears of the debug adapters of the IDE that a debug
     * adapter of the project shadows, or no longer shadows, too. It is removed when the project closes.
     *
     * @param listener the listener.
     */
    public void addDebugAdapterServerListener(@NotNull DebugAdapterServerListener listener) {
        listeners.add(listener);
    }

    public void removeDebugAdapterServerListener(@NotNull DebugAdapterServerListener listener) {
        listeners.remove(listener);
    }

    @Override
    public void dispose() {
        Snapshot closed;
        synchronized (lock) {
            disposed = true;
            closed = snapshot;
            snapshot = Snapshot.EMPTY;
        }
        // The environments of the debug adapters which the project had, which a save of its workspace after it keeps
        store.detachLocalValues(closed.getDebugAdapterServers());
        listeners.clear();
    }

    /**
     * Tells each listener of this project of the given event, also after one which fails, whose error is logged as a
     * bug, and also in a load which is cancelled, as the change which they hear of is made: they are told outside of its
     * cancellation. A listener which cancels what it does goes on up, once the others heard of the change.
     */
    private void fire(@NotNull Consumer<DebugAdapterServerListener> event) {
        ProgressManager.getInstance().executeNonCancelableSection(() -> {
            RuntimeException cancellation = null;
            for (var listener : listeners) {
                try {
                    event.accept(listener);
                } catch (ProcessCanceledException e) {
                    cancellation = ProjectServersLoader.withFailure(cancellation, e);
                } catch (Exception e) {
                    LOGGER.error("Error while telling a listener of the debug adapters of the project '{}'",
                            project.getName(), e);
                }
            }
            if (cancellation != null) {
                throw cancellation;
            }
        });
    }

    private void notifyRefused(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                               @NotNull DebugAdapterServerDefinition pluginServer) {
        LOGGER.warn("The debug adapter '{}' of the project '{}' isn't registered: its id '{}' is the one of the "
                        + "debug adapter '{}' of a plugin", definition.getDisplayName(), project.getName(),
                definition.getId(), pluginServer.getDisplayName());
        Notifications.Bus.notify(new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                definition.getDisplayName(),
                refusalText(definition.getDisplayName(), definition.getFolder(), pluginServer),
                NotificationType.WARNING), project);
    }

    /**
     * Returns the text which tells why the debug adapter of the given model, which the given folder stores, would be
     * refused, as a debug adapter of a plugin has its id, which a project can't replace, or null if no such one has it.
     * The loader tells it as the problem of the folder, once, until the folder has another id, rather than as each
     * load of the changes of {@code .lsp4ij} registers it again.
     *
     * @param model  the debug adapter, as its folder stores it.
     * @param folder the folder of the debug adapter.
     * @return the text, or null.
     */
    @Nullable
    String refusalOf(@NotNull ProjectDebugAdapterModel model, @NotNull Path folder) {
        var pluginServer = DebugAdapterManager.getInstance().getDebugAdapterServerById(model.id());
        if (pluginServer == null || pluginServer instanceof UserDefinedDebugAdapterServerDefinition) {
            return null;
        }
        return refusalText(ProjectUserDefinedDebugAdapterServerDefinition.nameOf(model, folder), folder, pluginServer);
    }

    private static @NotNull String refusalText(@NotNull String name,
                                               @NotNull Path folder,
                                               @NotNull DebugAdapterServerDefinition pluginServer) {
        return DAPBundle.message("dap.project.plugin.id.refused",
                StringUtil.escapeXmlEntities(name),
                StringUtil.escapeXmlEntities(String.valueOf(folder.getFileName())),
                StringUtil.escapeXmlEntities(pluginServer.getDisplayName()));
    }
}
