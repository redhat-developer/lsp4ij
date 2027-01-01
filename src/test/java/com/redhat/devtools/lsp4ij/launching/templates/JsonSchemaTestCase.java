/*******************************************************************************
 * Copyright (c) 2027 Red Hat Inc. and others.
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

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.codeInsight.daemon.impl.HighlightInfo;
import com.intellij.lang.annotation.HighlightSeverity;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.jetbrains.jsonSchema.impl.inspections.JsonSchemaComplianceInspection;
import com.redhat.devtools.lsp4ij.settings.jsonSchema.LSPJsonSchemaProviderFactory;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Base class of the tests of the schemas which LSP4IJ gives to its own JSON files, for completion and validation.
 */
abstract class JsonSchemaTestCase extends BasePlatformTestCase {

    private final @NotNull List<String> schemas;

    /**
     * @param schemas the schemas which the test uses, by their paths in the plugin.
     */
    JsonSchemaTestCase(@NotNull String... schemas) {
        this.schemas = List.of(schemas);
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The files of the IDE can still have the schema of an older build, from another run of the tests. LSP4IJ
        // refreshes it as it is first used, and IntelliJ then restarts the highlighting which uses it, which fails here
        for (String path : schemas) {
            URL url = LSPJsonSchemaProviderFactory.class.getResource(path);
            assertNotNull(path, url);
            var schema = VfsUtil.findFileByURL(url);
            assertNotNull(path, schema);
            schema.refresh(false, false);
        }
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        myFixture.enableInspections(new JsonSchemaComplianceInspection());
    }

    /**
     * Returns the keys which completion offers at the caret, without the quotes which it adds to them.
     */
    protected final @NotNull List<String> completeKeys() {
        myFixture.completeBasic();
        return Objects.requireNonNull(myFixture.getLookupElementStrings()).stream()
                .map(key -> key.replaceAll("^\"|\"$", ""))
                .toList();
    }

    /**
     * Returns the problems which the schema finds in the given file, opened under the given path.
     */
    protected final @NotNull List<String> problemsOf(@NotNull String path, @NotNull String text) {
        var file = myFixture.addFileToProject(path, text);
        myFixture.configureFromExistingVirtualFile(file.getVirtualFile());
        List<String> problems = new ArrayList<>();
        for (HighlightInfo info : myFixture.doHighlighting()) {
            if (info.getSeverity().compareTo(HighlightSeverity.WEAK_WARNING) >= 0 && info.getDescription() != null) {
                problems.add(info.getDescription() + " at "
                        + text.substring(info.getStartOffset(), info.getEndOffset()));
            }
        }
        return problems;
    }

    /**
     * Returns the keys of the JSON which the given class reads, its constants named {@code *_PROPERTY}.
     */
    protected static @NotNull Set<String> jsonProperties(@NotNull Class<?> type) throws IllegalAccessException {
        var keys = new TreeSet<String>();
        for (Field field : type.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) && field.getType() == String.class
                    && field.getName().endsWith("_PROPERTY")) {
                field.setAccessible(true);
                keys.add((String) field.get(null));
            }
        }
        return keys;
    }

    /**
     * Collects the names of the properties of the given part of the schema and of the parts in it, following the
     * references to definitions, but not to the definition of a task, whose keys are those of its own type.
     */
    protected static void collectProperties(@NotNull JsonElement element,
                                          @NotNull JsonObject definitions,
                                          @NotNull Set<String> keys,
                                          @NotNull Set<String> followed) {
        if (element.isJsonArray()) {
            element.getAsJsonArray().forEach(item -> collectProperties(item, definitions, keys, followed));
            return;
        }
        if (!element.isJsonObject()) {
            return;
        }
        var object = element.getAsJsonObject();
        if (object.has("$ref")) {
            String name = object.get("$ref").getAsString().substring("#/definitions/".length());
            if (!name.equals("task") && followed.add(name)) {
                collectProperties(definitions.get(name), definitions, keys, followed);
            }
        }
        if (object.has("properties")) {
            keys.addAll(object.getAsJsonObject("properties").keySet());
        }
        for (var member : object.entrySet()) {
            if (!member.getKey().equals("$ref")) {
                collectProperties(member.getValue(), definitions, keys, followed);
            }
        }
    }

    protected static @NotNull JsonObject readSchema(@NotNull String path) throws IOException {
        try (InputStream schema = LSPJsonSchemaProviderFactory.class.getResourceAsStream(path)) {
            assertNotNull(path, schema);
            return JsonParser.parseString(new String(schema.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }
}
