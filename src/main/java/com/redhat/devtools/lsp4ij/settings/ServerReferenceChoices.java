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

import com.intellij.openapi.Disposable;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.openapi.components.StoragePathMacros;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.xmlb.annotations.XMap;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The servers which the user chose in this IDE for the references of a shared file which several user-defined servers
 * match ({@link ServerReference}): the id which the reference stores, the one of the server in the IDE of whoever saved
 * the file, mapped to the id of the chosen server in this IDE (#2587).
 * <p>
 * The workspace file of the project ({@code .idea/workspace.xml}) keeps them, which IntelliJ keeps out of version
 * control: the shared file itself keeps the id which it stores. Were it to store the id of this IDE, the commits of
 * each member of the team would keep changing it. Each lookup of a reference reads them, also from pooled threads, so a
 * read takes no lock: the state is never changed, and each change replaces it.
 */
@ApiStatus.Internal
@State(
        name = "ServerReferenceChoices",
        storages = @Storage(StoragePathMacros.WORKSPACE_FILE)
)
public final class ServerReferenceChoices implements PersistentStateComponent<ServerReferenceChoices.ChoicesState> {

    /**
     * The kind of server which a reference refers to, whose choices are kept apart.
     */
    public enum Kind {
        DEBUG_ADAPTER,
        LANGUAGE_SERVER
    }

    private volatile @NotNull ChoicesState state = new ChoicesState();
    private final List<Runnable> changeListeners = ContainerUtil.createConcurrentList();

    public static @NotNull ServerReferenceChoices getInstance(@NotNull Project project) {
        return project.getService(ServerReferenceChoices.class);
    }

    /**
     * Returns the id of the server which the user chose in this IDE for references which store the given id.
     *
     * @param kind     the kind of server.
     * @param storedId the id which the references store.
     * @return the id of the chosen server, or null if the user chose none.
     */
    public @Nullable String getChosenId(@NotNull Kind kind, @NotNull String storedId) {
        return state.of(kind).get(storedId);
    }

    /**
     * Keeps the server which the user chose in this IDE for references which store the given id, and tells the
     * listeners.
     *
     * @param kind     the kind of server.
     * @param storedId the id which the references store.
     * @param chosenId the id of the chosen server.
     */
    public void choose(@NotNull Kind kind, @NotNull String storedId, @NotNull String chosenId) {
        synchronized (this) {
            if (chosenId.equals(getChosenId(kind, storedId))) {
                return;
            }
            var changed = state.copy();
            changed.of(kind).put(storedId, chosenId);
            state = changed;
        }
        changeListeners.forEach(Runnable::run);
    }

    /**
     * Adds a listener which is told of each choice, until the given parent is disposed.
     *
     * @param listener the listener.
     * @param parent   the parent, whose disposal removes the listener.
     */
    public void addChangeListener(@NotNull Runnable listener, @NotNull Disposable parent) {
        changeListeners.add(listener);
        Disposer.register(parent, () -> changeListeners.remove(listener));
    }

    @Override
    public @NotNull ChoicesState getState() {
        return state;
    }

    @Override
    public synchronized void loadState(@NotNull ChoicesState state) {
        this.state = state.copy();
    }

    /**
     * The saved form of the choices, sorted so that the file changes only where a choice does.
     */
    public static final class ChoicesState {

        @XMap(propertyElementName = "debugAdapters", entryTagName = "choice", keyAttributeName = "storedId",
                valueAttributeName = "chosenId")
        public Map<String, String> debugAdapters = new TreeMap<>();

        @XMap(propertyElementName = "languageServers", entryTagName = "choice", keyAttributeName = "storedId",
                valueAttributeName = "chosenId")
        public Map<String, String> languageServers = new TreeMap<>();

        private @NotNull Map<String, String> of(@NotNull Kind kind) {
            return kind == Kind.DEBUG_ADAPTER ? debugAdapters : languageServers;
        }

        private @NotNull ChoicesState copy() {
            var copy = new ChoicesState();
            copy.debugAdapters = new TreeMap<>(debugAdapters);
            copy.languageServers = new TreeMap<>(languageServers);
            return copy;
        }
    }
}
