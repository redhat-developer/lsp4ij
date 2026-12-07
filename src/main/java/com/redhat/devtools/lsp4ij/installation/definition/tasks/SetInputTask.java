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

import com.intellij.execution.ui.ConsoleViewContentType;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTask;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.logging.Level;

/**
 * Installer task that sets inputs of the command of the server, which the command takes as {@code ${input:id}},
 * instead of the whole command as {@code configureServer} does: so the changes which the user made to the command,
 * as an extra argument, stay after a reinstall (#2368). The values take the properties of the installer and of the
 * tasks before it, as {@code ${output.dir}} and {@code ${output.file.name}} of a download.
 * <p>
 * The task fails when the server has no input of an id, as one whose template doesn't declare it, or can't have
 * inputs, as a debug adapter. An input without a value for the OS is left as it is.
 *
 * <pre>
 * "setInput": {
 *   "name": "Set the path of the camel-lsp-server JAR",
 *   "installpath": "${output.dir}/${output.file.name}"
 * }
 * </pre>
 */
public class SetInputTask extends InstallerTask {

    private final @NotNull Map<String, String> values;

    /**
     * Creates the task.
     *
     * @param id                        the id of the task.
     * @param name                      the name of the task.
     * @param onFail                    the task which runs when this one fails.
     * @param onSuccess                 the task which runs when this one succeeds.
     * @param values                    the values of the inputs, by their id, in the order in which they are set.
     * @param serverInstallerDescriptor the installer.
     */
    public SetInputTask(@Nullable String id,
                        @Nullable String name,
                        @Nullable InstallerTask onFail,
                        @Nullable InstallerTask onSuccess,
                        @NotNull Map<String, String> values,
                        @NotNull ServerInstallerDescriptor serverInstallerDescriptor) {
        super(id, name, onFail, onSuccess, serverInstallerDescriptor);
        this.values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    @Override
    public boolean run(@NotNull InstallerContext context) {
        var commandLineUpdater = context.getCommandLineUpdater();
        boolean set = true;
        for (var input : values.entrySet()) {
            String id = input.getKey();
            String value = context.resolveValues(input.getValue());
            if (commandLineUpdater == null || !commandLineUpdater.setInput(id, value)) {
                context.printError("The input '" + id + "' can't be set: the server has no input of that id, or "
                        + "can't have inputs", true);
                set = false;
                continue;
            }
            // At INFO, as the line for the log of what the task did
            context.print("Input " + id + "=" + value, ConsoleViewContentType.NORMAL_OUTPUT, Level.INFO);
            context.addInfoMessage("The input '" + id + "' of the server has been set to '" + value + "'");
        }
        return set;
    }
}
