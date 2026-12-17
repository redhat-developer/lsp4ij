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

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateBase;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateManager;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateBase;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The hashes of the values of the templates of LSP4IJ, which {@code src/test/resources/templates/template-hashes.properties}
 * keeps, and their {@code lastChanged}, the release of the last change of their values which their users should get
 * (#2589).
 * <p>
 * The test of the build fails when the values of a template have another hash than the file has, so that whoever
 * changes a template runs {@code ./gradlew updateTemplateVersions}: it sets the {@code lastChanged} of each changed
 * {@code template.json} to the version of LSP4IJ, so that the servers created from the template are offered the
 * update, and writes the new hashes. With {@code -PtemplateChangeNotifies=false} it writes the hashes only, for a change
 * which the users needn't get, as a fixed typo, or a file which is only formatted anew. The hash is the one which
 * {@link ServerTemplateBase#computeHash()} computes at run time: a change of a field which a server doesn't take from
 * its template, as its command or its name, doesn't count, nor do the line separators of a file, but any other change
 * of the text of a value does, as the files of the configuration, of the installer and of the debug configurations are
 * hashed as they are written. Only the mappings are hashed as LSP4IJ writes them, whatever their formatting in the
 * file.
 */
final class TemplateHashes {

    /**
     * Set to {@code true} by {@code updateTemplateVersions}, which writes the hashes instead of failing.
     */
    static final String UPDATE_PROPERTY = "lsp4ij.templates.update";
    /**
     * The release which {@code updateTemplateVersions} writes as {@code lastChanged}: the version of LSP4IJ without
     * {@code -SNAPSHOT}.
     */
    static final String VERSION_PROPERTY = "lsp4ij.templates.version";
    /**
     * Set to {@code false} by {@code -PtemplateChangeNotifies=false}, which writes the hashes only.
     */
    static final String NOTIFIES_PROPERTY = "lsp4ij.templates.notifies";
    /**
     * The file in which {@code updateTemplateVersions} lists what it changed, which the task shows.
     */
    static final String REPORT_PROPERTY = "lsp4ij.templates.report";

    static final String HASHES_RESOURCE = "/templates/template-hashes.properties";
    static final String UPDATE_TASK = "./gradlew updateTemplateVersions";

    private static final String HEADER = """
            # The hash of the values of each template of LSP4IJ, which ServerTemplateBase.computeHash() computes (#2589).
            # BundledTemplateHashesTest fails when the values of a template have another hash: run
            #   ./gradlew updateTemplateVersions
            # which sets the lastChanged of each changed template.json to this version of LSP4IJ, so that the servers
            # created from the template are offered the update, and writes the new hashes here. Add
            # -PtemplateChangeNotifies=false to write the hashes only, for a change which the users needn't get.
            """;

    // The top-level "lastChanged" of a template.json, whose value is a string
    private static final Pattern LAST_CHANGED = Pattern.compile(
            "(\"" + ServerTemplate.LAST_CHANGED_JSON_PROPERTY + "\"\\s*:\\s*)\"[^\"]*\"");

    private TemplateHashes() {
    }

    /**
     * A template, with the hash of its values.
     *
     * @param key         the kind of the template and its id, as {@code lsp/gopls}, its key in the file of hashes.
     * @param folder      the kind of the template and the name of its folder, as {@code lsp/gopls}.
     * @param hash        the hash of its values.
     * @param lastChanged its {@code lastChanged}, or null if it has none.
     */
    record HashedTemplate(@NotNull String key,
                          @NotNull String folder,
                          @NotNull String hash,
                          @Nullable String lastChanged) {
    }

    /**
     * Reads the templates of the given folders of language server templates and of debug adapter templates, as LSP4IJ
     * reads them, with those which only show in the dev mode, and returns them with the hashes of their values, in the
     * order of their keys.
     *
     * @param languageServers the folder of the language server templates, as {@code templates/lsp}.
     * @param debugAdapters   the folder of the debug adapter templates, as {@code templates/dap}.
     * @return the templates.
     * @throws IOException if a template can't be read.
     */
    static @NotNull List<HashedTemplate> read(@NotNull VirtualFile languageServers,
                                              @NotNull VirtualFile debugAdapters) throws IOException {
        List<HashedTemplate> templates = new ArrayList<>();
        for (VirtualFile folder : languageServers.getChildren()) {
            if (folder.isDirectory()) {
                var template = LanguageServerTemplateManager.getInstance().importServerTemplate(folder);
                if (template == null) {
                    throw new IOException("The template in " + folder.getPath() + " can't be read");
                }
                templates.add(hashed("lsp", folder, template, LanguageServerTemplateBase.of(template)));
            }
        }
        for (VirtualFile folder : debugAdapters.getChildren()) {
            if (folder.isDirectory()) {
                // It logs why it can't read a template, and returns null
                var template = DAPTemplateManager.getInstance().importServerTemplate(folder);
                if (template == null) {
                    throw new IOException("The template in " + folder.getPath() + " can't be read");
                }
                templates.add(hashed("dap", folder, template, DAPTemplateBase.of(template)));
            }
        }
        templates.sort(Comparator.comparing(HashedTemplate::key));
        return templates;
    }

    private static @NotNull HashedTemplate hashed(@NotNull String kind,
                                                  @NotNull VirtualFile folder,
                                                  @NotNull ServerTemplate template,
                                                  @NotNull ServerTemplateBase base) {
        return new HashedTemplate(kind + "/" + template.getId(), kind + "/" + folder.getName(), base.computeHash(),
                template.getLastChanged());
    }

    /**
     * Returns what is wrong with the given templates and hashes, a message for each, which names the template and the
     * task which sets it right: a template whose values have another hash than the file has, or which it lacks, a
     * template without {@code lastChanged}, and a hash of a template which no longer exists.
     *
     * @param templates the templates.
     * @param hashes    the hashes of the file, by their keys.
     * @return the problems, none if the file has the hash of each template.
     */
    static @NotNull List<String> check(@NotNull List<HashedTemplate> templates, @NotNull Map<String, String> hashes) {
        List<String> problems = new ArrayList<>();
        Map<String, String> left = new TreeMap<>(hashes);
        for (var template : templates) {
            String hash = left.remove(template.key());
            if (hash == null) {
                problems.add("The template " + template.key() + " has no hash in " + HASHES_RESOURCE + ": run "
                        + UPDATE_TASK);
            } else if (!hash.equals(template.hash())) {
                problems.add("The values of the template " + template.key() + " changed: run " + UPDATE_TASK
                        + ", which sets its lastChanged, so that the servers created from it are offered the update,"
                        + " or add -PtemplateChangeNotifies=false for a change which their users needn't get");
            }
            if (template.lastChanged() == null || template.lastChanged().isBlank()) {
                problems.add("The template " + template.key() + " has no lastChanged: run " + UPDATE_TASK);
            }
        }
        left.keySet().forEach(key -> problems.add(HASHES_RESOURCE + " has a hash of " + key
                + ", which no template has: run " + UPDATE_TASK));
        return problems;
    }

    /**
     * Sets the given templates and hashes right, as {@code updateTemplateVersions} does: for each template whose values
     * have another hash than the file has, or which it lacks, sets the {@code lastChanged} of its {@code template.json}
     * to the given version, unless the change doesn't notify, and writes the new hashes. A template without
     * {@code lastChanged} gets one in any case.
     *
     * @param templates the templates.
     * @param hashes    the hashes of the file, by their keys.
     * @param sources   the folder of the sources of the templates, as {@code src/main/resources/templates}, with a
     *                  folder for each kind.
     * @param hashFile  the file of the hashes, which is written.
     * @param version   the release to write as {@code lastChanged}.
     * @param notifies  false to write the hashes only.
     * @return what it changed, a line for each template.
     * @throws IOException if a file can't be read or written.
     */
    static @NotNull List<String> update(@NotNull List<HashedTemplate> templates,
                                        @NotNull Map<String, String> hashes,
                                        @NotNull Path sources,
                                        @NotNull Path hashFile,
                                        @NotNull String version,
                                        boolean notifies) throws IOException {
        List<String> report = new ArrayList<>();
        Map<String, String> updated = new TreeMap<>();
        for (var template : templates) {
            updated.put(template.key(), template.hash());
            boolean changed = !template.hash().equals(hashes.get(template.key()));
            boolean withoutLastChanged = template.lastChanged() == null || template.lastChanged().isBlank();
            if ((changed && notifies) || withoutLastChanged) {
                Path templateJson = sources.resolve(template.folder()).resolve(ServerTemplate.TEMPLATE_FILE_NAME);
                String json = Files.readString(templateJson, StandardCharsets.UTF_8);
                String withVersion = setLastChanged(json, version);
                if (!withVersion.equals(json)) {
                    Files.writeString(templateJson, withVersion, StandardCharsets.UTF_8);
                }
                report.add(template.key() + ": lastChanged " + version + ", " + template.hash());
            } else if (changed) {
                report.add(template.key() + ": " + template.hash() + ", lastChanged stays " + template.lastChanged());
            }
        }
        hashes.keySet().stream()
                .filter(key -> !updated.containsKey(key))
                .forEach(key -> report.add(key + ": removed, as no template has it"));
        if (!updated.equals(new TreeMap<>(hashes)) || !Files.exists(hashFile)) {
            writeHashes(hashFile, updated);
        }
        return report;
    }

    /**
     * Returns the given text of a {@code template.json} with the given version as its {@code lastChanged}, formatted as
     * the file is: a {@code lastChanged} which it has gets the version, and otherwise a line with it is added after the
     * line of the {@code name}, indented as that line, with the line separators of the file.
     *
     * @param json    the text of a {@code template.json}.
     * @param version the version.
     * @return the text with the version as its {@code lastChanged}.
     * @throws IllegalArgumentException if the text isn't that of a {@code template.json} which this can change.
     */
    static @NotNull String setLastChanged(@NotNull String json, @NotNull String version) {
        JsonObject original = JsonParser.parseString(json).getAsJsonObject();
        String result;
        Matcher matcher = LAST_CHANGED.matcher(json);
        if (original.has(ServerTemplate.LAST_CHANGED_JSON_PROPERTY) && matcher.find()) {
            result = json.substring(0, matcher.start()) + matcher.group(1) + "\"" + version + "\""
                    + json.substring(matcher.end());
        } else {
            String separator = json.contains("\r\n") ? "\r\n" : "\n";
            // The keys of the template are on the lines which have the indentation of its first key, as "id"
            Matcher firstKey = Pattern.compile("^([ \\t]*)\"", Pattern.MULTILINE).matcher(json);
            if (!firstKey.find()) {
                throw new IllegalArgumentException("A template.json without a key on a line of its own");
            }
            String indentation = firstKey.group(1);
            Matcher name = Pattern.compile("^" + Pattern.quote(indentation) + "\""
                    + ServerTemplate.NAME_JSON_PROPERTY + "\"\\s*:.*,[ \\t]*$", Pattern.MULTILINE).matcher(json);
            if (!name.find()) {
                throw new IllegalArgumentException("A template.json without a \"name\" followed by another key");
            }
            int lineEnd = name.end();
            result = json.substring(0, lineEnd) + separator + indentation + "\""
                    + ServerTemplate.LAST_CHANGED_JSON_PROPERTY + "\": \"" + version + "\","
                    + json.substring(lineEnd);
        }
        // The same template, with the version: what the expressions above didn't expect fails here
        JsonObject expected = original.deepCopy();
        expected.addProperty(ServerTemplate.LAST_CHANGED_JSON_PROPERTY, version);
        JsonElement actual = JsonParser.parseString(result);
        if (!expected.equals(actual)) {
            throw new IllegalArgumentException("The lastChanged of the template.json can't be set: " + result);
        }
        return result;
    }

    /**
     * Reads the hashes of the given text of the file of hashes, by their keys.
     *
     * @param reader the text of the file of hashes.
     * @return the hashes, by their keys.
     * @throws IOException if it can't be read.
     */
    static @NotNull Map<String, String> readHashes(@NotNull Reader reader) throws IOException {
        Properties properties = new Properties();
        properties.load(reader);
        Map<String, String> hashes = new TreeMap<>();
        properties.forEach((key, value) -> hashes.put(key.toString(), value.toString()));
        return hashes;
    }

    /**
     * Reads the hashes of the given file of hashes, none if it doesn't exist.
     *
     * @param hashFile the file of hashes.
     * @return the hashes, by their keys.
     * @throws IOException if it can't be read.
     */
    static @NotNull Map<String, String> readHashes(@NotNull Path hashFile) throws IOException {
        if (!Files.exists(hashFile)) {
            return new TreeMap<>();
        }
        return readHashes(new StringReader(Files.readString(hashFile, StandardCharsets.UTF_8)));
    }

    /**
     * Writes the given hashes in the order of their keys, after a header which says how to update them, with
     * {@code \n} as the line separator on every OS, as git keeps the files of the repository.
     */
    private static void writeHashes(@NotNull Path hashFile, @NotNull Map<String, String> hashes) throws IOException {
        StringBuilder text = new StringBuilder(HEADER);
        new TreeMap<>(hashes).forEach((key, hash) -> text.append(key).append('=').append(hash).append('\n'));
        Files.createDirectories(hashFile.getParent());
        Files.writeString(hashFile, text.toString(), StandardCharsets.UTF_8);
    }
}
