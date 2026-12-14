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
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.templates.ServerTemplateManager;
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
import java.text.Normalizer;
import java.util.AbstractMap.SimpleEntry;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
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
    private static final int MAX_ZIP_ENTRY_BYTES = 65535;
    private static final int MAX_FOLDER_COMPONENT_BYTES = 200;
    private static final int MAX_CHILD_FILENAME_BYTES = Math.max(
            Math.max(
                    Math.max(utf8ByteLength(TEMPLATE_FILE_NAME), utf8ByteLength(INITIALIZATION_OPTIONS_FILE_NAME)),
                    Math.max(utf8ByteLength(EXPERIMENTAL_FILE_NAME), utf8ByteLength(SETTINGS_FILE_NAME))),
            Math.max(
                    Math.max(utf8ByteLength(SETTINGS_SCHEMA_FILE_NAME), utf8ByteLength(CLIENT_SETTINGS_FILE_NAME)),
                    Math.max(utf8ByteLength(INSTALLER_FILE_NAME), utf8ByteLength(WORKSPACE_FOLDER_SETTINGS_FILE_NAME))));
    private static final int MAX_FOLDER_NAME_BYTES = Math.min(
            MAX_FOLDER_COMPONENT_BYTES,
            MAX_ZIP_ENTRY_BYTES - 1 - MAX_CHILD_FILENAME_BYTES);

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
        String templateJson = null;
        String settingsJson = null;
        String settingsSchemaJson = null;
        String initializationOptionsJson = null;
        String experimentalJson = null;
        String clientSettingsJson = null;
        String installerSettingsJson = null;
        String workspaceFolderSettingsJson = null;
        String description = null;

        for (VirtualFile file : templateFolder.getChildren()) {
            if (file.isDirectory()) {
                continue;
            }
            switch (file.getName()) {
                case TEMPLATE_FILE_NAME:
                    templateJson = VfsUtilCore.loadText(file);
                    break;
                case SETTINGS_FILE_NAME:
                    settingsJson = VfsUtilCore.loadText(file);
                    break;
                case SETTINGS_SCHEMA_FILE_NAME:
                    settingsSchemaJson = VfsUtilCore.loadText(file);
                    break;
                case INITIALIZATION_OPTIONS_FILE_NAME:
                    initializationOptionsJson = VfsUtilCore.loadText(file);
                    break;
                case EXPERIMENTAL_FILE_NAME:
                    experimentalJson = VfsUtilCore.loadText(file);
                    break;
                case CLIENT_SETTINGS_FILE_NAME:
                    clientSettingsJson = VfsUtilCore.loadText(file);
                    break;
                case INSTALLER_FILE_NAME:
                    installerSettingsJson = VfsUtilCore.loadText(file);
                    break;
                case WORKSPACE_FOLDER_SETTINGS_FILE_NAME:
                    workspaceFolderSettingsJson = VfsUtilCore.loadText(file);
                    break;
                case README_FILE_NAME:
                    description = VfsUtilCore.loadText(file);
                    break;
                default:
                    break;
            }
        }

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
            throw new IOException("template.json of " + templateFolder.getName() + " is invalid: "
                    + Objects.requireNonNullElse(e.getMessage(), e.toString()), e);
        }
        if (template == null) {
            // Gson reads an empty text as no value
            throw new IOException("template.json of " + templateFolder.getName() + " is empty");
        }
        template.setConfiguration(settingsJson);
        template.setConfigurationSchema(settingsSchemaJson);
        template.setInitializationOptions(initializationOptionsJson);
        template.setExperimental(experimentalJson);
        template.setClientConfiguration(clientSettingsJson);
        template.setInstallerConfiguration(installerSettingsJson);
        template.setWorkspaceFolderConfiguration(workspaceFolderSettingsJson);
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
                Gson gson = new GsonBuilder()
                        .registerTypeAdapter(UserDefinedLanguageServerDefinition.class, new LanguageServerDefinitionSerializer())
                        .setPrettyPrinting()
                        .create();
                String template = gson.toJson(userDefined);
                String initializationOptions = userDefined.getDefaultInitializationOptionsContent();
                String experimental = userDefined.getDefaultExperimentalContent();
                String settings = userDefined.getDefaultConfigurationContent();
                String settingsSchema = userDefined.getDefaultConfigurationSchemaContent();
                String clientSettings = userDefined.getClientConfigurationContent();
                String installerSettings = userDefined.getInstallerConfigurationContent();
                String workspaceFolderSettings = userDefined.getWorkspaceFolderStrategyConfiguration();
                String entryFolderName = allocateUniqueFolderName(userDefined.getDisplayName(), usedFolderNames);

                writeToZip(entryFolderName, TEMPLATE_FILE_NAME, template, zos);
                writeToZip(entryFolderName, INITIALIZATION_OPTIONS_FILE_NAME, initializationOptions, zos);
                writeToZip(entryFolderName, EXPERIMENTAL_FILE_NAME, experimental, zos);
                writeToZip(entryFolderName, SETTINGS_FILE_NAME, settings, zos);
                writeToZip(entryFolderName, SETTINGS_SCHEMA_FILE_NAME, settingsSchema, zos);
                writeToZip(entryFolderName, CLIENT_SETTINGS_FILE_NAME, clientSettings, zos);
                writeToZip(entryFolderName, INSTALLER_FILE_NAME, installerSettings, zos);
                writeToZip(entryFolderName, WORKSPACE_FOLDER_SETTINGS_FILE_NAME, workspaceFolderSettings, zos);
                count++;
            }
        }
        return new SimpleEntry<>(count, baos.toByteArray());
    }

    private static final Set<String> WINDOWS_RESERVED_DEVICE_NAMES = Set.of(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
    );

    private static @NotNull String allocateUniqueFolderName(@Nullable String displayName,
                                                            @NotNull Set<String> usedFolderNames) {
        String baseName = sanitizeZipFolderName(displayName);
        String candidate = normalizeTruncatedFolderName(truncateUtf8(baseName, MAX_FOLDER_NAME_BYTES), MAX_FOLDER_NAME_BYTES);
        int suffix = 2;
        while (!usedFolderNames.add(folderNameKey(candidate))) {
            String suffixText = " (" + suffix + ")";
            int maxBaseBytes = Math.max(1, MAX_FOLDER_NAME_BYTES - utf8ByteLength(suffixText));
            String truncatedBase = normalizeTruncatedFolderName(truncateUtf8(baseName, maxBaseBytes), maxBaseBytes);
            candidate = truncatedBase + suffixText;
            suffix++;
        }
        return candidate;
    }

    /**
     * Returns the key of a folder name, which is the same for the names that a file system may take for the same folder:
     * names that differ only in their case, as on Windows and macOS, or in the normalization of their Unicode characters,
     * as on APFS.
     */
    private static @NotNull String folderNameKey(@NotNull String folderName) {
        return Normalizer.normalize(folderName.toLowerCase(Locale.ROOT), Normalizer.Form.NFC);
    }

    private static @NotNull String normalizeTruncatedFolderName(@NotNull String truncated, int maxBytes) {
        String cleaned = stripTrailingDotsAndSpaces(truncated.trim());
        if (cleaned.isEmpty() || ".".equals(cleaned) || "..".equals(cleaned)) {
            cleaned = "language-server";
        }
        if (isWindowsReservedDeviceName(cleaned)) {
            cleaned = "_" + cleaned;
        }
        if (utf8ByteLength(cleaned) > maxBytes) {
            cleaned = stripTrailingDotsAndSpaces(truncateUtf8(cleaned, maxBytes));
            if (cleaned.isEmpty() || ".".equals(cleaned) || "..".equals(cleaned) || isWindowsReservedDeviceName(cleaned)) {
                cleaned = truncateUtf8("language-server", maxBytes);
            }
        }
        return cleaned;
    }

    private static @NotNull String sanitizeZipFolderName(@Nullable String displayName) {
        if (StringUtils.isBlank(displayName)) {
            return "language-server";
        }
        StringBuilder sb = new StringBuilder(displayName.length());
        // Composed, so that two spellings of a name in Unicode give one folder name
        String trimmed = Normalizer.normalize(displayName.trim(), Normalizer.Form.NFC);
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (Character.isHighSurrogate(c) && i + 1 < trimmed.length() && Character.isLowSurrogate(trimmed.charAt(i + 1))) {
                // A surrogate pair, such as an emoji, stays
                sb.append(c).append(trimmed.charAt(++i));
            } else if (Character.isSurrogate(c) || c < 0x20 || c == 0x7F || c == '<' || c == '>' || c == ':' || c == '"'
                    || c == '/' || c == '\\' || c == '|' || c == '?' || c == '*') {
                sb.append('_');
            } else {
                sb.append(c);
            }
        }
        String sanitized = stripTrailingDotsAndSpaces(sb.toString().trim());
        if (sanitized.isBlank() || ".".equals(sanitized) || "..".equals(sanitized)) {
            return "language-server";
        }
        if (isWindowsReservedDeviceName(sanitized)) {
            return "_" + sanitized;
        }
        return sanitized;
    }

    private static @NotNull String stripTrailingDotsAndSpaces(@NotNull String value) {
        int end = value.length();
        while (end > 0) {
            char c = value.charAt(end - 1);
            if (c == '.' || c == ' ') {
                end--;
            } else {
                break;
            }
        }
        return end == value.length() ? value : value.substring(0, end);
    }

    private static boolean isWindowsReservedDeviceName(@NotNull String name) {
        int dotIndex = name.indexOf('.');
        String stem = (dotIndex >= 0 ? name.substring(0, dotIndex) : name).trim();
        return WINDOWS_RESERVED_DEVICE_NAMES.contains(stem.toUpperCase(Locale.ROOT));
    }

    private static int utf8ByteLength(@NotNull String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }

    private static @NotNull String truncateUtf8(@NotNull String value, int maxBytes) {
        if (utf8ByteLength(value) <= maxBytes) {
            return value;
        }
        int byteCount = 0;
        int i = 0;
        while (i < value.length()) {
            int cp = value.codePointAt(i);
            int charCount = Character.charCount(cp);
            int cpBytes = utf8CodePointLength(cp);
            if (byteCount + cpBytes > maxBytes) {
                break;
            }
            byteCount += cpBytes;
            i += charCount;
        }
        return value.substring(0, i);
    }

    private static int utf8CodePointLength(int codePoint) {
        if (codePoint <= 0x7F) {
            return 1;
        }
        if (codePoint <= 0x7FF) {
            return 2;
        }
        if (codePoint <= 0xFFFF) {
            return Character.isSurrogate((char) codePoint) ? 1 : 3;
        }
        return 4;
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
                            @Nullable String content,
                            @NotNull ZipOutputStream zos) throws IOException {
        if (StringUtils.isBlank(content)) {
            content = "{}";
        }

        ZipEntry entry = new ZipEntry(folderName + "/" + filename);
        zos.putNextEntry(entry);
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }
}