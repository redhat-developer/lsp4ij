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

import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.ServerMessageHandler;
import com.redhat.devtools.lsp4ij.installation.ServerInstallerBase;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.server.ServerProcessStart;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

import static com.intellij.openapi.util.text.StringUtil.escapeXmlEntities;

/**
 * The language servers of a project whose runtime is a tool of mise or asdf, as they are before a version of the tool
 * is set for the project (#2973): the ones which run keep the runtime from before until they start again, and the ones
 * which weren't installed show a message which is from before the version. What starts once the version is set has the
 * new version, and isn't among them.
 *
 * @param running      the language servers which run, and whose program is a shim of the version manager.
 * @param notInstalled the language servers whose installation the user declined, with the message which says so.
 */
record LanguageServersOfTool(@NotNull List<Running> running, @NotNull List<NotInstalled> notInstalled) {

    /**
     * A language server which runs.
     *
     * @param start     the start of its process, which tells it from a later one.
     * @param shim      its program.
     * @param directory the directory where it starts, which can have a version of its own below the project.
     * @param program   the file which the shim runs there, or null if no version which is set has it.
     */
    record Running(@NotNull LanguageServerWrapper languageServer,
                   @NotNull ServerProcessStart start,
                   @NotNull CheckRuntimeTask.Shim shim,
                   @NotNull Path directory,
                   @Nullable String program) {

        private @Nullable String programNow() {
            return shim.manager().which(shim.executable(), shim.program(), directory, start.getStartEnvironment());
        }
    }

    /**
     * A language server which isn't installed, its installer, and the message which says that it can't start.
     */
    record NotInstalled(@NotNull ServerInstallerBase installer, @NotNull Notification message) {
    }

    /**
     * Returns the language servers of the given project, as they are now, whose installer is one of the tool. It runs
     * the version manager, so not on the EDT.
     */
    static @NotNull LanguageServersOfTool find(@NotNull CheckRuntimeTask checkRuntime,
                                               @NotNull RuntimeVersionManager manager,
                                               @NotNull Project project,
                                               @NotNull Predicate<ServerInstallerBase> usesTool) {
        List<Running> running = new ArrayList<>();
        List<NotInstalled> notInstalled = new ArrayList<>();
        if (!project.isDisposed()) {
            for (var languageServer : List.copyOf(LanguageServiceAccessor.getInstance(project).getStartedServers())) {
                if (languageServer.isDisposed()
                        || !(languageServer.getClientFeatures().getServerInstaller()
                        instanceof ServerInstallerBase installer)
                        || !usesTool.test(installer)) {
                    continue;
                }
                var start = languageServer.getRunningStart();
                var message = languageServer.getStartError();
                if (start != null) {
                    var server = running(languageServer, start, checkRuntime, manager, project);
                    if (server != null) {
                        running.add(server);
                    }
                } else if (message != null && installer.isInstallationDeclined()) {
                    notInstalled.add(new NotInstalled(installer, message));
                }
            }
        }
        return new LanguageServersOfTool(running, notInstalled);
    }

    /**
     * Returns the given language server with the program which it runs, or null if a version which the given version
     * manager sets for the project doesn't concern it.
     */
    private static @Nullable Running running(@NotNull LanguageServerWrapper languageServer,
                                             @NotNull ServerProcessStart start,
                                             @NotNull CheckRuntimeTask checkRuntime,
                                             @NotNull RuntimeVersionManager manager,
                                             @NotNull Project project) {
        String command = start.getStartCommand();
        var arguments = command != null ? CommandUtils.createCommands(command) : List.<String>of();
        if (arguments.isEmpty()) {
            return null;
        }
        Path directory = directory(start);
        var shim = checkRuntime.findShim(arguments.get(0), directory, project, start.getStartEnvironment());
        if (shim == null || shim.manager() != manager) {
            return null;
        }
        Path startDirectory = directory != null ? directory : shim.projectDir();
        return new Running(languageServer, start, shim, startDirectory, manager.which(shim.executable(),
                shim.program(), startDirectory, start.getStartEnvironment()));
    }

    /**
     * Restarts the language servers which still run as before the given version was set, if their shim runs another
     * program since. One whose program isn't in that version keeps running, as it would stop working, and a
     * notification says so. It runs the version manager, so not on the EDT.
     */
    void restartRunning(@NotNull CheckRuntimeTask.VersionFix fix,
                        @NotNull String runtimeName,
                        @NotNull Project project) {
        // Once for all the instances of a language server
        Set<LanguageServerDefinition> kept = new HashSet<>();
        for (var server : running) {
            if (project.isDisposed()) {
                return;
            }
            String program = server.programNow();
            if (program != null) {
                if (!program.equals(server.program())) {
                    server.languageServer().restartIfRunning(server.start());
                }
            } else if (fix.manager().setsVersion(server.shim().executable(), server.shim().tool(), fix.version(),
                    server.directory(), server.start().getStartEnvironment())
                    && server.languageServer().getRunningStart() == server.start()
                    && kept.add(server.languageServer().getServerDefinition())) {
                notifyKept(server.languageServer().getServerDefinition().getDisplayName(), fix, runtimeName, project);
            }
        }
    }

    private static @Nullable Path directory(@NotNull ServerProcessStart start) {
        String directory = start.getStartDirectory();
        try {
            return directory != null ? Path.of(directory) : null;
        } catch (InvalidPathException e) {
            return null;
        }
    }

    private static void notifyKept(@NotNull String serverName,
                                   @NotNull CheckRuntimeTask.VersionFix fix,
                                   @NotNull String runtimeName,
                                   @NotNull Project project) {
        Notifications.Bus.notify(new Notification(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID,
                escapeXmlEntities(LanguageServerBundle.message("server.installer.version.kept.title",
                        ServerInstallerDescriptor.ServerKind.LANGUAGE_SERVER.describe(serverName, null), runtimeName,
                        fix.version())),
                escapeXmlEntities(LanguageServerBundle.message("server.installer.version.kept.content",
                        serverName, runtimeName, fix.version())),
                NotificationType.INFORMATION), project);
    }
}
