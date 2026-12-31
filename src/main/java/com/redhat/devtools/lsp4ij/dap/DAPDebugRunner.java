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
import com.intellij.execution.RunCanceledByUserException;
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.execution.configurations.RunProfile;
import com.intellij.execution.configurations.RunProfileState;
import com.intellij.execution.configurations.RunnerSettings;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.filters.TextConsoleBuilderFactory;
import com.intellij.execution.process.BaseProcessHandler;
import com.intellij.execution.runners.AsyncProgramRunner;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.runners.ExecutionUtil;
import com.intellij.execution.ui.ConsoleView;
import com.intellij.execution.ui.ConsoleViewContentType;
import com.intellij.execution.ui.RunContentDescriptor;
import com.intellij.execution.ui.RunContentManager;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.TransactionGuard;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.xdebugger.*;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPCommandLineState;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationBase;
import com.redhat.devtools.lsp4ij.dap.descriptors.DefaultDebugAdapterDescriptor;
import com.redhat.devtools.lsp4ij.dap.installation.DebugAdapterServerInstallerBase;
import com.redhat.devtools.lsp4ij.dap.installation.DeclarativeDebugAdapterServerInstaller;
import com.redhat.devtools.lsp4ij.installation.CommandLineUpdater;
import com.redhat.devtools.lsp4ij.installation.InstallQuestion;
import com.redhat.devtools.lsp4ij.installation.InstallerMessageShownException;
import com.redhat.devtools.lsp4ij.installation.ServerInstallationStatus;
import com.redhat.devtools.lsp4ij.installation.ServerInstaller;
import com.redhat.devtools.lsp4ij.installation.ServerInstallerBase;
import com.redhat.devtools.lsp4ij.installation.ServerNotInstalledException;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.RuntimeVersionOffer;
import java.util.LinkedHashMap;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;
import org.jetbrains.concurrency.AsyncPromise;
import org.jetbrains.concurrency.Promise;
import org.jetbrains.concurrency.Promises;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Debug runner that integrates with Debug Adapter Protocol (DAP).
 * Handles server installation if necessary and launches the debug process.
 */
public class DAPDebugRunner extends AsyncProgramRunner<RunnerSettings> {

    private static final Logger LOGGER = LoggerFactory.getLogger(DAPDebugRunner.class);

    // ID used to associate with the default IntelliJ debug executor
    public static final String DEBUG_EXECUTOR_ID = DefaultDebugExecutor.EXECUTOR_ID;

    // Unique ID for this runner
    private static final String RUNNER_ID = "DAPDebugRunner";

    // The runs which ended as the installer of their debug adapter asked whether to install it, and which start again
    // once it is installed, unless a run of their configuration started meanwhile (#2866)
    private static final Set<ExecutionEnvironment> RESTARTS_AFTER_INSTALL = ConcurrentHashMap.newKeySet();

    // The runs which started their configuration again once its debug adapter was installed, after they ended at the
    // question of its installer: the next run of their configuration goes on as they would have, had they waited for
    // the installation (#2866)
    private static final Set<ExecutionEnvironment> CONTINUES_AFTER_INSTALL = ConcurrentHashMap.newKeySet();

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
        // This run starts the debug session itself: an earlier run of its configuration which ended at the question of
        // the installer doesn't start it again once the debug adapter is installed (#2866)
        RESTARTS_AFTER_INSTALL.removeIf(earlier -> isSameConfiguration(earlier, env));
        // The run which a run that ended at the question starts once the debug adapter is installed starts the debug
        // session as that run would have, had it waited: not after a check of the installation again, as when the run
        // of the installer reported a failure, which would ask again if the check failed (#2866)
        boolean continuesInstallation = CONTINUES_AFTER_INSTALL.removeIf(earlier -> isSameConfiguration(earlier, env));
        // The environment of a rerun, and the copy which a run again copies, may still have the command which the start
        // check of an earlier run checked: this run starts the current command, unless it checks its start too (#2607)
        env.putUserData(DefaultDebugAdapterDescriptor.CHECKED_COMMAND, null);
        env.putUserData(DefaultDebugAdapterDescriptor.CHECKED_ENV_DATA, null);
        env.putUserData(DefaultDebugAdapterDescriptor.CHECKED_TRANSPORT, null);
        var serverDefinition = dapState.getServerDescriptor().getServerDefinition();
        final ServerInstaller installer = serverDefinition != null ? serverDefinition.getServerInstaller() : null;

        // If already installed or no installer required, run directly
        if (continuesInstallation ? isInstalledNow(installer) : isInstalled(installer)) {
            if (installer instanceof ServerInstallerBase installerBase && checksStart(installerBase, dapState)) {
                return checkStartAndExecute(env, dapState, installerBase, null);
            }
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
        var installation = checkInstallation(installer, env.getProject());
        // Whether the installer asked whether to install the debug adapter, and whether this run ended as it asked, on
        // the EDT (#2866)
        var asked = new AtomicBoolean();
        var endedAtQuestion = new AtomicBoolean();
        // The offer of the question to set the version of the runtime
        var versionOffer = new AtomicReference<@Nullable RuntimeVersionOffer>();
        if (installer instanceof ServerInstallerBase installerBase) {
            onQuestion(installerBase, installation, env.getProject(), question -> {
                asked.set(true);
                var offer = question != null ? question.versionOffer() : null;
                // Not the one for another project, whose debug run asked first
                versionOffer.set(offer != null && offer.isFor(env.getProject()) && !offer.isBeforeInstall()
                        ? offer : null);
            }, () -> {
                if (!promise.isDone()) {
                    endedAtQuestion.set(true);
                    endAtQuestion(env, dapState, installerBase, installation, versionOffer.get(), console, promise);
                }
            });
        }
        installation
                .handle((ignored, err) -> {
                    if (err != null) {
                        var cause = err instanceof CompletionException && err.getCause() != null ? err.getCause() : err;
                        ApplicationManager.getApplication().invokeLater(() -> {
                            if (endedAtQuestion.get()) {
                                endedAfterQuestion(env, console, cause);
                                return;
                            }
                            if (cause instanceof ServerNotInstalledException && asked.get()
                                    && installer instanceof ServerInstallerBase installerBase) {
                                // Not now came before this run ended at the question: it ends as it does after Not now
                                // which comes after, without a balloon, and with the link which asks again (#2866)
                                endAtQuestion(env, dapState, installerBase, installation, versionOffer.get(),
                                        console, promise);
                                endedAfterQuestion(env, console, cause);
                                return;
                            }
                            if (cause instanceof InstallerMessageShownException) {
                                // The installer showed what is missing, as a tool that the debug adapter needs, in a
                                // balloon: the debug session doesn't start, and no second balloon says it again (#2481)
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
                        if (endedAtQuestion.get()) {
                            // As below, for the run which starts again (#2556)
                            if (serverDefinition instanceof CommandLineUpdater commandLineUpdater) {
                                dapState.updateOwnCommandLine(commandLineUpdater.getCommandLine());
                            }
                            installedAfterQuestion(env, tempDescriptor);
                            return;
                        }
                        try {
                            // The run configuration uses the command of its debug adapter, which the installation may
                            // have updated, unless it has its own one, which is then replaced by the debug adapter's
                            // command (#2556)
                            if (serverDefinition instanceof CommandLineUpdater commandLineUpdater) {
                                dapState.updateOwnCommandLine(commandLineUpdater.getCommandLine());
                            }
                            if (installer instanceof ServerInstallerBase installerBase && checksStart(installerBase, dapState)) {
                                checkStartAndExecute(env, dapState, installerBase, tempDescriptor).processed(promise);
                                return;
                            }

                            RunContentDescriptor finalDescriptor = doExecute(env, dapState);

                            // Remove temporary initialization console
                            RunContentManager.getInstance(env.getProject())
                                    .removeRunContent(env.getExecutor(), tempDescriptor);

                            promise.setResult(finalDescriptor);
                        } catch (Throwable e) {
                            removeFailedInitializationConsole(env, tempDescriptor);
                            promise.setError(e);
                        }
                    });
                    return null;
                });

        return promise;
    }

    /**
     * Gives {@code whenAsked} the question once the given installation asks whether to install the debug adapter,
     * before this run hears of the end of the installation, as after Not now, and then runs {@code atQuestion} on the
     * event dispatch thread. Unless the user answered meanwhile: the debug run then waits for the installation, as
     * without a question, or ends as after Not now. The question is null if it was taken back as it was asked. A
     * question which goes meanwhile, as the user changed the settings, whose check then asks again if it fails (#2924),
     * has the run wait for the next one.
     */
    private static void onQuestion(@NotNull ServerInstallerBase installer,
                                   @NotNull CompletableFuture<ServerInstallationStatus> installation,
                                   @NotNull Project project,
                                   @NotNull Consumer<@Nullable InstallQuestion> whenAsked,
                                   @NotNull Runnable atQuestion) {
        installer.whenAsking(installation).thenAccept(question -> {
            whenAsked.accept(question);
            ApplicationManager.getApplication().invokeLater(() -> {
                if (installer.isAsking(question)) {
                    atQuestion.run();
                } else if (!installation.isDone()) {
                    onQuestion(installer, installation, project, whenAsked, atQuestion);
                }
            }, project.getDisposed());
        });
    }

    /**
     * Ends the given debug run, whose debug adapter isn't installed, as its installer asks the user whether to install
     * it, rather than let it wait for the answer with the Run button spinning, and without a Stop button (#2866): its
     * console says why, with a link which installs the debug adapter as Install in the notification of the question
     * does, and the configuration starts again once the debug adapter is installed. After Not now, the link starts the
     * configuration again, which asks again.
     */
    private static void endAtQuestion(@NotNull ExecutionEnvironment env,
                                      @NotNull DAPCommandLineState dapState,
                                      @NotNull ServerInstallerBase installer,
                                      @NotNull CompletableFuture<ServerInstallationStatus> installation,
                                      @Nullable RuntimeVersionOffer versionOffer,
                                      @NotNull ConsoleView console,
                                      @NotNull AsyncPromise<RunContentDescriptor> promise) {
        String serverName = dapState.getServerName() != null ? dapState.getServerName() : env.getRunProfile().getName();
        String message = versionOffer != null
                ? DAPBundle.message("dap.installer.question.version.not.set", versionOffer.getNotSetMessage(serverName))
                : DAPBundle.message("dap.installer.question.asked", serverName);
        console.print("❌ " + message + " ", ConsoleViewContentType.ERROR_OUTPUT);
        if (versionOffer != null) {
            // The check runs again once the version is set, and its end starts the configuration again (#2865)
            console.printHyperlink(versionOffer.getActionText(), project -> {
                if (installation.isDone()) {
                    // After Not now, no question waits anymore
                    versionOffer.setVersion(() -> ExecutionUtil.restart(env));
                } else {
                    versionOffer.setVersion();
                }
            });
            console.print(" ", ConsoleViewContentType.NORMAL_OUTPUT);
        }
        console.printHyperlink(DAPBundle.message("dap.installer.question.install"), project -> {
            if (installation.isDone()) {
                // Not now, or installed meanwhile: a new run, which asks again, or starts the debug session
                ExecutionUtil.restart(env);
            } else {
                // While the question waits for its answer. While the installation runs, its end starts the
                // configuration again, unless a run of it started meanwhile, or the installation fails
                installer.installIfAsking();
            }
        });
        console.print("\n", ConsoleViewContentType.NORMAL_OUTPUT);
        RESTARTS_AFTER_INSTALL.add(env);
        promise.setError(withoutBalloon(new ServerNotInstalledException(message)));
    }

    /**
     * Starts the configuration of a debug run which ended at the question of the installer again, once Install in the
     * question installed the debug adapter, unless a run of the configuration started meanwhile, which then starts the
     * debug session itself (#2866). The console of the installation goes: the {@code Installer} tab of the debug
     * session shows what it printed.
     */
    private static void installedAfterQuestion(@NotNull ExecutionEnvironment env,
                                               @NotNull RunContentDescriptor tempDescriptor) {
        boolean restart = RESTARTS_AFTER_INSTALL.remove(env);
        if (env.getProject().isDisposed()) {
            return;
        }
        RunContentManager.getInstance(env.getProject()).removeRunContent(env.getExecutor(), tempDescriptor);
        if (restart) {
            CONTINUES_AFTER_INSTALL.add(env);
            ExecutionUtil.restart(env);
        }
    }

    /**
     * Says in the console of a debug run which ended at the question of the installer how the installation ended
     * without installing the debug adapter (#2866). After Not now, the console says already that the debug session
     * doesn't start, and no balloon says it again; a failure of the installation which the user approved shows the
     * balloon of a failed debug run, as when the run waited for it.
     */
    private static void endedAfterQuestion(@NotNull ExecutionEnvironment env,
                                           @NotNull ConsoleView console,
                                           @NotNull Throwable cause) {
        RESTARTS_AFTER_INSTALL.remove(env);
        if (cause instanceof InstallerMessageShownException) {
            // The installer showed what is missing in a balloon (#2481)
            console.print("❌ " + cause.getMessage() + "\n", ConsoleViewContentType.ERROR_OUTPUT);
            return;
        }
        if (cause instanceof ServerNotInstalledException) {
            // Not now
            return;
        }
        if (cause instanceof CancellationException) {
            console.print("❌ Debugger installation was cancelled\n", ConsoleViewContentType.ERROR_OUTPUT);
            return;
        }
        console.print("❌ Debugger installation failed: " + cause.getMessage() + "\n",
                ConsoleViewContentType.ERROR_OUTPUT);
        if (!env.getProject().isDisposed()) {
            ExecutionUtil.handleExecutionError(env, new ExecutionException("Debugger installation failed", cause));
        }
    }

    /**
     * Returns true if the given debug run, which ended at the question of the installer, starts again once the debug
     * adapter is installed: not once a run of its configuration started since (#2866).
     *
     * @param env the execution environment of the debug run.
     * @return true if the given debug run starts again once the debug adapter is installed.
     */
    @VisibleForTesting
    static boolean startsAgainOnceInstalled(@NotNull ExecutionEnvironment env) {
        return RESTARTS_AFTER_INSTALL.contains(env);
    }

    /**
     * Returns true if the given environments run the same configuration of the same project, as a run of the toolbar
     * and the run which {@link ExecutionUtil#restart(ExecutionEnvironment)} starts.
     */
    private static boolean isSameConfiguration(@NotNull ExecutionEnvironment one, @NotNull ExecutionEnvironment other) {
        if (one.getProject() != other.getProject()) {
            return false;
        }
        if (one.getRunProfile() == other.getRunProfile()) {
            return true;
        }
        var settings = one.getRunnerAndConfigurationSettings();
        var otherSettings = other.getRunnerAndConfigurationSettings();
        return settings != null && otherSettings != null && settings.getUniqueID().equals(otherSettings.getUniqueID());
    }

    /**
     * Returns true if the given installer checks something before the debug session of the given run, as the
     * {@code start} of its {@code installer.json}: the run must start its debug adapter, as a launch does, and an
     * attach which starts it. An attach which connects to a debug adapter that runs already starts none, and its
     * runtime isn't checked (#2502).
     *
     * @param installer the installer of the debug adapter.
     * @param dapState  the state of the run configuration.
     * @return true if the installer checks something before the debug session.
     */
    private static boolean checksStart(@NotNull ServerInstallerBase installer, @NotNull DAPCommandLineState dapState) {
        return installer.hasStartCheck()
                && (dapState.getDebugMode() != DebugMode.ATTACH || dapState.getServerDescriptor().isServerStartedForAttach());
    }

    /**
     * Checks what the installer of the debug adapter checks before each debug session, as the {@code start} of its
     * {@code installer.json}, which checks that the runtime that the debug adapter needs runs in the directory where it
     * starts (#2502), in the background, and then starts the debug session. If the check fails, a balloon says why,
     * with its actions, as one which sets a version of the runtime for the project and then runs the configuration
     * again, and the debug run ends without a balloon of its own.
     *
     * @param env            the execution environment.
     * @param dapState       the state of the run configuration.
     * @param installer      the installer of the debug adapter.
     * @param tempDescriptor the console of the installation which this run ran first, which the debug session
     *                       replaces, or null.
     * @return the promise of the descriptor of the debug session.
     */
    private @NotNull Promise<@Nullable RunContentDescriptor> checkStartAndExecute(@NotNull ExecutionEnvironment env,
                                                                                 @NotNull DAPCommandLineState dapState,
                                                                                 @NotNull ServerInstallerBase installer,
                                                                                 @Nullable RunContentDescriptor tempDescriptor) {
        var promise = new AsyncPromise<@Nullable RunContentDescriptor>();
        // The callers handle its error, which can come before they add their handlers, as when the check runs at once and
        // its task dispatches the events meanwhile: a promise without a handler would log it
        promise.onError(error -> {
        });
        Project project = env.getProject();
        String command = dapState.getStartCommand();
        // The descriptor starts the command which the check checks, and not the one which the user may give the debug
        // adapter in its settings while the check runs (#2607)
        env.putUserData(DefaultDebugAdapterDescriptor.CHECKED_COMMAND, Objects.requireNonNullElse(command, ""));
        // And the transport which it talks with (#2563)
        env.putUserData(DefaultDebugAdapterDescriptor.CHECKED_TRANSPORT, dapState.getStartTransport());
        String directory = dapState.getStartDirectory();
        // As the command, the environment variables which the check checks (#2612)
        var envData = dapState.getStartEnvData();
        env.putUserData(DefaultDebugAdapterDescriptor.CHECKED_ENV_DATA, envData);
        Map<String, String> environment = dapState.getStartEnvironment(envData);
        String serverName = dapState.getServerName();
        new Task.Backgroundable(project, DAPBundle.message("dap.start.check.title",
                serverName != null ? serverName : env.getRunProfile().getName()), true) {
            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                var failure = installer.checkStart(project, command, directory, environment,
                        () -> ExecutionUtil.restart(env),
                        path -> env.putUserData(DefaultDebugAdapterDescriptor.CHECKED_ENV_DATA,
                                withPath(envData, path)));
                // A check which was cancelled meanwhile starts no debug session: onCancel() ends the run
                indicator.checkCanceled();
                ApplicationManager.getApplication().invokeLater(() -> {
                    if (indicator.isCanceled()) {
                        // As a run which the user cancels: no balloon says that it failed
                        promise.setError(new RunCanceledByUserException());
                        return;
                    }
                    if (failure != null) {
                        failure.createNotification().notify(project);
                        promise.setError(withoutBalloon(new InstallerMessageShownException(failure.getPlainTitle())));
                        return;
                    }
                    try {
                        RunContentDescriptor descriptor = doExecute(env, dapState);
                        if (tempDescriptor != null) {
                            RunContentManager.getInstance(project).removeRunContent(env.getExecutor(), tempDescriptor);
                        }
                        promise.setResult(descriptor);
                    } catch (Throwable e) {
                        if (tempDescriptor != null) {
                            removeFailedInitializationConsole(env, tempDescriptor);
                        }
                        promise.setError(e);
                    }
                }, ModalityState.nonModal(), project.getDisposed());
            }

            @Override
            public void onCancel() {
                promise.setError(new RunCanceledByUserException());
            }

            @Override
            public void onThrowable(@NotNull Throwable error) {
                // The balloon of the failed run says its message only
                LOGGER.warn("The check before the start of '{}' failed", serverName, error);
                promise.setError(error);
            }
        }.queue();
        return promise;
    }

    /**
     * Returns the given environment variables with the given PATH, with which the debug adapter finds the runtime which
     * LSP4IJ installed (#3017).
     */
    static @NotNull EnvironmentVariablesData withPath(@Nullable EnvironmentVariablesData envData,
                                                      @NotNull String path) {
        Map<String, String> variables = new LinkedHashMap<>(envData != null ? envData.getEnvs() : Map.of());
        if (SystemInfo.isWindows) {
            // As Path
            variables.keySet().removeIf("PATH"::equalsIgnoreCase);
        }
        variables.put("PATH", path);
        return EnvironmentVariablesData.create(variables, envData == null || envData.isPassParentEnvs());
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
        // Which IntelliJ handles itself, without a balloon (ExecutionUtil.handleExecutionError)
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
     * which says what is missing, as a tool that the debug adapter needs, this debug run checks the installation again
     * (#2481).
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
        return isInstalledNow(installer);
    }

    /**
     * Returns true if the given debug adapter has no installer, or its installer says that it is installed, also after
     * a failed run of the installer.
     */
    private static boolean isInstalledNow(@Nullable ServerInstaller installer) {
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
     * Launches the actual debug session using the IntelliJ XDebugger infrastructure, and ends what it acquired if it
     * fails (#2654).
     */
    private @NotNull RunContentDescriptor doExecute(@NotNull ExecutionEnvironment env, DAPCommandLineState dapState)
            throws ExecutionException {
        // What the start acquires, which a start that fails ends (#2654)
        AtomicReference<ExecutionResult> acquired = new AtomicReference<>();
        AtomicReference<DAPDebugProcess> created = new AtomicReference<>();
        XDebugProcessStarter starter = new XDebugProcessStarter() {
            @Override
            public @NotNull XDebugProcess start(@NotNull XDebugSession session) throws ExecutionException {
                ExecutionResult result = dapState.execute(env.getExecutor(), DAPDebugRunner.this);
                acquired.set(result);
                boolean debugMode = DEBUG_EXECUTOR_ID.equals(env.getExecutor().getId());
                var debugProcess = new DAPDebugProcess(dapState, session, result, debugMode);
                created.set(debugProcess);
                return debugProcess;
            }
        };
        try {
            RunContentDescriptor descriptor = startSession(env, starter);
            var serverDefinition = dapState.getServerDescriptor().getServerDefinition();
            var installer = serverDefinition != null ? serverDefinition.getServerInstaller() : null;
            if (installer instanceof DeclarativeDebugAdapterServerInstaller declarativeInstaller) {
                // Once a day at most, in the background (#2835)
                declarativeInstaller.checkForNewerRelease();
            }
            return descriptor;
        } catch (ExecutionException | RuntimeException | Error e) {
            endFailedStart(acquired.get(), created.get(), e);
            throw e;
        }
    }

    /**
     * Removes the temporary console of the installation of a run whose debug session failed to start, which would
     * otherwise stay, as initializing, and keep its console, which no session takes over (#2654): the error is reported
     * as the error of the run.
     */
    private static void removeFailedInitializationConsole(@NotNull ExecutionEnvironment env,
                                                          @NotNull RunContentDescriptor tempDescriptor) {
        RunContentManager.getInstance(env.getProject()).removeRunContent(env.getExecutor(), tempDescriptor);
        Disposer.dispose(tempDescriptor);
    }

    /**
     * Ends what a start which failed acquired, as IntelliJ ends it only for a session which it initialized (#2654): the
     * process of the debug adapter, which the start started, and the debug process, which it created, unless the session
     * had started, which then ends as usual. Nothing connected to the debug adapter, which is ended at once, with the
     * processes that it started. Each part is ended also when one before it failed, as the dispose of the breakpoint
     * handler of an extension which throws: its failure is added to the error of the start, which stays the error of the
     * run.
     *
     * @param result       the result of the start of the debug adapter, or null if it didn't start.
     * @param debugProcess the debug process, or null if it wasn't created.
     * @param failure      the error of the start, which the failures of the ending are added to.
     */
    private static void endFailedStart(@Nullable ExecutionResult result,
                                       @Nullable DAPDebugProcess debugProcess,
                                       @NotNull Throwable failure) {
        if (result == null) {
            return;
        }
        if (debugProcess != null) {
            boolean aborted;
            try {
                aborted = debugProcess.abortStart();
            } catch (RuntimeException | Error e) {
                // Its dispose failed, once the start was claimed: a late start of the session finds it claimed, before
                // the handler is started below, and the debug adapter is ended all the same
                failure.addSuppressed(e);
                aborted = true;
            }
            if (!aborted) {
                return;
            }
        }
        var handler = result.getProcessHandler();
        endIndependently(failure, () -> {
            if (handler instanceof BaseProcessHandler<?> processHandler) {
                Process process = processHandler.getProcess();
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
        });
        endIndependently(failure, () -> {
            if (handler != null && !handler.isStartNotified()) {
                // So that the handler sees its process end, and its thread which waits for the end ends too: it waits
                // for the start of the handler, which the session would have started
                handler.startNotify();
            }
        });
        endIndependently(failure, () -> {
            if (result.getExecutionConsole() instanceof Disposable console) {
                Disposer.dispose(console);
            }
        });
    }

    /**
     * Ends a part of a start which failed, and adds its failure to the error of the start, so that the other parts end
     * too, and the error of the start stays the error of the run.
     */
    private static void endIndependently(@NotNull Throwable failure, @NotNull Runnable part) {
        try {
            part.run();
        } catch (RuntimeException | Error e) {
            failure.addSuppressed(e);
        }
    }

    /**
     * Starts the debug session of the given starter.
     *
     * Uses cached reflection to support both old and new debugger APIs:
     * - 2026.1+: newSessionBuilder() + XSessionStartedResult (no warnings)
     * - 2025.3: startSession() + getRunContentDescriptor() (legacy API)
     *
     * @see <a href="https://blog.jetbrains.com/platform/2026/01/platform-debugger-architecture-redesign-for-remote-development-in-2026-1/">Debugger Architecture Redesign</a>
     */
    private static @NotNull RunContentDescriptor startSession(@NotNull ExecutionEnvironment env,
                                                              @NotNull XDebugProcessStarter starter)
            throws ExecutionException {
        XDebuggerManager manager = XDebuggerManager.getInstance(env.getProject());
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
            // The API of 2025.3, which 2026.1 deprecates for newSessionBuilder()
            XDebugSession session = manager.startSession(env, starter);
            return session.getRunContentDescriptor();
        }
    }
}
