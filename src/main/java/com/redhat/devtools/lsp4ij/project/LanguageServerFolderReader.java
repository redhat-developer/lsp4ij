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
import com.intellij.lang.Language;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.JSONUtils;
import com.redhat.devtools.lsp4ij.internal.MinLsp4ijVersion;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateBase;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import com.redhat.devtools.lsp4ij.templates.JsonFileTexts;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import com.redhat.devtools.lsp4ij.templates.ServerTemplate;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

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
 *     <li>{@code env} is ignored, as a project shares no environment variables until #2588 part D;</li>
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
     * @throws IOException                if a file can't be read, or template.json is missing or invalid.
     */
    public @NotNull ProjectLanguageServerModel read(@NotNull VirtualFile folder) throws IOException {
        var content = LanguageServerFolderContent.read(folder);
        JsonElement parsed = JsonFileTexts.parse(content.get(TEMPLATE_FILE_NAME));
        JsonObject json = parsed != null && parsed.isJsonObject() ? parsed.getAsJsonObject() : new JsonObject();
        // Before the template is parsed: a later format may fail to parse, and the user should be told to update
        checkMinLsp4ijVersion(json, content.get(INSTALLER_FILE_NAME), "language server", folder.getName());

        var manager = LanguageServerTemplateManager.getInstance();
        LanguageServerTemplate template = manager.createLsTemplate(folder.getName(), content.filesOf(""));
        if (!template.getProblems().isEmpty()) {
            // As a socket mode which this LSP4IJ doesn't know, which it then reads as the standard input and output
            LOGGER.warn("{} of {}: {}", TEMPLATE_FILE_NAME, folder.getPath(), String.join(" ", template.getProblems()));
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
                JSONUtils.getString(json, IGNORED_TEMPLATE_VERSION_JSON_PROPERTY));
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
     * apply.
     */
    static boolean isResolvable(@NotNull ServerMappingSettings mapping) {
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
}
