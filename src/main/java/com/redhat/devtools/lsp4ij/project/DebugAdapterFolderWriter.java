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
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.intellij.application.options.CodeStyle;
import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateDeserializer;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateManager;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.templates.JsonFileTexts;
import com.redhat.devtools.lsp4ij.templates.ServerFolderNames;
import com.redhat.devtools.lsp4ij.templates.ServerTemplate;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

import static com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate.ATTACH_ADDRESS_PROPERTY;
import static com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate.ATTACH_FILE_START_NAME;
import static com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate.ATTACH_PORT_PROPERTY;
import static com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate.ATTACH_PROPERTY;
import static com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate.ATTACH_START_SERVER_PROPERTY;
import static com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate.CONNECT_TIMEOUT_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate.DEBUG_SERVER_READY_PATTERN_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate.LAUNCH_FILE_START_NAME;
import static com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate.LAUNCH_PROPERTY;
import static com.redhat.devtools.lsp4ij.project.LanguageServerFolderContent.BASE_FOLDER;
import static com.redhat.devtools.lsp4ij.project.LanguageServerFolderReader.IGNORED_TEMPLATE_VERSION_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.project.LanguageServerFolderWriter.jsonObject;
import static com.redhat.devtools.lsp4ij.project.LanguageServerFolderWriter.mergeTemplate;
import static com.redhat.devtools.lsp4ij.project.LanguageServerFolderWriter.optional;
import static com.redhat.devtools.lsp4ij.project.LanguageServerFolderWriter.string;
import static com.redhat.devtools.lsp4ij.project.LanguageServerFolderWriter.url;
import static com.redhat.devtools.lsp4ij.templates.ServerTemplate.INSTALLER_FILE_NAME;
import static com.redhat.devtools.lsp4ij.templates.ServerTemplate.LAST_CHANGED_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.templates.ServerTemplate.NAME_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.templates.ServerTemplate.SOCKET_HOST_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.templates.ServerTemplate.SOCKET_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.templates.ServerTemplate.SOCKET_MODE_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.templates.ServerTemplate.SOCKET_PORT_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.templates.ServerTemplate.TEMPLATE_FILE_NAME;
import static com.redhat.devtools.lsp4ij.templates.ServerTemplate.URL_JSON_PROPERTY;

/**
 * Writes a debug adapter as the files of its folder, which a project shares in {@code .lsp4ij/dap/<name>/} (#2588). The
 * files change as little as they can, as those of a language server ({@link LanguageServerFolderWriter}): a value of
 * {@code template.json} which reads back as that of the debug adapter stays as it is, and the command goes back to the
 * key of {@code launch} which it was read from. Besides:
 * <ul>
 *     <li>the transport is written as a {@code socket}, as that of a language server, only if the command and the ready
 *     pattern don't give it, as they give it to a template without one;</li>
 *     <li>each debug configuration is in the file whose name is its id, {@code launch*.json} or {@code attach*.json},
 *     with its name in its JSON; one whose id is no such name gets a file of its own, as {@code launch.json};</li>
 *     <li>the file of a debug configuration which the debug adapter no longer has, or whose id changed, is deleted,
 *     and so is a base which it no longer has, but the files of others in {@code base/};</li>
 *     <li>the mappings and a changed socket are merged into the entries of the file, as those of a language server
 *     ({@link TemplateJsonEntries}), and a changed attach into that of the file;</li>
 *     <li>a debug configuration whose id changes, as one which the migration of the DAP run configurations created,
 *     reads back with another id, which {@link #write} returns.</li>
 * </ul>
 * Environment variables aren't written, as the project shares none until #2588 part D.
 */
@ApiStatus.Internal
public final class DebugAdapterFolderWriter {

    // Reads a value of the file back as the reader reads it
    private static final Gson READ_BACK_GSON = new GsonBuilder()
            .registerTypeAdapter(DAPTemplate.class, new DAPTemplateDeserializer())
            .create();

    private static final String JSON_EXTENSION = ".json";
    // Merges a changed socket into that of the file, as for a language server
    private static final TemplateJsonEntries ENTRIES = new TemplateJsonEntries(false);
    private static final Set<String> SOCKET_KEYS = Set.of(SOCKET_MODE_JSON_PROPERTY, SOCKET_HOST_JSON_PROPERTY,
            SOCKET_PORT_JSON_PROPERTY);

    // Writes the files which a debug adapter has as a language server has them
    private final @NotNull LanguageServerFolderWriter writer;
    private final @NotNull String lineSeparator;

    /**
     * Creates a writer of the folders of a project.
     *
     * @param osKey              the key of this OS in {@code launch}, as {@code windows}, or null for none.
     * @param collapsePathMacros writes the paths of the path macros in a command as the macros.
     * @param lineSeparator      the line separator of a new file.
     */
    public DebugAdapterFolderWriter(@Nullable String osKey,
                                    @NotNull UnaryOperator<String> collapsePathMacros,
                                    @NotNull String lineSeparator) {
        this.writer = new LanguageServerFolderWriter(osKey, collapsePathMacros, lineSeparator);
        this.lineSeparator = lineSeparator;
    }

    /**
     * Returns the writer of the folders of the given project: with the command of this OS, the path macros of the
     * project, and its line separator.
     *
     * @param project the project.
     * @return the writer.
     */
    public static @NotNull DebugAdapterFolderWriter forProject(@NotNull Project project) {
        return new DebugAdapterFolderWriter(ServerTemplate.OS_KEY, ProjectServerPathCodec.of(project)::collapse,
                CodeStyle.getProjectOrDefaultSettings(project).getLineSeparator());
    }

    /**
     * The files of the folder of a debug adapter, and the ids which its debug configurations read back with.
     *
     * @param content          the files of the folder, which {@link DebugAdapterFolderContent#writeTo} writes.
     * @param configurationIds the id which each debug configuration of the debug adapter reads back with, the name of
     *                         its file, by its id, as {@code launch.json} for the id {@code launch} which the migration
     *                         of the DAP run configurations gives: the definition and the run configurations which name
     *                         a debug configuration by its id need the new one. Of two debug configurations of the same
     *                         id, that of the first, which the id finds.
     */
    public record Result(@NotNull DebugAdapterFolderContent content, @NotNull Map<String, String> configurationIds) {
    }

    /**
     * Returns the files of the folder of the given debug adapter, as the given files of the folder become with it: a
     * file which doesn't change keeps its text exactly, so that saving a debug adapter which didn't change writes
     * nothing, also for a folder written by hand.
     *
     * @param model    the debug adapter.
     * @param existing the files of the folder now, empty for a new folder.
     * @return the files of the folder, and the ids which the debug configurations read back with.
     * @throws IOException              if {@code template.json} isn't a JSON object, which merging would lose.
     * @throws IllegalArgumentException if the id of the debug adapter isn't a UUID, or a debug configuration isn't a JSON
     *                                  object.
     */
    public @NotNull Result write(@NotNull ProjectDebugAdapterModel model,
                                 @NotNull DebugAdapterFolderContent existing) throws IOException {
        if (!LanguageServerFolderReader.isServerId(model.id())) {
            // The reader would take it as the id of a template, and give the debug adapter another id
            throw new IllegalArgumentException("The id of a debug adapter in a folder must be a UUID, not \"" + model.id() + "\"");
        }
        var base = model.templateBase();
        model.launchConfigurations().forEach(DebugAdapterFolderWriter::requireJsonObject);
        if (base != null) {
            base.getLaunchConfigurations().forEach(DebugAdapterFolderWriter::requireJsonObject);
        }
        Map<String, String> files = new LinkedHashMap<>();
        Set<String> deletions = new LinkedHashSet<>();
        var current = new LanguageServerFolderContent(existing.files());
        JsonObject template = jsonObject(current, TEMPLATE_FILE_NAME);
        writer.putJson(files, current, TEMPLATE_FILE_NAME,
                mergeTemplate(template, templateValues(model, template), model.id(), model.templateId()));
        writer.putText(files, current, INSTALLER_FILE_NAME, model.installerConfiguration(), true);
        List<String> names = putLaunchConfigurations(files, deletions, existing, "", model.launchConfigurations());
        Map<String, String> configurationIds = new LinkedHashMap<>();
        for (int i = 0; i < names.size(); i++) {
            configurationIds.putIfAbsent(model.launchConfigurations().get(i).getId(), names.get(i));
        }

        // The base, as a template whose version is its lastChanged, which DAPTemplateBase.of reads back. The ids of its
        // debug configurations are the names of their files in the template already
        String prefix = BASE_FOLDER + "/";
        if (base == null) {
            // A base which the debug adapter no longer has goes, but the files of others in base/
            existing.files().keySet().stream().filter(path -> path.startsWith(prefix)).forEach(deletions::add);
        } else {
            JsonObject baseTemplate = jsonObject(current, prefix + TEMPLATE_FILE_NAME);
            Map<String, JsonElement> values = new LinkedHashMap<>();
            values.put(LAST_CHANGED_JSON_PROPERTY, LanguageServerFolderWriter.baseVersion(base, baseTemplate));
            TemplateJsonEntries.putMappings(values, baseTemplate, base.getMappings(), List.of());
            writer.putJson(files, current, prefix + TEMPLATE_FILE_NAME, JsonFileTexts.merge(baseTemplate, values));
            writer.putText(files, current, prefix + INSTALLER_FILE_NAME, base.getInstallerConfiguration(), false);
            putLaunchConfigurations(files, deletions, existing, BASE_FOLDER, base.getLaunchConfigurations());
        }
        return new Result(new DebugAdapterFolderContent(files, deletions), Collections.unmodifiableMap(configurationIds));
    }

    /**
     * Refuses a debug configuration whose content isn't a JSON object, which the reader would refuse the folder for. An
     * empty one is written as {@code {}}.
     */
    private static void requireJsonObject(@NotNull LaunchConfiguration configuration) {
        if (StringUtils.isBlank(configuration.getContent())) {
            return;
        }
        JsonElement json = JsonFileTexts.parse(configuration.getContent());
        if (json == null || !json.isJsonObject()) {
            throw new IllegalArgumentException("The debug configuration \"" + configuration.getName() + "\" ("
                    + configuration.getId() + ") of a folder must be a JSON object");
        }
    }

    /**
     * Returns the values of {@code template.json} but the id and the template id, in the order of a new file, null for
     * a key to leave out. A value which the file has, and which reads back as the value of the model, stays as it is,
     * as an attach with a key which this LSP4IJ doesn't know.
     */
    private @NotNull Map<String, JsonElement> templateValues(@NotNull ProjectDebugAdapterModel model,
                                                             @Nullable JsonObject existing) {
        Map<String, JsonElement> values = new LinkedHashMap<>();
        values.put(NAME_JSON_PROPERTY, string(model.name()));
        values.put(URL_JSON_PROPERTY, url(model.url(), existing));
        values.put(LAUNCH_PROPERTY, writer.commands(LAUNCH_PROPERTY, model.command(), existing));
        values.put(CONNECT_TIMEOUT_JSON_PROPERTY, unlessSame(existing, CONNECT_TIMEOUT_JSON_PROPERTY,
                model.connectTimeout(), DAPTemplate::getConnectTimeout,
                model.connectTimeout() != 0 ? new JsonPrimitive(model.connectTimeout()) : null));
        values.put(DEBUG_SERVER_READY_PATTERN_JSON_PROPERTY, unlessSame(existing, DEBUG_SERVER_READY_PATTERN_JSON_PROPERTY,
                model.debugServerReadyPattern(), template -> blankToNull(template.getDebugServerReadyPattern()),
                string(model.debugServerReadyPattern())));
        values.put(SOCKET_JSON_PROPERTY, socket(model, existing));
        var attach = new Attach(model.attachAddress(), model.attachPort(), model.attachStartServer());
        JsonElement currentAttach = existing != null ? existing.get(ATTACH_PROPERTY) : null;
        values.put(ATTACH_PROPERTY, unlessSame(existing, ATTACH_PROPERTY, attach, Attach::of, attach.toJson(currentAttach)));
        TemplateJsonEntries.putMappings(values, existing, model.mappings(), model.unresolvedMappings());
        values.put(IGNORED_TEMPLATE_VERSION_JSON_PROPERTY, optional(existing, IGNORED_TEMPLATE_VERSION_JSON_PROPERTY,
                string(model.ignoredTemplateVersion())));
        return values;
    }

    /**
     * Returns the socket of the folder: that of the file if it reads back as the transport of the model, and otherwise
     * the transport merged into the socket of the file, as that of a language server ({@link TemplateJsonEntries#socket}),
     * with these differences. A socket of the standard input and output says so with its mode, as the command would give
     * a debug adapter without one another transport. No socket is written if the command and the ready pattern give the
     * transport, as they give one to a template without a socket, so that a folder copied from a template stays
     * without, unless the socket of the file has keys which LSP4IJ doesn't know, which stay.
     */
    private static @Nullable JsonElement socket(@NotNull ProjectDebugAdapterModel model, @Nullable JsonObject existing) {
        var inferred = UserDefinedDebugAdapterServerDefinition.inferTransport(model.command(), model.connectTimeout(),
                model.debugServerReadyPattern());
        JsonElement current = existing != null ? existing.get(SOCKET_JSON_PROPERTY) : null;
        JsonObject socket = ENTRIES.socket(model.transport(), current);
        if (model.transport().mode() == UserDefinedTransport.Mode.STDIO) {
            socket.addProperty(SOCKET_MODE_JSON_PROPERTY, UserDefinedTransport.Mode.STDIO.getId());
        }
        if (model.transport().equals(inferred) && SOCKET_KEYS.containsAll(socket.keySet())) {
            socket = null;
        }
        return unlessSame(existing, SOCKET_JSON_PROPERTY, model.transport(), template -> {
            UserDefinedTransport transport = template.getTransport();
            return transport != null ? transport : inferred;
        }, socket);
    }

    /**
     * Returns the value of the given key of the file if it reads back as the given value of the model, as the template
     * of a debug adapter reads it, and the given written value otherwise, which is left out as its default.
     */
    private static @Nullable JsonElement unlessSame(@Nullable JsonObject existing,
                                                    @NotNull String key,
                                                    @Nullable Object value,
                                                    @NotNull Function<DAPTemplate, Object> read,
                                                    @Nullable JsonElement written) {
        DAPTemplate template = existing != null ? readBack(key, existing.get(key)) : null;
        if (template != null && Objects.equals(value, read.apply(template))) {
            return existing.get(key);
        }
        return optional(existing, key, written);
    }

    /**
     * Returns the template which the given value of the given key reads as, alone in a {@code template.json}, or null if
     * the reader refuses it.
     */
    private static @Nullable DAPTemplate readBack(@NotNull String key, @Nullable JsonElement value) {
        JsonObject json = new JsonObject();
        if (value != null) {
            json.add(key, value);
        }
        try {
            return READ_BACK_GSON.fromJson(json, DAPTemplate.class);
        } catch (RuntimeException e) {
            // A value which the reader refuses, which the template then wasn't read with
            return null;
        }
    }

    /**
     * Puts the files of the given debug configurations in the given subfolder, each in the file whose name is its id
     * ({@link #fileNames}), with its name in its JSON, and the files of the others of the folder into the deletions: a
     * debug configuration which the debug adapter no longer has, or whose id changed. A file which a debug
     * configuration keeps keeps its line separators and its final newline.
     *
     * @return the names of the files of the debug configurations, in their order.
     */
    private @NotNull List<String> putLaunchConfigurations(@NotNull Map<String, String> files,
                                         @NotNull Set<String> deletions,
                                         @NotNull DebugAdapterFolderContent existing,
                                         @NotNull String subfolder,
                                         @NotNull List<LaunchConfiguration> configurations) {
        String prefix = subfolder.isEmpty() ? "" : subfolder + "/";
        Set<String> existingNames = existing.filesOf(subfolder).keySet().stream()
                .filter(name -> DebugAdapterFolderContent.configurationMode(name) != null)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        List<String> names = fileNames(configurations, existingNames);
        for (int i = 0; i < configurations.size(); i++) {
            String path = prefix + names.get(i);
            files.put(path, JsonFileTexts.withStyleOf(existing.get(path), text(configurations.get(i)), lineSeparator));
        }
        existingNames.stream().filter(name -> !names.contains(name)).forEach(name -> deletions.add(prefix + name));
        return names;
    }

    /**
     * Returns the names of the files of the given debug configurations, in their order: the id of one whose id is the
     * name of a file of its debug mode which every file system takes, as one of a template, and a new name for another
     * one, as one which the migration of the DAP run configurations created: {@code launch.json}, or
     * {@code attach.json}, if it is free, else the name of the debug configuration between, as
     * {@code launch.Debug tests.json}, which a number makes unique, as the name of the folder of a server. A new name is
     * never that of a file of the folder, in any case, so that a file which a debug configuration no longer has is
     * deleted, rather than written over, also where the file system ignores the case.
     *
     * @param configurations the debug configurations.
     * @param existingNames  the names of the files of debug configurations of the folder.
     * @return the names of their files.
     */
    static @NotNull List<String> fileNames(@NotNull List<LaunchConfiguration> configurations,
                                           @NotNull Set<String> existingNames) {
        Map<String, String> existingByKey = new HashMap<>();
        existingNames.forEach(name -> existingByKey.put(ServerFolderNames.folderNameKey(name), name));
        Set<String> kept = new HashSet<>();
        String[] names = new String[configurations.size()];
        for (int i = 0; i < names.length; i++) {
            var configuration = configurations.get(i);
            String id = configuration.getId();
            if (isFileNameOf(id, configuration.getType())) {
                String key = ServerFolderNames.folderNameKey(id);
                // Not the name of another file in another case, which the file of the id would be where the case is ignored
                if (existingByKey.getOrDefault(key, id).equals(id) && kept.add(key)) {
                    names[i] = id;
                }
            }
        }
        Set<String> used = new HashSet<>(kept);
        used.addAll(existingByKey.keySet());
        for (int i = 0; i < names.length; i++) {
            if (names[i] == null) {
                names[i] = newFileName(configurations.get(i), used);
            }
        }
        return List.of(names);
    }

    private static boolean isFileNameOf(@Nullable String id, @NotNull DebugMode type) {
        // A name which a file system refuses or changes, as launch.a:b.json, which Windows refuses, or one over 200 bytes,
        // gets a new one, also in a save which changes nothing else: a teammate on another OS couldn't check out the file
        return id != null && DebugAdapterFolderContent.configurationMode(id) == type
                && ServerFolderNames.allocateUniqueFolderName(id, new HashSet<>())
                .equals(Normalizer.normalize(id, Normalizer.Form.NFC));
    }

    private static @NotNull String newFileName(@NotNull LaunchConfiguration configuration, @NotNull Set<String> used) {
        String prefix = configuration.getType() == DebugMode.ATTACH ? ATTACH_FILE_START_NAME : LAUNCH_FILE_START_NAME;
        String plain = prefix + JSON_EXTENSION.substring(1);
        if (used.add(ServerFolderNames.folderNameKey(plain))) {
            return plain;
        }
        // The keys of the names between the prefix and the extension of the files of the same debug mode
        Set<String> usedNames = used.stream()
                .filter(key -> key.startsWith(prefix) && key.endsWith(JSON_EXTENSION)
                        && key.length() > prefix.length() + JSON_EXTENSION.length())
                .map(key -> key.substring(prefix.length(), key.length() - JSON_EXTENSION.length()))
                .collect(Collectors.toCollection(HashSet::new));
        // Not the name of the folder of a server which has none
        String name = StringUtils.isBlank(configuration.getName()) ? "configuration" : configuration.getName();
        // The whole file name, with its start and its extension, at most as long as an unchanged save keeps it
        int reservedBytes = (prefix + JSON_EXTENSION).getBytes(StandardCharsets.UTF_8).length;
        String fileName = prefix + ServerFolderNames.allocateUniqueFolderName(name, usedNames, reservedBytes) + JSON_EXTENSION;
        used.add(ServerFolderNames.folderNameKey(fileName));
        return fileName;
    }

    /**
     * Returns the text of the file of the given debug configuration: its JSON, with its name as {@code name}, which the
     * reader takes it from, if the JSON doesn't have it already ({@link #requireJsonObject} refuses another JSON).
     */
    private static @NotNull String text(@NotNull LaunchConfiguration configuration) {
        String content = StringUtils.isBlank(configuration.getContent()) ? "{}" : configuration.getContent();
        String name = configuration.getName();
        JsonElement json = JsonFileTexts.parse(content);
        if (name == null || json == null || !json.isJsonObject() || name.equals(nameOf(json.getAsJsonObject()))) {
            return content;
        }
        return JsonFileTexts.toText(JsonFileTexts.merge(json.getAsJsonObject(),
                Map.of(NAME_JSON_PROPERTY, new JsonPrimitive(name))), JsonFileTexts.indentOf(content));
    }

    private static @Nullable String nameOf(@NotNull JsonObject json) {
        try {
            return DAPTemplateManager.getLaunchConfigurationName(json);
        } catch (RuntimeException e) {
            // A name which isn't a value, which the reader refuses, is replaced
            return null;
        }
    }

    private static @Nullable String blankToNull(@Nullable String value) {
        return StringUtils.isBlank(value) ? null : value;
    }

    /**
     * The attach of a debug adapter, as its model has it, without empty values.
     */
    private record Attach(@Nullable String address, @Nullable String port, boolean startServer) {

        Attach {
            address = blankToNull(address);
            port = blankToNull(port);
        }

        static @NotNull Attach of(@NotNull DAPTemplate template) {
            return new Attach(template.getAttachAddress(), template.getAttachPort(), template.isAttachStartServer());
        }

        /**
         * Returns this attach merged into the given one of the file: only a key whose value changes is written, so that
         * the keys which LSP4IJ doesn't know, and the values which read as the same, as a port as a number, stay.
         */
        @NotNull
        JsonObject toJson(@Nullable JsonElement current) {
            boolean merged = current != null && current.isJsonObject();
            JsonObject json = merged ? current.getAsJsonObject().deepCopy() : new JsonObject();
            DAPTemplate read = merged ? readBack(ATTACH_PROPERTY, current) : null;
            Attach was = read != null ? of(read) : null;
            if (was == null || !Objects.equals(was.address, address)) {
                put(json, ATTACH_ADDRESS_PROPERTY, address != null ? new JsonPrimitive(address) : null);
            }
            if (was == null || !Objects.equals(was.port, port)) {
                put(json, ATTACH_PORT_PROPERTY, port != null ? new JsonPrimitive(port) : null);
            }
            if (was == null || was.startServer != startServer) {
                put(json, ATTACH_START_SERVER_PROPERTY, startServer ? new JsonPrimitive(true) : null);
            }
            return json;
        }

        private static void put(@NotNull JsonObject json, @NotNull String key, @Nullable JsonElement value) {
            if (value != null) {
                json.add(key, value);
            } else {
                json.remove(key);
            }
        }
    }
}
