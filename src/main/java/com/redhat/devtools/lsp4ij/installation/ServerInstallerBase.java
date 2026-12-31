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

import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.progress.util.ProgressIndicatorUtils;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.ServerMessageHandler;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.internal.CancellationSupport;
import java.util.function.Consumer;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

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

    private static final Logger LOGGER = LoggerFactory.getLogger(ServerInstallerBase.class);

    protected static final CompletableFuture<ServerInstallationStatus> INSTALLED_FUTURE = CompletableFuture.completedFuture(ServerInstallationStatus.INSTALLED);

    /**
     * A {@link CompletableFuture} representing the installation process.
     * This future tracks the state of the installation and will be completed once installation is finished.
     */
    @Nullable
    private volatile CompletableFuture<ServerInstallationStatus> installFuture;

    /**
     * The current status of the server installation.
     * Defaults to {@link ServerInstallationStatus#NOT_INSTALLED}.
     * This field is used to track whether the server is installed, in the process of installation,
     * or not installed at all.
     */
    @NotNull
    private volatile ServerInstallationStatus status;

    /**
     * True while the server installs because the check found it not installed, rather than because the installation
     * is forced.
     */
    private volatile boolean installingAfterFailedCheck;

    /**
     * The tasks of the installations which run in the background, under the monitor of this installer (#1958): a reset
     * cancels the progress indicators of those of the installation which it withdraws, and the task of the next
     * installation, as a reinstall, waits until those of the other installations ended, as one which a reset cancelled
     * while it is in a step which checks its cancellation late. Two installations of the server don't run at the same
     * time, also after several resets in a row.
     */
    private final List<RunningTask> runningTasks = new ArrayList<>();

    // How many tasks wait for the tasks of other installations to end, for the tests
    private final AtomicInteger waitingTasks = new AtomicInteger();

    /**
     * The answer to the question which asks the user whether to install the server, while it waits for it (#1958).
     */
    private volatile @Nullable CompletableFuture<Boolean> pendingQuestion;

    // The question whose answer the pending question waits for, which a restart asks again as a reminder
    private volatile @Nullable InstallQuestion pendingInstallQuestion;

    // Completes once the installation of installFuture asks whether to install the server, as a debug run, which ends
    // then, waits for (#2866): with the question, as pendingInstallQuestion is gone once it is answered. Guarded by
    // this installer
    private @Nullable CompletableFuture<@Nullable InstallQuestion> installAsking;

    /**
     * The number of changes of the settings which the check of the installation depends on, as the command of the
     * server (#2924): a check which started before the last one may have checked the settings from before it, and runs
     * again.
     */
    private final AtomicInteger settingsChanges = new AtomicInteger();

    // Whether the server of this installer was removed: nothing asks whether to install it anymore (#2924)
    private volatile boolean serverRemoved;

    /**
     * The error with which the installation ended when the user answered Not now to the question which asks whether to
     * install the server (#1958), or when the installer showed what is missing (#2481), until a reset.
     */
    private volatile @Nullable ServerNotInstalledException declined;

    /**
     * Whether the last run of the installer failed, until a reset: its installation ended as one whose run succeeded,
     * and the server starts, as a run can report a failure for a server that it installed, as when a command prints a
     * warning on its standard error (#2498).
     */
    private volatile boolean runFailed;

    private volatile @Nullable ServerInstallationContext activeInstallationContext;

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
     * If the server is already installed, and the context doesn't force the installation, it returns a pre-completed
     * future. Otherwise it returns the installation which runs, waits for an answer, or ended, until a reset, or starts
     * a new one.
     *
     * @return a {@link CompletableFuture} that will be completed once the installation is finished.
     */
    @Override
    public @NotNull CompletableFuture<ServerInstallationStatus> checkInstallation(@NotNull ServerInstallationContext context) {
        var future = installFuture;
        if (!context.isForceInstall() && status == ServerInstallationStatus.INSTALLED
                && (future == null || future.isDone())) {
            // Server is already installed, return completed future. Not for a reinstall, nor while an installation is
            // in progress: an installation which a reset withdrew at its end may have said installed since the reset,
            // as the next one, which a reinstall started, waits for it to end
            if (context.isUserInitiated()) {
                notifyAlreadyInstalled(context);
            }
            return INSTALLED_FUTURE;
        }
        // Which gets the installation, or sets a new one, under the monitor of this installer, before its task: an
        // assignment here, once a task which ran in this thread ended, as in the tests, would bring back an installation
        // which a reset ended
        return createInstallFuture(context);
    }

    @Override
    public @NotNull ServerInstallationStatus getStatus() {
        return status;
    }

    /**
     * Determines if there is an installation which was not cancelled: one which runs, waits for the answer to its
     * question, or ended, also with an error, as after Not now. The checks of the installation get it until a reset, so
     * that a failed installation isn't run again for each file, and the question is asked once (#1958).
     *
     * @return true if there is an installation which was not cancelled, false otherwise.
     */
    protected boolean isInstallFutureInitialized() {
        var future = installFuture;
        return future != null && !future.isCancelled();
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
            // Before the task, so that a reset from now on finds this installation and ends it: before its task starts,
            // while the task checks or installs, or while it asks whether to install the server
            this.installFuture = installFuture;
            expectQuestion(installFuture);
            onInstallationCreated();
        }
        // Without the monitor of this installer, which the task takes at its start and at its end, as the one before it
        // which it may wait for does: the thread which starts a task can run it, or wait for its end, as in the tests
        runInBackground(context, installFuture, indicator -> checkAndInstallServer(context, installFuture, indicator));
        return installFuture;
    }

    /**
     * Called as a new installation is created, with the monitor of this installer, before its check. Does nothing by
     * default.
     */
    @ApiStatus.Internal
    protected void onInstallationCreated() {
    }

    /**
     * Has {@link #whenAsking} wait for the next question of the given installation, which is the one of this installer.
     * Called with the monitor of this installer.
     */
    private void expectQuestion(@NotNull CompletableFuture<ServerInstallationStatus> installFuture) {
        var asking = new CompletableFuture<@Nullable InstallQuestion>();
        installAsking = asking;
        // An installation which ends without asking, as one which finds the server installed, lets go of what waits for
        // its question, as a debug run with its project
        installFuture.whenComplete((status, error) -> asking.cancel(false));
    }

    /**
     * Checks whether the server is installed, unless its installation is forced, and ends the given installation if it
     * is. A change of the settings meanwhile, which the check may not have seen, checks it again (#2924). Otherwise
     * asks the user whether to install it, if its installer has a question, or installs it.
     */
    private void checkAndInstallServer(@NotNull ServerInstallationContext context,
                                       @NotNull CompletableFuture<ServerInstallationStatus> installFuture,
                                       @NotNull ProgressIndicator indicator) throws Exception {
        if (status == ServerInstallationStatus.NOT_INSTALLED) {
            progressCheckingServerInstalled(indicator);
            updateStatus(ServerInstallationStatus.CHECKING_INSTALLED);
        }
        // Check if user has canceled the server installer task
        ProgressManager.checkCanceled();

        int changes = settingsChanges.get();
        while (!context.isForceInstall()) {
            // Checking if the server is installed
            boolean installed = checkServerInstalled(indicator);
            // Check if user has canceled the server installer task
            ProgressManager.checkCanceled();
            int checkedChanges = changes;
            changes = settingsChanges.get();
            if (changes != checkedChanges) {
                continue;
            }
            if (!installed) {
                break;
            }
            if (context.isUserInitiated()) {
                notifyAlreadyInstalled(context);
            }
            markAsInstalled(context, installFuture);
            return;
        }

        // An installer which installs the server into the user's environment outside LSP4IJ asks the user first,
        // unless the user asked for the installation (#1958)
        var question = context.isAskBeforeGlobalInstall() ? getInstallQuestion() : null;
        if (question != null) {
            if (isQuestionWanted()) {
                ask(question, changes, context, installFuture);
            } else {
                endWithoutQuestion(installFuture);
            }
            return;
        }

        installServer(context, installFuture, indicator);
    }

    /**
     * Runs the given part of the installation in a background task, with a progress bar in the status bar, and ends
     * the given installation as the part fails or is cancelled.
     */
    private void runInBackground(@NotNull ServerInstallationContext context,
                                 @NotNull CompletableFuture<ServerInstallationStatus> installFuture,
                                 @NotNull InstallationPart part) {
        ProgressManager.getInstance().run(new Task.Backgroundable(getProject(), getInstallationTaskTitle(), canBeCancelled()) {
            @Override
            public void run(@NotNull ProgressIndicator taskIndicator) {
                var task = new RunningTask(installFuture, taskIndicator, Thread.currentThread(), new CompletableFuture<>());
                List<RunningTask> others;
                synchronized (ServerInstallerBase.this) {
                    if (isWithdrawn(installFuture)) {
                        // A reset withdrew the installation before its task started
                        return;
                    }
                    // The tasks of other installations, which a reset cancelled. Not a task of this installation, as
                    // the one which asked whether to install the server, which may run this one, nor a task of this
                    // thread, which runs this one as it ends, as in the tests: either waits for this one to end
                    others = runningTasks.stream()
                            .filter(other -> other.installation() != installFuture && other.thread() != task.thread())
                            .toList();
                    runningTasks.add(task);
                }
                try {
                    waitForTheEndOf(others, taskIndicator);
                    activeInstallationContext = context;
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
                    // Also a ProcessCanceledException, which extends CancellationException: a reset, or the user,
                    // with the cancel button of the progress bar, cancelled it
                    if (!isWithdrawn(installFuture)) {
                        updateStatus(ServerInstallationStatus.NOT_INSTALLED);
                    }
                    CancellationSupport.cancel(installFuture);
                } catch (InstallerMessageShownException e) {
                    // The installer showed what is missing, as a tool that the server needs (#2481): the server isn't
                    // installed, and doesn't start until the user starts it again, which checks again, as after Not now
                    LOGGER.info("The server isn't installed: " + e.getMessage());
                    synchronized (ServerInstallerBase.this) {
                        if (!isWithdrawn(installFuture)) {
                            updateStatus(ServerInstallationStatus.NOT_INSTALLED);
                            declined = e;
                        }
                    }
                    installFuture.completeExceptionally(e);
                } catch (Throwable e) {
                    LOGGER.warn("Error while installing the server", e);
                    if (!isWithdrawn(installFuture)) {
                        // Not the status of the next installation
                        updateStatus(ServerInstallationStatus.NOT_INSTALLED);
                    }
                    installFuture.completeExceptionally(e);
                } finally {
                    if (activeInstallationContext == context) {
                        activeInstallationContext = null;
                    }
                    synchronized (ServerInstallerBase.this) {
                        runningTasks.remove(task);
                    }
                    task.ended().complete(null);
                }
            }
        });
    }

    /**
     * The task of an installation which runs in the given thread: a reset cancels its progress indicator, and the task
     * of the next installation waits until it ended.
     */
    private record RunningTask(@NotNull CompletableFuture<ServerInstallationStatus> installation,
                               @NotNull ProgressIndicator indicator,
                               @NotNull Thread thread,
                               @NotNull CompletableFuture<Void> ended) {
    }

    /**
     * Waits until the given tasks, of installations which a reset cancelled, ended: they may still be in a step which
     * checks its cancellation only later, and two installations of the server don't run at the same time.
     */
    private void waitForTheEndOf(@NotNull List<RunningTask> tasks, @NotNull ProgressIndicator indicator) {
        CompletableFuture<?>[] ends = tasks.stream()
                .map(RunningTask::ended)
                .filter(ended -> !ended.isDone())
                .toArray(CompletableFuture<?>[]::new);
        if (ends.length == 0) {
            return;
        }
        waitingTasks.incrementAndGet();
        try {
            indicator.setText(LanguageServerBundle.message("server.installer.progress.waiting"));
            ProgressIndicatorUtils.awaitWithCheckCanceled(CompletableFuture.allOf(ends), indicator);
        } finally {
            waitingTasks.decrementAndGet();
        }
    }

    /**
     * Returns true while the task of an installation waits for the tasks of other installations, which a reset
     * cancelled, to end.
     *
     * @return true while the task of an installation waits for the tasks of other installations to end.
     */
    @TestOnly
    boolean isWaitingForAnEndingTask() {
        return waitingTasks.get() > 0;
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
     * {@link ServerNotInstalledException}, which says that the server isn't installed, and the server doesn't start. The
     * question doesn't hold a background task while it waits: the server counts as not installed meanwhile, and the
     * checks of the installation until the answer get the given installation, which waits for it, so that the question
     * is asked once.
     *
     * @param changes the number of changes of the settings which the check and the question have seen: another one,
     *                before the question can be answered, checks again.
     */
    private void ask(@NotNull InstallQuestion question,
                     int changes,
                     @NotNull ServerInstallationContext context,
                     @NotNull CompletableFuture<ServerInstallationStatus> installFuture) {
        // The status of the server until the answer, and after Not now
        updateStatus(ServerInstallationStatus.NOT_INSTALLED);
        var answer = question.ask(getProject());
        boolean withdrawn;
        CompletableFuture<@Nullable InstallQuestion> asking = null;
        synchronized (this) {
            // Under the monitor of a reset, which withdraws the question that it sees
            withdrawn = isWithdrawn(installFuture);
            if (!withdrawn) {
                pendingQuestion = answer;
                pendingInstallQuestion = question;
                // The one of this installation, which isn't withdrawn
                asking = installAsking;
            }
        }
        if (withdrawn) {
            // Without the monitor of this installer, as a reset cancels
            answer.cancel(true);
            return;
        }
        boolean takenBack = changes != settingsChanges.get()
                ? checkAgainIfAsking()
                : !isQuestionWanted() && withdrawQuestion();
        if (asking != null && !takenBack) {
            // Before the answer, which may be there already, so that what waits for the question hears of it first
            asking.complete(question);
        }
        answer.whenComplete((install, error) -> answered(answer, install, error, context, installFuture));
        if (asking != null && takenBack) {
            // Only once the question is gone, so that what waits for it, as a debug run, waits for the next one
            // instead of ending at this one
            asking.complete(null);
        }
    }

    /**
     * Goes on with the given installation as the user answered the question whether to install the server (#1958). An
     * error here would be lost in the future of the answer, and the installation would never end: it ends the
     * installation.
     */
    private void answered(@NotNull CompletableFuture<Boolean> answer,
                          @Nullable Boolean install,
                          @Nullable Throwable error,
                          @NotNull ServerInstallationContext context,
                          @NotNull CompletableFuture<ServerInstallationStatus> installFuture) {
        try {
            boolean installNow = error == null && Boolean.TRUE.equals(install);
            // Not now, or a dismissal of the question, which ended without an error. Its message comes from a hook,
            // which runs without the monitor of this installer
            var question = pendingInstallQuestion;
            var notInstalled = error == null && !installNow
                    ? new ServerNotInstalledException(question != null && question.versionOffer() != null
                    && !question.versionOffer().isBeforeInstall()
                    ? question.versionOffer().getHowToSetMessage(question.serverName())
                    : getNotInstalledMessage())
                    : null;
            synchronized (this) {
                forgetQuestion(answer);
                if (isWithdrawn(installFuture)) {
                    return;
                }
                if (notInstalled != null) {
                    // The server isn't installed, as its status says since the question, and doesn't start until the
                    // user installs it, or starts it again, which asks again
                    declined = notInstalled;
                } else if (installNow || error instanceof CheckAgainException) {
                    // The installation goes on, and asks again if a check which runs again fails: together with the
                    // question which goes, for a debug run, which ends at a question
                    expectQuestion(installFuture);
                }
            }
            if (error instanceof CheckAgainException) {
                // The settings which the check and the question depend on changed (#2924): what waits for the
                // installation, as the start of the server or a debug run, goes on waiting
                runInBackground(context, installFuture,
                        indicator -> checkAndInstallServer(context, installFuture, indicator));
            } else if (error instanceof QuestionWithdrawnException) {
                endWithoutQuestion(installFuture);
            } else if (installNow) {
                // Unless a reset came since the answer, see runInBackground
                runInBackground(context, installFuture, indicator -> installServer(context, installFuture, indicator));
            } else if (notInstalled != null) {
                installFuture.completeExceptionally(notInstalled);
                if (declined == notInstalled) {
                    // Unless a reset came meanwhile, as when the user installs the server
                    onInstallationDeclined(notInstalled);
                }
            } else if (error instanceof CancellationException) {
                // The question was cancelled other than by a reset, as by its asker: the installation ends, cancelled
                CancellationSupport.cancel(installFuture);
            } else {
                // The question failed: an error, which the user didn't answer
                LOGGER.warn("Error while asking whether to install the server", error);
                installFuture.completeExceptionally(error);
            }
        } catch (CancellationException e) {
            forgetQuestion(answer);
            CancellationSupport.cancel(installFuture);
        } catch (Throwable e) {
            forgetQuestion(answer);
            LOGGER.warn("Error after the answer to the question whether to install the server", e);
            installFuture.completeExceptionally(e);
        }
    }

    /**
     * Ends the given installation, whose question no user needs to answer anymore, as the server was switched off or
     * removed (#2924), so that the next check of the installation asks again.
     */
    private void endWithoutQuestion(@NotNull CompletableFuture<ServerInstallationStatus> installFuture) {
        synchronized (this) {
            // Not another installation, which a reset meanwhile left room for
            if (this.installFuture == installFuture) {
                this.installFuture = null;
                installAsking = null;
                status = ServerInstallationStatus.NOT_INSTALLED;
            }
        }
        // Not cancelled, as an installation which the user cancelled counts as done, and wouldn't ask again
        installFuture.completeExceptionally(new ServerNotInstalledException(getNotInstalledMessage()));
    }

    /**
     * Forgets the given question, which the user answered, unless another one replaced it: the installation no longer
     * waits for its answer.
     */
    private synchronized void forgetQuestion(@NotNull CompletableFuture<Boolean> answer) {
        if (pendingQuestion == answer) {
            pendingQuestion = null;
            pendingInstallQuestion = null;
        }
    }

    protected @Nullable ServerInstallationContext getActiveInstallationContext() {
        return activeInstallationContext;
    }

    protected void updateStatus(@NotNull ServerInstallationStatus status) {
        this.status = status;
    }

    private void markAsInstalled(@NotNull ServerInstallationContext context,
                                 @NotNull CompletableFuture<ServerInstallationStatus> installFuture) {
        if (isWithdrawn(installFuture)) {
            // A reset came at its end: the next installation says whether the server is installed
            return;
        }
        updateStatus(ServerInstallationStatus.INSTALLED);
        var afterCode = getAfterCode(context);
        if (afterCode != null) {
            afterCode.run();
        }
        installFuture.complete(status);
    }

    /**
     * Returns the optional server name for installation notifications.
     */
    protected @Nullable String getServerName() {
        return null;
    }

    /**
     * Notifies the user (and any feedback listener) that an explicit check found the server already installed.
     */
    @ApiStatus.Internal
    protected void notifyAlreadyInstalled(@NotNull ServerInstallationContext context) {
        String serverName = getServerName();
        String content = serverName != null && !serverName.isBlank()
                ? LanguageServerBundle.message("server.installer.already.installed.message.named", serverName)
                : LanguageServerBundle.message("server.installer.already.installed.message");
        var notification = new Notification(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID,
                LanguageServerBundle.message("server.installer.already.installed.title"),
                content,
                NotificationType.INFORMATION);
        Notifications.Bus.notify(notification, getProject());
        var listener = context.getNotificationListener();
        if (listener != null) {
            listener.accept(notification);
        }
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
     * runs is cancelled, which stops it at its next check of the cancellation; the task of the next installation waits
     * until it ended. It also forgets that the user answered
     * Not now to that question, or that the installer said what is missing, so that the next check of the installation
     * at the start of the server asks, or checks, again, and that the last run of the installer failed.
     */
    @Override
    public void reset() {
        CompletableFuture<Boolean> question;
        CompletableFuture<ServerInstallationStatus> future;
        List<ProgressIndicator> indicators;
        synchronized (this) {
            question = pendingQuestion;
            future = installFuture;
            // The tasks of an installation which ended may still be running their last lines: only those of one which
            // runs are cancelled
            indicators = future == null || future.isDone()
                    ? List.of()
                    : runningTasks.stream()
                    .filter(task -> task.installation() == future)
                    .map(RunningTask::indicator)
                    .toList();
            pendingQuestion = null;
            pendingInstallQuestion = null;
            installAsking = null;
            declined = null;
            runFailed = false;
            status = ServerInstallationStatus.NOT_INSTALLED;
            installFuture = null;
        }
        // Without the monitor of this installer: what depends on them runs as they are cancelled, and may take the
        // monitor of a language server, whose restart takes this one (see askAgainIfDeclined). The installation is no
        // longer the one of this installer, so its tasks see that it was withdrawn
        if (future != null && !future.isDone()) {
            CancellationSupport.cancel(future);
        }
        if (question != null) {
            question.cancel(true);
        }
        indicators.forEach(ProgressIndicator::cancel);
    }

    /**
     * Returns true if the given installation is no longer the one of this installer, or ended, as when a reset withdrew
     * it: the user installs or reinstalls the server while it asks whether to install it, or while its task runs. The
     * reset, which cancels it, left room for another installation, beside which this one doesn't go on.
     *
     * @param installFuture an installation, at the start of one of its tasks, once it found the server installed, or
     *                      once the user answered its question.
     * @return true if the given installation was withdrawn, or ended.
     */
    private synchronized boolean isWithdrawn(@NotNull CompletableFuture<ServerInstallationStatus> installFuture) {
        return installFuture != this.installFuture || installFuture.isDone();
    }

    /**
     * Returns true if the user answered Not now to the question which asks whether to install the server, as its
     * installer installs it into the user's environment outside LSP4IJ (#1958), or if the run of the installer stopped
     * at a message which says what is missing ({@link InstallerMessageShownException}, #2481), since the last reset: the
     * server isn't installed, and doesn't start until the user installs it, or starts it, which checks again, see
     * {@link #askAgainIfDeclined()}.
     *
     * @return true if the user answered Not now to the question which asks whether to install the server, or the
     * installer said what is missing.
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
        var answer = pendingQuestion;
        // Not once it has its answer, which the installation goes on with, or is taken back, while that is handled
        return answer != null && !answer.isDone();
    }

    /**
     * Returns true while the given question waits for its answer, as {@link #isAskingToInstall()} says it of any, and
     * not once another one took its place, as after a change of the settings (#2924).
     *
     * @param question the question, or null for one which was taken back.
     * @return true while the given question waits for its answer.
     */
    @ApiStatus.Internal
    public synchronized boolean isAsking(@Nullable InstallQuestion question) {
        return question != null && question == pendingInstallQuestion && isAskingToInstall();
    }

    /**
     * Returns a future which completes once the given installation of this installer asks the user whether to install
     * the server, as its installer installs it into the user's environment outside LSP4IJ (#1958), or at once if it
     * asks already: a debug run then ends, rather than wait for the answer (#2866). It is cancelled once the
     * installation ends without asking, as when its check finds the server installed, and at once for an installation
     * which isn't the one of this installer, as one which a reset withdrew.
     *
     * @param installation the installation, as {@link #checkInstallation()} gave it.
     * @return a future which completes once the given installation asks whether to install the server, with its
     * question, also when the user answered it already, or with null if the question was taken back as it was asked.
     */
    @ApiStatus.Internal
    public synchronized @NotNull CompletableFuture<@Nullable InstallQuestion> whenAsking(
            @NotNull CompletableFuture<ServerInstallationStatus> installation) {
        var asking = installAsking;
        // A copy, which its callers can't complete for the others
        if (installation == installFuture && asking != null) {
            return asking.copy();
        }
        var withdrawn = new CompletableFuture<@Nullable InstallQuestion>();
        withdrawn.cancel(false);
        return withdrawn;
    }

    /**
     * Answers Install to the question which asks the user whether to install the server, while it waits for its answer,
     * as the link of a debug run which ended at the question does (#2866): the installation goes on as with Install in
     * the notification of the question, which goes.
     *
     * @return true if the question waited for its answer, false otherwise.
     */
    @ApiStatus.Internal
    public boolean installIfAsking() {
        var answer = pendingQuestion;
        return answer != null && answer.complete(true);
    }

    /**
     * Checks the installation again while the question which asks the user whether to install the server waits for its
     * answer, as when the user changes the command or the installer of the server in its settings (#2924): the question
     * goes, and if the check passes now, as the new command starts a server which is installed already, the
     * installation ends as installed. Otherwise the user is asked again, with the commands of the installer as it is
     * now, which are those that Install runs. The installation goes on, with what waits for it.
     *
     * @return true if the question waited for its answer, false otherwise.
     */
    @ApiStatus.Internal
    public boolean checkAgainIfAsking() {
        var answer = pendingQuestion;
        // An answer which the user gives meanwhile wins: Install then runs the installer as it is now
        return answer != null && answer.completeExceptionally(new CheckAgainException());
    }

    /**
     * Withdraws the question which asks the user whether to install the server, while it waits for its answer, as when
     * the user switches the server off or removes it (#2924): the server isn't installed, without a message which says
     * so, and the next check of the installation asks again.
     *
     * @return true if the question waited for its answer, false otherwise.
     */
    @ApiStatus.Internal
    public boolean withdrawQuestion() {
        var answer = pendingQuestion;
        return answer != null && answer.completeExceptionally(new QuestionWithdrawnException());
    }

    /**
     * Checks the installation again once the settings of the server changed, which its check or its installer depend
     * on (#2924): while the question waits for its answer, see {@link #checkAgainIfAsking()}, and while the check runs,
     * which may have started with the settings from before.
     *
     * @param installer   the installer of the server, or null if it has none.
     * @param afterNotNow true to check, and ask, again after Not now too, or once the installer said what is missing,
     *                    as the next start by the user does: for a language server, which then starts, but not for a
     *                    debug adapter, which no debug run waits for.
     */
    @ApiStatus.Internal
    public static void checkAgainAfterChange(@Nullable ServerInstaller installer, boolean afterNotNow) {
        if (installer instanceof ServerInstallerBase base) {
            base.settingsChanges.incrementAndGet();
            if (!base.checkAgainIfAsking() && afterNotNow && base.isQuestionWanted() && base.askAgainIfDeclined()) {
                base.checkInstallation();
            }
        }
    }

    /**
     * Checks the installation again once a version of the runtime of the server was set for the given project, in which
     * the server may be, or not (#2968), if it is the project of the check: while the question waits for its answer,
     * see {@link #checkAgainIfAsking()}, and while the check runs. After Not now, the check runs without a question,
     * and the installation ends as installed, so that a language server starts, only if it passes now. Not on the EDT,
     * as it runs the check.
     *
     * @return true if the installation is checked again, and false if it is the one of another project.
     */
    @ApiStatus.Internal
    public boolean checkAgainAfterVersionSet(@NotNull Project project) {
        if (getProjectOfCheck() != project) {
            return false;
        }
        settingsChanges.incrementAndGet();
        var notNow = declined;
        if (checkAgainIfAsking() || notNow == null || !isQuestionWanted()) {
            return true;
        }
        try {
            if (checkServerInstalled(new EmptyProgressIndicator()) && selectProjectOfNextCheck(project, notNow)) {
                checkAgainAfterChange(this, true);
            }
        } catch (ProcessCanceledException e) {
            throw e;
        } catch (Exception e) {
            // Still not installed, as the user knows, who answered Not now
            LOGGER.info("The check of the installation failed once a version of its runtime was set", e);
        }
        return true;
    }

    /**
     * Has the next installation check in the given project, rather than in another one which asked for the installation
     * last, and may set no version, so that it would ask. Not if a start in another project, which shares this
     * installer, reset it since the given Not now: the next installation is the one of that project then. The reset
     * takes the monitor too, and that start selects its project after it, so that its selection comes last.
     *
     * @return true if the next installation checks in the given project.
     */
    private synchronized boolean selectProjectOfNextCheck(@NotNull Project project,
                                                          @NotNull ServerNotInstalledException notNow) {
        if (declined != notNow) {
            return false;
        }
        setProjectOfNextCheck(project);
        return true;
    }

    /**
     * Returns the project for which this installer checks whether the server is installed, or null for none.
     */
    protected @Nullable Project getProjectOfCheck() {
        return getProject();
    }

    /**
     * Has the next installation check in the given project, for an installer which the projects share. Called with the
     * monitor of this installer.
     */
    protected void setProjectOfNextCheck(@NotNull Project project) {
    }

    /**
     * Returns the {@code installer.json} of this installer, or null if it has none.
     */
    @ApiStatus.Internal
    public @Nullable ServerInstallerDescriptor getDeclaredInstaller() {
        return null;
    }

    /**
     * Withdraws the question of the given installer, whose server is removed, see {@link #withdrawQuestion()}, if it
     * waits for its answer, and has the installer ask no other one, as once a check which runs ends.
     */
    @ApiStatus.Internal
    public static void serverRemoved(@Nullable ServerInstaller installer) {
        if (installer instanceof ServerInstallerBase base) {
            base.serverRemoved = true;
            base.withdrawQuestion();
        }
    }

    /**
     * Withdraws the question of the given installer, whose server is switched off in its settings, see
     * {@link #withdrawQuestion()}, if it waits for its answer and no open project needs the server anymore.
     */
    @ApiStatus.Internal
    public static void withdrawUnwantedQuestion(@Nullable ServerInstaller installer) {
        if (installer instanceof ServerInstallerBase base && !base.isQuestionWanted()) {
            base.withdrawQuestion();
        }
    }

    private boolean isQuestionWanted() {
        return !serverRemoved && isServerEnabled();
    }

    /**
     * Returns false if the server is switched off in all open projects, so that nothing asks whether to install it
     * (#2924), and true otherwise.
     *
     * @return false if the server is switched off in all open projects, and true otherwise.
     */
    @ApiStatus.Internal
    protected boolean isServerEnabled() {
        return true;
    }

    /**
     * Returns true while the installation checks whether the server is installed, or waits for the answer to its
     * question, but not while it installs the server, nor once it is installed, as its start may have begun then: the
     * server starts once the installation ends, with the settings which it has then. Nor for an installation which
     * starts no server at its end, as Install if Needed, which starts only the server that it stopped, and not those of
     * other projects.
     *
     * @return true while the installation checks, or waits for the answer to its question.
     */
    @ApiStatus.Internal
    public boolean isCheckingOrAsking() {
        var status = this.status;
        var context = activeInstallationContext;
        return isInstallationInProgress() && (status == ServerInstallationStatus.NOT_INSTALLED
                || status == ServerInstallationStatus.CHECKING_INSTALLED)
                && (context == null || context.isStartServerAfterInstallation());
    }

    // Answers of a question which no user gave, without their stack traces
    private static final class CheckAgainException extends RuntimeException {
        CheckAgainException() {
            super("The installation is checked again", null, false, false);
        }
    }

    private static final class QuestionWithdrawnException extends RuntimeException {
        QuestionWithdrawnException() {
            super("The question whether to install the server is withdrawn", null, false, false);
        }
    }

    /**
     * Returns true while an installation runs, from its start until it ends, but not while it waits for the user to
     * answer whether to install the server, which an installation that the user asks for answers (#1958): another
     * installation would end it, and with it the start of the language server which it stopped for itself (#2657).
     *
     * @return true while an installation runs.
     */
    @ApiStatus.Internal
    public boolean isInstalling() {
        var future = installFuture;
        return future != null && !future.isDone() && pendingQuestion == null;
    }

    /**
     * Asks again the question which asks the user whether to install the server, while it waits for its answer, as the
     * user may have lost it, as with a balloon which went to the Notifications tool window (#1958). It asks it as a
     * reminder, whose answer answers the question: nothing is withdrawn or cancelled, so an answer which the user gives
     * meanwhile, to the question or to the reminder, is the one the installation goes on with. An answer to the
     * question withdraws the reminder.
     *
     * @return true if the question waits for its answer, and is asked again, false otherwise.
     */
    @ApiStatus.Internal
    public boolean askAgainIfAsking() {
        CompletableFuture<Boolean> answer;
        InstallQuestion question;
        synchronized (this) {
            answer = pendingQuestion;
            question = pendingInstallQuestion;
        }
        if (answer == null || question == null) {
            return false;
        }
        var reminder = question.ask(getProject());
        reminder.whenComplete((install, error) -> {
            // Install or Not now, as a dismissal, in the reminder answers the question; a withdrawn reminder doesn't
            if (error == null && install != null) {
                answer.complete(install);
            }
        });
        // Answered, as with the reminder or the question, or withdrawn, as by a reset: the reminder goes
        answer.whenComplete((install, error) -> reminder.cancel(true));
        return true;
    }

    /**
     * Returns true while an installation runs or waits for the answer to its question: it goes on in the project which
     * it started in, as a debug adapter, whose installer the projects share, does.
     *
     * @return true while an installation runs or waits for the answer to its question, false otherwise.
     */
    @ApiStatus.Internal
    public boolean isInstallationInProgress() {
        var future = installFuture;
        return future != null && !future.isDone();
    }

    /**
     * Resets this installer if the user answered Not now to the question which asks whether to install the server, so
     * that the next check of the installation asks again, as when the user starts the server (#1958), or if the
     * installer showed what is missing, so that the next check checks again (#2481).
     *
     * @return true if the user had answered Not now, or the installer showed what is missing, and this installer is
     * reset, false otherwise.
     */
    @ApiStatus.Internal
    public boolean askAgainIfDeclined() {
        synchronized (this) {
            if (declined == null) {
                return false;
            }
        }
        // Without the monitor of this installer, as the restart of a language server, which holds its own, calls this
        reset();
        return true;
    }

    /**
     * Records whether the run of the installer failed, as its output and its notification say. The installation still
     * ends as one whose run succeeded, and the server starts, as a run can report a failure for a server that it
     * installed, as when a command prints a warning on its standard error. See {@link #checkAgainIfRunFailed()}.
     *
     * @param runFailed true if the run of the installer failed, and false otherwise.
     */
    protected void setRunFailed(boolean runFailed) {
        this.runFailed = runFailed;
    }

    /**
     * Returns true if the last run of the installer failed, since the last reset. The installation then ended as one
     * whose run succeeded, and the server started, but it isn't done: a user-defined language server checks its
     * installation again at its first start in the next IDE session, and a debug adapter at its next debug run (see
     * {@link #checkAgainIfRunFailed()}), and they run the installer again if the check fails.
     *
     * @return true if the last run of the installer failed.
     */
    protected boolean hasRunFailed() {
        return runFailed;
    }

    /**
     * Resets this installer if its last run failed and its installation ended, so that the next check of the
     * installation checks again, and runs the installer again if the check fails, as at the next debug run of a debug
     * adapter, which the user starts (#2498). The check is quick when the run installed the server anyway, as when it
     * reported a failure for a warning on its standard error. Not for the checks of a language server for each of its
     * files, which would run a failing installer again for each file.
     *
     * @return true if the last run failed, and this installer is reset, false otherwise.
     */
    @ApiStatus.Internal
    public boolean checkAgainIfRunFailed() {
        synchronized (this) {
            var future = installFuture;
            if (!runFailed || future == null || !future.isDone()) {
                return false;
            }
        }
        // Without the monitor of this installer, as askAgainIfDeclined() does
        reset();
        return true;
    }

    /**
     * Returns the question to ask the user before the server, whose check found it not installed, is installed by
     * itself, as at its start, rather than on the user's request, or null to install it without asking, as by default
     * (#1958). A declarative installer asks when its {@code installer.json} says {@code "scope": "global"}, or a scope
     * which LSP4IJ doesn't know, as it installs the server into the user's environment outside LSP4IJ.
     *
     * @return the question to ask before the server is installed, or null to install it without asking.
     */
    @ApiStatus.Internal
    protected @Nullable InstallQuestion getInstallQuestion() {
        return null;
    }

    /**
     * Returns the message of the error of a server which isn't installed, as the user answered Not now to the question
     * which asks whether to install it: that it isn't installed, and, for a language server or a debug adapter, how to
     * install it (#1958).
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

    /**
     * Returns true if this installer checks something before each start of its server, as a {@code start} in its
     * {@code installer.json} that checks that the runtime which the server needs runs where it starts (#2502). The
     * base installer checks nothing. A subclass which checks overrides both this and
     * {@link #checkStart(Project, String, String, Map, Runnable)}, which runs only if this returns true.
     *
     * @return true if this installer checks something before each start of its server, and false otherwise.
     */
    @ApiStatus.Internal
    public boolean hasStartCheck() {
        return false;
    }

    /**
     * Checks, before a start of the server, as a debug session or the start of a language server, what this installer
     * checks then, in the directory where the server starts (#2502): the {@code start} of its {@code installer.json}.
     * It runs the commands of the check, so not on the EDT. The base installer checks nothing.
     *
     * @param project        the project of the start.
     * @param commandLine    the command which starts the server, or null if it is unknown.
     * @param startDirectory the directory where the server starts, or null if it starts in the IDE's working
     *                       directory, as a process without a directory of its own.
     * @param environment    the environment of the process of the server, which the commands of the check run in, or
     *                       null for the IDE's.
     * @param startAgain     what starts the server again, once an action of the message of a failed check, as one which
     *                       sets a version of the runtime for the project, fixed what made it fail, or null.
     * @param runtimePath    gets the PATH which the server has to start with, when it needs the runtime which LSP4IJ
     *                       installed (#3017).
     * @return why the server can't start, or null if it can.
     */
    @ApiStatus.Internal
    public @Nullable InstallerContext.StartFailure checkStart(@Nullable Project project,
                                                             @Nullable String commandLine,
                                                             @Nullable String startDirectory,
                                                             @Nullable Map<String, String> environment,
                                                             @Nullable Runnable startAgain,
                                                             @NotNull Consumer<String> runtimePath) {
        return null;
    }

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
