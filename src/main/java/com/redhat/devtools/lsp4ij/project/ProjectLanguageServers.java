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
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.ReadonlyStatusHandler;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.ThrowableRunnable;
import com.intellij.util.concurrency.ThreadingAssertions;
import com.redhat.devtools.lsp4ij.LSPNotificationConstants;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry.UpdateServerDefinitionRequest;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener.LanguageServerAddedEvent;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener.LanguageServerChangedEvent;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener.LanguageServerRemovedEvent;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerFileAssociation;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition.CommandLineAndTransport;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

import static com.redhat.devtools.lsp4ij.templates.ServerMappingSettings.toServerMappings;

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
         * The folder was written, but the language server was unregistered meanwhile, as while a dialog asked to check
         * out a file of the VCS, or the project closed: the language server, which is gone, doesn't change.
         */
        UNREGISTERED
    }

    /**
     * What an update of a language server of the project did.
     *
     * @param write the write of its folder.
     * @param event the change, which the listeners of the project are told of, or null if nothing changed, or if the
     *              language server didn't change, as {@link #write()} says.
     */
    public record UpdateResult(@NotNull WriteResult write, @Nullable LanguageServerChangedEvent event) {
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

    public ProjectLanguageServers(@NotNull Project project) {
        this.project = project;
        this.configurations = new ProjectServerConfigurations(project);
        this.store = new ProjectLanguageServerStore(this);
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
     * Registers the given language server of this project, without writing its folder: it starts for the open files of
     * this project which it serves, as when a plugin is installed without a restart. A language server of the IDE with
     * its id is removed from this project first, and one of a plugin refuses it, which a notification tells. Once the
     * project is closed, nothing is registered. On the event dispatch thread, as the listeners change the views of the
     * language servers.
     *
     * @param definition the language server.
     * @return true if it is registered, and false if it is refused, if the project has a language server of its id, or if
     * the project is closed.
     */
    public boolean register(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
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
            definition.setInputValues(store.localValues().getInputValues(serverId));
            configurations.put(definition.getModel());
            snapshot = snapshot.with(definition, associationsOf(definition));
        }
        registry.projectServersChanged();
        if (shadowed != null) {
            fire(listener -> listener.handleRemoved(new LanguageServerRemovedEvent(project, List.of(shadowed))));
        }
        fire(listener -> listener.handleAdded(new LanguageServerAddedEvent(project, List.of(definition))));
        return true;
    }

    /**
     * Unregisters the given language server of this project, without deleting its folder: its language servers stop,
     * and the language server of the IDE which it shadowed comes back in this project. Once the project is closed, its
     * language servers are gone already. On the event dispatch thread, as {@link #register}.
     *
     * @param definition the language server.
     */
    public void unregister(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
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
            store.forgetLocalValues(serverId);
        }
        definition.removeAssociations();
        var registry = LanguageServersRegistry.getInstance();
        registry.projectServersChanged();
        fire(listener -> listener.handleRemoved(new LanguageServerRemovedEvent(project, List.of(definition))));
        var unshadowed = registry.getServerDefinition(serverId);
        if (unshadowed != null) {
            fire(listener -> listener.handleAdded(new LanguageServerAddedEvent(project, List.of(unshadowed))));
        }
        // Disposes the client features that gave its workspace folder strategy
        definition.resetWorkspaceFolderStrategy();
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
     * nothing changes if it can't be. A project shares no environment variables, so those of the request are left out.
     * The values of the inputs of the command stay on this machine. The configurations of the language server are
     * written as {@link #getConfigurations()} has them, which the settings of the language server store there first, as
     * {@code LanguageServerView} does; if the folder can't be written, they go back to those of the folder. Once the
     * project is closed, nothing changes. On the event dispatch thread, as {@link #write}, and without the lock of the
     * language server, which its installer takes from its own thread: the write can ask to check out a file of the VCS
     * in a dialog, and takes the write lock.
     *
     * @param definition the language server.
     * @param request    the new settings of the language server.
     * @param notify     true to tell the listeners of this project of the change.
     * @return what the update did, with the change, if any.
     */
    public @NotNull UpdateResult update(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                                        @NotNull UpdateServerDefinitionRequest request,
                                        boolean notify) {
        return update(definition, request, definition.getInputValues(), keepsCommandLine(definition, request), notify);
    }

    /**
     * Updates the given language server as {@link #update(ProjectUserDefinedLanguageServerDefinition, UpdateServerDefinitionRequest, boolean)}
     * does, with the values of the inputs which the language server had when the request took its own: a value which an
     * installer set since wins over the one of the request, as the settings page of a language server of the IDE merges
     * it under the lock of the language server, which this update can't hold during its write. The same goes for the
     * command and the transport: those of an installer set since stay, unless the request changed them.
     *
     * @param definition          the language server.
     * @param request             the new settings of the language server.
     * @param inputValuesBaseline the values of the inputs of the language server when the request took its own.
     * @param keepsCommandLine    true if the request left the command and the transport as the language server used
     *                            them when the request took its own ({@link #keepsCommandLine}).
     * @param notify              true to tell the listeners of this project of the change.
     * @return what the update did, with the change, if any.
     */
    public @NotNull UpdateResult update(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                                        @NotNull UpdateServerDefinitionRequest request,
                                        @NotNull Map<String, String> inputValuesBaseline,
                                        boolean keepsCommandLine,
                                        boolean notify) {
        ThreadingAssertions.assertEventDispatchThread();
        if (isDisposed()) {
            LOGGER.debug("The project '{}' is closed: '{}' isn't updated", project.getName(), definition.getId());
            return new UpdateResult(WriteResult.FAILED, null);
        }
        String serverId = definition.getId();
        var model = definition.getModel();
        // A request which left the command and the transport as they were keeps those which the language server uses
        // now, which an installer may have set since, on this machine only, and the folder keeps its own. Otherwise it
        // changes them, which restarts the language server
        var before = ProjectLanguageServerStore.toItemSettings(definition);
        Map<String, String> inputValuesBefore = store.localValues().getInputValues(serverId);
        Map<String, String> inputValues = request.inputValues() != null ? request.inputValues() : inputValuesBefore;
        var shared = new UpdateServerDefinitionRequest(project, definition, request.name(), request.url(),
                keepsCommandLine ? before.getCommandLine() : request.commandLine(), request.workingDir(), Map.of(),
                true, request.mappings(), request.clientConfigurationContent(), request.installerConfigurationContent(),
                request.workspaceFolderStrategyConfiguration(),
                keepsCommandLine ? before.getTransport() : request.transport(), inputValues);
        var newModel = model.toBuilder()
                .name(request.name())
                .url(request.url())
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
        var written = write(definition, newModel.build(), keepsCommandLine ? CommandLine.KEPT : CommandLine.OF_MODEL);
        if (written == WriteResult.FAILED && getServerDefinition(serverId) == definition) {
            // Nothing changes: the configurations go back to those of the folder, which their listeners are told of,
            // unless another language server replaced this one during the write, whose configurations they are now
            configurations.update(definition.getModel());
        }
        if (written != WriteResult.WRITTEN) {
            return new UpdateResult(written, null);
        }
        if (getServerDefinition(serverId) != definition) {
            // Replaced by a listener of the write, as of the configurations: the values of this machine, which go by
            // the id, are those of the language server which replaced it now
            return new UpdateResult(WriteResult.UNREGISTERED, null);
        }
        Map<String, String> storedInputValues = new LinkedHashMap<>(inputValues);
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
        }
        // The strategy reads its configuration from the settings
        definition.resetWorkspaceFolderStrategy();
        var event = LanguageServersRegistry.computeChangedEvent(before, inputValuesBefore, shared, storedInputValues);
        if (event != null && notify) {
            fireChanged(event);
        }
        return new UpdateResult(WriteResult.WRITTEN, event);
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
     * it changed before. The configurations of the model which changed are told to the listeners of
     * {@link #getConfigurations()}, as the language client of the language server. The listeners of this project aren't
     * told of the other changes. Once the project is closed, nothing is written.
     *
     * @param definition the language server.
     * @param model      the new model of the language server.
     * @return what the write did.
     */
    public @NotNull WriteResult write(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                                      @NotNull ProjectLanguageServerModel model) {
        return write(definition, model, CommandLine.OF_MODEL);
    }

    private @NotNull WriteResult write(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                                       @NotNull ProjectLanguageServerModel model,
                                       @NotNull CommandLine commandLine) {
        // The command and the transport which the language server uses as the write begins: it takes those of the model
        // only if it uses them still once the folder is written, as an installer which sets others in between, as while
        // a dialog asks to check out a file, writes them next
        return write(definition, model, commandLine,
                commandLine == CommandLine.KEPT ? null : definition.getCommandLineAndTransport());
    }

    /**
     * Writes the given model of the given language server as
     * {@link #write(ProjectUserDefinedLanguageServerDefinition, ProjectLanguageServerModel)} does, where the language
     * server takes the command and the transport of the model only if it still uses the given ones once the folder is
     * written.
     *
     * @param replaced the command and the transport which the model replaces, or null to keep those which the language
     *                 server uses ({@link CommandLine#KEPT}).
     */
    private @NotNull WriteResult write(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                                       @NotNull ProjectLanguageServerModel model,
                                       @NotNull CommandLine commandLine,
                                       @Nullable CommandLineAndTransport replaced) {
        ThreadingAssertions.assertEventDispatchThread();
        if (isDisposed()) {
            LOGGER.debug("The project '{}' is closed: the folder of '{}' isn't written", project.getName(),
                    definition.getId());
            return WriteResult.FAILED;
        }
        if (getServerDefinition(definition.getId()) != definition) {
            throw new IllegalStateException("The language server '" + definition.getId()
                    + "' isn't registered in the project '" + project.getName() + "'");
        }
        // Before the folder changes, which the language server could otherwise not take (setModel)
        if (!model.id().equals(definition.getId())) {
            throw new IllegalArgumentException("The model of '" + model.id() + "' isn't one of '"
                    + definition.getId() + "'");
        }
        var writer = LanguageServerFolderWriter.forProject(project);
        try {
            writeFolder(definition.getFolder(), model, definition.getDisplayName(),
                    commandLine == CommandLine.OF_THIS_OS ? writer.withCommandOfThisOs() : writer);
        } catch (IOException e) {
            LOGGER.warn("Couldn't write the folder '{}' of the language server '{}'", definition.getFolder(),
                    definition.getId(), e);
            notifyWriteFailed(definition, e);
            return WriteResult.FAILED;
        }
        boolean mappingsChanged = !definition.getModel().mappings().equals(model.mappings());
        synchronized (lock) {
            if (disposed || snapshot.getServerDefinition(definition.getId()) != definition) {
                // Closed or unregistered while a dialog asked to check out a file: only the folder changes
                return WriteResult.UNREGISTERED;
            }
            definition.setModel(model, replaced);
            if (mappingsChanged) {
                definition.removeAssociations();
                snapshot = snapshot.with(definition, associationsOf(definition));
            }
        }
        if (mappingsChanged) {
            LanguageServersRegistry.getInstance().projectServersChanged();
        }
        configurations.update(model);
        return WriteResult.WRITTEN;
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
        ApplicationManager.getApplication().invokeLater(() -> {
            if (getServerDefinition(definition.getId()) == definition) {
                write(definition, change.apply(definition.getModel()), commandLine);
            }
        }, project.getDisposed());
    }

    /**
     * Writes the model which the given change makes of the current one of the given language server later, as
     * {@link #writeLater(ProjectUserDefinedLanguageServerDefinition, UnaryOperator, CommandLine)} does, under the key
     * of this OS, if the language server still uses the given command and transport then, which an installer set: not
     * once the user applied others, or the installer set others, whose write comes next. Nor if the folder has another
     * transport by then, which the command doesn't take: the language server keeps them on this machine, and the user
     * is told, as when the folder had another transport already ({@link ProjectLanguageServerStore}).
     *
     * @param definition the language server.
     * @param change     the change of its model.
     * @param installed  the command and the transport which the installer set.
     */
    void writeLater(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                    @NotNull UnaryOperator<ProjectLanguageServerModel> change,
                    @NotNull CommandLineAndTransport installed) {
        ApplicationManager.getApplication().invokeLater(() -> {
            // One sample, under the lock which the installer takes to set them, which the write then replaces: another
            // command which the installer sets in between isn't taken for this one
            if (getServerDefinition(definition.getId()) != definition
                    || !installed.equals(definition.getCommandLineAndTransport())) {
                return;
            }
            var model = change.apply(definition.getModel());
            // The transport of the folder, which all OSes share, may have changed since the installer set its command,
            // as by an Apply which wrote another one while the installer ran
            if (!installed.transport().equals(model.transport())) {
                ProjectLanguageServerStore.notifyTransportKept(definition);
                return;
            }
            write(definition, model, CommandLine.OF_THIS_OS, installed);
        }, project.getDisposed());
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

    private boolean isDisposed() {
        synchronized (lock) {
            return disposed;
        }
    }

    private void writeFolder(@NotNull Path folderPath,
                             @NotNull ProjectLanguageServerModel model,
                             @NotNull String name,
                             @NotNull LanguageServerFolderWriter writer) throws IOException {
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath);
        var onDisk = folder != null && folder.isDirectory()
                ? LanguageServerFolderContent.read(folder)
                : new LanguageServerFolderContent(Map.of());
        // Merged with what the user typed in an editor and didn't save, which the write keeps and saves, rather than
        // with the file, which would lose it
        var existing = folder != null ? onDisk.withUnsavedDocuments(folder) : onDisk;
        var content = writer.write(model, existing);
        Map<VirtualFile, String> changed = new LinkedHashMap<>();
        List<VirtualFile> deleted = new ArrayList<>();
        if (folder != null) {
            content.files().forEach((path, text) -> {
                VirtualFile file = folder.findFileByRelativePath(path);
                // Against the file, as the write of the folder compares: a document which has the new text, unsaved, is
                // saved, rather than its file written beside it
                if (file != null && !text.equals(onDisk.get(path))) {
                    changed.put(file, text);
                }
            });
            content.deletions().stream()
                    .filter(path -> !content.files().containsKey(path))
                    .map(folder::findFileByRelativePath)
                    .filter(Objects::nonNull)
                    .forEach(deleted::add);
        }
        // A file which the write deletes, as of a base which the language server no longer has, whose document has
        // changes which the user typed and didn't save, would lose them: nothing is written, and the write fails
        var documentManager = FileDocumentManager.getInstance();
        for (VirtualFile file : deleted) {
            var document = documentManager.getCachedDocument(file);
            if (document != null && documentManager.isDocumentUnsaved(document)) {
                throw new IOException("Couldn't delete " + file.getPresentableUrl() + ", which has unsaved changes");
            }
        }
        List<VirtualFile> touched = new ArrayList<>(changed.keySet());
        touched.addAll(deleted);
        // A file which the VCS locks, as with Perforce, is checked out, or the user is told why it can't be
        var status = ReadonlyStatusHandler.getInstance(project).ensureFilesWritable(touched);
        if (status.hasReadonlyFiles()) {
            throw new IOException(status.getReadonlyFilesMessage());
        }
        // Then each change of the folder is checked, before a document changes: a new file needs a directory which can
        // be written, or created, and so does a deletion, which the VCS doesn't check out
        var folderWrite = folder != null ? content.check(folder) : null;
        if (folder == null) {
            checkCanCreate(folderPath);
        }
        WriteCommandAction.writeCommandAction(project)
                .withName(LanguageServerBundle.message("language.server.project.write.command", name))
                .run(() -> {
                    // The files which the write is made of may have changed since, as a dialog which asks to check out
                    // a file lets other events run, and so do the listeners of the command: a change saved since would
                    // be lost, so nothing is written, and the write fails. So does a folder which was missing, and
                    // which exists now
                    boolean changedSince;
                    if (folder != null) {
                        var now = LanguageServerFolderContent.read(folder);
                        changedSince = !now.equals(onDisk) || !now.withUnsavedDocuments(folder).equals(existing);
                    } else {
                        changedSince = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath) != null;
                    }
                    if (changedSince) {
                        throw new IOException("The folder " + folderPath + " changed during the write");
                    }
                    // If a write fails, what changed before it is undone, the last change first, as the write of the
                    // folder undoes its own: nothing changes, the documents included
                    List<ThrowableRunnable<IOException>> undos = new ArrayList<>();
                    try {
                        var documents = FileDocumentManager.getInstance();
                        for (var change : changed.entrySet()) {
                            // An open file takes the text through its document, which would otherwise differ from it
                            VirtualFile file = change.getKey();
                            var document = documents.getCachedDocument(file);
                            if (document != null) {
                                byte[] previousContent = file.contentsToByteArray();
                                String previousText = document.getText();
                                undos.add(() -> {
                                    // The document, which is saved, takes the content of the file back, and then the
                                    // text which it had, which may not have been saved. A file which still has its
                                    // content, as when a plugin vetoed the save of its document, isn't written: a
                                    // write under an unsaved document is a conflict, which keeps the document from
                                    // being saved and asks the user whether to reload it
                                    if (!Arrays.equals(previousContent, file.contentsToByteArray())) {
                                        file.setBinaryContent(previousContent, -1, -1, store);
                                    }
                                    if (!previousText.contentEquals(document.getImmutableCharSequence())) {
                                        document.setText(previousText);
                                    }
                                });
                                document.setText(StringUtil.convertLineSeparators(change.getValue()));
                                documents.saveDocument(document);
                                if (documents.isDocumentUnsaved(document)) {
                                    // A plugin can keep a document from being saved (FileDocumentSynchronizationVetoer),
                                    // and the write of the folder would then write the file beside it
                                    throw new IOException("Couldn't save " + file.getPresentableUrl());
                                }
                            }
                        }
                        if (folderWrite != null) {
                            folderWrite.apply(store);
                        } else {
                            content.writeTo(createFolder(folderPath, undos), store);
                        }
                    } catch (IOException e) {
                        LanguageServerFolderContent.undo(undos, e);
                        throw e;
                    }
                });
    }

    /**
     * Checks that the given folder, which doesn't exist, can be created: the deepest directory above it which exists
     * must be writable.
     */
    private static void checkCanCreate(@NotNull Path folderPath) throws IOException {
        Path existingPath = folderPath.getParent();
        VirtualFile existing = null;
        while (existingPath != null && (existing = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(existingPath)) == null) {
            existingPath = existingPath.getParent();
        }
        if (existing == null || !existing.isWritable()) {
            throw new IOException("Can't create " + folderPath);
        }
    }

    /**
     * Creates the given folder, and the directories above it which don't exist, with the store as the requestor of the
     * events, as for the files of the folder.
     *
     * @param folderPath the path of the folder.
     * @param undos      what undoes each change of the write, which the deletion of the first directory created is
     *                   added to.
     * @return the folder.
     */
    private @NotNull VirtualFile createFolder(@NotNull Path folderPath,
                                              @NotNull List<ThrowableRunnable<IOException>> undos) throws IOException {
        Path existingPath = folderPath;
        VirtualFile existing = null;
        List<String> names = new ArrayList<>();
        while (existingPath != null && (existing = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(existingPath)) == null) {
            Path name = existingPath.getFileName();
            if (name != null) {
                names.add(0, name.toString());
            }
            existingPath = existingPath.getParent();
        }
        if (existing == null) {
            throw new IOException("Can't create " + folderPath);
        }
        VirtualFile folder = existing;
        for (int i = 0; i < names.size(); i++) {
            folder = folder.createChildDirectory(store, names.get(i));
            if (i == 0) {
                // The directories and files created below it go with it
                VirtualFile created = folder;
                undos.add(() -> created.delete(store));
            }
        }
        return folder;
    }

    /**
     * Tells the listeners of this project of the given change of one of its language servers, which a caller of
     * {@link #update} without notification tells later.
     *
     * @param event the change.
     */
    public void fireChanged(@NotNull LanguageServerChangedEvent event) {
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
        var registry = LanguageServersRegistry.getInstance();
        return toServerMappings(definition.getId(), definition.getModel().mappings()).stream()
                .map(mapping -> registry.createFileAssociation(definition, mapping))
                .filter(Objects::nonNull)
                .toList();
    }

    private void fire(@NotNull Consumer<LanguageServerDefinitionListener> event) {
        for (var listener : listeners) {
            try {
                event.accept(listener);
            } catch (Exception e) {
                LOGGER.error("Error while telling a listener of the language servers of the project '{}'", project.getName(), e);
            }
        }
    }

    private void notifyRefused(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                               @NotNull LanguageServerDefinition pluginServer) {
        LOGGER.warn("The language server '{}' of the project '{}' isn't registered: its id '{}' is the one of the "
                        + "language server '{}' of a plugin", definition.getDisplayName(), project.getName(),
                definition.getId(), pluginServer.getDisplayName());
        Notifications.Bus.notify(new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                definition.getDisplayName(),
                LanguageServerBundle.message("language.server.project.plugin.id.refused",
                        StringUtil.escapeXmlEntities(definition.getDisplayName()),
                        StringUtil.escapeXmlEntities(String.valueOf(definition.getFolder().getFileName())),
                        StringUtil.escapeXmlEntities(pluginServer.getDisplayName())),
                NotificationType.WARNING), project);
    }

    private void notifyWriteFailed(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                                   @NotNull IOException error) {
        Notifications.Bus.notify(new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                definition.getDisplayName(),
                LanguageServerBundle.message("language.server.project.write.failed",
                        StringUtil.escapeXmlEntities(definition.getFolder().toString()),
                        StringUtil.escapeXmlEntities(Objects.requireNonNullElse(error.getMessage(), error.toString()))),
                NotificationType.ERROR), project);
    }
}
