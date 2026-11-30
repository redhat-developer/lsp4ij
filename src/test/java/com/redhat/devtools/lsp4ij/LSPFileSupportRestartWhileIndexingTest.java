/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij;

import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.DumbService;
import com.intellij.testFramework.DumbModeTestUtils;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;

/**
 * A restart of the highlighting of a file that comes while the project is indexed waits for the end of indexing
 * (#2363), as {@link LSPFileSupport#restartDaemonCodeAnalyzerWithDebounce()} means it to: the daemon runs only the
 * passes that are dumb-aware meanwhile, and restarts the highlighting of every file once indexing ends.
 */
public class LSPFileSupportRestartWhileIndexingTest extends LSPCodeInsightFixtureTestCase {

    public LSPFileSupportRestartWhileIndexingTest() {
        super("*.ts");
    }

    public void testARestartRequestedWhileIndexingRunsOnceIndexingEnds() {
        var project = myFixture.getProject();
        var file = myFixture.configureByText("test.ts", "const x = 1;");
        var support = LSPFileSupport.getSupport(file);
        support.setRestartDebounce(Duration.ofMillis(10));
        // Whether the project was still indexed when the highlighting restarted
        var restartedWhileIndexing = new CompletableFuture<Boolean>();
        support.setRestartHook(() -> restartedWhileIndexing.complete(DumbService.isDumb(project)));
        var indexing = DumbModeTestUtils.startEternalDumbModeTask(project);
        boolean indexed = false;
        try {
            var before = support.getLastRestart();
            support.restartDaemonCodeAnalyzerWithDebounce();
            PlatformTestUtil.waitWithEventsDispatching("the debounce must submit the restart",
                    () -> support.getLastRestart() != before, IN_MEMORY_TIMEOUT_SECONDS);
            // An action submitted after the restart, which doesn't wait for the end of indexing: once it has run on the
            // EDT, a restart that doesn't wait would most likely have run too, and a restart that waits can't have
            var later = ReadAction.nonBlocking(() -> true)
                    .finishOnUiThread(ModalityState.any(), result -> {
                    })
                    .submit(AppExecutorUtil.getAppExecutorService());
            PlatformTestUtil.waitWithEventsDispatching("the later action must run", later::isDone,
                    IN_MEMORY_TIMEOUT_SECONDS);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertFalse("The restart must wait for the end of indexing", restartedWhileIndexing.isDone());

            DumbModeTestUtils.endEternalDumbModeTaskAndWaitForSmartMode(project, indexing);
            indexed = true;

            PlatformTestUtil.waitWithEventsDispatching("the restart must run once indexing ends",
                    restartedWhileIndexing::isDone, IN_MEMORY_TIMEOUT_SECONDS);
            assertFalse("The restart must run once indexing has ended", restartedWhileIndexing.join());
        } finally {
            if (!indexed) {
                DumbModeTestUtils.endEternalDumbModeTask(indexing);
            }
            support.setRestartHook(null);
        }
    }
}
