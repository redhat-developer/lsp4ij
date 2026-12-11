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

import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.templates.ServerTemplateManager;

/**
 * DAP (Debug Adapter Protocol) template manager.
 */
public class DAPTemplateManager extends ServerTemplateManager<DAPTemplate> {

    private static final Logger LOGGER = LoggerFactory.getLogger(DAPTemplateManager.class);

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
     * @return DAPTemplate or null if one couldn't be created
     */
    @Override
    @Nullable
    public DAPTemplate importServerTemplate(@NotNull VirtualFile templateFolder) throws IOException {
        DAPTemplate template = createDapTemplate(templateFolder);
        // A template which needs a newer LSP4IJ, which would misread it, is refused (#2090)
        String refusal = template != null ? template.checkMinLsp4ijVersion() : null;
        if (refusal != null) {
            throw new IOException(refusal);
        }
        return template;
    }

    /**
     * Parses the template files to create a DAPTemplate
     *
     * @param templateFolder directory that contains the template files
     * @return DAPTemplate or null if one couldn't be created
     * @throws IOException if an IO error occurs when loading the text from any template file
     */
    @Nullable
    public DAPTemplate createDapTemplate(@NotNull VirtualFile templateFolder) throws IOException {
        try {
            String templateJson = null;
            String installerJson = null;
            List<LaunchConfiguration> launchConfigurations = new ArrayList<>();

            // In the order of their names, whatever the order of the children: the New Debug Adapter Server dialog
            // fills the first launch configuration and the first attach configuration of the template
            List<VirtualFile> files = Arrays.stream(templateFolder.getChildren())
                    .sorted(Comparator.comparing(VirtualFile::getName))
                    .toList();
            for (VirtualFile file : files) {
                if (file.isDirectory()) {
                    continue;
                }
                String fileName = file.getName();
                if (TEMPLATE_FILE_NAME.equals(fileName)) {
                    templateJson = VfsUtilCore.loadText(file);
                } else if (INSTALLER_FILE_NAME.equals(fileName)) {
                    installerJson = VfsUtilCore.loadText(file);
                } else {
                    DebugMode type = getDebugMode(fileName);
                    if (type != null) {
                        String launchJson = VfsUtilCore.loadText(file);
                        JsonObject launch = (JsonObject) JsonParser.parseString(launchJson);
                        JsonElement jsonName = launch.get("name");
                        String name = jsonName != null ? jsonName.getAsString() : "undefined";
                        LaunchConfiguration launchConfiguration = new LaunchConfiguration(fileName, name, launchJson, type);
                        launchConfigurations.add(launchConfiguration);
                    }
                }
            }

            if (templateJson == null) {
                // Don't continue, if no template.json is found
                throw new FileNotFoundException("template.json is required");
            }

            GsonBuilder builder = new GsonBuilder();
            builder.registerTypeAdapter(DAPTemplate.class, new DAPTemplateDeserializer());
            Gson gson = builder.create();

            DAPTemplate template = gson.fromJson(templateJson, DAPTemplate.class);
            template.setLaunchConfigurations(launchConfigurations);
            template.setInstallerConfiguration(installerJson);
            return template;
        } catch (Exception e) {
            LOGGER.warn("Error while loading DAP template", e);
            return null;
        }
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

    @Nullable
    private DebugMode getDebugMode(String fileName) {
        if (fileName.startsWith(LAUNCH_FILE_START_NAME)) {
            return DebugMode.LAUNCH;
        }
        if (fileName.startsWith(ATTACH_FILE_START_NAME)) {
            return DebugMode.ATTACH;
        }
        return null;
    }

    /**
     * Exports one or more DAP templates to a zip file
     *
     * @param exportZip     target zip
     * @param lsDefinitions to export
     */
/*    public int exportDapTemplates(@NotNull VirtualFile exportZip, @NotNull List<DAPDefinition> lsDefinitions) {
        return ApplicationManager.getApplication().runWriteAction((Computable<Integer>) () -> {
            try {
                SimpleEntry<Integer, byte[]> result = createZipFromDAPs(lsDefinitions);
                exportZip.setBinaryContent(result.getValue());
                return result.getKey();
            } catch (IOException ex) {
                LOGGER.warn(ex.getLocalizedMessage(), ex);
                return 0;
            }
        });
    }
*/
    /**
     * Creates a zip file by handling each user defined DAP definitions
     *
     * @return zip file as a byte array
     * @throws IOException if an IO error occurs when writing to the zip file
     */
  /*  private SimpleEntry<Integer, byte[]> createZipFromDAPs(@NotNull List<DAPDefinition> lsDefinitions) throws IOException {
        Integer count = 0;
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ZipOutputStream zos = new ZipOutputStream(baos);

        for (DAPDefinition lsDefinition : lsDefinitions) {
            Gson gson = new GsonBuilder()
                    .registerTypeAdapter(UserDefinedDAPDefinition.class, new DAPDefinitionSerializer())
                    .setPrettyPrinting()
                    .create();
            String template = gson.toJson(lsDefinition);
            String initializationOptions = ((UserDefinedDAPDefinition) lsDefinition).getInitializationOptionsContent();
            String settings = ((UserDefinedDAPDefinition) lsDefinition).getConfigurationContent();
            String settingsSchema = ((UserDefinedDAPDefinition) lsDefinition).getConfigurationSchemaContent();
            String clientSettings = ((UserDefinedDAPDefinition) lsDefinition).getClientConfigurationContent();
            lsName = lsDefinition.getDisplayName();

            writeToZip(TEMPLATE_FILE_NAME, template, zos);
            writeToZip(INITIALIZATION_OPTIONS_FILE_NAME, initializationOptions, zos);
            writeToZip(SETTINGS_FILE_NAME, settings, zos);
            writeToZip(SETTINGS_SCHEMA_FILE_NAME, settingsSchema, zos);
            writeToZip(CLIENT_SETTINGS_FILE_NAME, clientSettings, zos);
            zos.closeEntry();
            count++;
        }

        zos.close();
        return new SimpleEntry<>(count, baos.toByteArray());
    }
*/
    /**
     * Writes a file (name + content) to a zip output stream
     *
     * @param filename name of the file to write
     * @param content  file content
     * @param zos      to write the file to
     */
  /*  private void writeToZip(String filename, String content, ZipOutputStream zos) throws IOException {
        if (StringUtils.isBlank(content)) {
            content = "{}";
        }

        ZipEntry entry = new ZipEntry(lsName + "/" + filename);
        zos.putNextEntry(entry);
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }*/
}
