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
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServers;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * The names of the user-defined language servers, of the IDE and of a project, which a new or a renamed language server
 * can't take: two language servers of the same name can't be told apart, neither in the settings nor in the LSP
 * Consoles (#2770).
 */
@ApiStatus.Internal
public final class LanguageServerNames {

    private LanguageServerNames() {
    }

    /**
     * Returns the names of the user-defined language servers of the IDE and of the given project, but those of the
     * language server of the given id: the language server which is renamed, and its copy in the project, which has its
     * id and its name (#2588).
     *
     * @param project  the project.
     * @param exceptId the id of the language server which is renamed, or null for a new one.
     * @return the names, trimmed.
     */
    public static @NotNull Set<String> takenIn(@NotNull Project project, @Nullable String exceptId) {
        Stream<? extends LanguageServerDefinition> projectServers = project.isDisposed()
                ? Stream.empty()
                : ProjectLanguageServers.getSnapshot(project).getServerDefinitions().stream();
        return takenBy(Stream.concat(LanguageServersRegistry.getInstance().getServerDefinitions().stream(), projectServers),
                exceptId);
    }

    /**
     * Returns the names of the user-defined language servers of the given ones, but those of the language server of the
     * given id.
     *
     * @param definitions the language servers, of which only the user-defined ones count.
     * @param exceptId    the id of the language server which is renamed, or null for a new one.
     * @return the names, trimmed.
     */
    public static @NotNull Set<String> takenBy(@NotNull Stream<? extends LanguageServerDefinition> definitions,
                                               @Nullable String exceptId) {
        return definitions
                .filter(UserDefinedLanguageServerDefinition.class::isInstance)
                .filter(definition -> !definition.getId().equals(exceptId))
                .map(LanguageServerDefinition::getDisplayName)
                .filter(Objects::nonNull)
                .map(String::trim)
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * Returns the given name, trimmed, if none of the given names is it, or else the name with the first number from 2
     * which none of them has, as {@code CSS Language Server (2)}.
     *
     * @param name  the name, as a template gives it, or null.
     * @param taken the names which the language server shouldn't take.
     * @return the name, empty if the given one is null or blank.
     */
    public static @NotNull String unique(@Nullable String name, @NotNull Set<String> taken) {
        String trimmed = name != null ? name.trim() : "";
        if (trimmed.isEmpty() || !taken.contains(trimmed)) {
            return trimmed;
        }
        return IntStream.iterate(2, number -> number + 1)
                .mapToObj(number -> trimmed + " (" + number + ")")
                .filter(candidate -> !taken.contains(candidate))
                .findFirst()
                .orElseThrow();
    }
}
