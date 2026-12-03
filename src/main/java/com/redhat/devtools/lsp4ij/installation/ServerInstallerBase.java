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
package com.redhat.devtools.lsp4ij.installation;

import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.progress.util.ProgressIndicatorUtils;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.internal.CancellationSupport;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Abstract class for handling server installation tasks.
 * <p>
 * This class manages the server installation process, including checking the installation status,
 * starting the installation process, and updating the installation state.
 * It is responsible for tracking the progress of the installation and interacting with the
 * {@link ProgressIndicator} to show status updates during installation.
 * <p>
 * Subclasses should implement the {@link #checkServerInstalled(ProgressIndicator)} and {@link #install(ProgressIndicator)}
 * methods to provide custom logic for checking if the server is installed and performing the installation.
 */
public abstract class ServerInstallerBase implements ServerInstaller {

    protected static final CompletableFuture<ServerInstallationStatus> INSTALLED_FUTURE = CompletableFuture.completedFuture(ServerInstallationStatus.INSTALLED);

    /**
     * A {@link CompletableFuture} representing the installation process.
     * This future tracks the state of the installation and will be completed once installation is finished.
     */
    @Nullable
    private CompletableFuture<ServerInstallationStatus> installFuture;

    /**
     * The current status of the server installation.
     * Defaults to {@link ServerInstallationStatus#NOT_INSTALLED}.
     * This field is used to track whether the server is installed, in the process of installation,
     * or not installed at all.
     */
    @NotNull
    private ServerInstallationStatus status;

    /**
     * True while the server installs because the check found it not installed, rather than because the installation
     * is forced.
     */
    private volatile boolean installingAfterFailedCheck;

    /**
     * The task of the installation which runs in the background, whose progress indicator a reset cancels, and whose
     * end the task of the next installation, as a reinstall, waits for: two installations of the server don't run at
     * the same time (#1958).
     */
    private @Nullable RunningTask runningTask;

    // Whether the task of an installation waits for the end of the task of the installation before it, for the tests
    private volatile boolean waitingForAnEndingTask;

    /**
     * The answer to the question which asks the user whether to install the server, while it waits for it (#1958).
     */
    private volatile @Nullable CompletableFuture<Boolean> pendingQuestion;

    /**
     * The error with which the installation ended when the user answered Not now to the question which asks whether to
     * install the server, until a reset (#1958).
     */
    private volatile @Nullable ServerNotInstalledException declined;

    private final List<ConsoleProvider> consoleProviders;

    public ServerInstallerBase() {
        reset();
        this.consoleProviders = new CopyOnWriteArrayList<>();
    }

    /**
     * Checks the current installation status and starts the installation if necessary, as at the start of the server,
     * which the user didn't ask to install: an installer which installs the server into the user's environment outside
     * LSP4IJ asks the user first, see {@link #getInstallQuestion()}.
     * <p>
     * If the server is already installed, it returns a pre-completed future.
     * If not, it creates a new installation task and returns a future representing the installation process.
     *
     * @return a {@link CompletableFuture} that will be completed once the installation is finished.
     */
    @Override
    public @NotNull CompletableFuture<ServerInstallationStatus> checkInstallation() {
        return checkInstallation(new ServerInstallationContext().setAskBeforeGlobalInstall(true));
    }

    /**
     * Checks the current installation status and starts the installation if necessary.
     * <p>
     * If the server is already installed, it returns a pre-completed future.
     * If not, it creates a new installation task and returns a future representing the installation process.
     *
     * @return a {@link CompletableFuture} that will be completed once the installation is finished.
     */
    @Override
    public @NotNull CompletableFuture<ServerInstallationStatus> checkInstallation(@NotNull ServerInstallationContext context) {
        if (!context.isForceInstall() && status == ServerInstallationStatus.INSTALLED) {
            // Server is already installed, return completed future. Not for a reinstall: an installation which a reset
            // withdrew at its end may have said installed since the reset
            return INSTALLED_FUTURE;
        }
        var future = installFuture;
        if (future != null && isInstallFutureInitialized()) {
            return future;
        }
        // Which sets the installation under the monitor of this installer, before its task: an assignment here, once a
        // task which ran in this thread ended, as in the tests, would bring back an installation which a reset ended
        return createInstallFuture(context);
    }

    @Override
    public @NotNull ServerInstallationStatus getStatus() {
        return status;
    }

    /**
     * Determines if the installation future is initialized and has not been cancelled or completed exceptionally.
     *
     * @return true if the installation future is initialized and valid, false otherwise.
     */
    protected boolean isInstallFutureInitialized() {
        return installFuture != null && (!installFuture.isCompletedExceptionally() || !installFuture.isCancelled());
    }

    /**
     * Creates a new install future and starts the installation process asynchronously.
     * This method runs the installation task in the background and tracks progress.
     *
     * @return a {@link CompletableFuture} representing the installation process.
     */
    @NotNull
    private CompletableFuture<ServerInstallationStatus> createInstallFuture(@NotNull ServerInstallationContext context) {
        CompletableFuture<ServerInstallationStatus> installFuture;
        synchronized (this) {
            if (this.installFuture != null && isInstallFutureInitialized()) {
                return this.installFuture;
            }
            installFuture = new CompletableFuture<>();
            // Before the task, which a reset while it asks whether to install the server finds then
            this.installFuture = installFuture;
        }
        // Without the monitor of this installer, which the answer to the question whether to install the server takes in
        // the task: the thread which starts a task can wait for its end, as in the tests
        runInBackground(installFuture, indicator -> {
            if (status == ServerInstallationStatus.NOT_INSTALLED) {
                progressCheckingServerInstalled(indicator);
                updateStatus(ServerInstallationStatus.CHECKING_INSTALLED);
            }
            // Check if user has canceled the server installer task
            ProgressManager.checkCanceled();

            if (!context.isForceInstall()) {
                // Checking if the server is installed
                if (checkServerInstalled(indicator)) {
                    markAsInstalled(context, installFuture);
                    return;
                }
            }

            // Check if user has canceled the server installer task
            ProgressManager.checkCanceled();

            // An installer which installs the server into the user's environment outside LSP4IJ asks the user first,
            // unless the user asked for the installation (#1958)
            var question = context.isAskBeforeGlobalInstall() ? getInstallQuestion() : null;
            if (question != null) {
                ask(question, context, installFuture);
                return;
            }

            installServer(context, installFuture, indicator);
        });
        return installFuture;
    }

    /**
     * Runs the given part of the installation in a background task, with a progress bar in the status bar, and ends
     * the given installation as the part fails or is cancelled.
     */
    private void runInBackground(@NotNull CompletableFuture<ServerInstallationStatus> installFuture,
                                 @NotNull InstallationPart part) {
        ProgressManager.getInstance().run(new Task.Backgroundable(getProject(), getInstallationTaskTitle(), canBeCancelled()) {
            @Override
            public void run(@NotNull ProgressIndicator taskIndicator) {
                var task = new RunningTask(installFuture, taskIndicator, new CompletableFuture<>());
                RunningTask previous;
                synchronized (ServerInstallerBase.this) {
                    if (isWithdrawn(installFuture)) {
                        // A reset withdrew the installation before its task started
                        return;
                    }
                    previous = runningTask;
                    runningTask = task;
                }
                try {
                    // Not for a task of this installation, as the one which asked whether to install the server, which
                    // may run this one, and ends with it
                    waitForTheEndOf(previous != null && previous.installation() != installFuture ? previous : null,
                            taskIndicator);
                    var indicator = new PrintableProgressIndicator(taskIndicator) {
                        @Override
                        protected void printProgress(@NotNull String progressMessage) {
                            getConsoleProviders()
                                    .forEach(provider -> provider.printProgress(progressMessage));
                        }
                    };
                    indicator.setIndeterminate(false);
                    part.run(indicator);
                } catch (CancellationException e) {
                    // Also a ProcessCanceledException, which extends CancellationException since IntelliJ 2024.2
                    CancellationSupport.cancel(installFuture);
                } catch (Throwable e) {
                    updateStatus(ServerInstallationStatus.NOT_INSTALLED);
                    installFuture.completeExceptionally(e);
                } finally {
                    task.ended().complete(null);
                    stopRunning(task);
                }
            }
        });
    }

    /**
     * The task of an installation which runs: a reset cancels its progress indicator, and the task of the next
     * installation waits until it ended.
     */
    private record RunningTask(@NotNull CompletableFuture<ServerInstallationStatus> installation,
                               @NotNull ProgressIndicator indicator,
                               @NotNull CompletableFuture<Void> ended) {
    }

    /**
     * Waits until the given task, of an installation which a reset cancelled, ended: it may still be in a step which
     * checks its cancellation only later, and two installations of the server don't run at the same time.
     */
    private void waitForTheEndOf(@Nullable RunningTask previous, @NotNull ProgressIndicator indicator) {
        if (previous == null || previous.ended().isDone()) {
            return;
        }
        waitingForAnEndingTask = true;
        try {
            ProgressIndicatorUtils.awaitWithCheckCanceled(previous.ended(), indicator);
        } finally {
            waitingForAnEndingTask = false;
        }
    }

    /**
     * Records that the given task, which ended, no longer runs.
     */
    private synchronized void stopRunning(@NotNull RunningTask task) {
        if (runningTask == task) {
            runningTask = null;
        }
    }

    /**
     * Returns true while the task of an installation waits for the end of the task of the installation before it,
     * which a reset cancelled.
     *
     * @return true while the task of an installation waits for the task of the installation before it.
     */
    @TestOnly
    public boolean isWaitingForAnEndingTask() {
        return waitingForAnEndingTask;
    }

    /**
     * A part of the installation, which runs in a background task.
     */
    @FunctionalInterface
    private interface InstallationPart {
        void run(@NotNull ProgressIndicator indicator) throws Exception;
    }

    /**
     * Installs the server, whose check found it not installed, or whose installation is forced, and ends the given
     * installation once it is installed.
     */
    private void installServer(@NotNull ServerInstallationContext context,
                               @NotNull CompletableFuture<ServerInstallationStatus> installFuture,
                               @NotNull ProgressIndicator indicator) throws Exception {
        // Unless a reset cancelled the installation
        ProgressManager.checkCanceled();
        // Installing the server
        progressInstallingServer(indicator);
        updateStatus(ServerInstallationStatus.INSTALLING);

        var beforeCode = getBeforeCode(context);
        if (beforeCode != null) {
            beforeCode.run();
        }
        // Check if user has canceled the server installer task
        ProgressManager.checkCanceled();

        // Process the installation
        installingAfterFailedCheck = !context.isForceInstall();
        try {
            install(indicator);
        } finally {
            installingAfterFailedCheck = false;
        }

        markAsInstalled(context, installFuture);
    }

    /**
     * Asks the user whether to install the server, whose check found it not installed, with the given question, and
     * goes on as the user answers (#1958): Install installs the server, in a new background task, as without the
     * question; Not now, or a dismissal of the question, ends the given installation with a
     * {@link ServerNotInstalledException}, which says how to install the server, and the server doesn't start. The
     * question doesn't hold a background task while it waits: the server counts as not installed meanwhile, and the
     * checks of the installation until the answer get the given installation, which waits for it, so that the question
     * is asked once.
     */
    private void ask(@NotNull InstallQuestion question,
                     @NotNull ServerInstallationContext context,
                     @NotNull CompletableFuture<ServerInstallationStatus> installFuture) {
        updateStatus(ServerInstallationStatus.NOT_INSTALLED);
        var answer = question.ask(getProject());
        synchronized (this) {
            // Under the monitor of a reset, which withdraws the question that it sees
            if (isWithdrawn(installFuture)) {
                answer.cancel(true);
                return;
            }
            pendingQuestion = answer;
        }
        answer.whenComplete((install, error) -> {
            boolean installNow;
            ServerNotInstalledException notInstalled = null;
            synchronized (this) {
                if (pendingQuestion == answer) {
                    pendingQuestion = null;
                }
                if (isWithdrawn(installFuture)) {
                    return;
                }
                installNow = error == null && Boolean.TRUE.equals(install);
                if (!installNow && !(error instanceof CancellationException)) {
                    // Not now: the server isn't installed, and doesn't start until the user installs it, or starts it
                    // again, which asks again
                    notInstalled = new ServerNotInstalledException(getNotInstalledMessage());
                    declined = notInstalled;
                }
            }
            if (installNow) {
                // Unless a reset came since the answer, see runInBackground
                runInBackground(installFuture, indicator -> installServer(context, installFuture, indicator));
            } else if (notInstalled == null) {
                // Withdrawn
                CancellationSupport.cancel(installFuture);
            } else {
                updateStatus(ServerInstallationStatus.NOT_INSTALLED);
                installFuture.completeExceptionally(notInstalled);
                if (declined == notInstalled) {
                    // Unless a reset came meanwhile, as when the user installs the server
                    onInstallationDeclined(notInstalled);
                }
            }
        });
    }

    protected void updateStatus(@NotNull ServerInstallationStatus status) {
        this.status = status;
    }

    private void markAsInstalled(@NotNull ServerInstallationContext context,
                                 @NotNull CompletableFuture<ServerInstallationStatus> installFuture) {
        synchronized (this) {
            if (isWithdrawn(installFuture)) {
                // A reset came at its end: the next installation says whether the server is installed
                return;
            }
            // Installed: a reset from now on no longer cancels its task, which only ends, and whose thread may run the
            // task of the next installation, as in the tests
            if (runningTask != null && runningTask.installation() == installFuture) {
                runningTask = null;
            }
        }
        updateStatus(ServerInstallationStatus.INSTALLED);
        var afterCode = getAfterCode(context);
        if (afterCode != null) {
            afterCode.run();
        }
        installFuture.complete(status);
    }

    /**
     * Displays progress while checking if the server is installed.
     *
     * @param indicator the progress indicator to update with progress.
     */
    protected void progressCheckingServerInstalled(@NotNull ProgressIndicator indicator) {
        progress(LanguageServerBundle.message("server.installer.progress.check.installed"), 0.1d, indicator);
    }

    /**
     * Displays progress during the installation process.
     *
     * @param indicator the progress indicator to update with progress.
     */
    protected void progressInstallingServer(@NotNull ProgressIndicator indicator) {
        progress(LanguageServerBundle.message("server.installer.progress.installing"), 0.2d, indicator);
    }

    /**
     * Updates the progress indicator with a message and fraction value.
     *
     * @param text      the message to display.
     * @param fraction  the progress fraction (0.0 to 1.0).
     * @param indicator the progress indicator to update.
     */
    protected void progress(@NotNull String text,
                            double fraction,
                            @NotNull ProgressIndicator indicator) {
        progress(text, indicator);
        indicator.setFraction(fraction);
    }

    /**
     * Updates the progress indicator with a message.
     *
     * @param text      the message to display.
     * @param indicator the progress indicator to update.
     */
    protected void progress(@NotNull String text,
                            @NotNull ProgressIndicator indicator) {
        indicator.setText(text);
    }

    /**
     * Resets the installation status to {@link ServerInstallationStatus#NOT_INSTALLED}.
     * This method can be used to re-initiate the installation process if needed. The current installation ends,
     * cancelled, so that the next one, as a reinstall, doesn't run beside it (#1958): the question which asks the user
     * whether to install the server is withdrawn while it waits for an answer, and the task of an installation which
     * runs is cancelled, which stops it at its next check of the cancellation. It also forgets that the user answered
     * Not now to that question, so that the next check of the installation at the start of the server asks again.
     */
    @Override
    public synchronized void reset() {
        var question = pendingQuestion;
        var future = installFuture;
        // The task of an installation which ended may still be running its last lines: only one which runs is cancelled
        var task = runningTask;
        var indicator = future != null && !future.isDone() && task != null && task.installation() == future
                ? task.indicator() : null;
        pendingQuestion = null;
        declined = null;
        status = ServerInstallationStatus.NOT_INSTALLED;
        installFuture = null;
        if (future != null && !future.isDone()) {
            CancellationSupport.cancel(future);
        }
        if (question != null) {
            question.cancel(true);
        }
        if (indicator != null) {
            indicator.cancel();
        }
    }

    /**
     * Returns true, and ends the given installation, cancelled, if a reset withdrew it since it was created, as when the
     * user installs the server while the installation asks whether to install it: the reset left room for another
     * installation, beside which this one doesn't install the server.
     *
     * @param installFuture an installation which asks whether to install the server.
     * @return true if a reset withdrew the given installation.
     */
    private synchronized boolean isWithdrawn(@NotNull CompletableFuture<ServerInstallationStatus> installFuture) {
        if (installFuture == this.installFuture && !installFuture.isDone()) {
            return false;
        }
        CancellationSupport.cancel(installFuture);
        return true;
    }

    /**
     * Returns true if the user answered Not now to the question which asks whether to install the server, as its
     * installer installs it into the user's environment outside LSP4IJ, since the last reset (#1958): the server isn't
     * installed, and doesn't start until the user installs it, or starts it, which asks again, see
     * {@link #askAgainIfDeclined()}.
     *
     * @return true if the user answered Not now to the question which asks whether to install the server.
     */
    @ApiStatus.Internal
    public boolean isInstallationDeclined() {
        return declined != null;
    }

    /**
     * Returns true while the question which asks the user whether to install the server waits for its answer, as its
     * installer installs it into the user's environment outside LSP4IJ (#1958): the server isn't installed, and the
     * installation goes on once the user answers.
     *
     * @return true while the question which asks whether to install the server waits for its answer.
     */
    @ApiStatus.Internal
    public boolean isAskingToInstall() {
        return pendingQuestion != null;
    }

    /**
     * Resets this installer if the user answered Not now to the question which asks whether to install the server, so
     * that the next check of the installation asks again, as when the user starts the server (#1958).
     *
     * @return true if the user had answered Not now, and this installer is reset, false otherwise.
     */
    @ApiStatus.Internal
    public synchronized boolean askAgainIfDeclined() {
        if (declined == null) {
            return false;
        }
        reset();
        return true;
    }

    /**
     * Returns the question to ask the user before the server, whose check found it not installed, is installed by
     * itself, as at its start, rather than on the user's request, or null to install it without asking, as by default
     * (#1958). A declarative installer asks when its {@code installer.json} says {@code "scope": "global"}, as it
     * installs the server into the user's environment outside LSP4IJ.
     *
     * @return the question to ask before the server is installed, or null to install it without asking.
     */
    protected @Nullable InstallQuestion getInstallQuestion() {
        return null;
    }

    /**
     * Returns the message of the error of a server which isn't installed, as the user answered Not now to the question
     * which asks whether to install it: that it isn't installed, and how to install it (#1958).
     *
     * @return the message of the error of a server which the user didn't want installed now.
     */
    protected @NotNull String getNotInstalledMessage() {
        return LanguageServerBundle.message("server.installer.not.installed");
    }

    /**
     * Called once the user answered Not now to the question which asks whether to install the server, after the
     * installation ended with the given error, so that the server says why it doesn't start, as where its failed starts
     * say so (#1958). Does nothing by default.
     *
     * @param error the error which says that the server isn't installed, and how to install it.
     */
    protected void onInstallationDeclined(@NotNull ServerNotInstalledException error) {
    }

    /**
     * Gets the title of the installation task.
     *
     * @return a string representing the title for the installation task.
     */
    protected String getInstallationTaskTitle() {
        return LanguageServerBundle.message("server.installer.task.installing");
    }

    /**
     * Determines whether the installation process can be cancelled.
     *
     * @return true if the installation can be cancelled, false otherwise.
     */
    protected boolean canBeCancelled() {
        return true;
    }

    /**
     * Checks if the server is installed.
     * <p>
     * Subclasses should implement this method to provide the logic for checking if the server
     * is already installed.
     *
     * @param indicator the progress indicator to update during the check.
     * @return true if the server is installed, false otherwise.
     */
    protected abstract boolean checkServerInstalled(@NotNull ProgressIndicator indicator) throws Exception;

    /**
     * Performs the actual installation of the server.
     * <p>
     * Subclasses should implement this method to define the installation process.
     *
     * @param indicator the progress indicator to update during the installation.
     * @throws Exception if an error occurs during installation.
     */
    protected abstract void install(@NotNull ProgressIndicator indicator) throws Exception;

    /**
     * Returns true while {@link #install(ProgressIndicator)} installs the server because the check found it not
     * installed, and false otherwise, as when the installation is forced, as by the Reinstall action.
     *
     * @return true while the server installs because the check found it not installed, and false otherwise.
     */
    protected boolean isInstallingAfterFailedCheck() {
        return installingAfterFailedCheck;
    }

    /**
     * Gets the project associated with this server installation process.
     *
     * @return the {@link Project} for the installation.
     */
    protected abstract @Nullable Project getProject();

    @Override
    public void registerConsoleProvider(@NotNull ConsoleProvider consoleProvider) {
        this.consoleProviders.add(consoleProvider);
        // Unregister the console provider when the console is disposed.
        Disposer.register(consoleProvider.getConsole(), () -> unregisterConsoleProvider(consoleProvider));
    }

    @Override
    public void unregisterConsoleProvider(@NotNull ConsoleProvider consoleProvider) {
        this.consoleProviders.remove(consoleProvider);
    }

    public @NotNull List<ConsoleProvider> getConsoleProviders() {
        return consoleProviders;
    }
}
