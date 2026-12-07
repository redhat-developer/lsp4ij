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
package com.redhat.devtools.lsp4ij.client;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests {@link SettingsHelper#mergeSettings(JsonElement, JsonElement)}, which merges the configuration of a project
 * over the configuration of all projects (#2305).
 */
public class SettingsHelper_mergeSettingsTest {

    @Test
    void testObjectsAreMergedKeyByKeyAtEveryLevel() {
        JsonElement merged = SettingsHelper.mergeSettings(
                json("{'server': {'mode': 'debug', 'log': {'level': 'info', 'file': 'a.log'}}, 'other': 1}"),
                json("{'server': {'mode': 'release', 'log': {'level': 'warn'}, 'port': 2}, 'added': true}"));

        assertEquals(json("{'server': {'mode': 'release', 'log': {'level': 'warn', 'file': 'a.log'}, 'port': 2},"
                + " 'other': 1, 'added': true}"), merged);
    }

    @Test
    void testAnArrayReplacesTheArrayItMeets() {
        JsonElement merged = SettingsHelper.mergeSettings(
                json("{'paths': ['a', 'b'], 'nested': {'list': [{'x': 1}, {'y': 2}]}}"),
                json("{'paths': ['c'], 'nested': {'list': [{'z': 3}]}}"));

        assertEquals(json("{'paths': ['c'], 'nested': {'list': [{'z': 3}]}}"), merged);
    }

    @Test
    void testNullReplacesTheValueItMeets() {
        JsonElement merged = SettingsHelper.mergeSettings(
                json("{'server': {'mode': 'debug'}, 'paths': ['a'], 'name': 'x'}"),
                json("{'server': null, 'paths': null, 'name': null}"));

        assertEquals(json("{'server': null, 'paths': null, 'name': null}"), merged);
        assertSame(JsonNull.INSTANCE, merged.getAsJsonObject().get("server"));
    }

    @Test
    void testAValueOfAnotherKindReplacesTheValueItMeets() {
        assertEquals(json("{'a': {'b': 1}, 'c': 'text', 'd': [1]}"), SettingsHelper.mergeSettings(
                json("{'a': 1, 'c': {'e': 2}, 'd': {'f': 3}}"),
                json("{'a': {'b': 1}, 'c': 'text', 'd': [1]}")));
        // At the top too: only two objects are merged
        assertEquals(json("['a']"), SettingsHelper.mergeSettings(json("{'a': 1}"), json("['a']")));
        assertEquals(json("{'a': 1}"), SettingsHelper.mergeSettings(json("['a']"), json("{'a': 1}")));
        assertEquals(JsonNull.INSTANCE, SettingsHelper.mergeSettings(json("{'a': 1}"), JsonNull.INSTANCE));
    }

    @Test
    void testOnlyOneSideIsReturnedAsACopy() {
        JsonElement settings = json("{'a': {'b': 1}, 'c': [1]}");
        JsonElement before = settings.deepCopy();

        for (JsonElement merged : new JsonElement[]{SettingsHelper.mergeSettings(settings, null),
                SettingsHelper.mergeSettings(null, settings)}) {
            assertEquals(before, merged);
            assertNotSame(settings, merged);
            // The caller owns the result: a change of it doesn't reach the settings it comes from
            merged.getAsJsonObject().getAsJsonObject("a").addProperty("b", 2);
            merged.getAsJsonObject().getAsJsonArray("c").add(2);
            assertEquals(before, settings);
        }
        assertNull(SettingsHelper.mergeSettings(null, null));
    }

    @Test
    void testTheSettingsMergedAreLeftUnchanged() {
        JsonElement base = json("{'server': {'mode': 'debug', 'paths': ['a'], 'log': {'level': 'info'}}, 'keep': {'x': 1}}");
        JsonElement override = json("{'server': {'mode': 'release', 'paths': ['b'], 'log': {'file': 'a.log'}}, 'new': {'y': [2]}}");
        JsonElement baseBefore = base.deepCopy();
        JsonElement overrideBefore = override.deepCopy();

        JsonElement merged = SettingsHelper.mergeSettings(base, override);
        assertEquals(baseBefore, base);
        assertEquals(overrideBefore, override);

        // The result shares no object or array with them: a change of it doesn't reach them
        var server = merged.getAsJsonObject().getAsJsonObject("server");
        server.addProperty("mode", "changed");
        server.getAsJsonArray("paths").add("changed");
        server.getAsJsonObject("log").addProperty("level", "changed");
        merged.getAsJsonObject().getAsJsonObject("keep").addProperty("x", "changed");
        merged.getAsJsonObject().getAsJsonObject("new").getAsJsonArray("y").add("changed");
        assertEquals(baseBefore, base);
        assertEquals(overrideBefore, override);
    }

    @Test
    void testDottedKeysExpandedOnBothSidesAreMergedAsObjects() {
        JsonElement merged = SettingsHelper.mergeSettings(
                SettingsHelper.parseJson("{\"server.log.level\": \"info\", \"server.mode\": \"debug\"}", true),
                SettingsHelper.parseJson("{\"server.log.file\": \"a.log\", \"server.mode\": \"release\"}", true));

        assertEquals(json("{'server': {'log': {'level': 'info', 'file': 'a.log'}, 'mode': 'release'}}"), merged);
    }

    @Test
    void testADottedKeyExpandedOverridesTheNestedKeyOfTheOtherSide() {
        JsonElement merged = SettingsHelper.mergeSettings(
                SettingsHelper.parseJson("{\"server\": {\"mode\": \"debug\", \"port\": 1}}", true),
                SettingsHelper.parseJson("{\"server.mode\": \"release\"}", true));

        assertEquals(json("{'server': {'mode': 'release', 'port': 1}}"), merged);
        assertEquals(new JsonPrimitive("release"),
                merged.getAsJsonObject().getAsJsonObject("server").get("mode"));
    }

    @Test
    void testAnEmptyObjectUnderADottedKeyReplacesAValueOfAnotherKind() {
        JsonElement merged = SettingsHelper.mergeSettings(
                SettingsHelper.parseJson("{\"server\": {\"options\": [\"default\"]}}", true),
                SettingsHelper.parseJson("{\"server.options\": {}, \"server.mode\": \"release\"}", true));

        assertEquals(json("{'server': {'options': {}, 'mode': 'release'}}"), merged);
    }

    @Test
    void testDottedKeysNotExpandedAreKeysOfTheirOwn() {
        JsonElement merged = SettingsHelper.mergeSettings(
                SettingsHelper.parseJson("{\"server\": {\"mode\": \"debug\"}}", false),
                SettingsHelper.parseJson("{\"server.mode\": \"release\"}", false));

        assertEquals(json("{'server': {'mode': 'debug'}, 'server.mode': 'release'}"), merged);
        assertTrue(merged.getAsJsonObject().has("server.mode"));
    }

    private static JsonElement json(String content) {
        return JsonParser.parseString(content);
    }
}
