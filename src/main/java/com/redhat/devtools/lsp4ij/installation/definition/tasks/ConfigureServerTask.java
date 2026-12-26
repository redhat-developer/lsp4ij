/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.installation.definition.tasks;

import com.intellij.execution.ui.ConsoleViewContentType;
import com.intellij.openapi.util.text.StringUtil;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTask;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.logging.Level;

/**
 * <pre>
 " "configureServer": {
 *   "name": "Configure jdt-ls server command",
 *   "command": "\"${output.dir}/${output.file.name}\" -configuration \"$USER_HOME$/.cache/jdtls\" -data \"$USER_HOME$/.lsp4ij/lsp/jdt-ls/data/$ProjectLocationHash$\"",
 *   "update": true
 * }
 * </pre>
 * <p>
 * A command with {@code ${check.file}} that no {@code fileExists} task found a file for is an error, and leaves the
 * command of the server as it is. So is one with another property of LSP4IJ which the installer doesn't have, as
 * {@code ${output.dir}} without a download (#2869).
 */
public class ConfigureServerTask extends InstallerTask {

    private static final String CHECK_FILE = "${" + FileExistsTask.CHECK_FILE_PROPERTY + "}";

    private final @NotNull String command;

    public ConfigureServerTask(@Nullable String id,
                               @Nullable String name,
                               @Nullable InstallerTask onFail,
                               @Nullable InstallerTask onSuccess,
                               @NotNull String command,
                               @NotNull ServerInstallerDescriptor serverInstallerDescriptor) {
        super(id, name, onFail, onSuccess, serverInstallerDescriptor);
        this.command = command;
    }

    @Override
    public boolean run(@NotNull InstallerContext context) {
        try {
            String resolvedCommand = context.resolveValues(command);
            if (resolvedCommand.contains(CHECK_FILE)) {
                printCommandError(context, CHECK_FILE + ", but no fileExists task found a file for it");
                return false;
            }
            String property = context.getUnresolvedPropertyOfCommand(command);
            if (property != null) {
                printCommandError(context, property + ", which the installer doesn't have");
                return false;
            }
            // At INFO, as the line for the log of what the task did
            context.print("Start server command=" + resolvedCommand, ConsoleViewContentType.NORMAL_OUTPUT, Level.INFO);
            var commandLineUpdater = context.getCommandLineUpdater();
            if (commandLineUpdater != null) {
                commandLineUpdater.setCommandLine(resolvedCommand);
            }
            context.addInfoMessage("Server command has been updated with '" + resolvedCommand + "'");
            return true;
        } catch (Exception e) {
            context.printError("", e);
            return false;
        }
    }

    private void printCommandError(@NotNull InstallerContext context, @NotNull String what) {
        String error = "The server command '" + command + "' has " + what;
        context.printError(error);
        // The notification shows it as HTML
        context.addErrorMessage(StringUtil.escapeXmlEntities(error));
    }

}
