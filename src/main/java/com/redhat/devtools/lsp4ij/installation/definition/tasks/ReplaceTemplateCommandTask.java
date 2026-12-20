/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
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
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTask;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.logging.Level;

/**
 * Installer task that replaces the command of the template with the given command, as {@code configureServer} does,
 * but only while the server has the command of the template, compared with their path macros expanded: so the check
 * of an installer, which also runs from <i>Check installation</i> in the settings, gives a server created from the
 * template the command of the file that it found, {@code ${check.file}}, and leaves a command that the user or an
 * earlier installation gave the server as it is. When the server has another command, the task leaves it and
 * succeeds. On an OS without a {@code templateCommand}, or without a {@code command}, it never changes the command,
 * and succeeds.
 * <p>
 * It is a task of its own, rather than an option of {@code configureServer}, so that an earlier version of LSP4IJ,
 * which skips a task type it doesn't know, doesn't give the server the command with {@code ${check.file}} unresolved.
 *
 * <pre>
 * "replaceTemplateCommand": {
 *   "name": "Configure clangd server command",
 *   "templateCommand": "clangd",
 *   "command": "\"${check.file}\""
 * }
 * </pre>
 */
public class ReplaceTemplateCommandTask extends ConfigureServerTask {

    private final @Nullable String templateCommand;
    private final @NotNull String command;

    public ReplaceTemplateCommandTask(@Nullable String id,
                                      @Nullable String name,
                                      @Nullable InstallerTask onFail,
                                      @Nullable InstallerTask onSuccess,
                                      @Nullable String templateCommand,
                                      @NotNull String command,
                                      @NotNull ServerInstallerDescriptor serverInstallerDescriptor) {
        super(id, name, onFail, onSuccess, command, serverInstallerDescriptor);
        this.templateCommand = templateCommand;
        this.command = command;
    }

    @Override
    public boolean run(@NotNull InstallerContext context) {
        var commandLineUpdater = context.getCommandLineUpdater();
        String currentCommand = commandLineUpdater != null ? commandLineUpdater.getCommandLine() : null;
        if (templateCommand == null || currentCommand == null || !isTheTemplateCommand(currentCommand, context)) {
            // At INFO, as the line for the log of what the task did
            context.print("Server command kept, since it is not the command of the template '" + templateCommand
                    + "': " + currentCommand, ConsoleViewContentType.NORMAL_OUTPUT, Level.INFO);
            return true;
        }
        if (command.isBlank()) {
            // No command for this OS: replacing the command of the template with it would leave the server without one
            context.print("Server command kept, since the task has no command for this OS: " + currentCommand,
                    ConsoleViewContentType.NORMAL_OUTPUT, Level.INFO);
            return true;
        }
        return super.run(context);
    }

    /**
     * Returns true if the given command of the server is the command of the template. They are compared with their
     * path macros expanded: once the IDE started again, the storage of a server of the IDE gives its command back with
     * {@code $USER_HOME$}, as the template has it, but the {@code templateCommand} of its installer with the path of
     * the user's home (#2775).
     */
    private boolean isTheTemplateCommand(@NotNull String currentCommand, @NotNull InstallerContext context) {
        if (currentCommand.equals(templateCommand)) {
            return true;
        }
        var project = context.getProject();
        return CommandUtils.resolveCommandLine(currentCommand, project)
                .equals(CommandUtils.resolveCommandLine(templateCommand, project));
    }
}
