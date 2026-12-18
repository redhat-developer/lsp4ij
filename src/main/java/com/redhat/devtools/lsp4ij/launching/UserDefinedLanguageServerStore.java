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
package com.redhat.devtools.lsp4ij.launching;

import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateBase;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettings;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Where the settings of a language server are stored, which the code that reads or changes the stored values of one
 * language server goes through, so that a language server can be stored elsewhere than in the settings of the IDE, as
 * one shared with a project in its {@code .lsp4ij} folder (#2588).
 * <p>
 * A store keeps the settings of a user-defined language server, its configuration of all projects with its JSON
 * Schema, initialization options and experimental capabilities, and, apart from those, the values which belong to this
 * machine. Its debug port, trace and error reporting are personal choices, which the settings of the IDE and of the
 * project keep for every language server, by its id, and no store has.
 */
@ApiStatus.Internal
public interface UserDefinedLanguageServerStore {

    /**
     * Returns the store of the given language server.
     *
     * @param definition a language server, user-defined or from a plugin.
     * @return the store of the language server: that of its project for a language server which a project shares, and
     * else the settings of the IDE, which keep the configuration of a language server of a plugin too.
     */
    static @NotNull UserDefinedLanguageServerStore of(@NotNull LanguageServerDefinition definition) {
        if (definition instanceof ProjectUserDefinedLanguageServerDefinition projectServer) {
            return projectServer.getStore();
        }
        return ide();
    }

    /**
     * Returns the store of the language servers of the IDE, which keep their settings in the settings of the IDE.
     *
     * @return the store of the language servers of the IDE.
     */
    static @NotNull UserDefinedLanguageServerStore ide() {
        return IdeLanguageServerStore.INSTANCE;
    }

    /**
     * Returns the stored settings of the given user-defined language server, which a change of their fields changes.
     *
     * @param serverId the id of the language server.
     * @return the settings of the language server, or null if this store has no language server of that id.
     */
    @Nullable
    UserDefinedLanguageServerItemSettings getItemSettings(@NotNull String serverId);

    /**
     * Returns the settings which keep the configuration of all projects of the language servers of this store, its JSON
     * Schema, the initialization options and the experimental capabilities, by the id of the language server, and tell
     * their listeners when they change.
     *
     * @return the settings of the configurations of the language servers of this store.
     */
    @NotNull
    LanguageServerSettings getConfigurations();

    /**
     * Stores the command and the transport which an installer gave the given language server, and tells the listeners
     * of the settings, which nothing else tells of the change.
     *
     * @param serverId    the id of the language server.
     * @param commandLine the command of the language server.
     * @param transport   how LSP4IJ talks to the language server with that command.
     */
    void setCommandLine(@NotNull String serverId, @Nullable String commandLine, @NotNull UserDefinedTransport transport);

    /**
     * Stores the command and the transport which an installer gave the given language server, as
     * {@link #setCommandLine(String, String, UserDefinedTransport)} does, for that language server only: a store which
     * stores them later stores nothing once another language server of the same id replaced it.
     *
     * @param definition  the language server.
     * @param commandLine the command of the language server.
     * @param transport   how LSP4IJ talks to the language server with that command.
     */
    default void setCommandLine(@NotNull UserDefinedLanguageServerDefinition definition,
                                @Nullable String commandLine,
                                @NotNull UserDefinedTransport transport) {
        setCommandLine(definition.getId(), commandLine, transport);
    }

    /**
     * Returns true if this store has the command and the transport which the given language server has: the settings of
     * the IDE have them as soon as they are set, and a store which stores them later, or which couldn't, may not, so
     * that an installer which sets them again stores them.
     *
     * @param definition the language server.
     * @return true if this store has the command and the transport of the language server.
     */
    default boolean hasCommandLineOf(@NotNull UserDefinedLanguageServerDefinition definition) {
        return true;
    }

    /**
     * Stores the values of the template which the given language server was created from, after an update from it
     * (#2589).
     *
     * @param serverId     the id of the language server.
     * @param templateBase the values of the template, and its version.
     */
    void setTemplateBase(@NotNull String serverId, @Nullable LanguageServerTemplateBase templateBase);

    /**
     * Stores the version of its template which the user chose to ignore for the given language server (#2589).
     *
     * @param serverId the id of the language server.
     * @param version  the ignored version of the template, or null to ignore none.
     */
    void setIgnoredTemplateVersion(@NotNull String serverId, @Nullable String version);

    /**
     * Returns the values of the language servers of this store which belong to this machine.
     *
     * @return the values of the language servers which belong to this machine.
     */
    @NotNull
    ServerLocalValues localValues();

    /**
     * Returns the values of the given language server which belong to this machine, as {@link #localValues()} has them,
     * for that language server only, which a task of it, as its installer, reads and sets by its id: a store which keeps
     * them for the registration of a language server gives none to one which is no longer registered, and keeps none of
     * it, also once another one of the same id replaced it (#2588).
     *
     * @param definition the language server.
     * @return the values of the language server which belong to this machine.
     */
    default @NotNull ServerLocalValues localValuesOf(@NotNull UserDefinedLanguageServerDefinition definition) {
        return localValues();
    }
}
