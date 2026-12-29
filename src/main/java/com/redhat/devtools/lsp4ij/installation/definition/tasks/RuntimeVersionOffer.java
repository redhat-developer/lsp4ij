/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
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
package com.redhat.devtools.lsp4ij.installation.definition.tasks;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.HtmlChunk;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.installation.ServerInstallerBase;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTask;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.function.Supplier;

/**
 * An offer to set the version of a runtime for the project, with mise or asdf, when the program of a server is one of
 * their shims, which fails since the project sets no version (#2865): the server is installed, in a version which isn't
 * set, so that an installation wouldn't help, and would go to another one.
 */
@ApiStatus.Internal
public final class RuntimeVersionOffer {

    private final @NotNull CheckRuntimeTask checkRuntime;
    private final @NotNull String runtime;
    private final @NotNull String program;
    private final @NotNull CheckRuntimeTask.VersionFix fix;
    // Weakly, as the installer, which the projects share, keeps its last question after its answer
    private final @NotNull WeakReference<Project> project;
    private final @NotNull String projectName;
    private final @NotNull ServerInstallerBase installer;
    private final boolean beforeInstall;

    private RuntimeVersionOffer(@NotNull CheckRuntimeTask checkRuntime,
                                @NotNull String runtime,
                                @NotNull String program,
                                @NotNull CheckRuntimeTask.VersionFix fix,
                                @NotNull Project project,
                                @NotNull ServerInstallerBase installer,
                                boolean beforeInstall) {
        this.beforeInstall = beforeInstall;
        this.checkRuntime = checkRuntime;
        this.runtime = runtime;
        this.program = program;
        this.fix = fix;
        this.project = new WeakReference<>(project);
        this.projectName = project.getName();
        this.installer = installer;
    }

    /**
     * Returns the offer for the given program of a server, whose check failed, or null if a version of its runtime
     * wouldn't help: the {@code checkRuntime} of the {@code start} of the installer says which tool of mise and asdf
     * the runtime is. If the server isn't in any version, the offer is for the program which installs it, as
     * {@code gem}, which would install it for another runtime ({@link #isBeforeInstall()}, #2968). It runs the
     * programs, so not on the EDT.
     *
     * @param descriptor  the installer of the server.
     * @param program     the program of the command of the server, or null if it is unknown.
     * @param project     the project, or null for none.
     * @param environment the environment of the server.
     * @param installer   the installer which asks the question: once the version is set, it checks the installation
     *                    again while its question waits, and otherwise the user is told to start the server again.
     * @return the offer, or null.
     */
    public static @Nullable RuntimeVersionOffer find(@Nullable ServerInstallerDescriptor descriptor,
                                                     @Nullable String program,
                                                     @Nullable Project project,
                                                     @NotNull Map<String, String> environment,
                                                     @NotNull ServerInstallerBase installer) {
        if (descriptor == null || program == null || program.isBlank() || project == null) {
            return null;
        }
        for (InstallerTask task = descriptor.getStart(); task != null; task = task.getOnSuccess()) {
            if (task instanceof CheckRuntimeTask checkRuntime && checkRuntime.getRuntime() != null) {
                var fix = checkRuntime.findVersionFixOfUnsetVersion(program, null, project, environment,
                        RuntimeVersionManager.TIMEOUT_MILLIS);
                if (fix != null) {
                    return new RuntimeVersionOffer(checkRuntime, checkRuntime.getRuntime(), program, fix, project,
                            installer, false);
                }
                String installProgram = getInstallProgram(descriptor.getRun(), project);
                fix = installProgram != null
                        ? checkRuntime.findVersionFixBeforeInstall(installProgram, project, environment) : null;
                if (fix != null) {
                    return new RuntimeVersionOffer(checkRuntime, checkRuntime.getRuntime(), installProgram, fix,
                            project, installer, true);
                }
            }
        }
        return null;
    }

    /**
     * Returns the program of the first command which the {@code run} of an installer runs, as {@code gem}, or null if
     * it has none, or if its name depends on the installation.
     */
    private static @Nullable String getInstallProgram(@Nullable InstallerTask run, @NotNull Project project) {
        for (InstallerTask task = run; task != null; task = task.getOnSuccess()) {
            if (task instanceof ExecTask exec) {
                String program = exec.getCommand().isEmpty() ? ""
                        : CommandUtils.resolveCommandLine(exec.getCommand().get(0), project);
                return program.isBlank() || program.contains("${") ? null : program;
            }
        }
        return null;
    }

    /**
     * Returns true if the server isn't installed for any version, so that the version is to set before its
     * installation, and false if it is there, and only a version is missing.
     */
    public boolean isBeforeInstall() {
        return beforeInstall;
    }

    /**
     * Returns the name of the project which this offer sets the version for: the question of a language server, whose
     * installer the projects share, isn't asked in one of them, so that it goes on when that one closes.
     */
    public @NotNull String getProjectName() {
        return projectName;
    }

    /**
     * Returns true if this offer sets the version for the given project, and false for another one, which shares the
     * installer of a debug adapter.
     */
    public boolean isFor(@NotNull Project project) {
        return this.project.get() == project;
    }

    /**
     * Returns the text of the action which sets the version, as {@code Set Ruby 4.0.9 for This Project}.
     */
    public @NotNull String getActionText() {
        return CheckRuntimeTask.getSetVersionText(runtime, fix);
    }

    /**
     * Returns why the program doesn't run, and what the action does, in HTML.
     */
    public @NotNull String getContent() {
        return beforeInstall
                ? LanguageServerBundle.messageHtmlBody("server.installer.version.before.install", program,
                fix.manager().getId(), runtime, HtmlChunk.text(getActionText()).italic(), fix.commandText())
                : CheckRuntimeTask.getUnsetVersionContent(program, runtime, fix);
    }

    /**
     * Returns the message which says that the given server doesn't run in the project, since no version is set.
     */
    public @NotNull String getNotSetMessage(@NotNull String serverName) {
        return LanguageServerBundle.message("server.installer.version.not.set", serverName, fix.manager().getId(),
                runtime, getProjectName());
    }

    /**
     * Returns the message which says that the given server doesn't start, as no version is set, and how to set one.
     */
    public @NotNull String getHowToSetMessage(@NotNull String serverName) {
        return LanguageServerBundle.message("server.installer.version.not.set.how", getNotSetMessage(serverName),
                fix.commandText());
    }

    /**
     * Sets the version for the project, in the background, says how it went, and goes on once it is set.
     */
    public void setVersion() {
        setVersion(() -> installer.isAskingToInstall() ? this::checkAgain : null);
    }

    private void checkAgain() {
        var project = this.project.get();
        if (!installer.checkAgainIfAsking() && project != null) {
            // Not now came since the version is set
            ApplicationManager.getApplication()
                    .executeOnPooledThread(() -> installer.checkAgainAfterVersionSet(project));
        }
    }

    /**
     * Sets the version for the project, in the background, says how it went, and runs the given runnable once it is
     * set, as when the question doesn't wait anymore.
     */
    public void setVersion(@NotNull Runnable startAgain) {
        setVersion(() -> startAgain);
    }

    private void setVersion(@NotNull Supplier<@Nullable Runnable> whenSet) {
        var project = this.project.get();
        if (project == null || project.isDisposed()) {
            CheckRuntimeTask.goOn(whenSet);
            return;
        }
        new Task.Backgroundable(project, getActionText(), false) {
            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                checkRuntime.setUnsetVersion(fix, runtime, program, whenSet, project, installer);
            }
        }.queue();
    }
}
