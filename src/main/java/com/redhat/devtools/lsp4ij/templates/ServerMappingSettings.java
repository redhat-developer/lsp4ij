/*******************************************************************************
 * Copyright (c) 2024 Red Hat Inc. and others.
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
package com.redhat.devtools.lsp4ij.templates;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.intellij.lang.Language;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.util.xmlb.annotations.Attribute;
import com.intellij.util.xmlb.annotations.Tag;
import com.intellij.util.xmlb.annotations.Transient;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.server.definition.ServerFileNamePatternMapping;
import com.redhat.devtools.lsp4ij.server.definition.ServerFileTypeMapping;
import com.redhat.devtools.lsp4ij.server.definition.ServerLanguageMapping;
import com.redhat.devtools.lsp4ij.server.definition.ServerMapping;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static com.redhat.devtools.lsp4ij.server.definition.extension.LanguageMappingExtensionPointBean.DEFAULT_DOCUMENT_MATCHER;

/**
 * Language Server mapping settings used by the launch configuration.
 */
public class ServerMappingSettings {

    @Attribute("language")
    private String language;

    @Tag("fileType")
    private FileTypeSettings fileType;

    @Attribute("languageId")
    private String languageId;

    public ServerMappingSettings() {

    }

    private ServerMappingSettings(@Nullable String language,
                                  @Nullable FileTypeSettings fileType,
                                  @Nullable String languageId) {
        this.language = language;
        this.fileType = fileType;
        this.languageId = languageId;
    }

    public static ServerMappingSettings createLanguageMappingSettings(@NotNull String language, @Nullable String languageId) {
        return new ServerMappingSettings(language, null, languageId);
    }

    public static ServerMappingSettings createFileTypeMappingSettings(@NotNull String fileType, @Nullable String languageId) {
        return new ServerMappingSettings(null, new FileTypeSettings(fileType, null), languageId);
    }

    public static ServerMappingSettings createFileNamePatternsMappingSettings(@NotNull List<String> fileNamePatterns, @Nullable String languageId) {
        return new ServerMappingSettings(null, new FileTypeSettings(null, fileNamePatterns), languageId);
    }

    /**
     * Returns a copy of this mapping, which shares no list with it.
     *
     * @return a copy of this mapping.
     */
    public @NotNull ServerMappingSettings copy() {
        FileTypeSettings fileTypeCopy = null;
        if (fileType != null) {
            List<String> patterns = fileType.getPatterns();
            fileTypeCopy = new FileTypeSettings(fileType.getName(), patterns != null ? new ArrayList<>(patterns) : null);
        }
        return new ServerMappingSettings(language, fileTypeCopy, languageId);
    }

    public String getLanguage() {
        return language;
    }

    // The accessors of the file type are not stored: the fileType field is. The serializer would store the patterns
    // once more as an option, whose setter replaces the file type without its name when it is read after it (#2553)
    @Transient
    public String getFileType() {
        return fileType != null ? fileType.getName() : null;
    }

    @Transient
    public List<String> getFileNamePatterns() {
        return fileType != null ? fileType.getPatterns() : null;
    }

    public String getLanguageId() {
        return languageId;
    }

    public void setLanguage(String language) {
        this.language = language;
    }

    @Transient
    public void setFileType(String fileType) {
        this.fileType = new FileTypeSettings(fileType, null);
    }

    @Transient
    public void setFileNamePatterns(List<String> fileNamePatterns) {
        this.fileType = new FileTypeSettings(null, fileNamePatterns);
    }

    public void setLanguageId(String languageId) {
        this.languageId = languageId;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        ServerMappingSettings that = (ServerMappingSettings) o;
        return Objects.equals(language, that.language) && Objects.equals(fileType, that.fileType) && Objects.equals(languageId, that.languageId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(language, fileType, languageId);
    }

    public static List<ServerMapping> toServerMappings(@NotNull String serverId,
                                                       @Nullable List<ServerMappingSettings> mappingSettings) {
        List<ServerMapping> mappings = new ArrayList<>();
        if (mappingSettings != null && !mappingSettings.isEmpty()) {
            for (var mapping : mappingSettings) {
                String languageId = mapping.getLanguageId();
                String mappingLanguage = mapping.getLanguage();
                if (!StringUtils.isEmpty(mappingLanguage)) {
                    Language language = Language.findLanguageByID(mappingLanguage);
                    if (language != null) {
                        mappings.add(new ServerLanguageMapping(language, serverId, languageId, DEFAULT_DOCUMENT_MATCHER));
                    }
                } else {
                    boolean fileTypeMappingCreated = false;
                    String mappingFileType = mapping.getFileType();
                    if (!StringUtils.isEmpty(mappingFileType)) {
                        FileType fileType = FileTypeManager.getInstance().findFileTypeByName(mappingFileType);
                        if (fileType != null) {
                            // Register file type mapping from settings
                            mappings.add(new ServerFileTypeMapping(fileType, serverId, languageId, DEFAULT_DOCUMENT_MATCHER));
                            fileTypeMappingCreated = true;
                        }
                    }
                    if (!fileTypeMappingCreated) {
                        List<String> patterns = mapping.getFileNamePatterns();
                        if (patterns != null) {
                            // Register file name patterns mapping from settings
                            mappings.add(new ServerFileNamePatternMapping(patterns, serverId, languageId, DEFAULT_DOCUMENT_MATCHER));
                        }
                    }
                }
            }
        }
        return mappings;
    }

    /**
     * Returns the given mappings as the {@code languageMappings} and the {@code fileTypeMappings} of a
     * {@code template.json}, in a form which depends only on what they map, not on how the settings store them: the
     * base of a server hashes its mappings so, and Compare with template shows the mappings of a server and of its
     * template so (#2604). A mapping of a file type with patterns, as a template declares one, is written as a mapping
     * of the file type and one of the patterns, as the settings page of a language server keeps it. The mappings of
     * each kind are sorted, those of file types before those of patterns, as the tables of the settings pages order
     * them by kind.
     *
     * @param mappings the mappings.
     * @return the mappings as the JSON of a template.
     */
    public static @NotNull String toTemplateJson(@NotNull List<ServerMappingSettings> mappings) {
        List<JsonObject> languageMappings = new ArrayList<>();
        List<JsonObject> fileTypeNameMappings = new ArrayList<>();
        List<JsonObject> fileNamePatternMappings = new ArrayList<>();
        for (var mapping : mappings) {
            if (!StringUtils.isEmpty(mapping.language)) {
                languageMappings.add(toTemplateJson(ServerTemplate.LANGUAGE_JSON_PROPERTY,
                        new JsonPrimitive(mapping.language), mapping.languageId));
            } else if (mapping.fileType != null) {
                if (mapping.fileType.getName() != null) {
                    JsonObject fileType = new JsonObject();
                    fileType.addProperty(ServerTemplate.NAME_JSON_PROPERTY, mapping.fileType.getName());
                    fileTypeNameMappings.add(toTemplateJson(ServerTemplate.FILE_TYPE_JSON_PROPERTY, fileType,
                            mapping.languageId));
                }
                if (mapping.fileType.getPatterns() != null) {
                    JsonArray patterns = new JsonArray();
                    mapping.fileType.getPatterns().forEach(patterns::add);
                    JsonObject fileType = new JsonObject();
                    fileType.add(ServerTemplate.PATTERNS_JSON_PROPERTY, patterns);
                    fileNamePatternMappings.add(toTemplateJson(ServerTemplate.FILE_TYPE_JSON_PROPERTY, fileType,
                            mapping.languageId));
                }
            }
        }
        JsonObject template = new JsonObject();
        template.add(ServerTemplate.LANGUAGE_MAPPINGS_JSON_PROPERTY, toSortedArray(languageMappings));
        JsonArray fileTypeMappings = toSortedArray(fileTypeNameMappings);
        fileTypeMappings.addAll(toSortedArray(fileNamePatternMappings));
        template.add(ServerTemplate.FILE_TYPE_MAPPINGS_JSON_PROPERTY, fileTypeMappings);
        return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(template);
    }

    /**
     * Returns the mappings of the given JSON, the {@code languageMappings} and the {@code fileTypeMappings} of a
     * {@code template.json}, as {@link #toTemplateJson(List)} writes them: those of an update from a template, which the
     * user may have merged (#2589). A file type with a name and patterns gives a mapping of the file type and one of
     * the patterns, as a template does.
     *
     * @param json the JSON of the mappings.
     * @return the mappings, languages first.
     * @throws IllegalArgumentException if the JSON isn't that of mappings.
     */
    @ApiStatus.Internal
    public static @NotNull List<ServerMappingSettings> fromTemplateJson(@NotNull String json) {
        List<ServerMappingSettings> languageMappings = new ArrayList<>();
        List<ServerMappingSettings> fileTypeMappings = new ArrayList<>();
        try {
            readTemplateMappings(JsonParser.parseString(json).getAsJsonObject(), languageMappings::add,
                    fileTypeMappings::add);
        } catch (RuntimeException e) {
            // Gson's accessors throw an unchecked exception for a value of another type than a template has there
            throw new IllegalArgumentException(Objects.requireNonNullElse(e.getMessage(), e.toString()), e);
        }
        languageMappings.addAll(fileTypeMappings);
        return languageMappings;
    }

    /**
     * Reads the {@code languageMappings} and the {@code fileTypeMappings} of the given JSON object of a
     * {@code template.json}: a {@code fileType} with {@code patterns} gives a mapping of the patterns, and one with a
     * {@code name} a mapping of the file type.
     *
     * @param json             the JSON object of a {@code template.json}.
     * @param languageMappings takes each mapping of a language.
     * @param fileTypeMappings takes each mapping of a file type or of patterns.
     */
    static void readTemplateMappings(@NotNull JsonObject json,
                                     @NotNull Consumer<ServerMappingSettings> languageMappings,
                                     @NotNull Consumer<ServerMappingSettings> fileTypeMappings) {
        JsonArray fileTypes = json.getAsJsonArray(ServerTemplate.FILE_TYPE_MAPPINGS_JSON_PROPERTY);
        if (fileTypes != null) {
            for (JsonElement ftm : fileTypes) {
                String languageId = getString(ftm.getAsJsonObject(), ServerTemplate.LANGUAGE_ID_JSON_PROPERTY);
                List<String> patterns = new ArrayList<>();
                JsonObject fileType = ftm.getAsJsonObject().getAsJsonObject(ServerTemplate.FILE_TYPE_JSON_PROPERTY);
                JsonArray patternArray = fileType.getAsJsonArray(ServerTemplate.PATTERNS_JSON_PROPERTY);
                if (patternArray != null) {
                    for (JsonElement pattern : patternArray) {
                        patterns.add(pattern.getAsString());
                    }
                }
                if (!patterns.isEmpty()) {
                    fileTypeMappings.accept(createFileNamePatternsMappingSettings(patterns, languageId));
                }
                String name = getString(fileType, ServerTemplate.NAME_JSON_PROPERTY);
                if (name != null) {
                    fileTypeMappings.accept(createFileTypeMappingSettings(name, languageId));
                }
            }
        }
        JsonArray languages = json.getAsJsonArray(ServerTemplate.LANGUAGE_MAPPINGS_JSON_PROPERTY);
        if (languages != null) {
            for (JsonElement language : languages) {
                String lang = getString(language.getAsJsonObject(), ServerTemplate.LANGUAGE_JSON_PROPERTY);
                if (lang != null) {
                    languageMappings.accept(createLanguageMappingSettings(lang,
                            getString(language.getAsJsonObject(), ServerTemplate.LANGUAGE_ID_JSON_PROPERTY)));
                }
            }
        }
    }

    /**
     * Returns the string of the given name of the given JSON object, as its text for a value which isn't a string,
     * or null if it has none.
     */
    private static @Nullable String getString(@NotNull JsonObject json, @NotNull String name) {
        JsonElement value = json.get(name);
        return value != null && !value.isJsonNull() ? value.getAsString() : null;
    }

    private static @NotNull JsonObject toTemplateJson(@NotNull String property,
                                                      @NotNull JsonElement value,
                                                      @Nullable String languageId) {
        JsonObject json = new JsonObject();
        json.add(property, value);
        if (languageId != null) {
            json.addProperty(ServerTemplate.LANGUAGE_ID_JSON_PROPERTY, languageId);
        }
        return json;
    }

    /**
     * Returns the given mappings in an array, sorted by their JSON, which has the language, the file type or the
     * patterns first, and the language id after.
     */
    private static @NotNull JsonArray toSortedArray(@NotNull List<JsonObject> mappings) {
        JsonArray array = new JsonArray();
        mappings.stream()
                .sorted(Comparator.comparing(JsonObject::toString))
                .forEach(array::add);
        return array;
    }

    @NotNull
    public static List<ServerMappingSettings> toServerMappingSettings(@NotNull List<ServerMapping> mappings) {
        return mappings
                .stream()
                .map(mapping -> {
                    if (mapping instanceof ServerLanguageMapping languageMapping) {
                        return ServerMappingSettings.createLanguageMappingSettings(languageMapping.getLanguage().getID(), languageMapping.getLanguageId());
                    } else if (mapping instanceof ServerFileTypeMapping fileTypeMapping) {
                        return ServerMappingSettings.createFileTypeMappingSettings(fileTypeMapping.getFileType().getName(), fileTypeMapping.getLanguageId());
                    } else if (mapping instanceof ServerFileNamePatternMapping fileNamePatternMapping) {
                        return ServerMappingSettings.createFileNamePatternsMappingSettings(fileNamePatternMapping.getFileNamePatterns(), fileNamePatternMapping.getLanguageId());
                    }
                    // should never occur
                    return null;
                })
                .filter(Objects::nonNull)
                .collect(Collectors.toList());
    }


}
