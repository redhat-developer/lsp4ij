/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.descriptors.templates;

import static com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate.ATTACH_FILE_START_NAME;
import static com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate.LAUNCH_FILE_START_NAME;
import static com.redhat.devtools.lsp4ij.templates.ServerTemplate.INSTALLER_FILE_NAME;
import static com.redhat.devtools.lsp4ij.templates.ServerTemplate.TEMPLATE_FILE_NAME;

import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.project.DebugAdapterFolderReader;
import com.redhat.devtools.lsp4ij.project.DebugAdapterFolderWriter;
import com.redhat.devtools.lsp4ij.templates.ServerFolderNames;
import com.redhat.devtools.lsp4ij.templates.ServerTemplateManager;

/**
 * DAP (Debug Adapter Protocol) template manager.
 */
public class DAPTemplateManager extends ServerTemplateManager<DAPTemplate> {

    private static final String TEMPLATES_DIR = "templates/dap";

    // The ids which the installers of the templates had until LSP4IJ 0.30.3 gave each the id of its template, mapped to
    // that id: a debug adapter created from a template before then has a copy of its installer with the old id. Taken
    // from the history of src/main/resources/templates/dap/*/installer.json, and of
    // src/main/resources/dap/templates/*/installer.json before 2025-05-24. The installer of ruby-rdbg always had its
    // id: ruby-lsp, which git shows when it follows the copy, is the one of the installer of a language server
    private static final Map<String, String> TEMPLATE_IDS_BY_FORMER_INSTALLER_ID = Map.of(
            "debugpy", "python-debugpy",
            "erlang-edb-installer", "erlang-edb",
            "perl-dap-installer", "perl-dap",
            "vscode-js-debug-installer", "vscode-js-debug");

    public static DAPTemplateManager getInstance() {
        return ApplicationManager.getApplication().getService(DAPTemplateManager.class);
    }

    /**
     * Loads templates from resources/templates
     */
    private DAPTemplateManager() {
        // Loads templates from resources/dap/templates
        super(TEMPLATES_DIR);
    }

    /**
     * Import DAP template from a directory
     *
     * @param templateFolder directory that contains the template files
     * @return the template.
     * @throws IOException if the template can't be read ({@link #createDapTemplate(VirtualFile)}), or needs a newer
     *                     LSP4IJ.
     */
    @Override
    public @NotNull DAPTemplate importServerTemplate(@NotNull VirtualFile templateFolder) throws IOException {
        DAPTemplate template = createDapTemplate(templateFolder);
        // A template which needs a newer LSP4IJ, which would misread it, is refused (#2090)
        String refusal = template.checkMinLsp4ijVersion();
        if (refusal != null) {
            throw new IOException(refusal);
        }
        return template;
    }

    /**
     * Parses the template files to create a DAPTemplate. Each file which the template reads is checked first, as those
     * of the folder of a debug adapter which a project shares are: the error names the file, and the place in it, so
     * that the import of a template folder tells the user what to fix (#2767).
     *
     * @param templateFolder directory that contains the template files
     * @return the template.
     * @throws IOException if a file of the template can't be read, if template.json is missing, empty or invalid, if a
     *                     file isn't JSON, as {@code launch.json} with a trailing comma, or if a debug configuration
     *                     isn't a JSON object.
     */
    public @NotNull DAPTemplate createDapTemplate(@NotNull VirtualFile templateFolder) throws IOException {
        // In the order of their names, so that the file which an error names is the same on every machine
        Map<String, String> files = new TreeMap<>();
        for (VirtualFile file : templateFolder.getChildren()) {
            if (!file.isDirectory() && isTemplateFile(file.getName())) {
                files.put(file.getName(), VfsUtilCore.loadText(file));
            }
        }
        if (files.containsKey(TEMPLATE_FILE_NAME)) {
            DebugAdapterFolderReader.checkTemplateFiles(files);
        }
        // Without template.json, it says that one is required
        return createDapTemplate(templateFolder.getName(), files);
    }

    /**
     * Parses the given texts of the files of a template, as {@link #createDapTemplate(VirtualFile)} parses those of a
     * folder: the folder of a debug adapter which a project shares reads its files as UTF-8 itself (#2588).
     *
     * @param folderName the name of the folder of the template, for the messages.
     * @param files      the texts of the files of the template by their names, as {@code template.json}.
     * @return the template.
     * @throws IOException if template.json is missing, empty or invalid, or a debug configuration isn't a JSON object.
     */
    @ApiStatus.Internal
    public @NotNull DAPTemplate createDapTemplate(@NotNull String folderName,
                                                 @NotNull Map<String, String> files) throws IOException {
        String templateJson = files.get(TEMPLATE_FILE_NAME);
        if (templateJson == null) {
            // Don't continue, if no template.json is found
            throw new FileNotFoundException(
                    DAPBundle.message("new.debug.adapter.dialog.import.folder.missing.template"));
        }
        try {
            // In the order of their names, whatever the order of the children: the New Debug Adapter Server dialog
            // fills the first launch configuration and the first attach configuration of the template
            List<LaunchConfiguration> launchConfigurations = new ArrayList<>();
            for (String fileName : files.keySet().stream().sorted().toList()) {
                DebugMode type = getDebugMode(fileName);
                if (type != null) {
                    String launchJson = files.get(fileName);
                    JsonObject launch = (JsonObject) JsonParser.parseString(launchJson);
                    launchConfigurations.add(new LaunchConfiguration(fileName, getLaunchConfigurationName(launch),
                            launchJson, type));
                }
            }

            GsonBuilder builder = new GsonBuilder();
            builder.registerTypeAdapter(DAPTemplate.class, new DAPTemplateDeserializer());
            Gson gson = builder.create();

            DAPTemplate template = gson.fromJson(templateJson, DAPTemplate.class);
            if (template == null) {
                // Gson reads an empty text as no value
                throw new IOException("template.json of " + folderName + " is empty");
            }
            // With the default of each debug mode which template.json names first, as an export of a debug adapter
            // names it when it isn't the first by the names of the files (#2858). One which names no file is a problem
            // of the template, which the New Debug Adapter Server dialog of Import... shows, as the folder of a debug
            // adapter of a project does
            JsonElement json = JsonParser.parseString(templateJson);
            if (json.isJsonObject()) {
                List<String> problems = new ArrayList<>(template.getProblems());
                template.setLaunchConfigurations(DebugAdapterFolderReader.withDefaultsFirst(launchConfigurations,
                        json.getAsJsonObject(), (key, name) -> problems.add(DAPBundle.messageHtmlBody(
                                "dap.project.folder.default.configuration.missing", key, name))));
                template.setProblems(problems);
            } else {
                template.setLaunchConfigurations(launchConfigurations);
            }
            template.setInstallerConfiguration(files.get(INSTALLER_FILE_NAME));
            return template;
        } catch (RuntimeException e) {
            // Gson's accessors throw an unchecked exception for a value of another type than a template has there
            throw new IOException("The template of " + folderName + " is invalid: "
                    + Objects.requireNonNullElse(e.getMessage(), e.toString()), e);
        }
    }

    /**
     * Returns the name of a debug configuration, which its JSON has as {@code name}, as a template gives it.
     *
     * @param launch the JSON of the debug configuration.
     * @return the name of the debug configuration, or {@code undefined} if its JSON has none.
     */
    @ApiStatus.Internal
    public static @NotNull String getLaunchConfigurationName(@NotNull JsonObject launch) {
        JsonElement jsonName = launch.get("name");
        return jsonName != null ? jsonName.getAsString() : "undefined";
    }

    /**
     * Returns true if a file of the given name is one of a template: its {@code template.json}, its
     * {@code installer.json}, or a debug configuration ({@link #getDebugMode(String)}).
     *
     * @param fileName the name of a file of the folder of a template.
     * @return true if the file is one of the template.
     */
    @ApiStatus.Internal
    public static boolean isTemplateFile(@NotNull String fileName) {
        return TEMPLATE_FILE_NAME.equals(fileName) || INSTALLER_FILE_NAME.equals(fileName)
                || getDebugMode(fileName) != null;
    }

    /**
     * Returns the id of the template of LSP4IJ which the given installer names: a debug adapter created from a template
     * before LSP4IJ stored the id of its template copied its installer, whose {@code "id"} is the id of the template,
     * as {@code "python-debugpy"}, or the id which the installer of the template had before LSP4IJ 0.30.3, as
     * {@code "debugpy"}. Only an id which is exactly one of these is taken. The templates are read only for an
     * installer which has an id.
     *
     * @param installerConfiguration the installer (JSON) of a debug adapter, or null if it has none.
     * @return the id of the template, or null if the installer names none of LSP4IJ, or isn't a JSON object.
     */
    public static @Nullable String findTemplateIdOfInstaller(@Nullable String installerConfiguration) {
        String id = getInstallerId(installerConfiguration);
        if (id == null) {
            return null;
        }
        String templateId = TEMPLATE_IDS_BY_FORMER_INSTALLER_ID.getOrDefault(id, id);
        return getInstance().findTemplateById(templateId) != null ? templateId : null;
    }

    private static @Nullable String getInstallerId(@Nullable String installerConfiguration) {
        if (installerConfiguration == null || installerConfiguration.isBlank()) {
            return null;
        }
        try {
            JsonElement installer = JsonParser.parseString(installerConfiguration);
            if (installer.isJsonObject() && installer.getAsJsonObject().get("id") instanceof JsonElement id
                    && id.isJsonPrimitive() && id.getAsJsonPrimitive().isString() && !id.getAsString().isBlank()) {
                return id.getAsString();
            }
        } catch (JsonParseException e) {
            // An installer which isn't valid JSON names no template
        }
        return null;
    }

    /**
     * Returns the debug mode of the debug configuration of a template in the file of the given name: a launch for
     * {@code launch.*}, an attach for {@code attach.*}.
     *
     * @param fileName the name of a file of the folder of a template.
     * @return the debug mode, or null if the file is no debug configuration.
     */
    @ApiStatus.Internal
    public static @Nullable DebugMode getDebugMode(@NotNull String fileName) {
        if (fileName.startsWith(LAUNCH_FILE_START_NAME)) {
            return DebugMode.LAUNCH;
        }
        if (fileName.startsWith(ATTACH_FILE_START_NAME)) {
            return DebugMode.ATTACH;
        }
        return null;
    }

    /**
     * Writes the given user-defined debug adapters to the given zip, each in a folder named after it, made unique as
     * the folders of the language servers of an export are, which {@code Import...} reads as a custom template
     * ({@link DebugAdapterFolderWriter#export}, #2858).
     *
     * @param exportZip   the zip.
     * @param definitions the debug adapters.
     * @return the number of debug adapters which were exported.
     * @throws IOException if the files of a debug adapter can't be read, if a debug configuration isn't a JSON object,
     *                     which the import would refuse, or if the zip can't be written.
     */
    @ApiStatus.Internal
    public int exportDebugAdapters(@NotNull VirtualFile exportZip,
                                   @NotNull List<? extends UserDefinedDebugAdapterServerDefinition> definitions)
            throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            Set<String> usedFolderNames = new HashSet<>();
            for (var definition : definitions) {
                Map<String, String> files;
                try {
                    files = DebugAdapterFolderWriter.export(definition);
                } catch (DebugAdapterFolderWriter.NotAJsonObjectException | IOException e) {
                    // Which of the debug adapters of an Export All
                    throw new IOException(definition.getDisplayName() + ": " + e.getMessage(), e);
                }
                String folderName = ServerFolderNames.allocateUniqueFolderName(definition.getDisplayName(),
                        usedFolderNames);
                for (var file : files.entrySet()) {
                    zip.putNextEntry(new ZipEntry(folderName + "/" + file.getKey()));
                    zip.write(file.getValue().getBytes(StandardCharsets.UTF_8));
                    zip.closeEntry();
                }
            }
        }
        WriteAction.runAndWait(() -> exportZip.setBinaryContent(bytes.toByteArray()));
        return definitions.size();
    }
}
