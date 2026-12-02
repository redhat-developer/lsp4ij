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

import com.intellij.openapi.progress.util.ProgressIndicatorBase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.concurrency.AppExecutorUtil;
import org.eclipse.lsp4j.debug.ProgressEndEventArguments;
import org.eclipse.lsp4j.debug.ProgressStartEventArguments;
import org.eclipse.lsp4j.debug.ProgressUpdateEventArguments;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * The progress events of a DAP server: what each progress shows, its end, and its cancel by the user (#2107).
 */
public class DAPProgressManagerTest extends BasePlatformTestCase {

    private static final int BOUND_SECONDS = 30;

    // So long that no task shows during a test, which drives the task itself with follow()
    private static final long NO_TASK_DELAY_MILLIS = TimeUnit.HOURS.toMillis(1);

    private final List<String> cancels = new CopyOnWriteArrayList<>();
    private DAPProgressManager manager;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        manager = new DAPProgressManager(getProject(), "app", cancels::add, NO_TASK_DELAY_MILLIS);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            manager.dispose();
        } finally {
            super.tearDown();
        }
    }

    public void testAProgressHasTheTitleOfItsSessionAndItsMessageAndPercentage() {
        manager.start(start("1", "Indexing", "symbols", 25.0, false));

        var progress = progress("1");
        assertEquals("app: Indexing", progress.getTitle());
        assertEquals("symbols", progress.getMessage());
        assertEquals(0.25, progress.getFraction());
        assertFalse(progress.isCancellable());
    }

    public void testAnUpdateWithoutAMessageKeepsItAndOneWithoutAPercentageShowsNone() {
        manager.start(start("1", "Indexing", "symbols", 25.0, false));

        manager.update(update("1", "types", 50.0));
        assertEquals("types", progress("1").getMessage());
        assertEquals(0.5, progress("1").getFraction());

        // DAP: "If omitted, the previous message (if any) is used", and without a percentage none is shown
        manager.update(update("1", null, null));
        assertEquals("types", progress("1").getMessage());
        assertNull(progress("1").getFraction());
    }

    public void testThePercentageIsAFractionBetweenZeroAndOne() {
        assertEquals(0.0, DAPProgressManager.DAPProgress.toFraction(-5.0));
        assertEquals(0.5, DAPProgressManager.DAPProgress.toFraction(50.0));
        assertEquals(1.0, DAPProgressManager.DAPProgress.toFraction(150.0));
        assertNull(DAPProgressManager.DAPProgress.toFraction(null));
    }

    public void testASecondStartOfAProgressWhichGoesOnIsIgnored() {
        manager.start(start("1", "Indexing", "symbols", null, false));
        manager.start(start("1", "Loading", "modules", null, true));

        assertEquals("app: Indexing", progress("1").getTitle());
        assertFalse(progress("1").isCancellable());
    }

    public void testTheEndOfAProgressEndsItsTaskAndForgetsIt() {
        manager.start(start("1", "Indexing", null, null, false));
        var progress = progress("1");
        var indicator = new ProgressIndicatorBase();
        var task = follow(progress, indicator);

        manager.update(update("1", "types", 40.0));
        PlatformTestUtil.waitWithEventsDispatching("the task shows the update",
                () -> "types".equals(indicator.getText2()) && indicator.getFraction() == 0.4, BOUND_SECONDS);

        manager.end(end("1"));
        PlatformTestUtil.waitWithEventsDispatching("the task ends with its progress", task::isDone, BOUND_SECONDS);
        assertNull(manager.getProgress("1"));
        assertTrue(progress.isEnded());
        assertEquals(List.of(), cancels);
    }

    public void testAProgressWithoutAPercentageIsIndeterminate() {
        manager.start(start("1", "Indexing", "symbols", null, false));
        var indicator = new ProgressIndicatorBase();
        var task = follow(progress("1"), indicator);

        PlatformTestUtil.waitWithEventsDispatching("the task shows the progress",
                () -> "symbols".equals(indicator.getText2()), BOUND_SECONDS);
        assertTrue(indicator.isIndeterminate());

        manager.end(end("1"));
        PlatformTestUtil.waitWithEventsDispatching("the task ends with its progress", task::isDone, BOUND_SECONDS);
    }

    public void testCancellingATaskSendsCancelOnceAndIgnoresTheUpdatesUntilTheEnd() {
        manager.start(start("1", "Waiting for browser approval", null, null, true));
        var progress = progress("1");
        assertTrue(progress.isCancellable());
        var indicator = new ProgressIndicatorBase();
        var task = follow(progress, indicator);

        indicator.cancel();
        PlatformTestUtil.waitWithEventsDispatching("the cancelled task ends", task::isDone, BOUND_SECONDS);
        assertEquals(List.of("1"), cancels);
        assertTrue(progress.isCancelled());

        // DAP: "A client should not assume that progress just got cancelled", so it goes on until its end
        manager.update(update("1", "still waiting", 10.0));
        assertNull(progress.getMessage());
        assertSame(progress, manager.getProgress("1"));
        manager.end(end("1"));
        assertNull(manager.getProgress("1"));
        assertEquals(List.of("1"), cancels);
    }

    public void testTheEndOfTheSessionEndsItsProgresses() {
        manager.start(start("1", "Indexing", null, null, false));
        manager.start(start("2", "Loading", null, null, false));
        var first = progress("1");
        var second = progress("2");
        var task = follow(first, new ProgressIndicatorBase());

        manager.dispose();
        PlatformTestUtil.waitWithEventsDispatching("the task ends with its session", task::isDone, BOUND_SECONDS);
        assertTrue(first.isEnded());
        assertTrue(second.isEnded());
        assertNull(manager.getProgress("1"));

        // A progress which starts after the end of the session is ignored
        manager.start(start("3", "Late", null, null, false));
        assertNull(manager.getProgress("3"));
    }

    public void testATaskShowsOnceTheProgressHasGoneOnForTheDelay() {
        var shown = new DAPProgressManager(getProject(), "app", cancels::add, 0);
        try {
            shown.start(start("1", "Indexing", null, null, false));
            var progress = Objects.requireNonNull(shown.getProgress("1"));
            shown.update(update("1", "types", 30.0));
            // The task runs in a background thread, which follows the progress until its end
            shown.end(end("1"));
            assertTrue(progress.isEnded());
            assertNull(shown.getProgress("1"));
        } finally {
            shown.dispose();
        }
    }

    private @NotNull DAPProgressManager.DAPProgress progress(@NotNull String id) {
        var progress = manager.getProgress(id);
        assertNotNull("the progress " + id + " goes on", progress);
        return progress;
    }

    /**
     * Runs the task of the given progress, with the given indicator, in a background thread, as IntelliJ runs it.
     */
    private @NotNull CompletableFuture<Void> follow(@NotNull DAPProgressManager.DAPProgress progress,
                                                    @NotNull ProgressIndicatorBase indicator) {
        return CompletableFuture.runAsync(() -> manager.follow(progress, indicator), AppExecutorUtil.getAppExecutorService());
    }

    private static ProgressStartEventArguments start(@NotNull String id, @NotNull String title, @Nullable String message,
                                                     @Nullable Double percentage, boolean cancellable) {
        var args = new ProgressStartEventArguments();
        args.setProgressId(id);
        args.setTitle(title);
        args.setMessage(message);
        args.setPercentage(percentage);
        args.setCancellable(cancellable);
        return args;
    }

    private static ProgressUpdateEventArguments update(@NotNull String id, @Nullable String message, @Nullable Double percentage) {
        var args = new ProgressUpdateEventArguments();
        args.setProgressId(id);
        args.setMessage(message);
        args.setPercentage(percentage);
        return args;
    }

    private static ProgressEndEventArguments end(@NotNull String id) {
        var args = new ProgressEndEventArguments();
        args.setProgressId(id);
        return args;
    }
}
