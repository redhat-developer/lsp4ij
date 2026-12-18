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
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
 *     <li>{@code env} is ignored, as a project shares no environment variables until #2588 part D;</li>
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
     * @throws IOException                                            if a file can't be read, or template.json is
     *                                                                missing or invalid, or a debug configuration
     *                                                                isn't a JSON object.
     */
    public @NotNull ProjectDebugAdapterModel read(@NotNull VirtualFile folder) throws IOException {
        var content = DebugAdapterFolderContent.read(folder);
        JsonElement parsed = JsonFileTexts.parse(content.get(TEMPLATE_FILE_NAME));
        JsonObject json = parsed != null && parsed.isJsonObject() ? parsed.getAsJsonObject() : new JsonObject();
        // Before the template is parsed: a later format may fail to parse, and the user should be told to update
        LanguageServerFolderReader.checkMinLsp4ijVersion(json, content.get(INSTALLER_FILE_NAME), "debug adapter",
                folder.getName());

        var manager = DAPTemplateManager.getInstance();
        DAPTemplate template = manager.createDapTemplate(folder.getName(), content.filesOf(""));
        if (!template.getProblems().isEmpty()) {
            // As a socket mode which this LSP4IJ doesn't know, which it then reads as the standard input and output
            LOGGER.warn("{} of {}: {}", TEMPLATE_FILE_NAME, folder.getPath(), String.join(" ", template.getProblems()));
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
                resolvable.get(false), withDefaultsFirst(template.getLaunchConfigurations(), json),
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
     * Returns the given debug configurations, in the order of the names of their files, as those of a template, with
     * the default one of each debug mode which the given {@code template.json} names first of its mode: the first one
     * by name otherwise. A name which no debug configuration of that mode has is ignored.
     */
    private static @NotNull List<LaunchConfiguration> withDefaultsFirst(
            @NotNull List<LaunchConfiguration> configurations,
            @NotNull JsonObject json) {
        List<LaunchConfiguration> ordered = new ArrayList<>(configurations);
        for (DebugMode mode : DebugMode.values()) {
            String name = JSONUtils.getString(json, defaultConfigurationKey(mode));
            int first = -1;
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
                    break;
                }
            }
        }
        return ordered;
    }
}
