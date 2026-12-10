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
package com.redhat.devtools.lsp4ij.templates;

import com.google.gson.Gson;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.xmlb.XmlSerializer;
import org.jdom.Element;

import java.util.List;

/**
 * A mapping is stored by its fields only: a mapping with a file type name and patterns, as a template declares it, was
 * stored with an extra {@code fileNamePatterns} option from its accessors, whose reading, depending on its place in
 * the XML, dropped the file type name (#2553).
 */
public class ServerMappingSettingsSerializationTest extends BasePlatformTestCase {

    public void testAMappingIsStoredWithoutTheOptionOfItsAccessors() {
        var mapping = fileTypeWithPatterns();

        Element stored = XmlSerializer.serialize(mapping);

        String xml = JDOMUtil.write(stored);
        assertFalse(xml, xml.contains("fileNamePatterns"));
        assertEquals(mapping, XmlSerializer.deserialize(stored, ServerMappingSettings.class));
    }

    public void testAMappingStoredWithTheOptionBeforeItsFileTypeKeepsItsName() throws Exception {
        // As LSP4IJ wrote it before: the option first, then the fileType tag
        assertEquals(fileTypeWithPatterns(), read("""
                <ServerMappingSettings languageId="json">
                  <option name="fileNamePatterns">
                    <list>
                      <option value="*.json" />
                    </list>
                  </option>
                  <fileType>
                    <FileTypeSettings name="JSON">
                      <option name="patterns">
                        <option value="*.json" />
                      </option>
                    </FileTypeSettings>
                  </fileType>
                </ServerMappingSettings>
                """));
    }

    public void testAMappingStoredWithTheOptionAfterItsFileTypeKeepsItsName() throws Exception {
        // As another tool, or a hand, could write it: the option no longer replaces the file type without its name
        assertEquals(fileTypeWithPatterns(), read("""
                <ServerMappingSettings languageId="json">
                  <fileType>
                    <FileTypeSettings name="JSON">
                      <option name="patterns">
                        <option value="*.json" />
                      </option>
                    </FileTypeSettings>
                  </fileType>
                  <option name="fileNamePatterns">
                    <list>
                      <option value="*.json" />
                    </list>
                  </option>
                </ServerMappingSettings>
                """));
    }

    private static ServerMappingSettings fileTypeWithPatterns() {
        // As a template declares it
        var mapping = new Gson().fromJson("""
                {"fileType": {"name": "JSON", "patterns": ["*.json"]}, "languageId": "json"}
                """, ServerMappingSettings.class);
        assertEquals("JSON", mapping.getFileType());
        assertEquals(List.of("*.json"), mapping.getFileNamePatterns());
        return mapping;
    }

    private static ServerMappingSettings read(String xml) throws Exception {
        return XmlSerializer.deserialize(JDOMUtil.load(xml), ServerMappingSettings.class);
    }
}
