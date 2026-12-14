/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.settings.ui;

import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.xmlb.XmlSerializer;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * Editing a cell of a mapping table, which commits its value whether it changed or not, keeps the hidden half of a
 * mapping with a file type name and patterns, which is one row (#2626), unless the value changed.
 */
public class ServerMappingTableCellEditTest extends BasePlatformTestCase {

    public void testCommittingTheSameFileTypeKeepsThePatternsOfTheRow() throws Exception {
        var panel = new FileTypeServerMappingTablePanel(true, true);
        var mapping = fileType(PlainTextFileType.INSTANCE.getName(), "*.txt");
        panel.refresh(List.of(mapping.copy()));

        panel.getTable().getListTableModel().setValueAt(PlainTextFileType.INSTANCE.getName(), 0, 0);

        assertEquals(List.of(mapping), panel.getServerMappings());
    }

    public void testCommittingTheSamePatternsKeepsTheFileTypeNameOfTheRow() throws Exception {
        var panel = new FileNamePatternServerMappingTablePanel(true, true);
        var mapping = fileType("Not installed", "*.notinstalled");
        panel.refresh(List.of(mapping.copy()));

        panel.getTable().getListTableModel().setValueAt("*.notinstalled", 0, 0);

        assertEquals(List.of(mapping), panel.getServerMappings());
    }

    public void testAnotherFileTypeReplacesTheFileTypeOfTheRow() throws Exception {
        var panel = new FileTypeServerMappingTablePanel(true, true);
        panel.refresh(List.of(fileType(PlainTextFileType.INSTANCE.getName(), "*.txt")));

        panel.getTable().getListTableModel().setValueAt("XML", 0, 0);

        assertEquals("XML", panel.getServerMappings().get(0).getFileType());
    }

    /**
     * Returns a mapping with a file type name and patterns, as a settings file written by hand has it.
     */
    private static @NotNull ServerMappingSettings fileType(@NotNull String name, @NotNull String pattern)
            throws Exception {
        var mapping = XmlSerializer.deserialize(JDOMUtil.load("""
                <ServerMappingSettings>
                  <fileType>
                    <FileTypeSettings name="%s">
                      <option name="patterns">
                        <option value="%s" />
                      </option>
                    </FileTypeSettings>
                  </fileType>
                </ServerMappingSettings>""".formatted(name, pattern)), ServerMappingSettings.class);
        assertEquals(List.of(pattern), mapping.getFileNamePatterns());
        return mapping;
    }
}
