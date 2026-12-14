/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.configurations;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.intellij.execution.RunManager;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.ui.FormBuilder;
import com.redhat.devtools.lsp4ij.dap.settings.ui.DebugAdapterServerPanel;
import com.redhat.devtools.lsp4ij.settings.ui.ServerMappingsPanel;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * The mappings of a DAP run configuration stay as they are when it is reopened and saved. Each mapping is shown in
 * exactly one table of the Mappings tab of a debug adapter, while a mapping with a file type name and patterns was shown
 * in the File type and the File name patterns tables, and so saved twice, at each reopening and saving. The editor of a
 * run configuration no longer shows them (#2556): it keeps the run configuration's own ones as they are.
 */
public class DAPSettingsEditorMappingsTest extends BasePlatformTestCase {

    private static final String UNKNOWN_FILE_TYPE = "AFileTypeWhichIsNotRegistered";

    private static @NotNull List<ServerMappingSettings> allKindsOfMappings() {
        String knownFileType = knownFileType();
        // In the order in which the editor saves them: languages, file types, file name patterns
        return List.of(
                ServerMappingSettings.createLanguageMappingSettings("JAVA", null),
                fileType(knownFileType, List.of("*.txt")),
                fileType(knownFileType, null),
                fileType(UNKNOWN_FILE_TYPE, null),
                fileType(UNKNOWN_FILE_TYPE, List.of("*.unknown")),
                ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.foo", "*.bar"), null));
    }

    public void testReopeningAndSavingKeepsTheMappings() throws Exception {
        var editor = new DAPSettingsEditor(getProject());
        Disposer.register(getTestRootDisposable(), editor);
        var configuration = create();
        configuration.setServerMappings(new ArrayList<>(allKindsOfMappings()));

        for (int round = 1; round <= 3; round++) {
            editor.resetFrom(configuration);
            editor.applyTo(configuration);

            assertEquals("after round " + round, allKindsOfMappings(), configuration.getOptions().resolveServerMappings());
        }
    }

    public void testEachMappingIsShownInExactlyOneTable() {
        var panel = mappingsPanel();

        panel.setMappings(allKindsOfMappings());

        var mappings = allKindsOfMappings();
        assertEquals(mappings.subList(0, 1), panel.getLanguageMappings());
        // A known file type, and an unknown one without patterns, which is shown as unknown rather than lost
        assertEquals(mappings.subList(1, 4), panel.getFileTypeMappings());
        // An unknown file type with patterns is matched by its patterns
        assertEquals(mappings.subList(4, 6), panel.getFileNamePatternMappings());
    }

    public void testTheTemplateMappingsOfAServerAreShownInExactlyOneTable() {
        var panel = mappingsPanel();
        var mappings = allKindsOfMappings();

        // As New Debug Adapter Server gives the language mappings of a template and its file type mappings (#2571)
        panel.setMappings(mappings);

        assertEquals(mappings, panel.getAllMappings());
    }

    public void testAnEditInATableDoesNotChangeTheGivenMapping() {
        var panel = mappingsPanel();
        var mapping = fileType(knownFileType(), List.of("*.txt"));

        panel.setMappings(List.of(mapping));
        panel.getFileTypeMappings().get(0).setLanguageId("edited");

        assertNull(mapping.getLanguageId());
    }

    public void testACopyIsEqualAndSharesNoList() {
        var patterns = new ArrayList<>(List.of("*.txt"));
        var mapping = new ServerMappingSettings();
        mapping.setLanguageId("text");
        mapping.setFileNamePatterns(patterns);

        var copy = mapping.copy();

        assertEquals(mapping, copy);
        assertNotSame(mapping, copy);
        patterns.add("*.text");
        assertEquals(List.of("*.txt"), copy.getFileNamePatterns());
    }

    private static @NotNull String knownFileType() {
        // A file type which the mappings panel finds by its name
        var fileTypeManager = FileTypeManager.getInstance();
        for (var fileType : fileTypeManager.getRegisteredFileTypes()) {
            if (fileTypeManager.findFileTypeByName(fileType.getName()) != null) {
                return fileType.getName();
            }
        }
        throw new AssertionError("no file type is found by its name");
    }

    private static @NotNull ServerMappingSettings fileType(@NotNull String name, @Nullable List<String> patterns) {
        // As a template declares it, as {"fileType": {"name": "Go", "patterns": ["*.go"]}}
        var fileType = new JsonObject();
        fileType.addProperty("name", name);
        if (patterns != null) {
            var array = new JsonArray();
            patterns.forEach(array::add);
            fileType.add("patterns", array);
        }
        var mapping = new JsonObject();
        mapping.add("fileType", fileType);
        return new Gson().fromJson(mapping, ServerMappingSettings.class);
    }

    private @NotNull DAPRunConfiguration create() {
        var factory = DAPConfigurationType.getInstance().getConfigurationFactories()[0];
        return (DAPRunConfiguration) RunManager.getInstance(getProject()).createConfiguration("test", factory).getConfiguration();
    }

    /**
     * Returns the mappings of the settings page of a debug adapter, those of a language server (#2571).
     */
    private @NotNull ServerMappingsPanel mappingsPanel() {
        return new DebugAdapterServerPanel(FormBuilder.createFormBuilder(), null,
                DebugAdapterServerPanel.EditionMode.NEW_USER_DEFINED, getProject()).getMappingsPanel();
    }
}
