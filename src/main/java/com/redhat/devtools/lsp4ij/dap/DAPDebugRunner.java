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
package com.redhat.devtools.lsp4ij.dap;

import com.intellij.execution.CantRunException;
import com.intellij.execution.ExecutionException;
import com.intellij.execution.ExecutionResult;
import com.intellij.execution.configurations.RunProfile;
import com.intellij.execution.configurations.RunProfileState;
import com.intellij.execution.configurations.RunnerSettings;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.filters.TextConsoleBuilderFactory;
import com.intellij.execution.runners.AsyncProgramRunner;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.ui.ConsoleViewContentType;
import com.intellij.execution.ui.RunContentDescriptor;
import com.intellij.execution.ui.RunContentManager;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.TransactionGuard;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.xdebugger.*;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPCommandLineState;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationBase;
import com.redhat.devtools.lsp4ij.dap.installation.DebugAdapterServerInstallerBase;
import com.redhat.devtools.lsp4ij.installation.CommandLineUpdater;
import com.redhat.devtools.lsp4ij.installation.InstallerMessageShownException;
import com.redhat.devtools.lsp4ij.installation.ServerInstallationStatus;
import com.redhat.devtools.lsp4ij.installation.ServerInstaller;
import com.redhat.devtools.lsp4ij.installation.ServerInstallerBase;
import com.redhat.devtools.lsp4ij.installation.ServerNotInstalledException;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.concurrency.AsyncPromise;
import org.jetbrains.concurrency.Promise;
import org.jetbrains.concurrency.Promises;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;

/**
 * Debug runner that integrates with Debug Adapter Protocol (DAP).
 * Handles server installation if necessary and launches the debug process.
 */
public class DAPDebugRunner extends AsyncProgramRunner<RunnerSettings> {

    // ID used to associate with the default IntelliJ debug executor
    public static final String DEBUG_EXECUTOR_ID = DefaultDebugExecutor.EXECUTOR_ID;

    // Unique ID for this runner
    private static final String RUNNER_ID = "DAPDebugRunner";

    // Cache for API detection (null = not yet checked, true = new API available, false = old API only)
    private static volatile Boolean useNewDebuggerApi = null;

    // Cached reflection methods for new debugger API (2026.1+) - initialized once for performance
    private static java.lang.reflect.Method newSessionBuilderMethod = null;
    private static java.lang.reflect.Method environmentMethod = null;
    private static java.lang.reflect.Method startSessionMethod = null;
    private static java.lang.reflect.Method getRunContentDescriptorMethod = null;

    @Override
    public @NotNull String getRunnerId() {
        return RUNNER_ID;
    }

    /**
     * Determines whether this runner can handle the given run configuration.
     */
    @Override
    public boolean canRun(@NotNull String executorId, @NotNull RunProfile profile) {
        return profile instanceof DAPRunConfigurationBase<?> dap && dap.canRun(executorId);
    }

    /**
     * Executes the run configuration. If the debugger needs to be installed, it shows
     * a temporary console and performs installation first, then launches the debug session.
     */
    @Override
    protected @NotNull Promise<@Nullable RunContentDescriptor> execute(@NotNull ExecutionEnvironment env,
                                                                       @NotNull RunProfileState state) {
        // The documents are saved before the run, as the program may read their files. Rerun of a session that still
        // runs starts the run once the session has ended, from where saving isn't allowed: the documents are saved,
        // and the run starts, as soon as it is
        if (TransactionGuard.getInstance().isWritingAllowed()) {
            FileDocumentManager.getInstance().saveAllDocuments();
            return executeSaved(env, state);
        }
        var promise = new AsyncPromise<@Nullable RunContentDescriptor>();
        ApplicationManager.getApplication().invokeLater(() -> {
            try {
                FileDocumentManager.getInstance().saveAllDocuments();
                executeSaved(env, state).processed(promise);
            } catch (Throwable e) {
                promise.setError(e);
            }
        }, ModalityState.nonModal(), env.getProject().getDisposed());
        return promise;
    }

    /**
     * Executes the run configuration once the documents are saved. If the debugger needs to be installed, it shows a
     * temporary console and performs installation first, then launches the debug session.
     */
    private @NotNull Promise<@Nullable RunContentDescriptor> executeSaved(@NotNull ExecutionEnvironment env,
                                                                          @NotNull RunProfileState state) {
        final DAPCommandLineState dapState = (DAPCommandLineState) state;
        var serverDefinition = dapState.getServerDescriptor().getServerDefinition();
        final ServerInstaller installer = serverDefinition != null ? serverDefinition.getServerInstaller() : null;

        // If already installed or no installer required, run directly
        if (isInstalled(installer)) {
            try {
                return Promises.resolvedPromise(doExecute(env, dapState));
            } catch (Exception e) {
                return Promises.rejectedPromise(e);
            }
        }

        // Otherwise, install the debugger first
        AsyncPromise<RunContentDescriptor> promise = new AsyncPromise<>();

        // Create a temporary console to show installation progress
        var consoleBuilder = TextConsoleBuilderFactory.getInstance().createBuilder(env.getProject());
        var console = consoleBuilder.getConsole();
        console.print("⏳ Downloading debugger...\n", ConsoleViewContentType.NORMAL_OUTPUT);

        RunContentDescriptor tempDescriptor = new RunContentDescriptor(
                console, null, console.getComponent(), "DAP Debugger (initializing)"
        );
        RunContentManager.getInstance(env.getProject())
                .showRunContent(env.getExecutor(), tempDescriptor);

        // The console is removed once the session starts: the "Installer" tab of the session shows what it printed
        var consoleProvider = DAPInstallerOutput.record(console, env.getProject(), env);
        installer.registerConsoleProvider(consoleProvider);

        // Trigger installation
        checkInstallation(installer, env.getProject())
                .handle((ignored, err) -> {
                    if (err != null) {
                        var cause = err instanceof CompletionException && err.getCause() != null ? err.getCause() : err;
                        ApplicationManager.getApplication().invokeLater(() -> {
                            if (cause instanceof InstallerMessageShownException) {
                                // The installer showed what is missing, as Node.js for vscode-js-debug, in a balloon:
                                // the debug session doesn't start, and no second balloon says it again (#2481)
                                console.print("❌ " + cause.getMessage(), ConsoleViewContentType.ERROR_OUTPUT);
                                promise.setError(withoutBalloon(cause));
                                return;
                            }
                            if (cause instanceof ServerNotInstalledException) {
                                // The user answered Not now to the question of the installer, which installs the debug
                                // adapter into the user's environment outside LSP4IJ: the message says how to install it
                                // (#1958)
                                console.print("❌ " + cause.getMessage(), ConsoleViewContentType.ERROR_OUTPUT);
                                promise.setError(new ExecutionException(cause.getMessage(), cause));
                                return;
                            }
                            if (cause instanceof CancellationException) {
                                // A reset, as a reinstall, or the cancel button of its progress bar, cancelled it
                                console.print("❌ Debugger installation was cancelled", ConsoleViewContentType.ERROR_OUTPUT);
                                promise.setError(new ExecutionException("Debugger installation was cancelled", cause));
                                return;
                            }
                            console.print("❌ Debugger installation failed: " + cause.getMessage(),
                                    ConsoleViewContentType.ERROR_OUTPUT);
                            promise.setError(new ExecutionException("Debugger installation failed", err));
                        });
                        return null;
                    }

                    // Launch the debug session after installation
                    ApplicationManager.getApplication().invokeLater(() -> {
                        try {
                            if (serverDefinition instanceof CommandLineUpdater commandLineUpdater) {
                                dapState.setCommandLine(commandLineUpdater.getCommandLine());
                            }

                            RunContentDescriptor finalDescriptor = doExecute(env, dapState);

                            // Remove temporary initialization console
                            RunContentManager.getInstance(env.getProject())
                                    .removeRunContent(env.getExecutor(), tempDescriptor);

                            promise.setResult(finalDescriptor);
                        } catch (Throwable e) {
                            promise.setError(e);
                        }
                    });
                    return null;
                });

        return promise;
    }

    /**
     * Returns the error with which a debug run ends when the installer of its debug adapter showed what is missing,
     * which IntelliJ doesn't show in a balloon of its own, as it shows the error of a run which failed: the balloon of
     * the installer said it already (#2481).
     *
     * @param cause the error of the installation, which says that the debug adapter isn't installed.
     * @return the error with which the debug run ends.
     */
    static @NotNull ExecutionException withoutBalloon(@NotNull Throwable cause) {
        // Which IntelliJ handles itself, without a balloon, since IntelliJ 2024.2 at least (ExecutionUtil.handleExecutionError)
        var error = new CantRunException.CustomProcessedCantRunException();
        error.initCause(cause);
        return error;
    }

    /**
     * Checks the installation of the debug adapter with the given installer, for the given project of the run
     * configuration: the commands of the installer run in the directory of the project, as those of the installer of a
     * language server, unless the installer gives a {@code workingDir} (#2295). If the user answered Not now when the
     * installer, which installs the debug adapter into the user's environment outside LSP4IJ, asked whether to install
     * it, this debug run, which the user started, asks again (#1958). If the run of the installer stopped at a message
     * which says what is missing, as Node.js for vscode-js-debug, this debug run checks the installation again (#2481).
     *
     * @param installer the installer of the debug adapter.
     * @param project   the project of the run configuration.
     * @return the future of the installation.
     */
    static @NotNull CompletableFuture<ServerInstallationStatus> checkInstallation(@NotNull ServerInstaller installer,
                                                                                @NotNull Project project) {
        if (installer instanceof DebugAdapterServerInstallerBase debugAdapterInstaller
                && !debugAdapterInstaller.isInstallationInProgress()) {
            // Not while an installation waits for the answer to its question, whose commands the project expanded, or
            // runs, also between the answer and its steps: the installer, which the projects share, installs in the
            // project which the user approved it for (#1958)
            debugAdapterInstaller.setProject(project);
        }
        if (installer instanceof ServerInstallerBase installerBase) {
            installerBase.askAgainIfDeclined();
        }
        return installer.checkInstallation();
    }

    /**
     * Returns true if a debug run starts its debug adapter without checking its installation first: the debug adapter
     * has no installer, or its installer says that it is installed. After a failed run of the installer, as when a
     * download failed, the installer says so too, as the debug session of that run started: this debug run then checks
     * the installation again, and runs the installer again if the check fails (#2498).
     *
     * @param installer the installer of the debug adapter, or null if it has none.
     * @return true if the debug run starts its debug adapter without checking its installation first.
     */
    static boolean isInstalled(@Nullable ServerInstaller installer) {
        if (installer instanceof ServerInstallerBase installerBase) {
            installerBase.checkAgainIfRunFailed();
        }
        return installer == null || installer.getStatus() == ServerInstallationStatus.INSTALLED;
    }

    /**
     * Detects which debugger API is available and caches the result along with reflection methods.
     *
     * @return true if new API (2026.1+) is available, false otherwise
     */
    private static boolean isNewDebuggerApiAvailable() {
        if (useNewDebuggerApi == null) {
            synchronized (DAPDebugRunner.class) {
                if (useNewDebuggerApi == null) {
                    try {
                        // Check if newSessionBuilder method exists (2026.1+) and cache all required methods
                        newSessionBuilderMethod = XDebuggerManager.class.getMethod("newSessionBuilder", XDebugProcessStarter.class);

                        // Cache the builder methods by inspecting the return type
                        Class<?> builderClass = newSessionBuilderMethod.getReturnType();
                        environmentMethod = builderClass.getMethod("environment", ExecutionEnvironment.class);
                        startSessionMethod = builderClass.getMethod("startSession");

                        // Cache the result method
                        Class<?> resultClass = startSessionMethod.getReturnType();
                        getRunContentDescriptorMethod = resultClass.getMethod("getRunContentDescriptor");

                        useNewDebuggerApi = true;
                    } catch (NoSuchMethodException e) {
                        useNewDebuggerApi = false;
                    }
                }
            }
        }
        return useNewDebuggerApi;
    }

    /**
     * Launches the actual debug session using the IntelliJ XDebugger infrastructure.
     *
     * Uses cached reflection to support both old and new debugger APIs:
     * - 2026.1+: newSessionBuilder() + XSessionStartedResult (no warnings)
     * - 2024.2-2025.3: startSession() + getRunContentDescriptor() (legacy API)
     *
     * @see <a href="https://blog.jetbrains.com/platform/2026/01/platform-debugger-architecture-redesign-for-remote-development-in-2026-1/">Debugger Architecture Redesign</a>
     */
    private @NotNull RunContentDescriptor doExecute(@NotNull ExecutionEnvironment env, DAPCommandLineState dapState)
            throws ExecutionException {
        XDebuggerManager manager = XDebuggerManager.getInstance(env.getProject());
        XDebugProcessStarter starter = new XDebugProcessStarter() {
            @Override
            public @NotNull XDebugProcess start(@NotNull XDebugSession session) throws ExecutionException {
                ExecutionResult result = dapState.execute(env.getExecutor(), DAPDebugRunner.this);
                boolean debugMode = DEBUG_EXECUTOR_ID.equals(env.getExecutor().getId());
                return new DAPDebugProcess(dapState, session, result, debugMode);
            }
        };

        if (isNewDebuggerApiAvailable()) {
            // Use new API (2026.1+) via cached reflection methods
            try {
                // newSessionBuilder(starter)
                var builder = newSessionBuilderMethod.invoke(manager, starter);
                // .environment(env)
                builder = environmentMethod.invoke(builder, env);
                // .startSession()
                var sessionResult = startSessionMethod.invoke(builder);
                // .getRunContentDescriptor()
                return (RunContentDescriptor) getRunContentDescriptorMethod.invoke(sessionResult);
            } catch (java.lang.reflect.InvocationTargetException e) {
                // Unwrap the reflection wrapper so the real error (ex: "Cannot run program ...") is shown to the user,
                // like with the old API.
                Throwable cause = e.getCause();
                if (cause instanceof ExecutionException executionException) {
                    throw executionException;
                }
                if (cause instanceof RuntimeException runtimeException) {
                    throw runtimeException;
                }
                throw new ExecutionException(cause != null ? cause.getMessage() : e.getMessage(), cause != null ? cause : e);
            } catch (Exception e) {
                throw new ExecutionException("Failed to start debug session using new API", e);
            }
        } else {
            // Use old API for versions < 2026.1
            @SuppressWarnings("deprecation")
            XDebugSession session = manager.startSession(env, starter);
            return session.getRunContentDescriptor();
        }
    }
}
