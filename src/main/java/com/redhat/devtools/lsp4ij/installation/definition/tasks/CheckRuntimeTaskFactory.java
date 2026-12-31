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
package com.redhat.devtools.lsp4ij.installation.definition.tasks;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.redhat.devtools.lsp4ij.JSONUtils;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTask;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTaskFactoryBase;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Creates a {@link CheckRuntimeTask} from its JSON (#2502):
 * <pre>
 * "checkRuntime": {
 *   "name": "Check that Node.js runs",
 *   "runtime": "Node.js",
 *   "url": "https://nodejs.org/",
 *   "program": "node",
 *   "command": "\"${runtime.program}\" --version",
 *   "version": ">=22",
 *   "versionManagers": {
 *     "mise": "node",
 *     "asdf": "nodejs"
 *   }
 * }
 * </pre>
 * {@code program}, when given, is the name of the runtime's program, or an array of its names, as
 * {@code ["node", "nodejs"]}: {@code ${runtime.program}} is then the program of the server's command when it is one of
 * them, as the path of a {@code node}, and otherwise the first of them which the PATH of the server finds, or the
 * first name if it finds none. {@code command} is given as for an {@code exec}: a string, an array, or either for each
 * OS. {@code workingDir} and {@code timeout}, in milliseconds, are optional, as for an {@code exec}; without a {@code workingDir}, the
 * command runs where the server starts, in the {@code start} of an installer, and in the directory of the project
 * otherwise. {@code versionManagers} gives the name of the tool for each version manager which can set its version for
 * the project, as asdf names Node.js {@code nodejs} where mise names it {@code node}. {@code version}, which is
 * optional, is the range of the versions which the server supports, as {@code >=22}, {@code >=22 <25} or {@code <25},
 * which only the list of the runtimes compares: a start doesn't (#3007).
 */
public class CheckRuntimeTaskFactory extends InstallerTaskFactoryBase {

    private static final Logger LOGGER = LoggerFactory.getLogger(CheckRuntimeTaskFactory.class);

    private static final String RUNTIME_JSON_PROPERTY = "runtime";
    private static final String URL_JSON_PROPERTY = "url";
    private static final String PROGRAM_JSON_PROPERTY = "program";
    private static final String WORKING_DIR_JSON_PROPERTY = "workingDir";
    private static final String TIMEOUT_JSON_PROPERTY = "timeout";
    private static final String VERSION_MANAGERS_JSON_PROPERTY = "versionManagers";
    private static final String VERSION_JSON_PROPERTY = "version";

    @Override
    protected @NotNull InstallerTask create(@Nullable String id,
                                            @Nullable String name,
                                            @Nullable InstallerTask onFail,
                                            @Nullable InstallerTask onSuccess,
                                            @NotNull JsonObject json,
                                            @NotNull ServerInstallerDescriptor serverInstallerDeclaration) {
        return new CheckRuntimeTask(id, name, onFail, onSuccess,
                JSONUtils.getString(json, RUNTIME_JSON_PROPERTY),
                JSONUtils.getString(json, URL_JSON_PROPERTY),
                getPrograms(json),
                ExecTaskFactory.getCommand(json),
                JSONUtils.getString(json, WORKING_DIR_JSON_PROPERTY),
                JSONUtils.getInteger(json, TIMEOUT_JSON_PROPERTY),
                getVersionManagers(json),
                getVersion(json),
                serverInstallerDeclaration);
    }

    /**
     * Returns the names of the runtime's program: one name, or an array of them. A name which isn't a string, or is
     * blank, is left out, and the log says so, for the author of the installer.
     */
    private static @NotNull List<String> getPrograms(@NotNull JsonObject json) {
        JsonElement program = json.get(PROGRAM_JSON_PROPERTY);
        if (program == null || program.isJsonNull()) {
            return List.of();
        }
        if (program.isJsonArray()) {
            List<String> programs = new ArrayList<>();
            for (JsonElement name : program.getAsJsonArray()) {
                if (isName(name)) {
                    programs.add(name.getAsString());
                } else {
                    LOGGER.warn("A program of a checkRuntime task is no name, and is left out: {}", name);
                }
            }
            return programs;
        }
        if (isName(program)) {
            return List.of(program.getAsString());
        }
        LOGGER.warn("The program of a checkRuntime task is no name, and is left out: {}", program);
        return List.of();
    }

    private static boolean isName(@NotNull JsonElement name) {
        return name.isJsonPrimitive() && name.getAsJsonPrimitive().isString() && !name.getAsString().isBlank();
    }

    /**
     * Returns the range of the versions which the server supports, as it is written, or null if there is none. One
     * which isn't valid stays, so that the list of the runtimes shows it, and the log says so, for the author of the
     * installer.
     */
    private static @Nullable String getVersion(@NotNull JsonObject json) {
        JsonElement version = json.get(VERSION_JSON_PROPERTY);
        if (version == null || version.isJsonNull()) {
            return null;
        }
        String range = version.isJsonPrimitive() ? version.getAsString() : version.toString();
        if (RuntimeVersionRange.parse(range) == null) {
            LOGGER.warn("The version of a checkRuntime task is no range such as '>=22', '>=22 <25' or '<25': {}",
                    version);
        }
        return range;
    }

    private static @NotNull Map<String, String> getVersionManagers(@NotNull JsonObject json) {
        Map<String, String> versionManagers = new LinkedHashMap<>();
        JsonObject managers = JSONUtils.getJsonObject(json, VERSION_MANAGERS_JSON_PROPERTY);
        if (managers != null) {
            for (Map.Entry<String, JsonElement> manager : managers.entrySet()) {
                // A name which no version manager has, as a typo, would turn the action off without a word
                if (Arrays.stream(RuntimeVersionManager.values()).noneMatch(known -> known.getId().equals(manager.getKey()))) {
                    LOGGER.warn("A checkRuntime task names the version manager '{}', which LSP4IJ doesn't know: it knows {}",
                            manager.getKey(), Arrays.stream(RuntimeVersionManager.values()).map(RuntimeVersionManager::getId).toList());
                } else if (isName(manager.getValue())) {
                    versionManagers.put(manager.getKey(), manager.getValue().getAsString());
                } else {
                    LOGGER.warn("A checkRuntime task gives no name of the tool for {}: {}", manager.getKey(), manager.getValue());
                }
            }
        }
        return versionManagers;
    }
}
