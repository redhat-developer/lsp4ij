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

import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTask;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What a {@code checkRuntime} of a server finds, for the list of the runtimes (#3007). It says it without a message,
 * and changes nothing.
 *
 * @param runtime       the name of the runtime, as {@code Node.js}.
 * @param state         whether the server can use it.
 * @param version       its version, or null if it isn't known.
 * @param path          the full path of its program, or null if none is found.
 * @param shimOf        the version manager whose shim the program is, as {@code mise}, or null if it is no shim.
 * @param shimTarget    the program which the shim runs, or null if it is no shim, or if the version manager
 *                      doesn't say it.
 * @param neededVersion the {@code version} of the {@code checkRuntime}, as {@code >=25}, or null if it gives none.
 * @param problem       why the runtime can't be used or checked, or null.
 * @param downloadable  whether LSP4IJ offers to download one which the server can use (#3017).
 */
@ApiStatus.Internal
public record RuntimeLookup(@NotNull String runtime,
                            @NotNull State state,
                            @Nullable String version,
                            @Nullable Path path,
                            @Nullable String shimOf,
                            @Nullable String shimTarget,
                            @Nullable String neededVersion,
                            @Nullable String problem,
                            boolean downloadable) {

    /**
     * A runtime which LSP4IJ doesn't offer to download.
     */
    public RuntimeLookup(@NotNull String runtime,
                         @NotNull State state,
                         @Nullable String version,
                         @Nullable Path path,
                         @Nullable String shimOf,
                         @Nullable String shimTarget,
                         @Nullable String neededVersion,
                         @Nullable String problem) {
        this(runtime, state, version, path, shimOf, shimTarget, neededVersion, problem, false);
    }

    /**
     * Returns this runtime with the given text after its problem.
     */
    @NotNull RuntimeLookup withProblem(@NotNull String text) {
        return new RuntimeLookup(runtime, state, version, path, shimOf, shimTarget, neededVersion,
                problem != null ? problem + "\n" + text : text, downloadable);
    }

    /**
     * Returns this runtime as one which LSP4IJ offers to download (#3017).
     */
    @NotNull RuntimeLookup asDownloadable() {
        return new RuntimeLookup(runtime, state, version, path, shimOf, shimTarget, neededVersion, problem, true);
    }

    /**
     * Whether a server can use a runtime.
     */
    public enum State {
        /** It runs, and no range says that the server doesn't support its version. */
        FOUND,
        /** The PATH of the server doesn't find it. */
        MISSING,
        /** Its program is there, but fails, as a shim without a version for the project. */
        DOES_NOT_RUN,
        TOO_OLD,
        TOO_NEW,
        /** The installer doesn't say how to run it, or gives a range which is none. */
        NOT_CHECKED
    }

    /**
     * What the servers of one list found, so that a program which several of them run in the same directory and
     * environment runs once.
     */
    public static final class Cache {
        final Map<Run, Result> results = new HashMap<>();
    }

    /**
     * How a runtime is run.
     */
    record Run(@NotNull List<String> command, @NotNull Path directory, @NotNull Map<String, String> environment) {
    }

    /**
     * What running a runtime gives.
     */
    record Result(@NotNull ExecTask.Outcome outcome,
                  @Nullable Path path,
                  @Nullable String shimOf,
                  @Nullable String shimTarget) {
    }

    /**
     * Looks up the runtimes which the {@code start} of the given installer checks. It runs them, so not on the EDT. The
     * ones which only an {@code onFail} checks aren't among them: a server which starts without it doesn't need them.
     *
     * @param installer      the installer of the server.
     * @param context        the context of a start of the server.
     * @param cache          what the other servers of the list found.
     * @param checkedAtStart true if the installer is the one of the server, and false if it is the current one of its
     *                       template, as its own has no check, so that the server can't use the Node.js of LSP4IJ
     *                       (#3017).
     * @return the runtimes.
     */
    public static @NotNull List<RuntimeLookup> of(@NotNull ServerInstallerDescriptor installer,
                                                  @NotNull InstallerContext context,
                                                  @NotNull Cache cache,
                                                  boolean checkedAtStart) {
        List<RuntimeLookup> runtimes = new ArrayList<>();
        for (InstallerTask task = installer.getStart(); task != null; task = task.getOnSuccess()) {
            if (task instanceof CheckRuntimeTask checkRuntime) {
                runtimes.add(checkRuntime.lookUp(context, cache, checkedAtStart));
            }
        }
        return runtimes;
    }

    /**
     * Returns true if the {@code start} of the given installer checks a runtime, which {@link #of} would look up.
     */
    public static boolean isDeclaredBy(@NotNull ServerInstallerDescriptor installer) {
        for (InstallerTask task = installer.getStart(); task != null; task = task.getOnSuccess()) {
            if (task instanceof CheckRuntimeTask) {
                return true;
            }
        }
        return false;
    }
}
