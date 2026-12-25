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
import com.intellij.openapi.util.SystemInfo;
import com.intellij.util.SystemProperties;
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
import java.util.EnumMap;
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
 *     and so is a base which it no longer has, but the files of others in {@code base/}; the files of a
 *     {@code base/} without {@code base/template.json}, which the reader reads as no base, stay (#2742);</li>
 *     <li>the mappings and a changed socket are merged into the entries of the file, as those of a language server
 *     ({@link TemplateJsonEntries}), and a changed attach into that of the file;</li>
 *     <li>a debug configuration whose id changes, as one which the migration of the DAP run configurations created,
 *     reads back with another id, which {@link #write} returns.</li>
 * </ul>
 * Environment variables aren't written, as the project shares none: each machine keeps its own in the workspace of
 * the project ({@link ProjectServerLocalValues}, #2815).
 */
@ApiStatus.Internal
public final class DebugAdapterFolderWriter {

    // Reads a value of the file back as the reader reads it
    private static final Gson READ_BACK_GSON = new GsonBuilder()
            .registerTypeAdapter(DAPTemplate.class, new DAPTemplateDeserializer())
            .create();

    private static final String JSON_EXTENSION = ".json";
    // As the export of a language server: HTML escaped, and without nulls
    private static final Gson EXPORT_GSON = new GsonBuilder().setPrettyPrinting().create();
    // The export of a debug adapter of the IDE, with its command as the one of every OS
    private static final DebugAdapterFolderWriter EXPORT = new DebugAdapterFolderWriter(null, UnaryOperator.identity(),
            "\n");
    // The export of the commands by OS of the folder of a debug adapter of a project, of which the command of its model
    // is the one of this OS
    private static final DebugAdapterFolderWriter EXPORT_OF_THIS_OS =
            new DebugAdapterFolderWriter(ServerTemplate.OS_KEY, UnaryOperator.identity(), "\n");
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
        this(new LanguageServerFolderWriter(osKey, collapsePathMacros, lineSeparator), lineSeparator);
    }

    private DebugAdapterFolderWriter(@NotNull LanguageServerFolderWriter writer, @NotNull String lineSeparator) {
        this.writer = writer;
        this.lineSeparator = lineSeparator;
    }

    /**
     * Returns this writer for the command which an installer sets, which is the one of this machine: it goes under the
     * key of this OS in {@code launch}, and the {@code default} of the other OSes stays, as for a language server
     * ({@link LanguageServerFolderWriter#withCommandOfThisOs()}).
     *
     * @return the writer of the command of an installer.
     */
    public @NotNull DebugAdapterFolderWriter withCommandOfThisOs() {
        return new DebugAdapterFolderWriter(writer.withCommandOfThisOs(), lineSeparator);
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
     * Returns the files of the given debug adapter in a zip export, which {@code Import...} reads as a custom template
     * (#2858): a {@code template.json} without the id, the template id and the ignored version of the template, which
     * the importer chooses, with the command as {@code default}; the debug configurations, in files named as in the
     * folder of a project, with the default of each debug mode which isn't the first by the names of the files named in
     * {@code template.json}; and {@code installer.json}, if the debug adapter has an installer. A debug adapter of a
     * project has its command and its transport as its folder has them, which the team shares, and the commands of the
     * other OSes which the {@code template.json} which its model was read from has, rather than only the one of this
     * OS. The paths of the user's home, and of the project for a debug adapter of a project, are written as their
     * macros in the installer and the debug configurations, which the storage of the IDE expands as it loads them, as
     * a copy to a project writes them, so that the export is the same on every machine. The base of the template
     * ({@code base/}) and the environment variables aren't exported, as for a language server.
     *
     * @param definition a user-defined debug adapter.
     * @return the texts of the files of the export, by their names.
     * @throws IOException             if the {@code template.json} which the model of a debug adapter of a project was
     *                                 read from isn't known, or isn't a JSON object: the commands of the other OSes
     *                                 would be lost.
     * @throws NotAJsonObjectException if a debug configuration isn't a JSON object, which the import would refuse.
     */
    public static @NotNull Map<String, String> export(@NotNull UserDefinedDebugAdapterServerDefinition definition)
            throws IOException {
        if (definition instanceof ProjectUserDefinedDebugAdapterServerDefinition projectAdapter) {
            // The template.json which the model was read from, rather than the folder now, which a merge can have
            // broken while the debug adapter keeps the model it had
            FolderRevision revision = projectAdapter.getRevision();
            JsonElement json = revision != null ? JsonFileTexts.parse(revision.files().get(TEMPLATE_FILE_NAME)) : null;
            if (json == null || !json.isJsonObject()) {
                throw new IOException("the " + TEMPLATE_FILE_NAME + " of its folder " + projectAdapter.getFolder()
                        + " can't be read, which has the commands of the other OSes");
            }
            return EXPORT.export(ProjectDebugAdapterModel.of(definition)
                    .withPathMacros(ProjectServerPathCodec.of(projectAdapter.getProject())), json.getAsJsonObject());
        }
        var userHome = new ProjectServerPathCodec(null, SystemProperties.getUserHome(),
                SystemInfo.isFileSystemCaseSensitive);
        return EXPORT.export(ProjectDebugAdapterModel.of(definition).withPathMacros(userHome), null);
    }

    private @NotNull Map<String, String> export(@NotNull ProjectDebugAdapterModel model,
                                                @Nullable JsonObject template) {
        var configurations = model.launchConfigurations();
        configurations.forEach(DebugAdapterFolderWriter::requireJsonObject);
        List<String> names = fileNames(configurations, Set.of());
        var values = templateValues(model, null, names);
        values.remove(IGNORED_TEMPLATE_VERSION_JSON_PROPERTY);
        if (template != null) {
            // The command of the model is the one of this OS among them, as the folder was read or written
            values.put(LAUNCH_PROPERTY, EXPORT_OF_THIS_OS.writer.commands(LAUNCH_PROPERTY, model.command(), template));
            // The socket of the folder, as its write keeps it, which the commands of the other OSes may need though
            // the one of this OS gives the transport without it, as a wrapper for Windows over the standard input and
            // output whose arguments have a ${port}
            values.put(SOCKET_JSON_PROPERTY, socket(model, template));
        }
        Map<String, String> files = new LinkedHashMap<>();
        files.put(TEMPLATE_FILE_NAME, EXPORT_GSON.toJson(JsonFileTexts.merge(null, values)));
        for (int i = 0; i < configurations.size(); i++) {
            files.put(names.get(i), text(configurations.get(i)));
        }
        if (StringUtils.isNotBlank(model.installerConfiguration())) {
            files.put(INSTALLER_FILE_NAME, model.installerConfiguration());
        }
        return files;
    }

    /**
     * The files of the folder of a debug adapter, and the ids which its debug configurations read back with.
     *
     * @param content                the files of the folder, which {@link DebugAdapterFolderContent#writeTo} writes.
     * @param configurationIds       the id which each debug configuration of the debug adapter reads back with, the
     *                               name of its file, by its debug mode and its id, as {@code launch.json} for the id
     *                               {@code launch} which the migration of the DAP run configurations gives: the run
     *                               configurations which name a debug configuration by its id need the new one. A
     *                               Launch and an Attach debug configuration may have the same id, which a run
     *                               configuration of each debug mode names; of two of the same debug mode, that of the
     *                               first, which the id finds.
     * @param configurationFileNames the names of the files of the debug configurations, in their order: the id which
     *                               each one reads back with, also one of two of the same id, which the definition of
     *                               the debug adapter needs, so that its next write keeps the same files.
     */
    public record Result(@NotNull DebugAdapterFolderContent content,
                         @NotNull Map<DebugMode, Map<String, String>> configurationIds,
                         @NotNull List<String> configurationFileNames) {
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
     * @throws IllegalArgumentException if the id of the debug adapter isn't a UUID, which is a bug of the caller.
     * @throws NotAJsonObjectException  if a debug configuration isn't a JSON object, which the user can have typed.
     */
    public @NotNull Result write(@NotNull ProjectDebugAdapterModel model,
                                 @NotNull DebugAdapterFolderContent existing) throws IOException {
        requireServerId(model.id());
        var base = model.templateBase();
        model.launchConfigurations().forEach(DebugAdapterFolderWriter::requireJsonObject);
        if (base != null) {
            base.getLaunchConfigurations().forEach(DebugAdapterFolderWriter::requireJsonObject);
        }
        Map<String, String> files = new LinkedHashMap<>();
        Set<String> deletions = new LinkedHashSet<>();
        var current = new LanguageServerFolderContent(existing.files());
        JsonObject template = jsonObject(current, TEMPLATE_FILE_NAME);
        List<String> names = fileNames(model.launchConfigurations(), configurationFileNames(existing, ""));
        writer.putJson(files, current, TEMPLATE_FILE_NAME,
                mergeTemplate(template, templateValues(model, template, names), model.id(), model.templateId()));
        writer.putText(files, current, INSTALLER_FILE_NAME, model.installerConfiguration(), true);
        putLaunchConfigurations(files, deletions, existing, "", model.launchConfigurations(), names);
        Map<DebugMode, Map<String, String>> configurationIds = new EnumMap<>(DebugMode.class);
        for (int i = 0; i < names.size(); i++) {
            var configuration = model.launchConfigurations().get(i);
            configurationIds.computeIfAbsent(configuration.getType(), mode -> new LinkedHashMap<>())
                    .putIfAbsent(configuration.getId(), names.get(i));
        }
        configurationIds.replaceAll((mode, ids) -> Collections.unmodifiableMap(ids));

        // The base, as a template whose version is its lastChanged, which DAPTemplateBase.of reads back. The ids of its
        // debug configurations are the names of their files in the template already
        String prefix = BASE_FOLDER + "/";
        if (base == null) {
            // A base which the debug adapter no longer has goes, but the files of others in base/. The files of a base/
            // without base/template.json, which the reader reads as no base, as one which a teammate began by hand, are
            // no base which the debug adapter had: they stay (#2742)
            if (existing.files().containsKey(prefix + TEMPLATE_FILE_NAME)) {
                existing.files().keySet().stream().filter(path -> path.startsWith(prefix)).forEach(deletions::add);
            }
        } else {
            JsonObject baseTemplate = jsonObject(current, prefix + TEMPLATE_FILE_NAME);
            Map<String, JsonElement> values = new LinkedHashMap<>();
            values.put(LAST_CHANGED_JSON_PROPERTY, LanguageServerFolderWriter.baseVersion(base, baseTemplate));
            TemplateJsonEntries.putMappings(values, baseTemplate, base.getMappings(), List.of());
            writer.putJson(files, current, prefix + TEMPLATE_FILE_NAME, JsonFileTexts.merge(baseTemplate, values));
            writer.putText(files, current, prefix + INSTALLER_FILE_NAME, base.getInstallerConfiguration(), false);
            var baseConfigurations = base.getLaunchConfigurations();
            putLaunchConfigurations(files, deletions, existing, BASE_FOLDER, baseConfigurations,
                    fileNames(baseConfigurations, configurationFileNames(existing, BASE_FOLDER)));
        }
        return new Result(new DebugAdapterFolderContent(files, deletions), Collections.unmodifiableMap(configurationIds),
                names);
    }

    /**
     * Returns the given files of the folder of the given debug adapter with its id and its template id in
     * {@code template.json}, which only their values change in its text, as for a language server
     * ({@link LanguageServerFolderWriter#writeId}), and no other change: the other files stay as they are, also
     * those which {@link #write} would change, as a debug configuration whose file it would rename.
     * A copy of the folder of another debug adapter, which loaded with the id of its name (G7 of #2588), takes that id
     * so, with nothing else changed.
     *
     * @param model    the debug adapter, whose debug configurations have the names of their files of the given files as
     *                 their ids, as the reader and {@link #write} give them.
     * @param existing the files of the folder now.
     * @return the files of the folder, and the ids which the debug configurations read back with: their own.
     * @throws IOException              if {@code template.json} isn't a JSON object, which merging would lose.
     * @throws IllegalArgumentException if the id of the debug adapter isn't a UUID.
     */
    public @NotNull Result writeId(@NotNull ProjectDebugAdapterModel model,
                                   @NotNull DebugAdapterFolderContent existing) throws IOException {
        requireServerId(model.id());
        var current = new LanguageServerFolderContent(existing.files());
        Map<String, String> files = new LinkedHashMap<>(existing.files());
        writer.putIdentity(files, current, model.id(), model.templateId());
        return withOwnConfigurationIds(model, files);
    }

    /**
     * Returns the given files of the folder of the given debug adapter with the version of its template which the team
     * ignores in {@code template.json}, and no other change, as for a language server
     * ({@link LanguageServerFolderWriter#writeIgnoredTemplateVersion}): the other files stay as they are, also those
     * which {@link #write} would change, as a debug configuration whose file it would rename. Ignore this version of
     * the update of the debug adapter from its template (#2589) writes it so.
     *
     * @param model    the debug adapter, with the version which the team ignores, whose debug configurations have the
     *                 names of their files of the given files as their ids, as the reader and {@link #write} give them.
     * @param existing the files of the folder now.
     * @return the files of the folder, and the ids which the debug configurations read back with: their own.
     * @throws IOException              if {@code template.json} isn't a JSON object, which merging would lose.
     * @throws IllegalArgumentException if the id of the debug adapter isn't a UUID.
     */
    public @NotNull Result writeIgnoredTemplateVersion(@NotNull ProjectDebugAdapterModel model,
                                                       @NotNull DebugAdapterFolderContent existing) throws IOException {
        requireServerId(model.id());
        var current = new LanguageServerFolderContent(existing.files());
        Map<String, String> files = new LinkedHashMap<>(existing.files());
        writer.putIgnoredTemplateVersion(files, current, model.ignoredTemplateVersion());
        return withOwnConfigurationIds(model, files);
    }

    /**
     * Returns the given files of the folder of the given debug adapter, whose debug configurations read back with their
     * own ids, as the files keep their names.
     */
    private static @NotNull Result withOwnConfigurationIds(@NotNull ProjectDebugAdapterModel model,
                                                           @NotNull Map<String, String> files) {
        Map<DebugMode, Map<String, String>> configurationIds = new EnumMap<>(DebugMode.class);
        model.launchConfigurations().forEach(configuration -> configurationIds
                .computeIfAbsent(configuration.getType(), mode -> new LinkedHashMap<>())
                .putIfAbsent(configuration.getId(), configuration.getId()));
        configurationIds.replaceAll((mode, ids) -> Collections.unmodifiableMap(ids));
        return new Result(new DebugAdapterFolderContent(files), Collections.unmodifiableMap(configurationIds),
                model.launchConfigurations().stream().map(LaunchConfiguration::getId).toList());
    }

    /**
     * Refuses an id of a debug adapter which isn't a UUID, which is a bug of the caller: the reader would take it as
     * the id of a template, and give the debug adapter another id.
     */
    private static void requireServerId(@NotNull String id) {
        if (!LanguageServerFolderReader.isServerId(id)) {
            throw new IllegalArgumentException("The id of a debug adapter in a folder must be a UUID, not \"" + id + "\"");
        }
    }

    /**
     * Refuses a debug configuration whose content isn't a JSON object, which the reader would refuse the folder for. An
     * empty one is written as {@code {}}.
     */
    private static void requireJsonObject(@NotNull LaunchConfiguration configuration) {
        if (!isJsonObject(configuration)) {
            throw new NotAJsonObjectException("The debug configuration \"" + configuration.getName() + "\" ("
                    + configuration.getId() + ") of a folder must be a JSON object");
        }
    }

    /**
     * Tells that a debug configuration isn't a JSON object, which a folder can't keep: the user can have typed it,
     * unlike an id which isn't a UUID, which is a bug.
     */
    @ApiStatus.Internal
    public static final class NotAJsonObjectException extends IllegalArgumentException {

        NotAJsonObjectException(@NotNull String message) {
            super(message);
        }
    }

    /**
     * Returns the first of the given debug configurations whose content isn't a JSON object, which a folder can't keep,
     * as the settings page of a debug adapter of a project checks before it writes the folder.
     *
     * @param configurations the debug configurations.
     * @return the first one which isn't a JSON object, or null if there is none.
     */
    public static @Nullable LaunchConfiguration findNotJsonObject(@NotNull List<LaunchConfiguration> configurations) {
        return configurations.stream()
                .filter(configuration -> !isJsonObject(configuration))
                .findFirst()
                .orElse(null);
    }

    /**
     * Returns true if the content of the given debug configuration is a JSON object, or empty, which is written as
     * {@code {}}.
     */
    private static boolean isJsonObject(@NotNull LaunchConfiguration configuration) {
        if (StringUtils.isBlank(configuration.getContent())) {
            return true;
        }
        JsonElement json = JsonFileTexts.parse(configuration.getContent());
        return json != null && json.isJsonObject();
    }

    /**
     * Returns the values of {@code template.json} but the id and the template id, in the order of a new file, null for
     * a key to leave out. A value which the file has, and which reads back as the value of the model, stays as it is,
     * as an attach with a key which this LSP4IJ doesn't know.
     *
     * @param names the names of the files of the debug configurations of the model, in their order.
     */
    private @NotNull Map<String, JsonElement> templateValues(@NotNull ProjectDebugAdapterModel model,
                                                             @Nullable JsonObject existing,
                                                             @NotNull List<String> names) {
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
        for (DebugMode mode : DebugMode.values()) {
            values.put(DebugAdapterFolderReader.defaultConfigurationKey(mode),
                    string(defaultFileName(model.launchConfigurations(), names, mode)));
        }
        return values;
    }

    /**
     * Returns the name of the file of the first debug configuration of the given debug mode, the default one, which a
     * run configuration without one uses, if the reader, which takes them in the order of the names of their files, as
     * those of a template, wouldn't find it first: a folder read again then has the same default. Null if it would, as
     * for the folder of a template, or if the debug adapter has none of that mode.
     *
     * @param configurations the debug configurations.
     * @param names          the names of their files, in their order.
     * @param mode           the debug mode.
     * @return the name of the file of the default debug configuration, or null.
     */
    private static @Nullable String defaultFileName(@NotNull List<LaunchConfiguration> configurations,
                                                    @NotNull List<String> names,
                                                    @NotNull DebugMode mode) {
        String first = null;
        String firstByName = null;
        for (int i = 0; i < configurations.size(); i++) {
            if (configurations.get(i).getType() != mode) {
                continue;
            }
            String name = names.get(i);
            if (first == null) {
                first = name;
            }
            // In the order in which the reader sorts them
            if (firstByName == null || name.compareTo(firstByName) < 0) {
                firstByName = name;
            }
        }
        return first != null && !first.equals(firstByName) ? first : null;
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
     * Returns true if the folder of the given debug adapter, whose {@code template.json} has the given files, keeps its
     * socket as it is once its model is written: the command of an installer, which goes under the key of this OS,
     * can't change the socket, which all OSes share, and which the default command of the others may not need, as one
     * over the standard input and output, which a socket would then override. False for a command of this OS which
     * doesn't give the transport of the model without a socket which the folder doesn't have.
     *
     * @param model the debug adapter, with the command of the installer.
     * @param files the files of the folder, as the model was read from them.
     * @return true if the socket of the folder stays as it is.
     * @throws IOException if {@code template.json} isn't a JSON object.
     */
    static boolean keepsSocket(@NotNull ProjectDebugAdapterModel model, @NotNull Map<String, String> files)
            throws IOException {
        JsonObject template = LanguageServerFolderWriter.jsonObject(new LanguageServerFolderContent(files),
                TEMPLATE_FILE_NAME);
        return Objects.equals(socket(model, template), template != null ? template.get(SOCKET_JSON_PROPERTY) : null);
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
     * Puts the files of the given debug configurations in the given subfolder, each in the file of the given name
     * ({@link #fileNames}), with its name in its JSON, and the files of the others of the folder into the deletions: a
     * debug configuration which the debug adapter no longer has, or whose id changed. A file which a debug
     * configuration keeps keeps its line separators and its final newline.
     *
     * @param names the names of the files of the debug configurations, in their order.
     */
    private void putLaunchConfigurations(@NotNull Map<String, String> files,
                                         @NotNull Set<String> deletions,
                                         @NotNull DebugAdapterFolderContent existing,
                                         @NotNull String subfolder,
                                         @NotNull List<LaunchConfiguration> configurations,
                                         @NotNull List<String> names) {
        String prefix = subfolder.isEmpty() ? "" : subfolder + "/";
        for (int i = 0; i < configurations.size(); i++) {
            String path = prefix + names.get(i);
            files.put(path, JsonFileTexts.withStyleOf(existing.get(path), text(configurations.get(i)), lineSeparator));
        }
        configurationFileNames(existing, subfolder).stream()
                .filter(name -> !names.contains(name))
                .forEach(name -> deletions.add(prefix + name));
    }

    /**
     * Returns the names of the files of the debug configurations of the given subfolder of the given files.
     */
    private static @NotNull Set<String> configurationFileNames(@NotNull DebugAdapterFolderContent existing,
                                                              @NotNull String subfolder) {
        return existing.filesOf(subfolder).keySet().stream()
                .filter(name -> DebugAdapterFolderContent.configurationMode(name) != null)
                .collect(Collectors.toCollection(LinkedHashSet::new));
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

    /**
     * Returns true if the given text, which a folder stores for the given debug configuration, is the one which a write
     * of the debug configuration gives, whatever its formatting: a write adds the name of the debug configuration to
     * its JSON, which the debug configuration of a debug adapter doesn't have.
     *
     * @param configuration a debug configuration.
     * @param stored        the text which a folder has for it, or null.
     * @return true if a write of the debug configuration gives the same JSON.
     */
    static boolean storesTheSame(@NotNull LaunchConfiguration configuration, @Nullable String stored) {
        return JsonFileTexts.sameJson(text(configuration), stored);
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
