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
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.JSONUtils;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateBase;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateManager;
import com.redhat.devtools.lsp4ij.templates.JsonFileTexts;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import com.redhat.devtools.lsp4ij.templates.ServerTemplate;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate.LAUNCH_PROPERTY;
import static com.redhat.devtools.lsp4ij.project.LanguageServerFolderContent.BASE_FOLDER;
import static com.redhat.devtools.lsp4ij.project.LanguageServerFolderReader.IGNORED_TEMPLATE_VERSION_JSON_PROPERTY;
import static com.redhat.devtools.lsp4ij.templates.ServerTemplate.INSTALLER_FILE_NAME;
import static com.redhat.devtools.lsp4ij.templates.ServerTemplate.TEMPLATE_FILE_NAME;
import static com.redhat.devtools.lsp4ij.templates.ServerTemplate.URL_JSON_PROPERTY;

/**
 * Reads the folder of a debug adapter which a project stores in {@code .lsp4ij/dap/<name>/} (#2588), as the template
 * of the same files is read, with the differences of the folder of a language server
 * ({@link LanguageServerFolderReader}):
 * <ul>
 *     <li>the files are UTF-8, whatever the encoding of the project;</li>
 *     <li>{@code id} is the id of the debug adapter if it is a UUID, and {@code templateId} the id of its template; the
 *     {@code id} of a template, as of a folder copied from a bundled one, is the id of the template;</li>
 *     <li>a folder without the id of a debug adapter has an id made from its name, the same on every machine, so
 *     loading never needs to write it;</li>
 *     <li>{@code url} is a link only if the file says one;</li>
 *     <li>{@code env} is ignored, as a project shares no environment variables: each machine keeps its own in the
 *     workspace of the project (#2815);</li>
 *     <li>{@code socket} says how LSP4IJ talks to the debug adapter, as for a language server; without it, the command
 *     and the ready pattern say it, as for a template;</li>
 *     <li>{@code base/} is the base of the debug adapter (#2589);</li>
 *     <li>{@code defaultLaunchConfiguration} and {@code defaultAttachConfiguration} name the files of the default debug
 *     configurations, which a run configuration without one uses: otherwise the first ones by name, as for a
 *     template.</li>
 * </ul>
 */
@ApiStatus.Internal
public final class DebugAdapterFolderReader {

    private static final Logger LOGGER = LoggerFactory.getLogger(DebugAdapterFolderReader.class);

    // The names of the files of the default debug configurations, which template.json has only if they aren't the
    // first ones by name (DebugAdapterFolderWriter)
    private static final String DEFAULT_LAUNCH_CONFIGURATION_JSON_PROPERTY = "defaultLaunchConfiguration";
    private static final String DEFAULT_ATTACH_CONFIGURATION_JSON_PROPERTY = "defaultAttachConfiguration";

    private final @Nullable String osKey;

    /**
     * Creates a reader which takes the command of this OS.
     */
    public DebugAdapterFolderReader() {
        this(ServerTemplate.OS_KEY);
    }

    /**
     * Creates a reader which takes the command of the given OS, and that of {@code default} without one.
     *
     * @param osKey the key of the OS in {@code launch}, as {@code windows}, or null for {@code default} only.
     */
    public DebugAdapterFolderReader(@Nullable String osKey) {
        this.osKey = osKey;
    }

    /**
     * Returns the id of a debug adapter whose folder has the given name and no id: the same on every machine which has
     * the folder, and another one than that of a language server in a folder of the same name.
     *
     * @param folderName the name of the folder.
     * @return the id.
     */
    public static @NotNull String folderId(@NotNull String folderName) {
        return LanguageServerFolderReader.folderId("dap", folderName);
    }

    /**
     * Reads the given folder of a debug adapter.
     *
     * @param folder the folder, with a {@code template.json}.
     * @return the debug adapter of the folder.
     * @throws LanguageServerFolderReader.NewerLsp4ijNeededException if the folder needs a later LSP4IJ, which would
     *                                                                misread it.
     * @throws LanguageServerFolderReader.InvalidJsonFileException    if a file of the folder isn't JSON, as one with
     *                                                                conflict markers, or a debug configuration isn't a
     *                                                                JSON object.
     * @throws IOException                                            if a file can't be read, or template.json is
     *                                                                missing or invalid.
     */
    public @NotNull ProjectDebugAdapterModel read(@NotNull VirtualFile folder) throws IOException {
        return read(folder, DebugAdapterFolderContent.read(folder));
    }

    /**
     * Reads the debug adapter of the given folder from the given files of the folder, which {@link FolderRevision#of}
     * makes the revision of, so that the model and its revision are those of one reading of the folder.
     *
     * @param folder  the folder, with a {@code template.json}.
     * @param content the files of the folder, as {@link DebugAdapterFolderContent#read} reads them.
     * @return the debug adapter of the folder.
     * @throws LanguageServerFolderReader.NewerLsp4ijNeededException if the folder needs a later LSP4IJ, which would
     *                                                                misread it.
     * @throws LanguageServerFolderReader.InvalidJsonFileException    if a file of the folder isn't JSON, as one with
     *                                                                conflict markers, or a debug configuration isn't a
     *                                                                JSON object.
     * @throws IOException                                            if template.json is missing or invalid.
     */
    public @NotNull ProjectDebugAdapterModel read(@NotNull VirtualFile folder,
                                                  @NotNull DebugAdapterFolderContent content) throws IOException {
        return read(folder, content, problem -> {
        });
    }

    /**
     * Reads the debug adapter of the given folder from the given files of the folder, as
     * {@link #read(VirtualFile, DebugAdapterFolderContent)} does, and gives the given consumer each value of its
     * {@code template.json} which LSP4IJ reads otherwise than it is written, as a socket mode which it doesn't know, or a
     * default debug configuration which the folder hasn't: the debug adapter loads all the same, and the user is told.
     *
     * @param folder   the folder, with a {@code template.json}.
     * @param content  the files of the folder, as {@link DebugAdapterFolderContent#read} reads them.
     * @param problems takes each such value, as a text in HTML.
     * @return the debug adapter of the folder.
     * @throws LanguageServerFolderReader.NewerLsp4ijNeededException if the folder needs a later LSP4IJ, which would
     *                                                                misread it.
     * @throws LanguageServerFolderReader.InvalidJsonFileException    if a file of the folder isn't JSON, as one with
     *                                                                conflict markers, or a debug configuration isn't a
     *                                                                JSON object.
     * @throws IOException                                            if template.json is missing or invalid.
     */
    public @NotNull ProjectDebugAdapterModel read(@NotNull VirtualFile folder,
                                                  @NotNull DebugAdapterFolderContent content,
                                                  @NotNull Consumer<@Nls String> problems) throws IOException {
        JsonElement parsed = JsonFileTexts.parse(content.get(TEMPLATE_FILE_NAME));
        JsonObject json = parsed != null && parsed.isJsonObject() ? parsed.getAsJsonObject() : new JsonObject();
        // Before the template is parsed: a later format may fail to parse, and the user should be told to update
        LanguageServerFolderReader.checkMinLsp4ijVersion(json, content.get(INSTALLER_FILE_NAME), "debug adapter",
                folder.getName());
        LanguageServerFolderReader.checkJson(content.files());
        checkConfigurations(content);

        var manager = DAPTemplateManager.getInstance();
        DAPTemplate template = manager.createDapTemplate(folder.getName(), content.filesOf(""));
        if (!template.getProblems().isEmpty()) {
            // As a socket mode which this LSP4IJ doesn't know, which it then reads as the standard input and output
            LOGGER.warn("{} of {}: {}", TEMPLATE_FILE_NAME, folder.getPath(), String.join(" ", template.getProblems()));
            template.getProblems().forEach(problems);
        }

        var identity = LanguageServerFolderReader.Identity.of(template.getId(), json, folderId(folder.getName()));
        String command = LanguageServerFolderReader.command(JSONUtils.getJsonObject(json, LAUNCH_PROPERTY), osKey);
        // Without a socket, the transport which the New Debug Adapter dialog gives a template, and the settings a debug
        // adapter stored without one
        var transport = template.getTransport() != null
                ? template.getTransport()
                : UserDefinedDebugAdapterServerDefinition.inferTransport(command, template.getConnectTimeout(),
                template.getDebugServerReadyPattern());
        Map<Boolean, List<ServerMappingSettings>> resolvable = template.getAllMappings().stream()
                .collect(Collectors.partitioningBy(LanguageServerFolderReader::isResolvable));
        Map<String, String> baseFiles = content.filesOf(BASE_FOLDER);
        DAPTemplateBase base = baseFiles.containsKey(TEMPLATE_FILE_NAME)
                ? DAPTemplateBase.of(manager.createDapTemplate(BASE_FOLDER, baseFiles))
                : null;
        // The url of the file only, without the link of a template without one
        String url = JSONUtils.getString(json, URL_JSON_PROPERTY);
        return new ProjectDebugAdapterModel(identity.id(), template.getName(), identity.templateId(), url, command,
                transport, template.getConnectTimeout(), template.getDebugServerReadyPattern(), resolvable.get(true),
                resolvable.get(false), template.getLaunchConfigurations(),
                template.getAttachAddress(),
                template.getAttachPort(), template.isAttachStartServer(), template.getInstallerConfiguration(), base,
                JSONUtils.getString(json, IGNORED_TEMPLATE_VERSION_JSON_PROPERTY));
    }

    /**
     * Returns the key of {@code template.json} which names the file of the default debug configuration of the given
     * debug mode, the first one, which a run configuration without one uses.
     *
     * @param mode the debug mode.
     * @return the key.
     */
    static @NotNull String defaultConfigurationKey(@NotNull DebugMode mode) {
        return mode == DebugMode.ATTACH
                ? DEFAULT_ATTACH_CONFIGURATION_JSON_PROPERTY
                : DEFAULT_LAUNCH_CONFIGURATION_JSON_PROPERTY;
    }

    /**
     * Refuses the given files of a template folder which the user imports, as a folder of a debug adapter is refused:
     * if one of them isn't JSON, or one of its debug configurations isn't a JSON object. The error names the file, and
     * the place in it where it isn't JSON, which the template manager, which reads the files after, wouldn't (#2767).
     *
     * @param files the texts of the files of the template, by their names, as {@code template.json}.
     * @throws LanguageServerFolderReader.InvalidJsonFileException for the first file which isn't valid.
     */
    public static void checkTemplateFiles(@NotNull Map<String, String> files)
            throws LanguageServerFolderReader.InvalidJsonFileException {
        LanguageServerFolderReader.checkJson(files);
        checkConfigurations(files, "");
    }

    /**
     * Refuses the folder if one of its debug configurations isn't a JSON object, as an empty file, or one with
     * {@code []} or {@code null}: the template manager would fail on it with an error which names no file. Those of its
     * base are checked too if it has one, which the template manager reads as well. The files are JSON, which
     * {@link LanguageServerFolderReader#checkJson} checked first.
     */
    private static void checkConfigurations(@NotNull DebugAdapterFolderContent content)
            throws LanguageServerFolderReader.InvalidJsonFileException {
        checkConfigurations(content.filesOf(""), "");
        Map<String, String> baseFiles = content.filesOf(BASE_FOLDER);
        if (baseFiles.containsKey(TEMPLATE_FILE_NAME)) {
            checkConfigurations(baseFiles, BASE_FOLDER + "/");
        }
    }

    private static void checkConfigurations(@NotNull Map<String, String> files, @NotNull String prefix)
            throws LanguageServerFolderReader.InvalidJsonFileException {
        for (var file : files.entrySet()) {
            // Each file which the template manager reads as a debug configuration, as launch.json.bak in a template
            // folder: a folder of a debug adapter has those of DebugAdapterFolderContent.configurationMode only
            if (DAPTemplateManager.getDebugMode(file.getKey()) == null) {
                continue;
            }
            JsonElement configuration = JsonFileTexts.parse(file.getValue());
            if (configuration == null || !configuration.isJsonObject()) {
                throw new LanguageServerFolderReader.InvalidJsonFileException(prefix + file.getKey(),
                        DAPBundle.message("dap.project.folder.configuration.not.object"));
            }
        }
    }

    /**
     * Returns the given debug configurations, in their order, with the default one of each debug mode which the given
     * {@code template.json} names, by the name of its file, as {@code "defaultLaunchConfiguration":
     * "launch.tests.json"}, first of its mode: the first one otherwise. The folder of a debug adapter of a project
     * names it so when the default isn't the first one by the names of the files, and so does an export of a debug
     * adapter, which Import... reads as a template (#2858).
     *
     * @param configurations the debug configurations, in the order of the names of their files.
     * @param json           the {@code template.json}.
     * @param missing        given the key and the value of a default which names no debug configuration of its mode.
     * @return the debug configurations, with the defaults first of their modes.
     */
    @ApiStatus.Internal
    public static @NotNull List<LaunchConfiguration> withDefaultsFirst(
            @NotNull List<LaunchConfiguration> configurations,
            @NotNull JsonObject json,
            @NotNull BiConsumer<@NotNull String, @NotNull String> missing) {
        List<LaunchConfiguration> ordered = new ArrayList<>(configurations);
        for (DebugMode mode : DebugMode.values()) {
            String key = defaultConfigurationKey(mode);
            JsonElement value = json.get(key);
            if (value == null || value.isJsonNull()) {
                continue;
            }
            String name = JSONUtils.getString(json, key);
            int first = -1;
            boolean found = false;
            for (int i = 0; i < ordered.size(); i++) {
                var configuration = ordered.get(i);
                if (configuration.getType() != mode) {
                    continue;
                }
                if (first < 0) {
                    first = i;
                }
                if (configuration.getId().equals(name)) {
                    ordered.add(first, ordered.remove(i));
                    found = true;
                    break;
                }
            }
            if (!found) {
                missing.accept(key, name != null ? name : value.toString());
            }
        }
        return ordered;
    }
}
