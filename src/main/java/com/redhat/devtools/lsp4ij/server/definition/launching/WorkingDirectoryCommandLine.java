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
package com.redhat.devtools.lsp4ij.server.definition.launching;

import com.intellij.execution.Platform;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.openapi.util.SystemInfo;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.util.List;

/**
 * A command line whose executable, when it is a name, is looked up as its process starts, in the PATH of the
 * environment that the process gets in its working directory, so that the tool which the directory provides, as with
 * mise or direnv, is the one that starts.
 * <p>
 * Since 2025.1, the platform lets plugins customize the environment of a process for its working directory
 * ({@code CommandLineEnvCustomizer}) when the process starts, but it looks up the executable before that, in the PATH
 * given to the command line only. This command line looks it up again in the environment that the platform has
 * customized for the process, so the customizers run once for each start, and the executable is the one of the
 * environment that the process gets.
 * <p>
 * On Windows, a name without one of the executable extensions of PATHEXT, as {@code gem} or {@code rdbg}, is looked up
 * also without a working directory, with each of those extensions, see
 * {@link CommandUtils#findInWindowsPath(String, String, String)}: Windows adds only {@code .exe} to a name that it looks
 * up, so it doesn't find such a command when it is a {@code .bat} or a {@code .cmd} file. Any other command line without
 * a working directory, or whose executable is a path, starts as the platform starts it.
 */
@ApiStatus.Internal
public class WorkingDirectoryCommandLine extends GeneralCommandLine {

    // The PATH of the environment that the process got as it started, or null before
    private volatile @Nullable String processPath;

    public WorkingDirectoryCommandLine(@NotNull List<String> command) {
        super(command);
    }

    /**
     * Returns the PATH of the environment that the process got as it started, which the platform customizes for its
     * working directory since 2025.1, or, before it started, the PATH of the environment that this command line gives
     * it; or null if the environment has none.
     *
     * @return the PATH of the environment of the process, or null if it has none.
     */
    public @Nullable String getProcessPath() {
        String path = processPath;
        return path != null ? path : CommandUtils.getVariable(getEffectiveEnvironment(), "PATH");
    }

    /**
     * Returns true if the executable is looked up as the process starts: with a working directory, in the environment
     * that the process gets there, and on Windows, also without one, a name without one of the executable extensions
     * of PATHEXT, which Windows doesn't find when it is a {@code .bat} or a {@code .cmd} file (#2475).
     *
     * @param executable           the executable of the command line.
     * @param withWorkingDirectory true if the command line has a working directory.
     * @param windows              true on Windows.
     * @param pathExt              the PATHEXT of the environment, or null for the default executable extensions of
     *                             Windows.
     * @return true if the executable is looked up as the process starts and false otherwise.
     */
    static boolean isLookedUp(@NotNull String executable,
                              boolean withWorkingDirectory,
                              boolean windows,
                              @Nullable String pathExt) {
        return withWorkingDirectory || windows && !CommandUtils.hasWindowsExecutableExtension(executable, pathExt);
    }

    @Override
    protected @NotNull Process createProcess(@NotNull ProcessBuilder processBuilder) throws IOException {
        processPath = CommandUtils.getVariable(processBuilder.environment(), "PATH");
        String name = CommandUtils.getExecutable(this);
        if (name != null && isLookedUp(name, getWorkDirectory() != null, SystemInfo.isWindows,
                CommandUtils.getVariable(processBuilder.environment(), "PATHEXT"))) {
            // The environment of the process, which the platform has customized for its working directory, if it has one
            File executable = CommandUtils.findExecutable(name, processBuilder.environment());
            if (executable != null) {
                setExePath(executable.getPath());
                processBuilder.command(prepareCommandLine(executable.getPath(), getParametersList().getList(),
                        Platform.current()));
            }
        }
        return super.createProcess(processBuilder);
    }
}
