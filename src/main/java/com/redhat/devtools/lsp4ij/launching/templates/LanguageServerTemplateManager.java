/*******************************************************************************
 * Copyright (c) 2024 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.launching.templates;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.util.Computable;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.project.LanguageServerFolderWriter;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServerModel;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.templates.ServerFolderNames;
import com.redhat.devtools.lsp4ij.templates.ServerTemplateManager;
import com.redhat.devtools.lsp4ij.ui.ServerIcons;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.AbstractMap.SimpleEntry;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.*;

/**
 * Language server template manager.
 */
public class LanguageServerTemplateManager extends ServerTemplateManager<LanguageServerTemplate> {

    private static final Logger LOGGER = LoggerFactory.getLogger(LanguageServerTemplateManager.class);

    private static final String TEMPLATES_DIR = "templates/lsp";
    private static final Set<String> TEMPLATE_FILE_NAMES = Set.of(TEMPLATE_FILE_NAME, SETTINGS_FILE_NAME,
            SETTINGS_SCHEMA_FILE_NAME, INITIALIZATION_OPTIONS_FILE_NAME, EXPERIMENTAL_FILE_NAME, CLIENT_SETTINGS_FILE_NAME,
            INSTALLER_FILE_NAME, WORKSPACE_FOLDER_SETTINGS_FILE_NAME, README_FILE_NAME);

    @ApiStatus.Internal
    public record ExportResult(int exportedCount, @Nullable String errorMessage) {
    }

    public static LanguageServerTemplateManager getInstance() {
        return ApplicationManager.getApplication().getService(LanguageServerTemplateManager.class);
    }

    /**
     * Loads templates from resources/templates
     */
    private LanguageServerTemplateManager() {
        // Loads templates from resources/lsp/templates
        super(TEMPLATES_DIR);
    }

    @TestOnly
    protected LanguageServerTemplateManager(@SuppressWarnings("unused") boolean forTest) {
        super(TEMPLATES_DIR);
    }

    /**
     * Import language server template from a directory
     *
     * @param templateFolder directory that contains the template files
     * @return LanguageServerTemplate or null if one couldn't be created
     */
    @Override
    @Nullable
    public LanguageServerTemplate importServerTemplate(@NotNull VirtualFile templateFolder) throws IOException {
        LanguageServerTemplate template = createLsTemplate(templateFolder);
        // A template which needs a newer LSP4IJ, which would misread it, is refused (#2090)
        String refusal = template != null ? template.checkMinLsp4ijVersion() : null;
        if (refusal != null) {
            throw new IOException(refusal);
        }
        return template;
    }

    /**
     * Parses the template files to create a LanguageServerTemplate
     *
     * @param templateFolder directory that contains the template files
     * @return LanguageServerTemplate or null if one couldn't be created
     * @throws IOException if an IO error occurs when loading the text from any template file, or if template.json is
     *                     missing, empty or invalid
     */
    @Nullable
    public LanguageServerTemplate createLsTemplate(@NotNull VirtualFile templateFolder) throws IOException {
        Map<String, String> files = new HashMap<>();
        for (VirtualFile file : templateFolder.getChildren()) {
            if (!file.isDirectory() && TEMPLATE_FILE_NAMES.contains(file.getName())) {
                files.put(file.getName(), VfsUtilCore.loadText(file));
            }
        }
        putIcon(templateFolder, files);
        return createLsTemplate(templateFolder.getName(), files);
    }

    /**
     * Adds the icon of the given template folder to the texts of its files, {@code icon.svg}, or {@code icon.png} if it
     * has none. A file which isn't an image, or which is too large, gives no icon: the template is loaded all the same.
     */
    private static void putIcon(@NotNull VirtualFile templateFolder, @NotNull Map<String, String> files) {
        VirtualFile file = null;
        for (VirtualFile child : templateFolder.getChildren()) {
            if (!child.isDirectory() && (ICON_FILE_NAME.equals(child.getName())
                    || file == null && PNG_ICON_FILE_NAME.equals(child.getName()))) {
                file = child;
            }
        }
        if (file == null) {
            return;
        }
        try {
            files.put(ICON_FILE_NAME, ServerIcons.fromImage(file.contentsToByteArray()));
        } catch (IOException e) {
            LOGGER.warn("{} of the template {} isn't used: {}", file.getName(), templateFolder.getName(),
                    e.getMessage());
        }
    }

    /**
     * Parses the given texts of the files of a template, as {@link #createLsTemplate(VirtualFile)} parses those of a
     * folder: the folder of a language server which a project shares reads its files as UTF-8 itself (#2588).
     *
     * @param folderName the name of the folder of the template, for the messages.
     * @param files      the texts of the files of the template by their names, as {@code template.json}.
     * @return the template.
     * @throws IOException if template.json is missing, empty or invalid.
     */
    @ApiStatus.Internal
    public @NotNull LanguageServerTemplate createLsTemplate(@NotNull String folderName,
                                                           @NotNull Map<String, String> files) throws IOException {
        String templateJson = files.get(TEMPLATE_FILE_NAME);
        String settingsJson = files.get(SETTINGS_FILE_NAME);
        String settingsSchemaJson = files.get(SETTINGS_SCHEMA_FILE_NAME);
        String initializationOptionsJson = files.get(INITIALIZATION_OPTIONS_FILE_NAME);
        String experimentalJson = files.get(EXPERIMENTAL_FILE_NAME);
        String clientSettingsJson = files.get(CLIENT_SETTINGS_FILE_NAME);
        String installerSettingsJson = files.get(INSTALLER_FILE_NAME);
        String workspaceFolderSettingsJson = files.get(WORKSPACE_FOLDER_SETTINGS_FILE_NAME);
        String description = files.get(README_FILE_NAME);

        if (templateJson == null) {
            // Don't continue, if no template.json is found
            throw new FileNotFoundException(LanguageServerBundle.message("new.language.server.dialog.import.folder.missing.template"));
        }
        if (settingsJson == null) {
            settingsJson = "{}";
        }
        if (initializationOptionsJson == null) {
            initializationOptionsJson = "{}";
        }
        if (experimentalJson == null) {
            experimentalJson = "{}";
        }
        if (clientSettingsJson == null) {
            clientSettingsJson = "{}";
        }

        GsonBuilder builder = new GsonBuilder();
        builder.registerTypeAdapter(LanguageServerTemplate.class, new LanguageServerTemplateDeserializer());
        Gson gson = builder.create();

        LanguageServerTemplate template;
        try {
            template = gson.fromJson(templateJson, LanguageServerTemplate.class);
        } catch (RuntimeException e) {
            // Gson throws a JsonParseException for text which isn't JSON, and the deserializer, which reads the values
            // with Gson's accessors, an unchecked exception for a value of the wrong type, such as an object where an
            // array is expected. As an IOException, it fails this template only, which the import reports, and the
            // other templates still load
            throw new IOException("template.json of " + folderName + " is invalid: "
                    + Objects.requireNonNullElse(e.getMessage(), e.toString()), e);
        }
        if (template == null) {
            // Gson reads an empty text as no value
            throw new IOException("template.json of " + folderName + " is empty");
        }
        template.setConfiguration(settingsJson);
        template.setConfigurationSchema(settingsSchemaJson);
        template.setInitializationOptions(initializationOptionsJson);
        template.setExperimental(experimentalJson);
        template.setClientConfiguration(clientSettingsJson);
        template.setInstallerConfiguration(installerSettingsJson);
        template.setWorkspaceFolderConfiguration(workspaceFolderSettingsJson);
        template.setIcon(files.get(ICON_FILE_NAME));
        if (StringUtils.isNotBlank(description)) {
            template.setDescription(description);
        }

        return template;
    }

    /**
     * Exports one or more language server templates to a zip file
     *
     * @param exportZip     target zip
     * @param lsDefinitions to export
     */
    public int exportLsTemplates(@NotNull VirtualFile exportZip, @NotNull List<LanguageServerDefinition> lsDefinitions) {
        return exportLsTemplatesWithResult(exportZip, lsDefinitions).exportedCount();
    }

    /**
     * Exports one or more language server templates to a zip file, returning count and any failure reason.
     */
    @ApiStatus.Internal
    public @NotNull ExportResult exportLsTemplatesWithResult(@NotNull VirtualFile exportZip,
                                                             @NotNull List<LanguageServerDefinition> lsDefinitions) {
        return ApplicationManager.getApplication().runWriteAction((Computable<ExportResult>) () -> {
            try {
                SimpleEntry<Integer, byte[]> result = createZipFromLanguageServers(lsDefinitions);
                if (result.getKey() <= 0) {
                    return new ExportResult(0, null);
                }
                exportZip.setBinaryContent(result.getValue());
                return new ExportResult(result.getKey(), null);
            } catch (IOException ex) {
                LOGGER.warn(ex.getLocalizedMessage(), ex);
                return new ExportResult(0, Objects.requireNonNullElse(ex.getLocalizedMessage(), ex.toString()));
            }
        });
    }

    /**
     * Creates a zip file by handling each user defined language server definitions
     *
     * @return zip file as a byte array
     * @throws IOException if an IO error occurs when writing to the zip file
     */
    private SimpleEntry<Integer, byte[]> createZipFromLanguageServers(@NotNull List<LanguageServerDefinition> lsDefinitions) throws IOException {
        int count = 0;
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            Set<String> usedFolderNames = new HashSet<>();
            for (LanguageServerDefinition lsDefinition : lsDefinitions) {
                if (!(lsDefinition instanceof UserDefinedLanguageServerDefinition userDefined)) {
                    continue;
                }
                // The files of the folder in which a project stores a language server, without its id, template id
                // and link, which belong to the IDE which imports it (#2588)
                var files = (userDefined instanceof ProjectUserDefinedLanguageServerDefinition projectServer
                        ? LanguageServerFolderWriter.export(projectServer)
                        : LanguageServerFolderWriter.export(ProjectLanguageServerModel.of(userDefined))).files();
                String entryFolderName = ServerFolderNames.allocateUniqueFolderName(userDefined.getDisplayName(), usedFolderNames);
                for (var file : files.entrySet()) {
                    writeToZip(entryFolderName, file.getKey(), file.getValue(), zos);
                }
                count++;
            }
        }
        return new SimpleEntry<>(count, baos.toByteArray());
    }

    /**
     * Writes a file (name + content) to a zip output stream
     *
     * @param folderName zip directory name for this server
     * @param filename   name of the file to write
     * @param content    file content
     * @param zos        to write the file to
     */
    private void writeToZip(@NotNull String folderName,
                            @NotNull String filename,
                            @NotNull String content,
                            @NotNull ZipOutputStream zos) throws IOException {
        ZipEntry entry = new ZipEntry(folderName + "/" + filename);
        zos.putNextEntry(entry);
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }
}
