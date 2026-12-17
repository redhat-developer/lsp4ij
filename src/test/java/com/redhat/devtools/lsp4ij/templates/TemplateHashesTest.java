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

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * What {@code ./gradlew updateTemplateVersions} and the test of the hashes of the templates do (#2589): a template
 * whose values changed fails the test, with a message which names it and the task, and the task sets its
 * {@code lastChanged} and writes its hash, or writes only its hash with {@code -PtemplateChangeNotifies=false}.
 */
public class TemplateHashesTest {

    private static final String GOPLS = """
            {
              "id": "gopls",
              "name": "Go Language Server",
              "lastChanged": "0.31.1",
              "programArgs": {
                "default": "gopls"
              }
            }
            """;

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void aChangedTemplateFailsTheTestWithAMessageWhichNamesItAndTheTask() {
        var problems = TemplateHashes.check(
                List.of(template("lsp/gopls", "sha256:new", "0.31.1"), template("dap/gdb", "sha256:same", "0.31.1")),
                Map.of("lsp/gopls", "sha256:old", "dap/gdb", "sha256:same"));

        assertEquals(1, problems.size());
        assertTrue(problems.get(0), problems.get(0).contains("lsp/gopls"));
        assertTrue(problems.get(0), problems.get(0).contains("./gradlew updateTemplateVersions"));
        assertTrue(problems.get(0), problems.get(0).contains("-PtemplateChangeNotifies=false"));
    }

    @Test
    public void aNewTemplateATemplateWithoutLastChangedAndARemovedOneFailTheTest() {
        var problems = TemplateHashes.check(
                List.of(template("lsp/new", "sha256:new", "0.31.1"), template("lsp/gopls", "sha256:same", null)),
                Map.of("lsp/gopls", "sha256:same", "lsp/removed", "sha256:removed"));

        assertEquals(3, problems.size());
        assertTrue(problems.stream().allMatch(problem -> problem.contains("./gradlew updateTemplateVersions")));
        assertTrue(problems.stream().anyMatch(problem -> problem.contains("lsp/new") && problem.contains("no hash")));
        assertTrue(problems.stream().anyMatch(problem -> problem.contains("lsp/gopls")
                && problem.contains("no lastChanged")));
        assertTrue(problems.stream().anyMatch(problem -> problem.contains("lsp/removed")));
    }

    @Test
    public void theTaskSetsTheLastChangedOfAChangedTemplateAndWritesItsHash() throws IOException {
        Path sources = folder.newFolder("templates").toPath();
        Path gopls = write(sources.resolve("lsp/gopls/template.json"), GOPLS.replace("0.31.1", "0.31.0"));
        Path gdb = write(sources.resolve("dap/gdb/template.json"), GOPLS.replace("gopls", "gdb"));
        Path hashFile = write(folder.getRoot().toPath().resolve("template-hashes.properties"),
                "dap/gdb=sha256:same\nlsp/gopls=sha256:old\nlsp/removed=sha256:removed\n");

        var report = TemplateHashes.update(
                List.of(template("dap/gdb", "sha256:same", "0.31.1"), template("lsp/gopls", "sha256:new", "0.31.0")),
                TemplateHashes.readHashes(hashFile), sources, hashFile, "0.31.2", true);

        assertEquals(GOPLS.replace("0.31.1", "0.31.2"), Files.readString(gopls));
        assertEquals("an unchanged template keeps its lastChanged", GOPLS.replace("gopls", "gdb"),
                Files.readString(gdb));
        assertEquals(new TreeMap<>(Map.of("dap/gdb", "sha256:same", "lsp/gopls", "sha256:new")),
                TemplateHashes.readHashes(hashFile));
        assertEquals(List.of("lsp/gopls: lastChanged 0.31.2, sha256:new", "lsp/removed: removed, as no template has it"),
                report);
    }

    @Test
    public void withoutNotifyingTheTaskWritesOnlyTheHash() throws IOException {
        Path sources = folder.newFolder("templates").toPath();
        Path gopls = write(sources.resolve("lsp/gopls/template.json"), GOPLS);
        Path hashFile = write(folder.getRoot().toPath().resolve("template-hashes.properties"),
                "lsp/gopls=sha256:old\n");

        var report = TemplateHashes.update(List.of(template("lsp/gopls", "sha256:new", "0.31.1")),
                TemplateHashes.readHashes(hashFile), sources, hashFile, "0.31.2", false);

        assertEquals(GOPLS, Files.readString(gopls));
        assertEquals(Map.of("lsp/gopls", "sha256:new"), TemplateHashes.readHashes(hashFile));
        assertEquals(List.of("lsp/gopls: sha256:new, lastChanged stays 0.31.1"), report);
    }

    @Test
    public void aTemplateWithoutLastChangedGetsOneEvenWithoutNotifying() throws IOException {
        Path sources = folder.newFolder("templates").toPath();
        String withoutLastChanged = GOPLS.replace("  \"lastChanged\": \"0.31.1\",\n", "");
        Path gopls = write(sources.resolve("lsp/gopls/template.json"), withoutLastChanged);
        Path hashFile = folder.getRoot().toPath().resolve("template-hashes.properties");

        TemplateHashes.update(List.of(template("lsp/gopls", "sha256:new", null)), Map.of(), sources, hashFile,
                "0.31.1", false);

        assertEquals(GOPLS, Files.readString(gopls));
        assertEquals(Map.of("lsp/gopls", "sha256:new"), TemplateHashes.readHashes(hashFile));
    }

    @Test
    public void lastChangedIsAddedAfterTheNameAsTheFileIsFormatted() {
        String withoutLastChanged = GOPLS.replace("  \"lastChanged\": \"0.31.1\",\n", "");

        assertEquals(GOPLS, TemplateHashes.setLastChanged(withoutLastChanged, "0.31.1"));
        assertEquals("the line separators of the file", GOPLS.replace("\n", "\r\n"),
                TemplateHashes.setLastChanged(withoutLastChanged.replace("\n", "\r\n"), "0.31.1"));
        assertEquals("a file without a final line separator keeps none", GOPLS.stripTrailing(),
                TemplateHashes.setLastChanged(withoutLastChanged.stripTrailing(), "0.31.1"));
        assertEquals("its own indentation", GOPLS.replace("\n  \"", "\n    \""),
                TemplateHashes.setLastChanged(withoutLastChanged.replace("\n  \"", "\n    \""), "0.31.1"));
    }

    @Test
    public void aLastChangedWhichTheFileHasGetsTheVersion() {
        assertEquals(GOPLS.replace("0.31.1", "0.32.0"), TemplateHashes.setLastChanged(GOPLS, "0.32.0"));
    }

    @Test
    public void aFileWhichCanNotBeChangedAsExpectedFails() {
        // The name is its last key, which ends without a comma
        assertThrows(IllegalArgumentException.class, () -> TemplateHashes.setLastChanged(
                "{\n  \"id\": \"gopls\",\n  \"name\": \"Go\"\n}\n", "0.31.1"));
        // A "lastChanged" which isn't its own, but in one of its objects, isn't taken for it
        String nested = "{\n  \"id\": \"gopls\",\n  \"name\": \"Go\",\n  \"x\": {\"lastChanged\": \"1\"}\n}\n";
        assertEquals("{\n  \"id\": \"gopls\",\n  \"name\": \"Go\",\n  \"lastChanged\": \"0.31.1\",\n"
                + "  \"x\": {\"lastChanged\": \"1\"}\n}\n", TemplateHashes.setLastChanged(nested, "0.31.1"));
    }

    @Test
    public void theHashFileIsWrittenInTheOrderOfItsKeysWithLineFeeds() throws IOException {
        Path sources = folder.newFolder("templates").toPath();
        Path hashFile = folder.getRoot().toPath().resolve("template-hashes.properties");
        write(sources.resolve("lsp/b/template.json"), GOPLS);
        write(sources.resolve("dap/a/template.json"), GOPLS);

        TemplateHashes.update(List.of(template("lsp/b", "sha256:b", "0.31.1"), template("dap/a", "sha256:a", "0.31.1")),
                Map.of(), sources, hashFile, "0.31.1", true);

        String text = Files.readString(hashFile);
        assertFalse(text.contains("\r"));
        assertTrue(text, text.endsWith("dap/a=sha256:a\nlsp/b=sha256:b\n"));
        assertTrue(text, text.startsWith("#"));
    }

    private static @NotNull TemplateHashes.HashedTemplate template(@NotNull String key,
                                                                   @NotNull String hash,
                                                                   @Nullable String lastChanged) {
        return new TemplateHashes.HashedTemplate(key, key, hash, lastChanged);
    }

    private static @NotNull Path write(@NotNull Path file, @NotNull String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
        return file;
    }
}
