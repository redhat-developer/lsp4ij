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
package com.redhat.devtools.lsp4ij.dap.client;

import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import org.eclipse.lsp4j.debug.ProgressEndEventArguments;
import org.eclipse.lsp4j.debug.ProgressStartEventArguments;
import org.eclipse.lsp4j.debug.ProgressUpdateEventArguments;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Shows the progress that a DAP server reports with the
 * <a href="https://microsoft.github.io/debug-adapter-protocol/specification#Events_ProgressStart">progressStart</a>,
 * <a href="https://microsoft.github.io/debug-adapter-protocol/specification#Events_ProgressUpdate">progressUpdate</a>
 * and <a href="https://microsoft.github.io/debug-adapter-protocol/specification#Events_ProgressEnd">progressEnd</a>
 * events, which it sends once the client declares {@code supportsProgressReporting}: each progress is an IntelliJ
 * background task, titled with the name of the debug session and the title of the progress, which shows its message
 * and its percentage. As in VS Code, a progress that ends within {@value #SHOW_DELAY_MILLIS} ms shows no task.
 * <p>
 * The ids of the progresses are unique within a debug session only, so each {@link DAPClient}, a child session's too,
 * has its own manager.
 * <p>
 * The user can cancel a progress that the DAP server says is {@code cancellable}: the DAP server then gets the
 * <a href="https://microsoft.github.io/debug-adapter-protocol/specification#Base_Protocol_Cancel">cancel</a> request
 * with its {@code progressId}, as VS Code sends it, whether the DAP server declares {@code supportsCancelRequest} or
 * not: vscode-js-debug, for one, accepts it without declaring it. The DAP server still ends the progress with
 * {@code progressEnd}, and its updates until then are ignored.
 */
final class DAPProgressManager {

    /**
     * How long a progress goes on before its task shows, in milliseconds, as in VS Code.
     */
    static final long SHOW_DELAY_MILLIS = 500;

    // How long a task waits for a change of its progress before it checks whether the user cancelled it
    private static final long CANCEL_CHECK_MILLIS = 100;

    private final @NotNull Project project;
    private final @NotNull String sessionName;
    private final @NotNull Consumer<String> sendCancel;
    private final long showDelayMillis;
    private final Map<String, DAPProgress> progresses = new ConcurrentHashMap<>();
    private volatile boolean disposed;

    /**
     * Creates the progress manager of a debug session.
     *
     * @param project     the project.
     * @param sessionName the name of the debug session, which the title of each task starts with.
     * @param sendCancel  sends the {@code cancel} request for the progress of the given id.
     */
    DAPProgressManager(@NotNull Project project, @NotNull String sessionName, @NotNull Consumer<String> sendCancel) {
        this(project, sessionName, sendCancel, SHOW_DELAY_MILLIS);
    }

    @VisibleForTesting
    DAPProgressManager(@NotNull Project project,
                       @NotNull String sessionName,
                       @NotNull Consumer<String> sendCancel,
                       long showDelayMillis) {
        this.project = project;
        this.sessionName = sessionName;
        this.sendCancel = sendCancel;
        this.showDelayMillis = showDelayMillis;
    }

    /**
     * Starts the progress of the given {@code progressStart} event, whose task shows unless it ends first. A second
     * {@code progressStart} with the id of a progress which goes on is ignored.
     *
     * @param args the {@code progressStart} event.
     */
    void start(@NotNull ProgressStartEventArguments args) {
        String id = args.getProgressId();
        if (id == null || disposed) {
            return;
        }
        String title = DAPBundle.message("dap.progress.title", sessionName, Objects.requireNonNullElse(args.getTitle(), ""));
        var progress = new DAPProgress(id, title, Boolean.TRUE.equals(args.getCancellable()), args.getMessage(), args.getPercentage());
        if (progresses.putIfAbsent(id, progress) != null) {
            return;
        }
        AppExecutorUtil.getAppScheduledExecutorService().schedule(() -> show(progress), showDelayMillis, TimeUnit.MILLISECONDS);
    }

    /**
     * Updates the message and the percentage of the progress of the given {@code progressUpdate} event. An update
     * without a message keeps the message, and one without a percentage shows none, as the specification says. A
     * progress which the user cancelled ignores its updates.
     *
     * @param args the {@code progressUpdate} event.
     */
    void update(@NotNull ProgressUpdateEventArguments args) {
        var progress = getProgress(args.getProgressId());
        if (progress != null && !progress.isCancelled()) {
            progress.update(args.getMessage(), args.getPercentage());
        }
    }

    /**
     * Ends the progress of the given {@code progressEnd} event, and its task.
     *
     * @param args the {@code progressEnd} event.
     */
    void end(@NotNull ProgressEndEventArguments args) {
        String id = args.getProgressId();
        var progress = id != null ? progresses.remove(id) : null;
        if (progress != null) {
            progress.end();
        }
    }

    /**
     * Ends all the progresses and their tasks, as when the debug session ends: no {@code progressEnd} comes then.
     */
    void dispose() {
        disposed = true;
        progresses.values().forEach(DAPProgress::end);
        progresses.clear();
    }

    /**
     * Returns the progress of the given id which goes on, and null when there is none.
     */
    @VisibleForTesting
    @Nullable DAPProgress getProgress(@Nullable String id) {
        return id != null ? progresses.get(id) : null;
    }

    /**
     * Shows the task of the given progress, unless it ended meanwhile.
     */
    private void show(@NotNull DAPProgress progress) {
        if (progress.isEnded() || disposed) {
            return;
        }
        var task = new Task.Backgroundable(project, progress.getTitle(), progress.isCancellable()) {
            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                follow(progress, indicator);
            }
        };
        // Not in the thread of the scheduled executor: in a headless application, as in tests, the platform runs a
        // background task in the thread that starts it
        AppExecutorUtil.getAppExecutorService().execute(() -> ProgressManager.getInstance().run(task));
    }

    /**
     * Shows the given progress in the given indicator until it ends, or until the user cancels it, which sends the
     * {@code cancel} request for it.
     *
     * @param progress  the progress.
     * @param indicator the indicator of its task.
     */
    @VisibleForTesting
    void follow(@NotNull DAPProgress progress, @NotNull ProgressIndicator indicator) {
        while (!progress.isEnded() && !disposed) {
            progress.showIn(indicator);
            if (indicator.isCanceled()) {
                cancel(progress);
                return;
            }
            try {
                progress.awaitChange(CANCEL_CHECK_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /**
     * Cancels the given progress, once: the DAP server gets the {@code cancel} request with its id.
     */
    private void cancel(@NotNull DAPProgress progress) {
        if (progress.markCancelled()) {
            sendCancel.accept(progress.getId());
        }
    }

    /**
     * A progress of the DAP server: what its task shows, which the events of the DAP server change.
     */
    static final class DAPProgress {

        private final @NotNull String id;
        private final @NotNull String title;
        private final boolean cancellable;
        private volatile @Nullable String message;
        private volatile @Nullable Double percentage;
        private volatile boolean ended;
        private final AtomicBoolean cancelled = new AtomicBoolean();
        // Released at each change, which the task waits for
        private final Semaphore changed = new Semaphore(0);

        DAPProgress(@NotNull String id,
                    @NotNull String title,
                    boolean cancellable,
                    @Nullable String message,
                    @Nullable Double percentage) {
            this.id = id;
            this.title = title;
            this.cancellable = cancellable;
            this.message = message;
            this.percentage = percentage;
        }

        @NotNull String getId() {
            return id;
        }

        @NotNull String getTitle() {
            return title;
        }

        boolean isCancellable() {
            return cancellable;
        }

        @Nullable String getMessage() {
            return message;
        }

        /**
         * Returns the fraction of the percentage of the progress, between 0 and 1, and null when it has none.
         */
        @Nullable Double getFraction() {
            return toFraction(percentage);
        }

        boolean isEnded() {
            return ended;
        }

        boolean isCancelled() {
            return cancelled.get();
        }

        void update(@Nullable String message, @Nullable Double percentage) {
            if (message != null) {
                this.message = message;
            }
            this.percentage = percentage;
            changed.release();
        }

        void end() {
            ended = true;
            changed.release();
        }

        /**
         * Marks the progress as cancelled, and returns true the first time.
         */
        boolean markCancelled() {
            return cancelled.compareAndSet(false, true);
        }

        void awaitChange(long timeoutMillis) throws InterruptedException {
            if (changed.tryAcquire(timeoutMillis, TimeUnit.MILLISECONDS)) {
                // The next wait is for the changes after the ones that the task shows now
                changed.drainPermits();
            }
        }

        /**
         * Shows the message and the percentage of the progress in the given indicator, whose text is its title.
         */
        void showIn(@NotNull ProgressIndicator indicator) {
            indicator.setText2(Objects.requireNonNullElse(message, ""));
            Double fraction = getFraction();
            indicator.setIndeterminate(fraction == null);
            if (fraction != null) {
                indicator.setFraction(fraction);
            }
        }

        /**
         * Returns the fraction of the given percentage, between 0 and 1, and null when there is none.
         */
        static @Nullable Double toFraction(@Nullable Double percentage) {
            return percentage != null ? Math.min(1.0, Math.max(0.0, percentage / 100)) : null;
        }
    }
}
