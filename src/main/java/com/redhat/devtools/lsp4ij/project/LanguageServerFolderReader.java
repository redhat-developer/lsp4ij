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

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.MalformedJsonException;
import com.intellij.lang.Language;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.JSONUtils;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.internal.MinLsp4ijVersion;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateBase;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import com.redhat.devtools.lsp4ij.templates.JsonFileTexts;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import com.redhat.devtools.lsp4ij.templates.ServerTemplate;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.EOFException;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.ICON_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.INSTALLER_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.PROGRAM_ARGS_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.TEMPLATE_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.URL_JSON_PROPERTY;

/**
 * Reads the folder of a language server which a project stores in {@code .lsp4ij/lsp/<name>/} (#2588), as the template
 * of the same files is read, with these differences:
 * <ul>
 *     <li>the files are UTF-8, whatever the encoding of the project;</li>
 *     <li>{@code id} is the id of the language server if it is a UUID, and {@code templateId} the id of its template;
 *     the {@code id} of a template, as of a folder copied from a bundled one, is the id of the template;</li>
 *     <li>a folder without the id of a language server has an id made from its name, the same on every machine, so
 *     loading never needs to write it;</li>
 *     <li>{@code url} is a link only if the file says one: the link to the documentation of a bundled template, which a
 *     template without one has, would be wrong for a UUID;</li>
 *     <li>{@code env} is ignored, as a project shares no environment variables: each machine keeps its own in the
 *     workspace of the project (#2815);</li>
 *     <li>{@code base/} is the base of the language server (#2589).</li>
 * </ul>
 */
@ApiStatus.Internal
public final class LanguageServerFolderReader {

    private static final Logger LOGGER = LoggerFactory.getLogger(LanguageServerFolderReader.class);

    /**
     * The key of {@code template.json} of the id of the template which the language server was created from: a
     * template's own {@code id} is the id of the language server in a folder.
     */
    public static final String TEMPLATE_ID_JSON_PROPERTY = "templateId";
    public static final String IGNORED_TEMPLATE_VERSION_JSON_PROPERTY = "ignoredTemplateVersion";

    // Where Gson tells that it refused a text, at the end of the first line of its message
    private static final Pattern GSON_LOCATION = Pattern.compile(" at line (\\d+) column (\\d+)");

    private final @Nullable String osKey;

    /**
     * Creates a reader which takes the command of this OS.
     */
    public LanguageServerFolderReader() {
        this(ServerTemplate.OS_KEY);
    }

    /**
     * Creates a reader which takes the command of the given OS, and that of {@code default} without one.
     *
     * @param osKey the key of the OS in {@code programArgs}, as {@code windows}, or null for {@code default} only.
     */
    public LanguageServerFolderReader(@Nullable String osKey) {
        this.osKey = osKey;
    }

    /**
     * Returns the id of a language server whose folder has the given name and no id: the same on every machine which
     * has the folder, as a clone of the project, also on macOS, whose file system gives names decomposed.
     *
     * @param folderName the name of the folder.
     * @return the id.
     */
    public static @NotNull String folderId(@NotNull String folderName) {
        return folderId("lsp", folderName);
    }

    /**
     * Returns the id of a server of the given kind, {@code lsp} or {@code dap}, whose folder has the given name and no
     * id, as {@link #folderId(String)}: the kind makes those of a language server and of a debug adapter differ.
     */
    static @NotNull String folderId(@NotNull String kind, @NotNull String folderName) {
        String name = Normalizer.normalize(folderName, Normalizer.Form.NFC);
        return UUID.nameUUIDFromBytes(("lsp4ij:" + kind + "/" + name).getBytes(StandardCharsets.UTF_8)).toString();
    }

    /**
     * Returns true if the given {@code id} of a {@code template.json} is the id of a language server, a UUID, as LSP4IJ
     * gives each, rather than the id of a template.
     */
    static boolean isServerId(@Nullable String id) {
        if (id == null) {
            return false;
        }
        try {
            // UUID.fromString takes a shorter form too
            return UUID.fromString(id).toString().equals(id.toLowerCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Reads the given folder of a language server.
     *
     * @param folder the folder, with a {@code template.json}.
     * @return the language server of the folder.
     * @throws NewerLsp4ijNeededException if the folder needs a later LSP4IJ, which would misread it.
     * @throws InvalidJsonFileException   if a file of the folder isn't JSON, as one with conflict markers.
     * @throws IOException                if a file can't be read, or template.json is missing or invalid.
     */
    public @NotNull ProjectLanguageServerModel read(@NotNull VirtualFile folder) throws IOException {
        return read(folder, LanguageServerFolderContent.read(folder));
    }

    /**
     * Reads the language server of the given folder from the given files of the folder, which {@link FolderRevision#of}
     * makes the revision of, so that the model and its revision are those of one reading of the folder.
     *
     * @param folder  the folder, with a {@code template.json}.
     * @param content the files of the folder, as {@link LanguageServerFolderContent#read} reads them.
     * @return the language server of the folder.
     * @throws NewerLsp4ijNeededException if the folder needs a later LSP4IJ, which would misread it.
     * @throws InvalidJsonFileException   if a file of the folder isn't JSON, as one with conflict markers.
     * @throws IOException                if template.json is missing or invalid.
     */
    public @NotNull ProjectLanguageServerModel read(@NotNull VirtualFile folder,
                                                    @NotNull LanguageServerFolderContent content) throws IOException {
        return read(folder, content, problem -> {
        });
    }

    /**
     * Reads the language server of the given folder from the given files of the folder, as
     * {@link #read(VirtualFile, LanguageServerFolderContent)} does, and gives the given consumer each value of its
     * {@code template.json} which LSP4IJ reads otherwise than it is written, as a socket mode which it doesn't know,
     * which it reads as the standard input and output: the language server loads all the same, and the user is told.
     *
     * @param folder   the folder, with a {@code template.json}.
     * @param content  the files of the folder, as {@link LanguageServerFolderContent#read} reads them.
     * @param problems takes each such value, as a text in HTML, as the template tells it.
     * @return the language server of the folder.
     * @throws NewerLsp4ijNeededException if the folder needs a later LSP4IJ, which would misread it.
     * @throws InvalidJsonFileException   if a file of the folder isn't JSON, as one with conflict markers.
     * @throws IOException                if template.json is missing or invalid.
     */
    public @NotNull ProjectLanguageServerModel read(@NotNull VirtualFile folder,
                                                    @NotNull LanguageServerFolderContent content,
                                                    @NotNull Consumer<@Nls String> problems) throws IOException {
        JsonElement parsed = JsonFileTexts.parse(content.get(TEMPLATE_FILE_NAME));
        JsonObject json = parsed != null && parsed.isJsonObject() ? parsed.getAsJsonObject() : new JsonObject();
        // Before the template is parsed: a later format may fail to parse, and the user should be told to update
        checkMinLsp4ijVersion(json, content.get(INSTALLER_FILE_NAME), "language server", folder.getName());
        checkJson(content.files());

        var manager = LanguageServerTemplateManager.getInstance();
        LanguageServerTemplate template = manager.createLsTemplate(folder.getName(), content.filesOf(""));
        if (!template.getProblems().isEmpty()) {
            // As a socket mode which this LSP4IJ doesn't know, which it then reads as the standard input and output
            LOGGER.warn("{} of {}: {}", TEMPLATE_FILE_NAME, folder.getPath(), String.join(" ", template.getProblems()));
            template.getProblems().forEach(problems);
        }

        var identity = Identity.of(template.getId(), json, folderId(folder.getName()));
        Map<Boolean, List<ServerMappingSettings>> resolvable = template.getAllMappings().stream()
                .collect(Collectors.partitioningBy(LanguageServerFolderReader::isResolvable));
        Map<String, String> baseFiles = content.filesOf(LanguageServerFolderContent.BASE_FOLDER);
        LanguageServerTemplateBase base = baseFiles.containsKey(TEMPLATE_FILE_NAME)
                ? LanguageServerTemplateBase.of(manager.createLsTemplate(LanguageServerFolderContent.BASE_FOLDER, baseFiles))
                : null;
        // The url of the file only, without the link of a template without one
        String url = JSONUtils.getString(json, URL_JSON_PROPERTY);
        return new ProjectLanguageServerModel(identity.id(), template.getName(), identity.templateId(), url, command(json),
                template.getWorkingDir(), template.getTransport(), template.getSupportedTransports(), template.getInputs(),
                resolvable.get(true), resolvable.get(false), template.isExpandConfiguration(), template.getConfiguration(),
                template.getConfigurationSchema(), template.getInitializationOptions(), template.getExperimental(),
                template.getClientConfiguration(), template.getInstallerConfiguration(),
                template.getWorkspaceFolderConfiguration(), base,
                JSONUtils.getString(json, IGNORED_TEMPLATE_VERSION_JSON_PROPERTY), template.getIcon());
    }

    /**
     * The id of a server in a folder, and the id of its template.
     *
     * @param id         the id of the server, a UUID.
     * @param templateId the id of its template, or null.
     */
    record Identity(@NotNull String id, @Nullable String templateId) {

        /**
         * Returns the identity of the server of a {@code template.json} whose {@code id} the template reads as the given
         * one: the id if it is a UUID, and otherwise the given id of the folder, with the id of the template as the id of
         * its template, unless the file has {@code templateId}.
         */
        static @NotNull Identity of(@Nullable String id, @NotNull JsonObject template, @NotNull String folderId) {
            String templateId = JSONUtils.getString(template, TEMPLATE_ID_JSON_PROPERTY);
            if (isServerId(id)) {
                return new Identity(id, templateId);
            }
            // A folder unzipped from an export has no id, and one copied from a bundled template the id of the template
            return new Identity(folderId, templateId == null && StringUtils.isNotBlank(id) ? id : templateId);
        }
    }

    /**
     * Refuses the folder if its {@code template.json} or its {@code installer.json} says that it needs a later LSP4IJ
     * with {@code minLsp4ijVersion} (#2090).
     *
     * @param server what the folder is of, as {@code language server}, for the message.
     */
    static void checkMinLsp4ijVersion(@NotNull JsonObject template,
                                      @Nullable String installer,
                                      @NotNull String server,
                                      @NotNull String folderName) throws NewerLsp4ijNeededException {
        String refusal = MinLsp4ijVersion.check(MinLsp4ijVersion.read(template), "The " + server + " of " + folderName);
        if (refusal == null) {
            refusal = MinLsp4ijVersion.check(MinLsp4ijVersion.read(installer), "The installer of the " + server + " of " + folderName);
        }
        if (refusal != null) {
            throw new NewerLsp4ijNeededException(refusal);
        }
    }

    /**
     * Checks that each of the given files of a folder is JSON, which one that a merge left with its conflict markers
     * isn't: the folder is then refused, rather than read without the values of that file (G17 of #2588). A file
     * without a value, as an empty one or one with comments only, is JSON, and so is one with comments before or in its
     * value, which LSP4IJ reads leniently. A comment after the value isn't supported: the parsers which read the files
     * then, as {@link JsonParser#parseString} and {@code Gson.fromJson}, refuse it, so the folder is refused here too,
     * rather than loaded without the values of that file. A {@code null} may have comments after it, as those parsers
     * check nothing after a null, but nothing else, as the conflict markers of a merge. What follows the value is told
     * in LSP4IJ's words, with its place, rather than in those of Gson, which tell how to make its reader lenient
     * ({@link #jsonError}).
     *
     * @param files the texts of the files of the folder, by their paths in it.
     * @throws InvalidJsonFileException for the first file which isn't JSON.
     */
    static void checkJson(@NotNull Map<String, String> files) throws InvalidJsonFileException {
        for (var file : files.entrySet()) {
            if (ICON_FILE_NAME.equals(file.getKey())) {
                // An image, whose errors give the default icon
                continue;
            }
            String reason = jsonError(file.getValue());
            if (reason != null) {
                throw new InvalidJsonFileException(file.getKey(), reason);
            }
        }
    }

    /**
     * Returns why the given text isn't JSON as the files of a folder must be ({@link #checkJson}), or null if it is:
     * the settings of a language server check the texts which the user types with it too, so that they accept what a
     * folder can keep, and nothing which the folder would then be refused for.
     *
     * @param text the text of a JSON file or field.
     * @return why the text isn't JSON, as Gson tells it, or as LSP4IJ tells that something follows the value, or null.
     */
    public static @Nullable String jsonError(@NotNull String text) {
        // Without a byte order mark, which Gson skips and counts no column for, as the places of what follows the value
        // are offsets in the text which Gson reads
        String json = text.startsWith("\uFEFF") ? text.substring(1) : text;
        try (var reader = new JsonReader(new StringReader(json))) {
            // The value leniently, as JsonParser.parseString reads it
            reader.setStrictness(Strictness.LENIENT);
            try {
                reader.peek();
            } catch (EOFException e) {
                // No value, which LSP4IJ reads as none
                return null;
            }
            boolean isNull = JsonParser.parseReader(reader).isJsonNull();
            // What follows the value as strictly as JsonParser.parseString checks it: a strict reader refuses anything
            // but the end there, with a message which tells how to make it lenient. After a null, which it doesn't
            // check, and reads as null whatever follows it, comments may follow too, but nothing else: a null with the
            // conflict markers of a merge after it would be JSON otherwise
            reader.setStrictness(Strictness.LEGACY_STRICT);
            try {
                return reader.peek() == JsonToken.END_DOCUMENT ? null : textAfterTheValue(json, -1);
            } catch (MalformedJsonException e) {
                int start = startOfTheTextAfterTheValue(json, e);
                if (isNull && start >= 0) {
                    start = afterBlanksAndComments(json, start);
                    if (start == json.length()) {
                        return null;
                    }
                }
                return textAfterTheValue(json, start);
            }
        } catch (JsonParseException | IOException e) {
            return reasonOf(e);
        }
    }

    /**
     * Returns the offset in the given text of what follows its value, at the place which the given refusal of a strict
     * reader tells, or -1 if it tells none: Gson reads the character which it refuses before it refuses it, and tells
     * the column after it, in lines which only {@code \n} ends.
     */
    private static int startOfTheTextAfterTheValue(@NotNull String text, @NotNull MalformedJsonException refusal) {
        Matcher location = refusal.getMessage() != null ? GSON_LOCATION.matcher(refusal.getMessage()) : null;
        if (location == null || !location.find()) {
            return -1;
        }
        int lineStart = 0;
        for (int line = Integer.parseInt(location.group(1)); line > 1; line--) {
            lineStart = text.indexOf('\n', lineStart) + 1;
            if (lineStart == 0) {
                return -1;
            }
        }
        int offset = lineStart + Math.max(1, Integer.parseInt(location.group(2)) - 1) - 1;
        return offset < text.length() ? offset : -1;
    }

    /**
     * Returns the offset of the first character at or after the given one which is neither white space nor in a
     * comment, as Gson's lenient reader skips them: {@code //} and {@code #} to the end of their line, {@code /*} to its
     * end. The offset of a comment which isn't closed is that of its start, and the length of the text if nothing else
     * follows.
     */
    private static int afterBlanksAndComments(@NotNull String text, int offset) {
        int position = offset;
        while (position < text.length()) {
            char c = text.charAt(position);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                position++;
            } else if (c == '#' || text.startsWith("//", position)) {
                while (position < text.length() && text.charAt(position) != '\n' && text.charAt(position) != '\r') {
                    position++;
                }
            } else if (text.startsWith("/*", position)) {
                int end = text.indexOf("*/", position + 2);
                if (end < 0) {
                    return position;
                }
                position = end + 2;
            } else {
                return position;
            }
        }
        return position;
    }

    /**
     * Returns why a text which has something after its value isn't JSON, at the given offset of what follows it, in
     * lines which only {@code \n} ends, as Gson counts them, or without a place if the offset is -1.
     */
    private static @NotNull String textAfterTheValue(@NotNull String text, int start) {
        if (start < 0) {
            return LanguageServerBundle.message("language.server.project.json.trailing.text");
        }
        int lineStart = text.lastIndexOf('\n', start - 1) + 1;
        long line = 1 + text.chars().limit(lineStart).filter(c -> c == '\n').count();
        // As text, which MessageFormat formats without the separator of thousands
        return LanguageServerBundle.message("language.server.project.json.trailing.text.at", String.valueOf(line),
                String.valueOf(start - lineStart + 1));
    }

    /**
     * Returns why Gson couldn't parse a text, as {@code Expected ':' at line 2 column 3 path $.a}: the first line of the
     * message of the deepest cause, without the class of the exception and the link to the troubleshooting of Gson.
     */
    static @NotNull String reasonOf(@NotNull Exception error) {
        Throwable cause = error;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        String message = Objects.requireNonNullElse(cause.getMessage(), cause.toString());
        return message.lines().findFirst().orElse(message);
    }

    /**
     * Returns the command of the OS of this reader in the {@code programArgs} of the given {@code template.json}, and
     * that of {@code default} if it has none, as {@link ServerTemplate#getOSProgramArgs()} takes it: an empty command
     * of the OS, which clears the command on that OS, is the command.
     */
    private @Nullable String command(@NotNull JsonObject json) {
        return command(JSONUtils.getJsonObject(json, PROGRAM_ARGS_JSON_PROPERTY), osKey);
    }

    /**
     * Returns the command of the given OS in the given {@code programArgs}, and that of {@code default} if it has none.
     */
    static @Nullable String command(@Nullable JsonObject programArgs, @Nullable String osKey) {
        if (programArgs == null) {
            return null;
        }
        String command = osKey != null ? string(programArgs.get(osKey)) : null;
        return command != null ? command : string(programArgs.get(ServerTemplate.DEFAULT_KEY));
    }

    static @Nullable String string(@Nullable JsonElement value) {
        return value != null && value.isJsonPrimitive() ? value.getAsString() : null;
    }

    /**
     * Returns true if this IDE has the language or the file type of the given mapping. Patterns of file names always
     * apply. The model of a folder keeps the others apart ({@link ProjectLanguageServerModel#unresolvedMappings()}),
     * and an update from its template compares the mappings of the base and of the template without them (#2589).
     *
     * @param mapping a mapping of a folder, of its base, or of a template.
     * @return true if this IDE resolves the mapping.
     */
    public static boolean isResolvable(@NotNull ServerMappingSettings mapping) {
        if (!StringUtils.isEmpty(mapping.getLanguage())) {
            return Language.findLanguageByID(mapping.getLanguage()) != null;
        }
        if (mapping.getFileType() != null) {
            return FileTypeManager.getInstance().findFileTypeByName(mapping.getFileType()) != null;
        }
        return true;
    }

    /**
     * The folder of a language server, or of a debug adapter, needs a later LSP4IJ, which would misread it: its
     * {@code template.json} or its {@code installer.json} says so with {@code minLsp4ijVersion} (#2090).
     */
    public static final class NewerLsp4ijNeededException extends IOException {
        public NewerLsp4ijNeededException(@NotNull String message) {
            super(message);
        }
    }

    /**
     * A file of the folder of a language server, or of a debug adapter, isn't JSON, as one which a merge left with its
     * conflict markers (G17 of #2588), or isn't the JSON which it must be, as a debug configuration which isn't a JSON
     * object.
     */
    public static final class InvalidJsonFileException extends IOException {

        private final @NotNull String file;
        private final @NotNull String reason;

        public InvalidJsonFileException(@NotNull String file, @NotNull String reason) {
            super(file + " is invalid: " + reason);
            this.file = file;
            this.reason = reason;
        }

        /**
         * Returns the path of the file in its folder, as {@code settings.json} or {@code base/template.json}.
         *
         * @return the path of the file in its folder.
         */
        public @NotNull String getFile() {
            return file;
        }

        /**
         * Returns why the file is invalid, as Gson tells it, or as LSP4IJ does.
         *
         * @return why the file is invalid.
         */
        public @NotNull String getReason() {
            return reason;
        }
    }
}
