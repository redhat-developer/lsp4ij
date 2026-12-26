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

import com.google.gson.JsonParser;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * The three-way merge of a value of a server with the value of its template, against the value of its base, which the
 * template had when the server took it (#2589): a JSON value key by key, at every level, and any other value whole.
 */
public class TemplateMergeTest {

    @Test
    public void aKeyWhichTheTemplateAddsIsAdded() {
        assertMerged("{\"a\": 1, \"own\": true, \"b\": 2}",
                "{\"a\": 1, \"own\": true}",
                "{\"a\": 1}",
                "{\"a\": 1, \"b\": 2}");
    }

    @Test
    public void aKeyWhichTheUserDeletedStaysDeleted() {
        // Even when the template changed it since
        assertMerged("{\"a\": 1}",
                "{\"a\": 1}",
                "{\"a\": 1, \"b\": 2}",
                "{\"a\": 1, \"b\": 2}");
    }

    @Test
    public void aKeyWhichTheTemplateDeletesIsDeletedUnlessTheUserChangedIt() {
        assertMerged("{\"a\": 1}",
                "{\"a\": 1, \"b\": 2}",
                "{\"a\": 1, \"b\": 2}",
                "{\"a\": 1}");
        assertConflict("{\"a\": 1, \"b\": 3}",
                "{\"a\": 1, \"b\": 2}",
                "{\"a\": 1}");
    }

    @Test
    public void aKeyWhichOnlyTheTemplateChangedTakesTheTemplatesValue() {
        assertMerged("{\"a\": 2, \"b\": \"own\"}",
                "{\"a\": 1, \"b\": \"own\"}",
                "{\"a\": 1, \"b\": \"base\"}",
                "{\"a\": 2, \"b\": \"base\"}");
    }

    @Test
    public void aKeyWhichBothChangedTheSameWayIsNoConflict() {
        assertMerged("{\"a\": 2}",
                "{\"a\": 2}",
                "{\"a\": 1}",
                "{\"a\": 2}");
    }

    @Test
    public void aKeyWhichBothChangedDifferentlyIsAConflict() {
        assertConflict("{\"a\": 3}",
                "{\"a\": 1}",
                "{\"a\": 2}");
    }

    @Test
    public void objectsAreMergedAtEveryLevel() {
        assertMerged("{\"server\": {\"lint\": false, \"format\": true}}",
                "{\"server\": {\"lint\": false}}",
                "{\"server\": {\"lint\": true}}",
                "{\"server\": {\"lint\": true, \"format\": true}}");
        assertConflict("{\"server\": {\"lint\": false}}",
                "{\"server\": {\"lint\": true}}",
                "{\"server\": {\"lint\": \"warn\"}}");
    }

    @Test
    public void anArrayIsMergedWhole() {
        assertMerged("{\"args\": [\"--stdio\", \"--log\"]}",
                "{\"args\": [\"--stdio\"]}",
                "{\"args\": [\"--stdio\"]}",
                "{\"args\": [\"--stdio\", \"--log\"]}");
        assertConflict("{\"args\": [\"--stdio\", \"--own\"]}",
                "{\"args\": [\"--stdio\"]}",
                "{\"args\": [\"--stdio\", \"--log\"]}");
    }

    @Test
    public void aValueWhichTheServerOrTheTemplateDoesNotHaveIsMergedAsEmpty() {
        // The template added a value which the server and the base didn't have
        assertMerged("{\"trace\": true}", "", "", "{\"trace\": true}");
        // The user emptied a value which the template didn't change
        assertEquals("", TemplateMerge.merge("", "{\"trace\": true}", "{\"trace\": true}", true).value());
    }

    @Test
    public void howTheJsonIsFormattedIsNoChange() {
        var result = TemplateMerge.merge("{\n  \"a\": 1\n}", "{\"a\":1}", "{ \"a\" : 1 }", true);

        assertFalse(result.conflict());
        assertEquals("the server's own text", "{\n  \"a\": 1\n}", result.value());
    }

    @Test
    public void aKeyWhoseValueIsNullIsKept() {
        var result = TemplateMerge.merge("{\"x\": null, \"own\": true}", "{\"x\": null}",
                "{\"x\": null, \"new\": true}", true);

        assertFalse(result.conflict());
        assertEquals(JsonParser.parseString("{\"x\": null, \"own\": true, \"new\": true}"),
                JsonParser.parseString(result.value()));
        assertTrue(result.value(), result.value().contains("\"x\": null"));
        String suggested = TemplateMerge.withMissingKeys("{\"own\": true}", "{\"x\": null, \"own\": false}");
        assertTrue(suggested, suggested.contains("\"x\": null"));
        // A value which is null as a whole is still an empty value
        assertTrue(TemplateMerge.isSame("null", "", true));
        assertEquals("{\"trace\": true}", TemplateMerge.merge("null", "", "{\"trace\": true}", true).value());
    }

    @Test
    public void aValueWhichCanBeSavedIsValidJsonOrEmpty() {
        assertTrue(TemplateMerge.isValidJson("{\"a\": 1}"));
        assertTrue("an empty value deletes the value", TemplateMerge.isValidJson(""));
        assertTrue(TemplateMerge.isValidJson("{}"));
        assertFalse(TemplateMerge.isValidJson("{"));
        assertFalse(TemplateMerge.isValidJson("{\"a\": }"));
    }

    @Test
    public void anEmptyObjectIsTheSameAsAnEmptyValue() {
        // As the configuration {} of a server whose template has none
        assertTrue(TemplateMerge.isSame("", "{}", true));
        assertTrue(TemplateMerge.isSame(" \n", "{ }", true));
        assertFalse("not for a value which isn't JSON", TemplateMerge.isSame("", "{}", false));
        assertFalse("not inside an object", TemplateMerge.isSame("{\"a\": {}}", "{}", true));

        var result = TemplateMerge.merge("{}", "", "", true);
        assertFalse(result.conflict());
        assertEquals("the server keeps its text", "{}", result.value());
        assertEquals("{}", TemplateMerge.merge("{}", "{}", "", true).value());
        assertEquals("{\"trace\": true}", TemplateMerge.merge("{}", "", "{\"trace\": true}", true).value());
        assertEquals("{}", TemplateMerge.withMissingKeys("{}", ""));

        var value = new TemplateValue("configuration", "Configuration", true, false, "{}", null, "");
        assertTrue(value.isSameAsTemplate());
        assertFalse(value.isChangedByTemplate());
    }

    @Test
    public void aValueWhichIsNotJsonIsMergedWhole() {
        assertEquals("own", TemplateMerge.merge("own", "base", "base", false).value());
        assertEquals("template", TemplateMerge.merge("base", "base", "template", false).value());
        assertEquals("same", TemplateMerge.merge("same", "base", "same", false).value());
        assertTrue(TemplateMerge.merge("own", "base", "template", false).conflict());
        // As JSON which the user broke: it is merged as a text
        assertTrue(TemplateMerge.merge("{\"a\": ", "{\"a\": 1}", "{\"a\": 2}", true).conflict());
        assertEquals("{\"a\": ", TemplateMerge.merge("{\"a\": ", "{\"a\": 1}", "{\"a\": 1}", true).value());
    }

    @Test
    public void theLineSeparatorsAreNoChange() {
        var result = TemplateMerge.merge("line 1\r\nline 2", "line 1\nline 2", "line 1\nline 2\nline 3", false);

        assertFalse(result.conflict());
        assertEquals("line 1\nline 2\nline 3", result.value());
        assertTrue(TemplateMerge.isSame("a\r\nb", "a\nb", false));
    }

    @Test
    public void theKeysOfTheTemplateWhichAServerLacksAreAddedAtEveryLevel() {
        String suggested = TemplateMerge.withMissingKeys(
                "{\"server\": {\"lint\": false}, \"own\": 1}",
                "{\"server\": {\"lint\": true, \"format\": true}, \"trace\": \"off\"}");

        assertEquals(JsonParser.parseString(
                        "{\"server\": {\"lint\": false, \"format\": true}, \"own\": 1, \"trace\": \"off\"}"),
                JsonParser.parseString(suggested));
        assertEquals("a server without a value gets the template's", "{\"trace\": true}",
                TemplateMerge.withMissingKeys("", "{\"trace\": true}"));
        assertEquals("a server which has every key keeps its text", "{\"a\": 1, \"b\": 2}",
                TemplateMerge.withMissingKeys("{\"a\": 1, \"b\": 2}", "{\"b\": 3}"));
    }

    /**
     * The JSON of an installer is a tree of steps, of which only the first of each onSuccess runs: the keys of the
     * template's steps, added to those of the server, would keep its old command, and add steps which never run
     * (#2894).
     */
    @Test
    public void aServerWithoutABaseIsSuggestedTheWholeInstallerOfTheTemplate() {
        String server = "{\"run\": {\"exec\": {\"command\": \"npm install foo\", \"onSuccess\": "
                + "{\"configureServer\": {}}}}}";
        String template = "{\"run\": {\"exec\": {\"command\": \"npm init -y\", \"onSuccess\": "
                + "{\"exec\": {\"command\": \"npm install foo@2\", \"onSuccess\": {\"configureServer\": {}}}}}}}";

        var added = installer(server, null, template);
        assertEquals(template, added.getTemplateOrSuggestion());
        assertTrue(added.isChangedByTemplate());
        assertFalse(added.isSameAsTemplate());
        assertEquals("a server without an installer gets the template's", template,
                installer("", null, template).getTemplateOrSuggestion());

        String own = "{\"run\": {\"exec\": {\"command\": \"npm install foo@1\", \"onSuccess\": "
                + "{\"configureServer\": {}}}}}";
        assertEquals("an installer which has every key may differ by the user's own values", own,
                installer(own, null, server).getTemplateOrSuggestion());
        assertFalse(installer(own, null, server).isChangedByTemplate());
        assertEquals("a template without an installer", server, installer(server, null, "").getTemplateOrSuggestion());
        assertEquals("a server with a base is merged with the template", server,
                installer(own, own, server).getTemplateOrSuggestion());
    }

    private static @NotNull TemplateValue installer(@NotNull String server,
                                                    @Nullable String base,
                                                    @NotNull String template) {
        return new TemplateValue("installer", "Installer", true, true, server, base, template);
    }

    private static void assertMerged(@NotNull String expected,
                                     @NotNull String server,
                                     @NotNull String base,
                                     @NotNull String template) {
        var result = TemplateMerge.merge(server, base, template, true);
        assertFalse(result.conflict());
        assertEquals(JsonParser.parseString(expected), JsonParser.parseString(result.value()));
    }

    private static void assertConflict(@NotNull String server, @NotNull String base, @NotNull String template) {
        var result = TemplateMerge.merge(server, base, template, true);
        assertTrue(result.conflict());
        assertNull(result.value());
    }
}
