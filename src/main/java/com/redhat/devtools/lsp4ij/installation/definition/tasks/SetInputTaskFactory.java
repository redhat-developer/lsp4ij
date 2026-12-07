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

import com.google.gson.JsonObject;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTask;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTaskFactoryBase;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Factory for creating {@link SetInputTask} instances from JSON configuration: each key of the task is the id of an
 * input, and its value the value of the input, by OS and architecture as the {@code command} of a
 * {@code configureServer}, except the keys which every task has.
 *
 * <pre>
 * "setInput": {
 *   "name": "Set the path of the camel-lsp-server JAR",
 *   "installpath": "${output.dir}/${output.file.name}"
 * }
 * </pre>
 */
public class SetInputTaskFactory extends InstallerTaskFactoryBase {

    // The keys of every task, which InstallerTaskFactoryBase reads: they aren't inputs
    private static final Set<String> TASK_JSON_PROPERTIES = Set.of("id", "name", "onFail", "onSuccess");

    @Override
    protected @NotNull InstallerTask create(@Nullable String id,
                                            @Nullable String name,
                                            @Nullable InstallerTask onFail,
                                            @Nullable InstallerTask onSuccess,
                                            @NotNull JsonObject json,
                                            @NotNull ServerInstallerDescriptor serverInstallerDescriptor) {
        Map<String, String> values = new LinkedHashMap<>();
        for (String input : json.keySet()) {
            if (TASK_JSON_PROPERTIES.contains(input)) {
                continue;
            }
            // An input without a value for this OS is left as it is
            String value = getStringFromOs(json, input);
            if (value != null) {
                values.put(input, value);
            }
        }
        return new SetInputTask(id, name, onFail, onSuccess, values, serverInstallerDescriptor);
    }
}
