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

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.RoamingType;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.openapi.components.StoragePathMacros;
import com.intellij.openapi.project.Project;
import com.intellij.util.xmlb.annotations.XCollection;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.Collections;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * The ids of the language servers which the user disabled in one scope, all projects or one project (#1393), see
 * {@link LanguageServerEnablement}. Each check of a language server reads them, also from pooled threads, so a read
 * takes no lock: the set is immutable, and each change replaces it.
 */
@ApiStatus.Internal
public abstract class DisabledLanguageServers implements PersistentStateComponent<DisabledLanguageServers.IdsState> {

    private volatile @NotNull SortedSet<String> disabledIds = Collections.emptySortedSet();

    /**
     * Returns true if the user disabled the language server with the given id in the scope of this store.
     *
     * @param languageServerId the language server id.
     * @return true if the language server is disabled in the scope of this store.
     */
    public boolean isDisabled(@NotNull String languageServerId) {
        return disabledIds.contains(languageServerId);
    }

    /**
     * Disables the language server with the given id in the scope of this store, or enables it again. This neither
     * stops nor starts it, see {@link LanguageServerEnablement#setEnabled}.
     *
     * @param languageServerId the language server id.
     * @param disabled         true to disable the language server, false to enable it.
     * @return true if this changed the store, and false if it already said so.
     */
    public synchronized boolean setDisabled(@NotNull String languageServerId, boolean disabled) {
        if (disabledIds.contains(languageServerId) == disabled) {
            return false;
        }
        var ids = new TreeSet<>(disabledIds);
        if (disabled) {
            ids.add(languageServerId);
        } else {
            ids.remove(languageServerId);
        }
        disabledIds = Collections.unmodifiableSortedSet(ids);
        return true;
    }

    @Override
    public @NotNull IdsState getState() {
        var state = new IdsState();
        state.ids.addAll(disabledIds);
        return state;
    }

    @Override
    public synchronized void loadState(@NotNull IdsState state) {
        disabledIds = Collections.unmodifiableSortedSet(new TreeSet<>(state.ids));
    }

    /**
     * The saved form of the ids, sorted so that the file changes only where an id does.
     */
    public static final class IdsState {

        @XCollection(elementName = "languageServer", valueAttributeName = "id")
        public Set<String> ids = new TreeSet<>();
    }

    /**
     * The language servers disabled in all projects. They are saved in a file of their own in the settings of this IDE,
     * which aren't synced to the other IDEs of the user: "all projects" are those of this IDE.
     */
    @State(
            name = "DisabledLanguageServers",
            storages = @Storage(value = "DisabledLanguageServers.xml", roamingType = RoamingType.DISABLED)
    )
    public static final class InAllProjects extends DisabledLanguageServers {

        public static @NotNull InAllProjects getInstance() {
            return ApplicationManager.getApplication().getService(InAllProjects.class);
        }
    }

    /**
     * The language servers disabled in one project. They are the user's own: the workspace file of the project
     * ({@code .idea/workspace.xml}) keeps them, which IntelliJ keeps out of version control, so that a language server
     * which one user disabled stays enabled for the others who share the project.
     */
    @State(
            name = "DisabledLanguageServers",
            storages = @Storage(StoragePathMacros.WORKSPACE_FILE)
    )
    public static final class InProject extends DisabledLanguageServers {

        public static @NotNull InProject getInstance(@NotNull Project project) {
            return project.getService(InProject.class);
        }
    }
}
