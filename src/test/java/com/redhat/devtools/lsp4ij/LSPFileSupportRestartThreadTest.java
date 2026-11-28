/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;

/**
 * The highlighting of a file restarts on the EDT (#2356). The daemon applies a pass on the EDT once it has checked that
 * the pass isn't cancelled, so a restart from another thread can come in between: the pass it cancels is then applied,
 * and when it had nothing to do, it marks the file as highlighted again, which loses the restart.
 */
public class LSPFileSupportRestartThreadTest extends LSPCodeInsightFixtureTestCase {

    public LSPFileSupportRestartThreadTest() {
        super("*.ts");
    }

    public void testTheHighlightingRestartsOnTheEdt() {
        var file = myFixture.configureByText("test.ts", "const x = 1;");
        var support = LSPFileSupport.getSupport(file);
        support.setRestartDebounce(Duration.ofMillis(10));
        var onTheEdt = new CompletableFuture<Boolean>();
        support.setRestartHook(() -> onTheEdt.complete(ApplicationManager.getApplication().isDispatchThread()));
        try {
            support.restartDaemonCodeAnalyzerWithDebounce();

            PlatformTestUtil.waitWithEventsDispatching("the highlighting of the file must restart", onTheEdt::isDone,
                    IN_MEMORY_TIMEOUT_SECONDS);
            assertTrue("The highlighting must restart on the EDT", onTheEdt.join());
        } finally {
            support.setRestartHook(null);
        }
    }
}
