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
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.intellij.application.options.CodeStyle;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.JSONUtils;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.templates.JsonFileTexts;
import com.redhat.devtools.lsp4ij.templates.ServerTemplate;
import com.redhat.devtools.lsp4ij.templates.ServerTemplateBase;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.UnaryOperator;

import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.CLIENT_SETTINGS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.EXPAND_CONFIGURATION_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.EXPERIMENTAL_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.ICON_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.ID_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.INITIALIZATION_OPTIONS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.INPUTS_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.INSTALLER_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.LAST_CHANGED_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.NAME_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.PROGRAM_ARGS_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.SETTINGS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.SETTINGS_SCHEMA_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.SOCKET_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.TEMPLATE_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.TRANSPORTS_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.URL_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.WORKING_DIR_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.WORKSPACE_FOLDER_SETTINGS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.project.LanguageServerFolderContent.BASE_FOLDER;
import static com.redhat.devtools.lsp4ij.project.LanguageServerFolderReader.IGNORED_TEMPLATE_VERSION_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.project.LanguageServerFolderReader.TEMPLATE_ID_JSON_PROPERTY;

/**
 * Writes a language server as the files of its folder, which a project shares in {@code .lsp4ij/lsp/<name>/} (#2588),
 * or which the export zips. The files of a project change as little as they can, so that a diff shows only what the
 * user changed:
 * <ul>
 *     <li>the values of {@code template.json} are merged into the file, whose other keys and their order stay, and the
 *     file is written only if its JSON changes; a value which reads back as that of the language server stays as it
 *     is, as a socket of a mode which this LSP4IJ doesn't know;</li>
 *     <li>an edit of an input, a transport, the socket or a mapping changes only its entry, and keeps its keys which
 *     LSP4IJ doesn't know ({@link TemplateJsonEntries});</li>
 *     <li>the other files keep their text if it is the same, and their line separators and final newline;</li>
 *     <li>the command goes back to the key of {@code programArgs} which it was read from;</li>
 *     <li>mappings of languages and file types which this IDE doesn't have stay;</li>
 *     <li>paths in the project and in the user's home are written with {@code $PROJECT_DIR$} and {@code $USER_HOME$};</li>
 *     <li>an optional file whose content is empty isn't created;</li>
 *     <li>a base which the language server no longer has is deleted, but the files of others in {@code base/}; the
 *     files of a {@code base/} without {@code base/template.json}, which the reader reads as no base, stay (#2742).</li>
 * </ul>
 * Environment variables aren't written, as the project shares none: each machine keeps its own in the workspace of
 * the project ({@link ProjectServerLocalValues}, #2815).
 */
@ApiStatus.Internal
public final class LanguageServerFolderWriter {

    // As the export of LSP4IJ 0.31.0, whose zip stays the same: HTML escaped, and without nulls
    private static final Gson EXPORT_GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final LanguageServerFolderWriter EXPORT = new LanguageServerFolderWriter(null, UnaryOperator.identity(), "\n", true, false);
    /**
     * The export of the commands by OS of the folder of a language server of a project, of which the command of its
     * model is the one of this OS.
     */
    private static final LanguageServerFolderWriter EXPORT_OF_THIS_OS =
            new LanguageServerFolderWriter(ServerTemplate.OS_KEY, UnaryOperator.identity(), "\n", true, false);
    private final @Nullable String osKey;
    private final @NotNull UnaryOperator<String> collapsePathMacros;
    private final @NotNull String lineSeparator;
    private final boolean export;
    // The command of an installer, which is the one of this machine, goes under the key of this OS (G11 of #2588)
    private final boolean commandOfThisOs;
    private final @NotNull TemplateJsonEntries entries;

    /**
     * Creates a writer of the folders of a project.
     *
     * @param osKey              the key of this OS in {@code programArgs}, as {@code windows}, or null for none.
     * @param collapsePathMacros writes the paths of the path macros in a command or a path as the macros.
     * @param lineSeparator      the line separator of a new file.
     */
    public LanguageServerFolderWriter(@Nullable String osKey,
                                      @NotNull UnaryOperator<String> collapsePathMacros,
                                      @NotNull String lineSeparator) {
        this(osKey, collapsePathMacros, lineSeparator, false, false);
    }

    private LanguageServerFolderWriter(@Nullable String osKey,
                                       @NotNull UnaryOperator<String> collapsePathMacros,
                                       @NotNull String lineSeparator,
                                       boolean export,
                                       boolean commandOfThisOs) {
        this.osKey = osKey;
        this.collapsePathMacros = collapsePathMacros;
        this.lineSeparator = lineSeparator;
        this.export = export;
        this.commandOfThisOs = commandOfThisOs;
        this.entries = new TemplateJsonEntries(export);
    }

    /**
     * Returns this writer for the command which an installer sets, which is the one of this machine: a command which
     * differs from the one of the folder goes under the key of this OS, also if the folder has the command under
     * {@code default} only, which stays for the other OSes, as for the teammates on Windows (G11 of #2588).
     *
     * @return the writer of the command of an installer.
     */
    public @NotNull LanguageServerFolderWriter withCommandOfThisOs() {
        return new LanguageServerFolderWriter(osKey, collapsePathMacros, lineSeparator, export, true);
    }

    /**
     * Returns the writer of the folders of the given project: with the command of this OS, the path macros of the
     * project, and its line separator.
     *
     * @param project the project.
     * @return the writer.
     */
    public static @NotNull LanguageServerFolderWriter forProject(@NotNull Project project) {
        return new LanguageServerFolderWriter(ServerTemplate.OS_KEY, ProjectServerPathCodec.of(project)::collapse,
                CodeStyle.getProjectOrDefaultSettings(project).getLineSeparator());
    }

    /**
     * Returns the files of the given language server in a zip export, as LSP4IJ 0.31.0 exported them: every file, an
     * empty one as {@code {}}, and a {@code template.json} without id, template id and link, which the importer
     * chooses, and with the command as {@code default}.
     *
     * @param model the language server.
     * @return the files of the export.
     */
    public static @NotNull LanguageServerFolderContent export(@NotNull ProjectLanguageServerModel model) {
        return export(model, null);
    }

    /**
     * Returns the files of the given language server of a project in a zip export, as
     * {@link #export(ProjectLanguageServerModel)} does, with its command and its transport as its folder has them,
     * which the team shares, and the commands of the other OSes which {@code template.json} has, rather than only the
     * one of this OS.
     *
     * @param projectServer the language server of a project.
     * @return the files of the export.
     * @throws IOException if the files of its folder can't be read.
     */
    public static @NotNull LanguageServerFolderContent export(
            @NotNull ProjectUserDefinedLanguageServerDefinition projectServer) throws IOException {
        VirtualFile folder = LocalFileSystem.getInstance().findFileByNioFile(projectServer.getFolder());
        JsonElement template = folder != null && folder.isDirectory()
                ? JsonFileTexts.parse(LanguageServerFolderContent.read(folder).get(TEMPLATE_FILE_NAME))
                : null;
        return export(ProjectLanguageServerModel.of(projectServer),
                template != null && template.isJsonObject() ? template.getAsJsonObject() : null);
    }

    private static @NotNull LanguageServerFolderContent export(@NotNull ProjectLanguageServerModel model,
                                                               @Nullable JsonObject template) {
        var values = EXPORT.templateValues(model, null);
        if (template != null) {
            // The command of the model is the one of this OS among them, as the folder was read or written
            values.put(PROGRAM_ARGS_JSON_PROPERTY,
                    EXPORT_OF_THIS_OS.commands(PROGRAM_ARGS_JSON_PROPERTY, model.command(), template));
        }
        Map<String, String> files = new LinkedHashMap<>();
        files.put(TEMPLATE_FILE_NAME, EXPORT_GSON.toJson(JsonFileTexts.merge(null, values)));
        files.put(INITIALIZATION_OPTIONS_FILE_NAME, exportText(model.initializationOptions()));
        files.put(EXPERIMENTAL_FILE_NAME, exportText(model.experimental()));
        files.put(SETTINGS_FILE_NAME, exportText(model.configuration()));
        files.put(SETTINGS_SCHEMA_FILE_NAME, exportText(model.configurationSchema()));
        files.put(CLIENT_SETTINGS_FILE_NAME, exportText(model.clientConfiguration()));
        files.put(INSTALLER_FILE_NAME, exportText(model.installerConfiguration()));
        files.put(WORKSPACE_FOLDER_SETTINGS_FILE_NAME, exportText(model.workspaceFolderStrategyConfiguration()));
        if (model.icon() != null) {
            files.put(ICON_FILE_NAME, model.icon());
        }
        return new LanguageServerFolderContent(files);
    }

    private static @NotNull String exportText(@Nullable String text) {
        return StringUtils.isBlank(text) ? "{}" : text;
    }

    /**
     * Returns the files of the folder of the given language server, as the given files of the folder become with it: a
     * file which doesn't change keeps its text exactly, so that saving a language server which didn't change writes
     * nothing, also for a folder written by hand.
     *
     * @param model    the language server.
     * @param existing the files of the folder now, empty for a new folder.
     * @return the files of the folder, which {@link LanguageServerFolderContent#writeTo} writes.
     * @throws IOException              if {@code template.json} isn't a JSON object, which merging would lose.
     * @throws IllegalArgumentException if the id of the language server isn't a UUID.
     */
    public @NotNull LanguageServerFolderContent write(@NotNull ProjectLanguageServerModel model,
                                                      @NotNull LanguageServerFolderContent existing) throws IOException {
        requireServerId(model.id());
        Map<String, String> files = new LinkedHashMap<>();
        JsonObject template = jsonObject(existing, TEMPLATE_FILE_NAME);
        putJson(files, existing, TEMPLATE_FILE_NAME,
                mergeTemplate(template, templateValues(model, template), model.id(), model.templateId()));
        // The configurations, which the user edits as text, are compared as text, so that a change of their formatting
        // is written; the installer and the workspace folder settings as JSON, as template.json
        putText(files, existing, INITIALIZATION_OPTIONS_FILE_NAME, model.initializationOptions(), false);
        putText(files, existing, EXPERIMENTAL_FILE_NAME, model.experimental(), false);
        putText(files, existing, SETTINGS_FILE_NAME, model.configuration(), false);
        putText(files, existing, SETTINGS_SCHEMA_FILE_NAME, model.configurationSchema(), false);
        putText(files, existing, CLIENT_SETTINGS_FILE_NAME, model.clientConfiguration(), false);
        putText(files, existing, INSTALLER_FILE_NAME, model.installerConfiguration(), true);
        putText(files, existing, WORKSPACE_FOLDER_SETTINGS_FILE_NAME, model.workspaceFolderStrategyConfiguration(), true);
        Set<String> deletions = new LinkedHashSet<>();
        if (model.icon() != null) {
            files.put(ICON_FILE_NAME, model.icon());
        } else if (!StringUtils.isBlank(existing.get(ICON_FILE_NAME))) {
            // The user went back to the default icon. An empty file, which gives the default icon too, stays
            deletions.add(ICON_FILE_NAME);
        }

        // The base, as a template whose version is its lastChanged, which LanguageServerTemplateBase.of reads back
        var base = model.templateBase();
        String prefix = BASE_FOLDER + "/";
        if (base == null) {
            // A base which the language server no longer has goes, but the files of others in base/. The files of a
            // base/ without base/template.json, which the reader reads as no base, as one which a teammate began by
            // hand, are no base which the language server had: they stay (#2742)
            if (!existing.files().containsKey(prefix + TEMPLATE_FILE_NAME)) {
                return new LanguageServerFolderContent(files, deletions);
            }
            existing.files().keySet().stream().filter(path -> path.startsWith(prefix)).forEach(deletions::add);
            return new LanguageServerFolderContent(files, deletions);
        }
        JsonObject baseTemplate = jsonObject(existing, prefix + TEMPLATE_FILE_NAME);
        Map<String, JsonElement> values = new LinkedHashMap<>();
        values.put(LAST_CHANGED_JSON_PROPERTY, baseVersion(base, baseTemplate));
        TemplateJsonEntries.putMappings(values, baseTemplate, base.getMappings(), List.of());
        putJson(files, existing, prefix + TEMPLATE_FILE_NAME, JsonFileTexts.merge(baseTemplate, values));
        putText(files, existing, prefix + INITIALIZATION_OPTIONS_FILE_NAME, base.getInitializationOptions(), false);
        putText(files, existing, prefix + SETTINGS_FILE_NAME, base.getConfiguration(), false);
        putText(files, existing, prefix + SETTINGS_SCHEMA_FILE_NAME, base.getConfigurationSchema(), false);
        putText(files, existing, prefix + CLIENT_SETTINGS_FILE_NAME, base.getClientConfiguration(), false);
        putText(files, existing, prefix + INSTALLER_FILE_NAME, base.getInstallerConfiguration(), false);
        return new LanguageServerFolderContent(files, deletions);
    }

    /**
     * Returns the given files of the folder of the given language server with its id and its template id in
     * {@code template.json}, and no other change ({@link #putIdentity}): the other files stay as they are, also those
     * which {@link #write} would change. A copy of the folder of another language server, which loaded with the id of
     * its name (G7 of #2588), takes that id so, with nothing else changed.
     *
     * @param model    the language server.
     * @param existing the files of the folder now.
     * @return the files of the folder, which {@link LanguageServerFolderContent#writeTo} writes.
     * @throws IOException              if {@code template.json} isn't a JSON object, which merging would lose.
     * @throws IllegalArgumentException if the id of the language server isn't a UUID.
     */
    public @NotNull LanguageServerFolderContent writeId(@NotNull ProjectLanguageServerModel model,
                                                        @NotNull LanguageServerFolderContent existing) throws IOException {
        requireServerId(model.id());
        Map<String, String> files = new LinkedHashMap<>(existing.files());
        putIdentity(files, existing, model.id(), model.templateId());
        return new LanguageServerFolderContent(files);
    }

    /**
     * Returns the given files of the folder of the given language server with the version of its template which the
     * team ignores in {@code template.json}, and no other change ({@link #putIgnoredTemplateVersion}): the other files
     * stay as they are, also those which {@link #write} would change. Ignore this version of the update of the
     * language server from its template (#2589) writes it so.
     *
     * @param model    the language server, with the version which the team ignores.
     * @param existing the files of the folder now.
     * @return the files of the folder, which {@link LanguageServerFolderContent#writeTo} writes.
     * @throws IOException              if {@code template.json} isn't a JSON object, which merging would lose.
     * @throws IllegalArgumentException if the id of the language server isn't a UUID.
     */
    public @NotNull LanguageServerFolderContent writeIgnoredTemplateVersion(
            @NotNull ProjectLanguageServerModel model,
            @NotNull LanguageServerFolderContent existing) throws IOException {
        requireServerId(model.id());
        Map<String, String> files = new LinkedHashMap<>(existing.files());
        putIgnoredTemplateVersion(files, existing, model.ignoredTemplateVersion());
        return new LanguageServerFolderContent(files);
    }

    /**
     * Puts the text of {@code template.json} of the given files with the given id and template id, which only the
     * values of its members {@code id} and {@code templateId} change, in the text as it is: its comments, which a
     * folder may have, its formatting and its other members stay as they are, so that a diff shows the id only. A
     * member which the file hasn't is added after its opening brace, but a template id of null, which the reader gives
     * a server whose file has no {@code templateId} which is a string, adds none, and leaves the file's as it is. A text
     * which can't be changed so, as one with a name without quotes, which Gson reads leniently, is written whole with
     * the same changes, which drops its comments, and so is one which wouldn't read back with the given id and template
     * id, and its other values as they are.
     *
     * @throws IOException if {@code template.json} isn't a JSON object, which merging would lose.
     */
    void putIdentity(@NotNull Map<String, String> files,
                     @NotNull LanguageServerFolderContent existing,
                     @NotNull String id,
                     @Nullable String templateId) throws IOException {
        String current = existing.get(TEMPLATE_FILE_NAME);
        Map<String, String> values = new LinkedHashMap<>();
        values.put(ID_JSON_PROPERTY, id);
        if (templateId != null) {
            values.put(TEMPLATE_ID_JSON_PROPERTY, templateId);
        }
        String edited = current != null ? JsonTopLevelMembers.withStrings(current, values) : null;
        if (edited != null && readsBackWith(edited, current, values)) {
            files.put(TEMPLATE_FILE_NAME, edited);
            return;
        }
        // The id and the template id only, as the edit of the text would change them
        JsonObject template = Objects.requireNonNullElseGet(jsonObject(existing, TEMPLATE_FILE_NAME), JsonObject::new);
        putJson(files, existing, TEMPLATE_FILE_NAME, withIdentity(template, id,
                templateId != null ? new JsonPrimitive(templateId) : template.get(TEMPLATE_ID_JSON_PROPERTY)));
    }

    /**
     * Puts the text of {@code template.json} of the given files with the given version of the template which the team
     * ignores, which only the value of its member {@code ignoredTemplateVersion} changes, in the text as it is, as
     * {@link #putIdentity} changes the id: a member which the file hasn't is added after its opening brace. A text
     * which can't be changed so, or which wouldn't read back with the version and its other values as they are, is
     * written whole with the same change, which drops its comments, and so is one whose member a version of null
     * removes.
     *
     * @throws IOException if {@code template.json} isn't a JSON object, which merging would lose.
     */
    void putIgnoredTemplateVersion(@NotNull Map<String, String> files,
                                   @NotNull LanguageServerFolderContent existing,
                                   @Nullable String version) throws IOException {
        String current = existing.get(TEMPLATE_FILE_NAME);
        if (current != null && version != null) {
            Map<String, String> values = Map.of(IGNORED_TEMPLATE_VERSION_JSON_PROPERTY, version);
            String edited = JsonTopLevelMembers.withStrings(current, values);
            if (edited != null && readsBackWith(edited, current, values)) {
                files.put(TEMPLATE_FILE_NAME, edited);
                return;
            }
        }
        // The ignored version only, as the edit of the text would change other values
        JsonObject template = Objects.requireNonNullElseGet(jsonObject(existing, TEMPLATE_FILE_NAME), JsonObject::new);
        if (version != null) {
            template.addProperty(IGNORED_TEMPLATE_VERSION_JSON_PROPERTY, version);
        } else {
            template.remove(IGNORED_TEMPLATE_VERSION_JSON_PROPERTY);
        }
        putJson(files, existing, TEMPLATE_FILE_NAME, template);
    }

    /**
     * Returns true if the given text of {@code template.json}, which an edit of the given one gave, reads back with the
     * given string values of its members, and with the other values of the given one.
     */
    private static boolean readsBackWith(@NotNull String edited,
                                         @NotNull String current,
                                         @NotNull Map<String, String> values) {
        JsonElement editedJson = JsonFileTexts.parse(edited);
        JsonElement currentJson = JsonFileTexts.parse(current);
        if (editedJson == null || !editedJson.isJsonObject() || currentJson == null || !currentJson.isJsonObject()) {
            return false;
        }
        JsonObject editedTemplate = editedJson.getAsJsonObject().deepCopy();
        JsonObject currentTemplate = currentJson.getAsJsonObject().deepCopy();
        for (var value : values.entrySet()) {
            if (!value.getValue().equals(JSONUtils.getString(editedTemplate, value.getKey()))) {
                return false;
            }
            editedTemplate.remove(value.getKey());
            currentTemplate.remove(value.getKey());
        }
        return JsonFileTexts.sameJson(editedTemplate, currentTemplate);
    }

    /**
     * Refuses an id of a server which isn't a UUID, which the reader would take as the id of a template, and give the
     * server another id.
     */
    private static void requireServerId(@NotNull String id) {
        if (!LanguageServerFolderReader.isServerId(id)) {
            throw new IllegalArgumentException("The id of a language server in a folder must be a UUID, not \"" + id + "\"");
        }
    }

    /**
     * Returns the {@code lastChanged} of {@code base/template.json}: the version of the base, but the value of the file,
     * none included, if it has no version and the version of the base is the hash of its values, which the reader then
     * reads it as.
     */
    static @Nullable JsonElement baseVersion(@NotNull ServerTemplateBase base, @Nullable JsonObject baseTemplate) {
        String version = base.getTemplateVersion();
        JsonElement current = baseTemplate != null ? baseTemplate.get(LAST_CHANGED_JSON_PROPERTY) : null;
        if (baseTemplate != null && StringUtils.isBlank(LanguageServerFolderReader.string(current))
                && version.equals(base.computeHash())) {
            return current;
        }
        return string(version);
    }

    /**
     * Returns the values of {@code template.json} but the id and the template id, in the order of a new file, null for
     * a key to leave out. A value which the file has, and which reads back as the value of the model, stays as it is,
     * as a socket of a mode which this LSP4IJ doesn't know, which it reads as the standard input and output.
     */
    private @NotNull Map<String, JsonElement> templateValues(@NotNull ProjectLanguageServerModel model,
                                                             @Nullable JsonObject existing) {
        Map<String, JsonElement> values = new LinkedHashMap<>();
        values.put(NAME_JSON_PROPERTY, string(model.name()));
        if (!export) {
            values.put(URL_JSON_PROPERTY, url(model.url(), existing));
        }
        values.put(PROGRAM_ARGS_JSON_PROPERTY, programArgs(model, existing));
        values.put(WORKING_DIR_JSON_PROPERTY, optional(existing, WORKING_DIR_JSON_PROPERTY,
                string(path(existing != null ? LanguageServerFolderReader.string(existing.get(WORKING_DIR_JSON_PROPERTY)) : null,
                        model.workingDir()))));
        values.put(SOCKET_JSON_PROPERTY, unlessSame(existing, SOCKET_JSON_PROPERTY, model.transport(),
                LanguageServerTemplate::getTransport, entries.socket(model.transport(), current(existing, SOCKET_JSON_PROPERTY))));
        values.put(TRANSPORTS_JSON_PROPERTY, unlessSame(existing, TRANSPORTS_JSON_PROPERTY, model.supportedTransports(),
                LanguageServerTemplate::getSupportedTransports,
                entries.transports(model.supportedTransports(), current(existing, TRANSPORTS_JSON_PROPERTY))));
        values.put(INPUTS_JSON_PROPERTY, unlessSame(existing, INPUTS_JSON_PROPERTY, model.inputs(),
                LanguageServerTemplate::getInputs, entries.inputs(model.inputs(), current(existing, INPUTS_JSON_PROPERTY))));
        TemplateJsonEntries.putMappings(values, existing, model.mappings(), model.unresolvedMappings());
        if (!export) {
            values.put(EXPAND_CONFIGURATION_JSON_PROPERTY, optional(existing, EXPAND_CONFIGURATION_JSON_PROPERTY,
                    new JsonPrimitive(model.expandConfiguration())));
            values.put(IGNORED_TEMPLATE_VERSION_JSON_PROPERTY, optional(existing, IGNORED_TEMPLATE_VERSION_JSON_PROPERTY,
                    string(model.ignoredTemplateVersion())));
        }
        return values;
    }

    /**
     * Returns the link of the documentation: {@code null} for none in a new file, rather than no key, as LSP4IJ gives a
     * template without url the link to the documentation of the bundled template of its id, which a UUID isn't, as
     * "Import template..." would. A file without the key and without a link stays without it.
     */
    static @Nullable JsonElement url(@Nullable String url, @Nullable JsonObject existing) {
        if (url != null) {
            return new JsonPrimitive(url);
        }
        return existing == null || existing.has(URL_JSON_PROPERTY) ? JsonNull.INSTANCE : null;
    }

    /**
     * Returns the given {@code template.json} merged with the given values, with the given id and template id if it
     * changes.
     */
    static @NotNull JsonObject mergeTemplate(@Nullable JsonObject template,
                                             @NotNull Map<String, JsonElement> values,
                                             @NotNull String id,
                                             @Nullable String templateId) {
        JsonObject merged = JsonFileTexts.merge(template, values);
        if (template == null || identityChanged(id, templateId, template) || !JsonFileTexts.sameJson(merged, template)) {
            // The id which the reader makes from the name of a folder without one is the same on every machine: it is
            // written only with another change, so that loading and saving a folder written by hand changes nothing
            JsonElement current = merged.get(TEMPLATE_ID_JSON_PROPERTY);
            merged = withIdentity(merged, id, templateId != null
                    ? new JsonPrimitive(templateId)
                    : current != null && isDefault(current) ? current : null);
        }
        return merged;
    }

    /**
     * Returns true if the id or the template id which the given {@code template.json} reads as differ from the given
     * ones. The id of a file which has none, or that of its template, is that of its folder, which the server has.
     */
    private static boolean identityChanged(@NotNull String serverId, @Nullable String serverTemplateId, @NotNull JsonObject template) {
        String id = LanguageServerFolderReader.string(template.get(ID_JSON_PROPERTY));
        String templateId = LanguageServerFolderReader.string(template.get(TEMPLATE_ID_JSON_PROPERTY));
        if (LanguageServerFolderReader.isServerId(id)) {
            return !serverId.equals(id) || !Objects.equals(serverTemplateId, templateId);
        }
        // The id of a folder copied from a template is the id of its template
        String readTemplateId = templateId == null && StringUtils.isNotBlank(id) ? id : templateId;
        return !Objects.equals(serverTemplateId, readTemplateId);
    }

    /**
     * Returns the given {@code template.json} with the given id and template id, null for none: an id first in a file
     * without one, and a template id after the name.
     */
    private static @NotNull JsonObject withIdentity(@NotNull JsonObject json, @NotNull String id, @Nullable JsonElement templateId) {
        JsonObject identified = new JsonObject();
        if (!json.has(ID_JSON_PROPERTY)) {
            identified.addProperty(ID_JSON_PROPERTY, id);
        }
        for (var entry : json.entrySet()) {
            switch (entry.getKey()) {
                case ID_JSON_PROPERTY -> identified.addProperty(ID_JSON_PROPERTY, id);
                case TEMPLATE_ID_JSON_PROPERTY -> {
                    if (templateId != null) {
                        identified.add(TEMPLATE_ID_JSON_PROPERTY, templateId);
                    }
                }
                default -> identified.add(entry.getKey(), entry.getValue());
            }
            if (entry.getKey().equals(NAME_JSON_PROPERTY) && templateId != null && !json.has(TEMPLATE_ID_JSON_PROPERTY)) {
                identified.add(TEMPLATE_ID_JSON_PROPERTY, templateId);
            }
        }
        if (templateId != null && !identified.has(TEMPLATE_ID_JSON_PROPERTY)) {
            identified.add(TEMPLATE_ID_JSON_PROPERTY, templateId);
        }
        return identified;
    }

    /**
     * Returns the {@code programArgs} of the folder with the command of the model: under the key of this OS if the file
     * has one, as the command was read from it then, and under {@code default} otherwise. The commands of the other
     * OSes stay. A cleared command is an empty one under the key of this OS, as the reader would otherwise take that
     * of {@code default}, and no command under {@code default}. An export has the command under {@code default} only.
     */
    private @Nullable JsonElement programArgs(@NotNull ProjectLanguageServerModel model, @Nullable JsonObject existing) {
        if (export) {
            JsonObject programArgs = new JsonObject();
            programArgs.addProperty(ServerTemplate.DEFAULT_KEY, model.command());
            return programArgs;
        }
        return commands(PROGRAM_ARGS_JSON_PROPERTY, model.command(), existing);
    }

    /**
     * Returns the commands by OS of the given key of the folder, as {@code programArgs}, with the given command, as
     * {@link #programArgs} writes them.
     */
    @Nullable
    JsonElement commands(@NotNull String commandsKey, @Nullable String command, @Nullable JsonObject existing) {
        JsonObject current = existing != null ? JSONUtils.getJsonObject(existing, commandsKey) : null;
        String read = LanguageServerFolderReader.command(current, osKey);
        if (existing != null && (Objects.equals(read, command) || StringUtils.isBlank(read) && StringUtils.isBlank(command))) {
            // The command which the file gives, as an empty one of default or one of blanks of this OS, stays as it is
            return existing.get(commandsKey);
        }
        JsonObject commands = current != null ? current.deepCopy() : new JsonObject();
        String key = osKey != null && (commandOfThisOs || commands.has(osKey) && !commands.get(osKey).isJsonNull())
                ? osKey
                : ServerTemplate.DEFAULT_KEY;
        if (StringUtils.isBlank(command)) {
            if (key.equals(ServerTemplate.DEFAULT_KEY)) {
                commands.remove(key);
            } else {
                commands.addProperty(key, "");
            }
        } else {
            commands.addProperty(key, path(LanguageServerFolderReader.string(commands.get(key)), command));
        }
        return optional(existing, commandsKey, commands);
    }

    /**
     * Returns the command or the path of the model with the paths of the project and of the home as their macros, or
     * the value of the file if it is the same with them, so that a path written by hand stays as it is.
     */
    private @Nullable String path(@Nullable String current, @Nullable String value) {
        if (value == null) {
            return null;
        }
        String collapsed = collapsePathMacros.apply(value);
        return current != null && collapsePathMacros.apply(current).equals(collapsed) ? current : collapsed;
    }

    /**
     * Returns the value of the given key of the file if it reads back as the given value of the model, and the given
     * written value otherwise, which is left out as its default.
     */
    private static @Nullable JsonElement unlessSame(@Nullable JsonObject existing,
                                                    @NotNull String key,
                                                    @NotNull Object value,
                                                    @NotNull Function<LanguageServerTemplate, Object> read,
                                                    @NotNull JsonElement written) {
        if (existing != null) {
            LanguageServerTemplate template = TemplateJsonEntries.readBack(key, existing.get(key));
            if (template != null && value.equals(read.apply(template))) {
                return existing.get(key);
            }
        }
        return optional(existing, key, written);
    }

    private static @Nullable JsonElement current(@Nullable JsonObject existing, @NotNull String key) {
        return existing != null ? existing.get(key) : null;
    }

    /**
     * Returns the value of an optional key: null, which leaves the key out, for its default value, unless the file has
     * the key with its default value, which then stays as it is.
     */
    static @Nullable JsonElement optional(@Nullable JsonObject existing, @NotNull String key, @Nullable JsonElement value) {
        if (!isDefault(value)) {
            return value;
        }
        JsonElement current = existing != null ? existing.get(key) : null;
        return current != null && isDefault(current) ? current : null;
    }

    private static boolean isDefault(@Nullable JsonElement value) {
        if (value == null || value.isJsonNull()) {
            return true;
        }
        if (value.isJsonPrimitive()) {
            var primitive = value.getAsJsonPrimitive();
            return primitive.isBoolean() ? !primitive.getAsBoolean() : primitive.isString() && primitive.getAsString().isBlank();
        }
        return value.isJsonArray() ? value.getAsJsonArray().isEmpty() : value.getAsJsonObject().isEmpty();
    }

    static @Nullable JsonPrimitive string(@Nullable String value) {
        return value != null ? new JsonPrimitive(value) : null;
    }

    static @Nullable JsonObject jsonObject(@NotNull LanguageServerFolderContent existing,
                                           @NotNull String path) throws IOException {
        String text = existing.get(path);
        if (text == null) {
            return null;
        }
        JsonElement json = JsonFileTexts.parse(text);
        if (json == null || !json.isJsonObject()) {
            throw new IOException(path + " isn't a JSON object");
        }
        return json.getAsJsonObject();
    }

    /**
     * Puts the given JSON as the text of the file of the given path, or the text of the file if it has the same JSON. A
     * file which changes keeps its indent, line separators and final newline.
     */
    void putJson(@NotNull Map<String, String> files,
                 @NotNull LanguageServerFolderContent existing,
                 @NotNull String path,
                 @NotNull JsonObject json) {
        String current = existing.get(path);
        JsonElement currentJson = JsonFileTexts.parse(current);
        files.put(path, current != null && currentJson != null && JsonFileTexts.sameJson(json, currentJson)
                ? current
                : JsonFileTexts.withStyleOf(current, JsonFileTexts.toText(json, JsonFileTexts.indentOf(current)), lineSeparator));
    }

    /**
     * Puts the given text as the text of the file of the given path, in the style of the file, unless it is the same,
     * as text or as JSON. An optional file which the folder hasn't is created only for a text which isn't empty; one
     * which it has gets {@code {}} for no text, as LSP4IJ removes files only with the language server, unless it is
     * empty or blank already.
     */
    void putText(@NotNull Map<String, String> files,
                 @NotNull LanguageServerFolderContent existing,
                 @NotNull String path,
                 @Nullable String text,
                 boolean json) {
        String current = existing.get(path);
        if (current == null) {
            if (!JsonFileTexts.isEmpty(text)) {
                files.put(path, JsonFileTexts.withStyleOf(null, text, lineSeparator));
            }
            return;
        }
        if ((StringUtils.isBlank(current) || StringUtils.isBlank(text))
                && JsonFileTexts.isEmpty(current) && JsonFileTexts.isEmpty(text)) {
            // An empty file stays empty, and one with {} stays so, as both read as no value
            files.put(path, current);
            return;
        }
        String styled = JsonFileTexts.withStyleOf(current, StringUtils.isBlank(text) ? "{}" : text, lineSeparator);
        boolean same = json ? JsonFileTexts.sameJson(current, styled) : current.equals(styled);
        files.put(path, same ? current : styled);
    }
}
