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
package com.redhat.devtools.lsp4ij.launching.templates;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.intellij.lang.Language;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.ServerFileNamePatternMapping;
import com.redhat.devtools.lsp4ij.server.definition.ServerFileTypeMapping;
import com.redhat.devtools.lsp4ij.server.definition.ServerLanguageMapping;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedInput;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.templates.ServerFolderNames;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.CLIENT_SETTINGS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.EXPERIMENTAL_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.INITIALIZATION_OPTIONS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.INSTALLER_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.SETTINGS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.SETTINGS_SCHEMA_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.TEMPLATE_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.WORKSPACE_FOLDER_SETTINGS_FILE_NAME;

/**
 * The zip which "Export" writes stays byte for byte what LSP4IJ 0.31.0 wrote, now that it is made with the writer of
 * the folders of project servers (#2588): {@link #referenceZip(List)} is the export of 0.31.0, with
 * {@link LanguageServerDefinitionSerializer}, which the export no longer uses. Only the times of the entries, which
 * are those of the export, may differ.
 */
public class LanguageServerExportGoldenTest extends BasePlatformTestCase {

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The bundled templates are read from the jar of LSP4IJ in the test sandbox, outside the roots that a test may
        // read when the checkout isn't in the user's home directory
        String templates = PathManager.getResourceRoot(LanguageServerTemplateManager.class, "/templates/lsp");
        assertNotNull(templates);
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), templates);
    }

    public void testTheExportOfEachBundledTemplateIsByteIdentical() throws IOException {
        List<LanguageServerDefinition> definitions = new ArrayList<>();
        for (var template : LanguageServerTemplateManager.getInstance().getTemplates()) {
            definitions.add(definitionOf(template));
        }
        assertTrue("LSP4IJ has more than 30 templates", definitions.size() > 30);

        assertExportIsTheReference(definitions);
    }

    public void testTheExportOfUnusualServersIsByteIdentical() throws IOException {
        // A socket, inputs, a working directory, characters which Gson escapes in HTML, names which collide on a file
        // system which ignores the case or which Windows reserves, and blank contents
        var socket = definition("Foo", "typescript-language-server", "server --port=${port} <a&b> 'x'", "$PROJECT_DIR$/work");
        socket.setTransport(UserDefinedTransport.of(UserDefinedTransport.Mode.ATTACH, "localhost", 6009));
        socket.setInputs(List.of(new UserDefinedInput("home", "Home of the server", true, true),
                new UserDefinedInput("jdk", "JDK", false, false)));
        var collision = definition("foo", null, "", null);
        var reserved = definition("CON", null, "con", "  ");
        var unicode = definition("Serveur \u00e9t\u00e9 \uD83D\uDE00 / <x>", "clangd", "clangd", null);
        // A mapping of any language, whose id is empty, and which is still one of a language
        var anyLanguage = definition("Any", null, "any", null);
        anyLanguage.getLanguageMappings().put(Language.ANY, "testing");

        assertExportIsTheReference(List.of(socket, collision, reserved, unicode, anyLanguage));
    }

    private void assertExportIsTheReference(@NotNull List<LanguageServerDefinition> definitions) throws IOException {
        var zip = myFixture.getTempDirFixture().createFile("export.zip");
        var result = LanguageServerTemplateManager.getInstance().exportLsTemplatesWithResult(zip, definitions);
        assertNull(result.errorMessage());
        assertEquals(definitions.size(), result.exportedCount());

        byte[] expected = referenceZip(definitions);
        byte[] actual = zip.contentsToByteArray();
        assertEquals("the export must have the length of the reference", expected.length, actual.length);
        assertTrue("the export must be byte identical to the reference, but for the times of its entries",
                Arrays.equals(withoutTimes(expected), withoutTimes(actual)));
    }

    /**
     * Returns the zip which the export of LSP4IJ 0.31.0 wrote for the given language servers, as its
     * {@code createZipFromLanguageServers} wrote it.
     */
    private static byte[] referenceZip(@NotNull List<LanguageServerDefinition> lsDefinitions) throws IOException {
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
                String folder = ServerFolderNames.allocateUniqueFolderName(userDefined.getDisplayName(), usedFolderNames);
                writeToZip(folder, TEMPLATE_FILE_NAME, template, zos);
                writeToZip(folder, INITIALIZATION_OPTIONS_FILE_NAME, userDefined.getDefaultInitializationOptionsContent(), zos);
                writeToZip(folder, EXPERIMENTAL_FILE_NAME, userDefined.getDefaultExperimentalContent(), zos);
                writeToZip(folder, SETTINGS_FILE_NAME, userDefined.getDefaultConfigurationContent(), zos);
                writeToZip(folder, SETTINGS_SCHEMA_FILE_NAME, userDefined.getDefaultConfigurationSchemaContent(), zos);
                writeToZip(folder, CLIENT_SETTINGS_FILE_NAME, userDefined.getClientConfigurationContent(), zos);
                writeToZip(folder, INSTALLER_FILE_NAME, userDefined.getInstallerConfigurationContent(), zos);
                writeToZip(folder, WORKSPACE_FOLDER_SETTINGS_FILE_NAME, userDefined.getWorkspaceFolderStrategyConfiguration(), zos);
            }
        }
        return baos.toByteArray();
    }

    private static void writeToZip(@NotNull String folderName, @NotNull String filename, @Nullable String content,
                                   @NotNull ZipOutputStream zos) throws IOException {
        if (StringUtils.isBlank(content)) {
            content = "{}";
        }
        zos.putNextEntry(new ZipEntry(folderName + "/" + filename));
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }

    /**
     * Returns a copy of the given zip without the modification times of its entries, in their local headers and in the
     * central directory, which are the times of the export.
     */
    private static byte[] withoutTimes(byte[] zip) {
        byte[] copy = zip.clone();
        ByteBuffer buffer = ByteBuffer.wrap(copy).order(ByteOrder.LITTLE_ENDIAN);
        int end = copy.length - 22;
        assertEquals("a zip without a comment ends with its end of central directory", 0x06054b50, buffer.getInt(end));
        int entries = Short.toUnsignedInt(buffer.getShort(end + 10));
        int entry = buffer.getInt(end + 16);
        for (int i = 0; i < entries; i++) {
            assertEquals(0x02014b50, buffer.getInt(entry));
            buffer.putInt(entry + 12, 0);
            int localHeader = buffer.getInt(entry + 42);
            assertEquals(0x04034b50, buffer.getInt(localHeader));
            buffer.putInt(localHeader + 10, 0);
            entry += 46 + Short.toUnsignedInt(buffer.getShort(entry + 28)) + Short.toUnsignedInt(buffer.getShort(entry + 30))
                    + Short.toUnsignedInt(buffer.getShort(entry + 32));
        }
        return copy;
    }

    /**
     * Returns the language server which the New Language Server dialog creates from the given template, with the
     * mappings which the registry gives it.
     */
    private static @NotNull UserDefinedLanguageServerDefinition definitionOf(@NotNull LanguageServerTemplate template) {
        var env = template.getEnvData();
        var definition = new UserDefinedLanguageServerDefinition(template.getId() + "-server", template.getId(),
                template.getName(), template.getUrl(), template.getDescription(),
                StringUtils.isNotBlank(template.getProgramArgs()) ? template.getProgramArgs() : "",
                template.getWorkingDir(), env != null ? env.getEnvs() : Map.of(), env == null || env.isPassParentEnvs(),
                template.getConfiguration(), template.isExpandConfiguration(), template.getConfigurationSchema(),
                template.getInitializationOptions(), template.getExperimental(), template.getClientConfiguration(),
                template.getInstallerConfiguration(), template.getWorkspaceFolderConfiguration());
        definition.setTransport(template.getTransport());
        definition.setInputs(template.getInputs());
        register(definition, template.getAllMappings());
        return definition;
    }

    private static @NotNull UserDefinedLanguageServerDefinition definition(@NotNull String name,
                                                                           @Nullable String templateId,
                                                                           @NotNull String command,
                                                                           @Nullable String workingDir) {
        var definition = new UserDefinedLanguageServerDefinition(name + "-id", templateId, name, null, null, command,
                workingDir, Map.of("A", "1"), false, null, true, "", "{\n  \"a\": \"<b>\"\n}", null, " ", "{}", null);
        register(definition, List.of(ServerMappingSettings.createLanguageMappingSettings("TEXT", "plaintext"),
                ServerMappingSettings.createFileTypeMappingSettings("PLAIN_TEXT", "text"),
                ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.foo", "Makefile"), "foo")));
        // And patterns without a language id, which the registry doesn't give, but a caller of the definition may
        var patterns = (ServerFileNamePatternMapping) ServerMappingSettings.toServerMappings(definition.getId(),
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.bar"), null))).get(0);
        definition.registerAssociation(patterns.getFileNameMatchers(), null);
        return definition;
    }

    /**
     * Gives the definition the given mappings, as the registry does: those with a language id.
     */
    private static void register(@NotNull LanguageServerDefinition definition, @NotNull List<ServerMappingSettings> mappings) {
        for (var mapping : ServerMappingSettings.toServerMappings(definition.getId(), mappings)) {
            String languageId = mapping.getLanguageId();
            if (StringUtils.isEmpty(languageId)) {
                continue;
            }
            if (mapping instanceof ServerLanguageMapping language) {
                definition.registerAssociation(language.getLanguage(), languageId);
            } else if (mapping instanceof ServerFileTypeMapping fileType) {
                definition.registerAssociation(fileType.getFileType(), languageId);
            } else if (mapping instanceof ServerFileNamePatternMapping patterns) {
                definition.registerAssociation(patterns.getFileNameMatchers(), languageId);
            }
        }
    }
}
