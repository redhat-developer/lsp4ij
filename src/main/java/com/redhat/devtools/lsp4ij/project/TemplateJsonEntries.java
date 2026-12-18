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

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateDeserializer;
import com.redhat.devtools.lsp4ij.server.definition.launching.TransportSupport;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedInput;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Function;

import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.FILE_TYPE_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.FILE_TYPE_MAPPINGS_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.INPUTS_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.INPUT_DESCRIPTION_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.INPUT_FILLED_BY_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.INPUT_ID_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.INPUT_OPTIONAL_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.LANGUAGE_ID_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.LANGUAGE_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.LANGUAGE_MAPPINGS_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.NAME_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.PATTERNS_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.SOCKET_HOST_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.SOCKET_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.SOCKET_MODE_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.SOCKET_PORT_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.TRANSPORTS_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.TRANSPORT_ARGUMENT_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.TRANSPORT_MODE_JSON_PROPERTY;

/**
 * Writes the socket, the transports, the inputs and the mappings of a language server into those of its
 * {@code template.json} (#2588): an edit changes only the keys of the entry or the object which it changes, matched by
 * the id of an input, the mode of a transport and the kind of a mapping, so that their keys which LSP4IJ doesn't know
 * stay, and an entry which LSP4IJ can't read stays where it is. Without those of a file, they are new, as an export has
 * them.
 */
final class TemplateJsonEntries {

    // Reads a value of the file back as the reader reads it
    private static final Gson READ_BACK_GSON = new GsonBuilder()
            .registerTypeAdapter(LanguageServerTemplate.class, new LanguageServerTemplateDeserializer())
            .create();

    private final boolean export;

    /**
     * @param export true for the entries of an export, which has a port 0 and a description which is the id of its
     *               input, as that of LSP4IJ 0.31.0.
     */
    TemplateJsonEntries(boolean export) {
        this.export = export;
    }

    /**
     * Returns the template which the given value of the given key reads as, alone in a {@code template.json}, or null if
     * the reader refuses it.
     */
    static @Nullable LanguageServerTemplate readBack(@NotNull String key, @Nullable JsonElement value) {
        JsonObject json = new JsonObject();
        if (value != null) {
            json.add(key, value);
        }
        try {
            return READ_BACK_GSON.fromJson(json, LanguageServerTemplate.class);
        } catch (RuntimeException e) {
            // A value which the reader refuses, which the template then wasn't read with
            return null;
        }
    }

    /**
     * Returns the socket of the transport, merged into the given one of the file: for the standard input and output, the
     * keys of the file's socket which LSP4IJ doesn't know, with its mode, or an empty object without such keys. A folder
     * has no port 0, which a socket without a port reads as.
     */
    @NotNull JsonObject socket(@NotNull UserDefinedTransport transport, @Nullable JsonElement current) {
        if (transport.mode() == UserDefinedTransport.Mode.STDIO) {
            return stdioSocket(current);
        }
        boolean merged = current != null && current.isJsonObject();
        JsonObject socket = merged ? current.getAsJsonObject().deepCopy() : new JsonObject();
        LanguageServerTemplate read = merged ? readBack(SOCKET_JSON_PROPERTY, current) : null;
        UserDefinedTransport was = read != null ? read.getTransport() : null;
        // For a new mode, the host and the port are compared with those which the file stores, not with those which
        // they read back as: a socket of the standard input and output reads back without its host and port
        boolean sameMode = was != null && was.mode() == transport.mode();
        if (!sameMode) {
            socket.addProperty(SOCKET_MODE_JSON_PROPERTY, transport.mode().getId());
        }
        JsonElement host = transport.host() != null ? new JsonPrimitive(transport.host()) : null;
        if (sameMode ? !Objects.equals(was.host(), transport.host()) : !Objects.equals(socket.get(SOCKET_HOST_JSON_PROPERTY), host)) {
            put(socket, SOCKET_HOST_JSON_PROPERTY, host);
        }
        JsonElement port = export || transport.port() != 0 ? new JsonPrimitive(transport.port()) : null;
        if (sameMode ? was.port() != transport.port() : !Objects.equals(socket.get(SOCKET_PORT_JSON_PROPERTY), port)) {
            put(socket, SOCKET_PORT_JSON_PROPERTY, port);
        }
        return socket;
    }

    /**
     * Returns the socket of the file for the standard input and output: its keys which LSP4IJ doesn't know stay, as
     * they do for a socket of another mode, so that a switch to the standard input and output loses no one's values.
     */
    private static @NotNull JsonObject stdioSocket(@Nullable JsonElement current) {
        if (current == null || !current.isJsonObject()) {
            return new JsonObject();
        }
        JsonObject socket = current.getAsJsonObject().deepCopy();
        socket.remove(SOCKET_HOST_JSON_PROPERTY);
        socket.remove(SOCKET_PORT_JSON_PROPERTY);
        if (socket.size() == (socket.has(SOCKET_MODE_JSON_PROPERTY) ? 1 : 0)) {
            return new JsonObject();
        }
        socket.addProperty(SOCKET_MODE_JSON_PROPERTY, UserDefinedTransport.Mode.STDIO.getId());
        return socket;
    }

    /**
     * Returns the transports, each merged into the entry of the file of the same mode.
     */
    @NotNull JsonArray transports(@NotNull List<TransportSupport> transports, @Nullable JsonElement current) {
        return mergeEntries(transports, current, TRANSPORTS_JSON_PROPERTY, LanguageServerTemplate::getSupportedTransports,
                (transport, was) -> transport.mode() == was.mode(), (transport, original) -> {
                    JsonObject json = original != null ? original.json().deepCopy() : new JsonObject();
                    if (original == null) {
                        json.addProperty(TRANSPORT_MODE_JSON_PROPERTY, transport.mode().getId());
                    }
                    if (original == null || !Objects.equals(original.value().argument(), transport.argument())) {
                        put(json, TRANSPORT_ARGUMENT_JSON_PROPERTY,
                                transport.argument() != null ? new JsonPrimitive(transport.argument()) : null);
                    }
                    return json;
                });
    }

    /**
     * Returns the inputs of the command, each merged into the entry of the file of the same id: what each is, but not
     * its value, which is the user's, as a path on their machine. A folder has no description which is the id, which an
     * input without one reads as.
     */
    @NotNull JsonArray inputs(@NotNull List<UserDefinedInput> inputs, @Nullable JsonElement current) {
        return mergeEntries(inputs, current, INPUTS_JSON_PROPERTY, LanguageServerTemplate::getInputs,
                (input, was) -> input.id().equals(was.id()), (input, original) -> {
                    JsonObject json = original != null ? original.json().deepCopy() : new JsonObject();
                    UserDefinedInput was = original != null ? original.value() : null;
                    if (was == null) {
                        json.addProperty(INPUT_ID_JSON_PROPERTY, input.id());
                    }
                    if (was == null || !Objects.equals(was.description(), input.description())) {
                        put(json, INPUT_DESCRIPTION_JSON_PROPERTY, export || !input.id().equals(input.description())
                                ? new JsonPrimitive(input.description()) : null);
                    }
                    if (was == null || was.optional() != input.optional()) {
                        put(json, INPUT_OPTIONAL_JSON_PROPERTY, input.optional() ? new JsonPrimitive(true) : null);
                    }
                    if (was == null || was.filledByInstaller() != input.filledByInstaller()) {
                        put(json, INPUT_FILLED_BY_JSON_PROPERTY,
                                input.filledByInstaller() ? new JsonPrimitive(UserDefinedInput.FILLED_BY_INSTALLER) : null);
                    }
                    return json;
                });
    }

    /**
     * An entry of an array of the file, with the value which it reads as.
     */
    private record Original<T>(@NotNull JsonObject json, @NotNull T value) {
    }

    /**
     * Returns the given values as the entries of an array, in the places of the entries of the given array of the file
     * which LSP4IJ reads, in their order: each merged into the entry of the file which it matches, and a new entry for
     * the others. An entry which LSP4IJ skips, as a transport of a mode which it doesn't know, stays where it is.
     */
    private static <T> @NotNull JsonArray mergeEntries(@NotNull List<T> values,
                                                       @Nullable JsonElement current,
                                                       @NotNull String key,
                                                       @NotNull Function<LanguageServerTemplate, List<T>> read,
                                                       @NotNull BiPredicate<T, T> matches,
                                                       @NotNull BiFunction<T, @Nullable Original<T>, JsonObject> entry) {
        List<JsonElement> elements = current != null && current.isJsonArray() ? current.getAsJsonArray().asList() : List.of();
        List<Original<T>> originals = new ArrayList<>();
        for (JsonElement element : elements) {
            JsonArray alone = new JsonArray();
            alone.add(element);
            LanguageServerTemplate template = readBack(key, alone);
            List<T> value = template != null ? read.apply(template) : List.of();
            originals.add(value.size() == 1 ? new Original<>(element.getAsJsonObject(), value.get(0)) : null);
        }
        boolean[] used = new boolean[elements.size()];
        Function<T, JsonObject> entryOf = value -> {
            for (int i = 0; i < originals.size(); i++) {
                Original<T> original = originals.get(i);
                if (!used[i] && original != null && matches.test(value, original.value())) {
                    used[i] = true;
                    return entry.apply(value, original);
                }
            }
            return entry.apply(value, null);
        };
        var next = values.iterator();
        JsonArray array = new JsonArray();
        for (int i = 0; i < elements.size(); i++) {
            if (originals.get(i) == null) {
                array.add(elements.get(i));
            } else if (next.hasNext()) {
                array.add(entryOf.apply(next.next()));
            }
        }
        next.forEachRemaining(value -> array.add(entryOf.apply(value)));
        return array;
    }

    /**
     * The kinds of mappings: of a language, in {@code languageMappings}, and of a file type and of patterns of file
     * names, in {@code fileTypeMappings}.
     */
    private enum MappingKind {
        LANGUAGE, FILE_TYPE, PATTERNS;

        static @NotNull MappingKind of(@NotNull ServerMappingSettings mapping) {
            // The language of Language.ANY is empty, and still a language
            if (mapping.getLanguage() != null) {
                return LANGUAGE;
            }
            return mapping.getFileType() != null ? FILE_TYPE : PATTERNS;
        }
    }

    /**
     * Puts the {@code languageMappings} and the {@code fileTypeMappings} of the given mappings into the given values,
     * merged into those of the given {@code template.json}. The mappings of a language, of a file type and of patterns
     * are compared with those of the file each in their order, as the first pattern which matches a file wins: those
     * of a kind which doesn't change stay as they are, and an entry of the file which reads as a mapping of a kind which
     * changes keeps its JSON if a mapping of the model is the same. A mapping which this IDE can't resolve stays where
     * it is.
     *
     * @param values     the values of {@code template.json}.
     * @param existing   the {@code template.json} of the folder, or null for a new one.
     * @param mappings   the mappings of the language server, which this IDE resolves.
     * @param unresolved the mappings of the file which this IDE can't resolve.
     */
    static void putMappings(@NotNull Map<String, JsonElement> values,
                            @Nullable JsonObject existing,
                            @NotNull List<ServerMappingSettings> mappings,
                            @NotNull List<ServerMappingSettings> unresolved) {
        if (existing != null) {
            try {
                values.put(LANGUAGE_MAPPINGS_JSON_PROPERTY, mergeMappings(existing.get(LANGUAGE_MAPPINGS_JSON_PROPERTY),
                        LANGUAGE_MAPPINGS_JSON_PROPERTY, EnumSet.of(MappingKind.LANGUAGE), mappings, unresolved));
                values.put(FILE_TYPE_MAPPINGS_JSON_PROPERTY, mergeMappings(existing.get(FILE_TYPE_MAPPINGS_JSON_PROPERTY),
                        FILE_TYPE_MAPPINGS_JSON_PROPERTY, EnumSet.of(MappingKind.FILE_TYPE, MappingKind.PATTERNS),
                        mappings, unresolved));
                return;
            } catch (RuntimeException e) {
                // Mappings which LSP4IJ can't read, which the reader then refused, are replaced
            }
        }
        JsonArray languages = new JsonArray();
        JsonArray fileTypes = new JsonArray();
        List<ServerMappingSettings> all = new ArrayList<>(mappings);
        unresolved.stream().filter(mapping -> !all.contains(mapping)).forEach(all::add);
        for (var mapping : all) {
            (MappingKind.of(mapping) == MappingKind.LANGUAGE ? languages : fileTypes).add(mappingJson(mapping));
        }
        values.put(LANGUAGE_MAPPINGS_JSON_PROPERTY, languages.isEmpty() ? null : languages);
        values.put(FILE_TYPE_MAPPINGS_JSON_PROPERTY, fileTypes.isEmpty() ? null : fileTypes);
    }

    /**
     * Returns the array of the given key of the file with the mappings of the given kinds, or the array of the file if
     * they don't change.
     */
    private static @Nullable JsonElement mergeMappings(@Nullable JsonElement current,
                                                       @NotNull String key,
                                                       @NotNull Set<MappingKind> kinds,
                                                       @NotNull List<ServerMappingSettings> mappings,
                                                       @NotNull List<ServerMappingSettings> unresolved) {
        List<JsonElement> elements = current != null ? current.getAsJsonArray().asList() : List.of();
        List<List<ServerMappingSettings>> reads = new ArrayList<>();
        for (JsonElement element : elements) {
            JsonObject alone = new JsonObject();
            JsonArray array = new JsonArray();
            array.add(element);
            alone.add(key, array);
            reads.add(ServerMappingSettings.fromTemplateJson(alone.toString()));
        }
        Map<MappingKind, List<ServerMappingSettings>> file = new EnumMap<>(MappingKind.class);
        Map<MappingKind, Deque<ServerMappingSettings>> model = new EnumMap<>(MappingKind.class);
        for (MappingKind kind : kinds) {
            file.put(kind, new ArrayList<>());
            model.put(kind, new ArrayDeque<>());
        }
        reads.stream().flatMap(List::stream).filter(mapping -> !unresolved.contains(mapping))
                .forEach(mapping -> file.get(MappingKind.of(mapping)).add(mapping));
        mappings.stream().filter(mapping -> kinds.contains(MappingKind.of(mapping)))
                .forEach(mapping -> model.get(MappingKind.of(mapping)).add(mapping));
        Set<MappingKind> changed = EnumSet.noneOf(MappingKind.class);
        kinds.stream().filter(kind -> !file.get(kind).equals(List.copyOf(model.get(kind)))).forEach(changed::add);
        if (changed.isEmpty()) {
            return current;
        }

        boolean[] used = new boolean[elements.size()];
        Function<ServerMappingSettings, JsonElement> entryOf = mapping -> {
            for (int i = 0; i < elements.size(); i++) {
                if (!used[i] && reads.get(i).equals(List.of(mapping))) {
                    used[i] = true;
                    return elements.get(i);
                }
            }
            return mappingJson(mapping);
        };
        JsonArray array = new JsonArray();
        for (int i = 0; i < elements.size(); i++) {
            List<ServerMappingSettings> read = reads.get(i);
            if (read.stream().noneMatch(mapping -> changed.contains(MappingKind.of(mapping)) && !unresolved.contains(mapping))) {
                // An entry of a kind which doesn't change, one which this IDE can't resolve, or one which reads as none
                array.add(elements.get(i));
                continue;
            }
            for (var mapping : read) {
                if (changed.contains(MappingKind.of(mapping)) && !unresolved.contains(mapping)) {
                    var next = model.get(MappingKind.of(mapping)).poll();
                    if (next != null) {
                        array.add(entryOf.apply(next));
                    }
                } else {
                    // The part of an entry of a file type and of patterns which doesn't change stays, as an entry
                    array.add(partOf(elements.get(i).getAsJsonObject(), MappingKind.of(mapping)));
                }
            }
        }
        changed.forEach(kind -> model.get(kind).forEach(mapping -> array.add(entryOf.apply(mapping))));
        return array.isEmpty() ? null : array;
    }

    /**
     * Returns the given entry of {@code fileTypeMappings} with the file type or the patterns only.
     */
    private static @NotNull JsonObject partOf(@NotNull JsonObject entry, @NotNull MappingKind kind) {
        JsonObject part = entry.deepCopy();
        JsonObject fileType = part.getAsJsonObject(FILE_TYPE_JSON_PROPERTY);
        fileType.remove(kind == MappingKind.FILE_TYPE ? PATTERNS_JSON_PROPERTY : NAME_JSON_PROPERTY);
        return part;
    }

    private static @NotNull JsonObject mappingJson(@NotNull ServerMappingSettings mapping) {
        JsonObject json = new JsonObject();
        if (MappingKind.of(mapping) == MappingKind.LANGUAGE) {
            json.addProperty(LANGUAGE_JSON_PROPERTY, mapping.getLanguage());
        } else {
            JsonObject fileType = new JsonObject();
            if (mapping.getFileType() != null) {
                fileType.addProperty(NAME_JSON_PROPERTY, mapping.getFileType());
            }
            if (mapping.getFileNamePatterns() != null) {
                JsonArray patterns = new JsonArray();
                mapping.getFileNamePatterns().forEach(patterns::add);
                fileType.add(PATTERNS_JSON_PROPERTY, patterns);
            }
            json.add(FILE_TYPE_JSON_PROPERTY, fileType);
        }
        if (mapping.getLanguageId() != null) {
            json.addProperty(LANGUAGE_ID_JSON_PROPERTY, mapping.getLanguageId());
        }
        return json;
    }

    /**
     * Puts the given value under the given key, in its place if the object has it, or removes the key for null.
     */
    private static void put(@NotNull JsonObject json, @NotNull String key, @Nullable JsonElement value) {
        if (value != null) {
            json.add(key, value);
        } else {
            json.remove(key);
        }
    }
}
