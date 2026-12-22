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
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.openapi.components.StoragePathMacros;
import com.intellij.openapi.project.Project;
import com.intellij.util.xmlb.annotations.Attribute;
import com.intellij.util.xmlb.annotations.Tag;
import com.intellij.util.xmlb.annotations.XCollection;
import com.intellij.util.xmlb.annotations.XMap;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition.CommandLineAndTransport;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;

/**
 * The values of the language servers and the debug adapters which a project shares in {@code .lsp4ij} that belong to
 * this machine, which the project's {@code workspace.xml} keeps, and never its folders (#2815, part D of #2588): their
 * environment variables, the values of the inputs of a language server's command and whether its installer ran. A
 * store of the servers of the project attaches to it ({@link #attach}), takes the values which were loaded for its
 * servers, and gives those which it has whenever the IDE saves the workspace, with the folders which its servers have
 * then; until it attaches, as in a session which doesn't load the servers of the project, the values which were loaded
 * are saved again as they are.
 */
@ApiStatus.Internal
@State(
        name = "LSP4IJProjectServers",
        storages = @Storage(StoragePathMacros.WORKSPACE_FILE)
)
public final class ProjectServerLocalValues implements PersistentStateComponent<ProjectServerLocalValues.LocalState> {

    /**
     * The kind of server whose values a store gives.
     */
    enum Kind {
        LANGUAGE_SERVER,
        DEBUG_ADAPTER
    }

    /**
     * A store of the servers of a project of one kind, which gives the values of this machine to save.
     */
    @FunctionalInterface
    interface Source {

        /**
         * Returns the values of this machine of the servers of the store, those of the servers which are registered and
         * those which it keeps for servers whose folder is gone, as by a checkout of another branch: none for a server
         * which has none.
         *
         * @return the values to save.
         */
        @NotNull List<ServerValues> valuesToSave();
    }

    private final Object lock = new Object();
    // The values of each kind which were loaded, or saved last, of a kind whose store isn't attached
    private final Map<Kind, List<ServerValues>> saved = new EnumMap<>(Kind.class);
    private final Map<Kind, Source> sources = new EnumMap<>(Kind.class);

    public static @NotNull ProjectServerLocalValues getInstance(@NotNull Project project) {
        return project.getService(ProjectServerLocalValues.class);
    }

    /**
     * Attaches the store of the given kind, which gives the values to save from now on, once it took those which were
     * loaded for its servers, for it to give back to each server which registers with their id and folder: a save
     * can't come in between, which would take the values which the store had loaded so far for all of them.
     *
     * @param kind   the kind of the servers of the store.
     * @param source the store.
     * @param load   takes the values which were loaded, copies which the store can keep, under the lock of this
     *               component: it mustn't take another lock.
     */
    void attach(@NotNull Kind kind, @NotNull Source source, @NotNull Consumer<List<ServerValues>> load) {
        synchronized (lock) {
            load.accept(saved.getOrDefault(kind, List.of()).stream().map(ServerValues::copy).toList());
            sources.put(kind, source);
        }
    }

    /**
     * Detaches the given store, as its project closes, with the values which it has now, which a save of the workspace
     * after it keeps.
     *
     * @param kind   the kind of the servers of the store.
     * @param source the store.
     * @param values the values which it has now ({@link Source#valuesToSave()}).
     */
    void detach(@NotNull Kind kind, @NotNull Source source, @NotNull List<ServerValues> values) {
        synchronized (lock) {
            if (sources.get(kind) == source) {
                sources.remove(kind);
                saved.put(kind, sorted(values));
            }
        }
    }

    @Override
    public @NotNull LocalState getState() {
        Map<Kind, Source> attached;
        synchronized (lock) {
            attached = new EnumMap<>(sources);
        }
        // Outside the lock, as a store takes its own to give its values
        Map<Kind, List<ServerValues>> given = new EnumMap<>(Kind.class);
        attached.forEach((kind, source) -> given.put(kind, sorted(source.valuesToSave())));
        synchronized (lock) {
            given.forEach((kind, values) -> {
                // Unless it detached meanwhile, with the values it had then
                if (sources.get(kind) == attached.get(kind)) {
                    saved.put(kind, values);
                }
            });
            var state = new LocalState();
            state.languageServers = copies(saved.get(Kind.LANGUAGE_SERVER));
            state.debugAdapters = copies(saved.get(Kind.DEBUG_ADAPTER));
            return state;
        }
    }

    /**
     * Takes the values of the workspace, which the store of each kind takes when it attaches: a store which attached
     * before, which only a reload of a changed {@code workspace.xml} comes after, keeps the values which it has, which
     * the next save writes.
     */
    @Override
    public void loadState(@NotNull LocalState state) {
        synchronized (lock) {
            saved.put(Kind.LANGUAGE_SERVER, copies(state.languageServers));
            saved.put(Kind.DEBUG_ADAPTER, copies(state.debugAdapters));
        }
    }

    private static @NotNull List<ServerValues> sorted(@NotNull List<ServerValues> values) {
        // So that the file changes only where a value does
        return values.stream()
                .sorted(Comparator.comparing((ServerValues value) -> String.valueOf(value.id))
                        .thenComparing(value -> String.valueOf(value.folder)))
                .map(ServerValues::copy)
                .toList();
    }

    private static @NotNull List<ServerValues> copies(@Nullable List<ServerValues> values) {
        if (values == null) {
            return new ArrayList<>();
        }
        return new ArrayList<>(values.stream()
                .filter(value -> value.id != null && value.folder != null)
                .map(ServerValues::copy)
                .toList());
    }

    /**
     * The saved form of the values.
     */
    public static final class LocalState {

        @XCollection(propertyElementName = "languageServers")
        public List<ServerValues> languageServers = new ArrayList<>();

        @XCollection(propertyElementName = "debugAdapters")
        public List<ServerValues> debugAdapters = new ArrayList<>();
    }

    /**
     * The values of this machine of one server, by its id and the name of its folder in {@code .lsp4ij/lsp} or
     * {@code .lsp4ij/dap}.
     */
    @Tag("server")
    public static final class ServerValues {

        @Attribute("id")
        public String id;

        @Attribute("folder")
        public String folder;

        @XMap(propertyElementName = "environment", entryTagName = "variable", keyAttributeName = "name",
                valueAttributeName = "value")
        public Map<String, String> environmentVariables = new TreeMap<>();

        @Attribute("includeSystemEnvironmentVariables")
        public boolean includeSystemEnvironmentVariables = true;

        @XMap(propertyElementName = "inputs", entryTagName = "input", keyAttributeName = "id",
                valueAttributeName = "value")
        public Map<String, String> inputValues = new TreeMap<>();

        @Attribute("installAlreadyDone")
        public boolean installAlreadyDone;

        // The command and the transport which the language server used when its installer ran, which the flag goes
        // with, and those of its folder then
        @Attribute("installedCommand")
        public String installedCommand;

        @Attribute("installedTransport")
        public String installedTransport;

        @Attribute("installedHost")
        public String installedHost;

        @Attribute("installedPort")
        public int installedPort;

        @Attribute("folderCommand")
        public String folderCommand;

        @Attribute("folderTransport")
        public String folderTransport;

        @Attribute("folderHost")
        public String folderHost;

        @Attribute("folderPort")
        public int folderPort;

        /**
         * Creates the values of the server of the given id and folder, which has none yet.
         *
         * @param id     the id of the server.
         * @param folder the name of its folder.
         * @return the values.
         */
        static @NotNull ServerValues of(@NotNull String id, @NotNull String folder) {
            var values = new ServerValues();
            values.id = id;
            values.folder = folder;
            return values;
        }

        /**
         * Returns the environment of the server.
         */
        @NotNull EnvironmentVariablesData environment() {
            return EnvironmentVariablesData.create(environmentVariables != null ? environmentVariables : Map.of(),
                    includeSystemEnvironmentVariables);
        }

        /**
         * Sets the environment of the server.
         */
        @NotNull ServerValues withEnvironment(@NotNull EnvironmentVariablesData environment) {
            environmentVariables = new TreeMap<>(environment.getEnvs());
            includeSystemEnvironmentVariables = environment.isPassParentEnvs();
            return this;
        }

        /**
         * Returns the values of the inputs of the command of the language server, in the order of their ids.
         */
        @NotNull Map<String, String> inputs() {
            return inputValues != null ? new LinkedHashMap<>(inputValues) : new LinkedHashMap<>();
        }

        /**
         * Sets the values of the inputs of the command of the language server.
         */
        @NotNull ServerValues withInputs(@NotNull Map<String, String> inputs) {
            inputValues = new TreeMap<>(inputs);
            return this;
        }

        /**
         * Returns the command and the transport which the language server used when its installer ran, or null if the
         * flag is off.
         */
        @Nullable CommandLineAndTransport installed() {
            return installAlreadyDone ? commandOf(installedCommand, installedTransport, installedHost, installedPort)
                    : null;
        }

        /**
         * Returns the command and the transport of the folder of the language server when its installer ran, or null
         * if the flag is off.
         */
        @Nullable CommandLineAndTransport ofFolderWhenInstalled() {
            return installAlreadyDone ? commandOf(folderCommand, folderTransport, folderHost, folderPort) : null;
        }

        /**
         * Sets that the installer of the language server ran, with the command and the transport which it used, and
         * those of its folder then.
         */
        @NotNull ServerValues withInstalled(@NotNull CommandLineAndTransport installed,
                                            @NotNull CommandLineAndTransport ofFolder) {
            installAlreadyDone = true;
            installedCommand = installed.commandLine();
            installedTransport = installed.transport().mode().getId();
            installedHost = installed.transport().host();
            installedPort = installed.transport().port();
            folderCommand = ofFolder.commandLine();
            folderTransport = ofFolder.transport().mode().getId();
            folderHost = ofFolder.transport().host();
            folderPort = ofFolder.transport().port();
            return this;
        }

        /**
         * Returns true if the server has no value of this machine, which then isn't saved.
         */
        boolean isEmpty() {
            return environment().equals(EnvironmentVariablesData.DEFAULT)
                    && (inputValues == null || inputValues.isEmpty())
                    && !installAlreadyDone;
        }

        @NotNull ServerValues copy() {
            var copy = new ServerValues();
            copy.id = id;
            copy.folder = folder;
            copy.environmentVariables = environmentVariables != null ? new TreeMap<>(environmentVariables)
                    : new TreeMap<>();
            copy.includeSystemEnvironmentVariables = includeSystemEnvironmentVariables;
            copy.inputValues = inputValues != null ? new TreeMap<>(inputValues) : new TreeMap<>();
            copy.installAlreadyDone = installAlreadyDone;
            copy.installedCommand = installedCommand;
            copy.installedTransport = installedTransport;
            copy.installedHost = installedHost;
            copy.installedPort = installedPort;
            copy.folderCommand = folderCommand;
            copy.folderTransport = folderTransport;
            copy.folderHost = folderHost;
            copy.folderPort = folderPort;
            return copy;
        }

        private static @NotNull CommandLineAndTransport commandOf(@Nullable String commandLine,
                                                                  @Nullable String transport,
                                                                  @Nullable String host,
                                                                  int port) {
            return new CommandLineAndTransport(commandLine, UserDefinedTransport.of(transport, host, port));
        }
    }
}
