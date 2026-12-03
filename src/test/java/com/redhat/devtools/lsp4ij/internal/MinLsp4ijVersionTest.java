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
package com.redhat.devtools.lsp4ij.internal;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * The minimum version of LSP4IJ of a template or an installer (#2090).
 */
public class MinLsp4ijVersionTest {

    private static final String FILE = "This template";

    @Test
    public void testAFileWithoutAMinimumIsReadByEveryVersion() {
        assertNull(MinLsp4ijVersion.check(null, "0.30.3", FILE));
        assertNull(MinLsp4ijVersion.check(null, null, FILE));
    }

    @Test
    public void testAFileWhoseMinimumIsThisVersionOrOlderIsRead() {
        assertNull(MinLsp4ijVersion.check("0.30.3", "0.30.3", FILE));
        assertNull(MinLsp4ijVersion.check("0.30.2", "0.30.3", FILE));
        assertNull(MinLsp4ijVersion.check("0.9.9", "0.30.3", FILE));
        assertNull(MinLsp4ijVersion.check("0.30", "0.30.0", FILE));
        assertNull(MinLsp4ijVersion.check("0.30.0", "0.30", FILE));
    }

    @Test
    public void testAFileWhichNeedsANewerVersionIsRefused() {
        assertEquals("This template needs LSP4IJ 0.31.0 or later, and this is 0.30.2.",
                MinLsp4ijVersion.check("0.31.0", "0.30.2", FILE));
        assertEquals("This template needs LSP4IJ 0.30.10 or later, and this is 0.30.9.",
                MinLsp4ijVersion.check("0.30.10", "0.30.9", FILE));
        assertEquals("This template needs LSP4IJ 1.0 or later, and this is 0.99.0.",
                MinLsp4ijVersion.check("1.0", "0.99.0", FILE));
    }

    @Test
    public void testASnapshotOrANightlyBuildCountsAsTheVersionThatItLeadsTo() {
        assertNull(MinLsp4ijVersion.check("0.31.0", "0.31.0-SNAPSHOT", FILE));
        assertNull(MinLsp4ijVersion.check("0.31.0", "0.31.0-20261201-170138", FILE));
        assertEquals("This template needs LSP4IJ 0.31.1 or later, and this is 0.31.0-SNAPSHOT.",
                MinLsp4ijVersion.check("0.31.1", "0.31.0-SNAPSHOT", FILE));
    }

    @Test
    public void testAMinimumWhichIsNoVersionIsRefused() {
        for (String minimum : new String[]{"latest", "v0.31.0", "0.31.", "", ".31", "{\"version\":\"0.31.0\"}"}) {
            assertEquals(minimum, "This template needs LSP4IJ \"" + minimum + "\", which isn't a version.",
                    MinLsp4ijVersion.check(minimum, "0.30.3", FILE));
        }
    }

    @Test
    public void testAnLsp4ijWhichDoesNotKnowItsVersionReadsTheFileAsBefore() {
        assertNull(MinLsp4ijVersion.check("0.31.0", null, FILE));
        assertNull(MinLsp4ijVersion.check("0.31.0", "unknown", FILE));
    }

    @Test
    public void testTheNumbersOfAVersion() {
        assertArrayEquals(new int[]{0, 30, 3}, MinLsp4ijVersion.parse("0.30.3"));
        assertArrayEquals(new int[]{0, 30, 3}, MinLsp4ijVersion.parse(" 0.30.3-SNAPSHOT "));
        assertArrayEquals(new int[]{1}, MinLsp4ijVersion.parse("1"));
        assertNull(MinLsp4ijVersion.parse("12345678901.0"));
    }

    @Test
    public void testTheMinimumIsReadFromTheJsonOfTheFile() {
        assertEquals("0.31.0", MinLsp4ijVersion.read(json("{\"minLsp4ijVersion\": \"0.31.0\"}")));
        // A number is read as the version that it is written as
        assertEquals("0.31", MinLsp4ijVersion.read(json("{\"minLsp4ijVersion\": 0.31}")));
        assertEquals("{\"version\":\"0.31.0\"}", MinLsp4ijVersion.read(json("{\"minLsp4ijVersion\": {\"version\": \"0.31.0\"}}")));
        assertNull(MinLsp4ijVersion.read(json("{\"minLsp4ijVersion\": null}")));
        assertNull(MinLsp4ijVersion.read(json("{\"name\": \"Test\"}")));
        assertEquals("0.31.0", MinLsp4ijVersion.read("{\"minLsp4ijVersion\": \"0.31.0\"}"));
        assertNull(MinLsp4ijVersion.read("not json {"));
        assertNull(MinLsp4ijVersion.read("[]"));
        assertNull(MinLsp4ijVersion.read((String) null));
    }

    private static JsonObject json(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }
}
