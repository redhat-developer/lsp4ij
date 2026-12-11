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

import com.redhat.devtools.lsp4ij.internal.StringUtils;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * A reference to a language server or a debug adapter which a file of a project stores, which a team may share: a DAP
 * run configuration in {@code .run} or {@code .idea/runConfigurations}, or an entry of
 * {@code .idea/LanguageServersSettings.xml}. Besides the id of the server, it stores, for a user-defined one, the id of
 * the template which it was created from, and its name: the id of a user-defined server is random, and differs in each
 * IDE, while the id of its template is the same in every IDE (#2587).
 * <p>
 * A reference is resolved in this order:
 * <ol>
 *     <li>to the server of its id;</li>
 *     <li>to the server which the user chose for it in this IDE ({@link ServerReferenceChoices});</li>
 *     <li>to the user-defined server created from its template, if exactly one was;</li>
 *     <li>without a template, or if no user-defined server was created from it, to the user-defined server of its name,
 *     if exactly one has it.</li>
 * </ol>
 * One of several user-defined servers which match is never taken: the reference is ambiguous until the user chooses
 * one. Only the id of a user-defined server, a random UUID, is resolved by a template or a name: the id of the server
 * of a plugin is the same in every IDE, and a user-defined server doesn't stand in for a plugin which isn't installed.
 * A reference is resolved so in this IDE too, as one to a user-defined server which was removed, which then finds one
 * created again from the same template or with the same name: not only one of a shared file in another IDE.
 *
 * @param id         the id of the server, as it is stored.
 * @param templateId the id of the template which the server was created from, or null if it wasn't, or isn't known.
 * @param name       the name of the server, or null if it isn't known.
 */
@ApiStatus.Internal
public record ServerReference(@NotNull String id, @Nullable String templateId, @Nullable String name) {

    // A user-defined language server or debug adapter has a random UUID as its id, see NewLanguageServerDialog and
    // NewDebugAdapterServerDialog
    private static final Pattern USER_DEFINED_ID =
            Pattern.compile("\\p{XDigit}{8}-\\p{XDigit}{4}-\\p{XDigit}{4}-\\p{XDigit}{4}-\\p{XDigit}{12}");

    /**
     * The servers which a reference is resolved among, as a kind of server has them.
     *
     * @param <T> the type of the servers.
     */
    public interface Servers<T> {

        /**
         * Returns the server of the given id.
         *
         * @param id the id of the server.
         * @return the server, or null if none has the id.
         */
        @Nullable T findById(@NotNull String id);

        /**
         * Returns the id of the server which the user chose in this IDE for a reference which stores the given id.
         *
         * @param storedId the id of the server, as the reference stores it.
         * @return the id of the chosen server, or null if the user chose none.
         */
        @Nullable String getChosenId(@NotNull String storedId);

        /**
         * Returns the user-defined servers, which a reference is resolved among by its template or its name.
         *
         * @return the user-defined servers.
         */
        @NotNull Collection<T> getUserDefined();

        /**
         * Returns the reference which is stored for the given server: its id, its template and its name.
         *
         * @param server the server.
         * @return the reference to the server.
         */
        @NotNull ServerReference getReference(@NotNull T server);
    }

    /**
     * What a reference resolves to.
     *
     * @param server     the server, or null if none is found, or if several match.
     * @param candidates the user-defined servers which match the reference by its template, or else by its name, in the
     *                   order of their names, whichever server the user chose, and none if the server of its id is
     *                   found.
     * @param <T>        the type of the servers.
     */
    public record Resolution<T>(@Nullable T server, @NotNull List<T> candidates) {

        /**
         * Returns true if several user-defined servers match the reference, and the user chose none of them.
         *
         * @return true if the reference is ambiguous.
         */
        public boolean isAmbiguous() {
            return server == null && candidates.size() > 1;
        }
    }

    /**
     * Returns true if the given id is one which a user-defined server has: a random UUID.
     *
     * @param id the id of a server.
     * @return true if the id is the one of a user-defined server.
     */
    public static boolean isUserDefinedId(@Nullable String id) {
        return id != null && USER_DEFINED_ID.matcher(id).matches();
    }

    /**
     * Resolves this reference among the given servers.
     *
     * @param servers the servers.
     * @param <T>     the type of the servers.
     * @return what the reference resolves to.
     */
    public <T> @NotNull Resolution<T> resolve(@NotNull Servers<T> servers) {
        T found = servers.findById(id);
        if (found != null) {
            return new Resolution<>(found, List.of());
        }
        if (!isUserDefinedId(id)) {
            return new Resolution<>(null, List.of());
        }
        List<T> candidates = findCandidates(servers);
        String chosenId = servers.getChosenId(id);
        T chosen = chosenId != null ? servers.findById(chosenId) : null;
        if (chosen != null) {
            return new Resolution<>(chosen, candidates);
        }
        return new Resolution<>(candidates.size() == 1 ? candidates.get(0) : null, candidates);
    }

    /**
     * Returns the user-defined servers created from the template of this reference, or if none was, or if it has none,
     * those which have its name.
     */
    private <T> @NotNull List<T> findCandidates(@NotNull Servers<T> servers) {
        if (StringUtils.isNotBlank(templateId)) {
            var fromTemplate = matching(servers, other -> templateId.equals(other.templateId()));
            if (!fromTemplate.isEmpty()) {
                return fromTemplate;
            }
        }
        if (StringUtils.isNotBlank(name)) {
            String trimmed = name.trim();
            return matching(servers, other -> other.name() != null && trimmed.equals(other.name().trim()));
        }
        return List.of();
    }

    private static <T> @NotNull List<T> matching(@NotNull Servers<T> servers,
                                                 @NotNull Predicate<ServerReference> matches) {
        Comparator<ServerReference> byName = Comparator.comparing(
                (ServerReference reference) -> Objects.requireNonNullElse(reference.name(), ""),
                String.CASE_INSENSITIVE_ORDER).thenComparing(ServerReference::id);
        return servers.getUserDefined().stream()
                .filter(server -> matches.test(servers.getReference(server)))
                // The same order each time, whatever the order of the settings
                .sorted(Comparator.comparing(servers::getReference, byName))
                .toList();
    }
}
