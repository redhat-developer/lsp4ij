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
package com.redhat.devtools.lsp4ij.templates;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The texts of the shared JSON files change as little as they can.
 */
public class JsonFileTextsTest {

    @Test
    public void mergedValuesKeepThePlaceOfTheirKeysAndNewKeysGoAtTheEnd() {
        var existing = JsonParser.parseString("{\"b\": 1, \"unknown\": [1], \"a\": 2, \"removed\": 3}").getAsJsonObject();
        Map<String, JsonElement> values = new LinkedHashMap<>();
        values.put("new", new JsonPrimitive("n"));
        values.put("a", new JsonPrimitive(20));
        values.put("removed", null);

        var merged = JsonFileTexts.merge(existing, values);

        assertEquals(List.of("b", "unknown", "a", "new"), List.copyOf(merged.keySet()));
        assertEquals(20, merged.get("a").getAsInt());
        assertEquals("the given object doesn't change", 4, existing.size());
    }

    @Test
    public void textsWithTheSameJsonAreTheSame() {
        assertTrue(JsonFileTexts.sameJson("{\"a\": 1, \"b\": [1, 2]}", "{\r\n  \"b\": [1, 2],\r\n  \"a\": 1\r\n}\r\n"));
        assertFalse(JsonFileTexts.sameJson("{\"b\": [1, 2]}", "{\"b\": [2, 1]}"));
        assertFalse(JsonFileTexts.sameJson("<<<<<<< HEAD", "{}"));
        assertTrue(JsonFileTexts.isEmpty(" {\n}\n"));
        assertFalse(JsonFileTexts.isEmpty("[]"));
    }

    @Test
    public void numbersAreTheSameOnlyAsTheSameText() {
        assertFalse("not as doubles", JsonFileTexts.sameJson("{\"a\": 12345678901234567890}", "{\"a\": 12345678901234567891}"));
        assertFalse(JsonFileTexts.sameJson("{\"a\": [1]}", "{\"a\": [1.0]}"));
        assertTrue(JsonFileTexts.sameJson("{\"a\": {\"b\": 1.50, \"c\": null}}", "{\"a\": {\"c\": null, \"b\": 1.50}}"));
        assertFalse(JsonFileTexts.sameJson("{\"a\": 1}", "{\"a\": \"1\"}"));
    }

    @Test
    public void aRewrittenFileKeepsItsIndent() {
        var json = JsonParser.parseString("{\"a\": {\"b\": 1}}");

        assertEquals("\t", JsonFileTexts.indentOf("{\r\n\t\"a\": 1\r\n}"));
        assertEquals("    ", JsonFileTexts.indentOf("{\n    \"a\": {\n        \"b\": 1\n    }\n}"));
        assertEquals("as Gson, for a new file", "  ", JsonFileTexts.indentOf(null));
        assertEquals("  ", JsonFileTexts.indentOf("{\"a\": 1}"));
        assertEquals("{\n\t\"a\": {\n\t\t\"b\": 1\n\t}\n}", JsonFileTexts.toText(json, "\t"));
    }

    @Test
    public void aTextTakesTheLineSeparatorsAndTheFinalNewlineOfTheFile() {
        assertEquals("{\r\n  \"a\": 1\r\n}\r\n", JsonFileTexts.withStyleOf("{\r\n}\r\n", "{\n  \"a\": 1\n}", "\n"));
        assertEquals("{\r\n  \"a\": 1\r\n}", JsonFileTexts.withStyleOf("{\r\n}", "{\n  \"a\": 1\n}\n", "\n"));
        assertEquals("a file of one line has the given separator", "{\r\n}", JsonFileTexts.withStyleOf("{}", "{\n}\n", "\r\n"));
        assertEquals("a new file has a final newline", "{\r\n}\r\n", JsonFileTexts.withStyleOf(null, "{\n}", "\r\n"));
    }
}
