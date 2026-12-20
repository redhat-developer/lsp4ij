/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.client.features;

import com.redhat.devtools.lsp4ij.features.workspaceFolder.ProjectWorkspaceFolderStrategy;
import com.redhat.devtools.lsp4ij.features.workspaceFolder.WorkspaceFolderStrategy;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedWorkspaceFolderFeature;
import junit.framework.TestCase;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Tests the workspace folder strategy that {@link LSPWorkspaceFolderFeature#getStrategy()} keeps when threads create it
 * at once, or when it is reset while it is created, as the workspace folder feature of a user-defined language server
 * resets it as its language server stops, after a change of its configuration (#2768).
 */
public class LSPWorkspaceFolderFeatureTest extends TestCase {

    // Only ends a hang: a wait whose condition is met returns at once
    private static final int TIMEOUT = 60;

    private ExecutorService executor;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        executor = Executors.newCachedThreadPool();
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            executor.shutdownNow();
        } finally {
            super.tearDown();
        }
    }

    public void testAStrategyCreatedBeforeAResetIsNotKept() throws Exception {
        var feature = new CreatingFeature();
        var creating = new CountDownLatch(1);
        var reset = new CountDownLatch(1);
        // Only the first strategy is created before the reset, and waits for it
        feature.creation = () -> {
            feature.creation = null;
            creating.countDown();
            await(reset);
        };
        var asking = CompletableFuture.supplyAsync(feature::getStrategy, executor);
        assertTrue(creating.await(TIMEOUT, TimeUnit.SECONDS));

        // As the stop of the language server does after a change of the configuration, while the strategy of the
        // configuration before is created. The reset doesn't wait for it
        feature.reset();
        reset.countDown();

        var strategy = asking.get(TIMEOUT, TimeUnit.SECONDS);
        assertEquals("The strategy must be created again after the reset", 2, feature.created.size());
        assertSame("The strategy created after the reset must be used", feature.created.get(1), strategy);
        assertSame(strategy, feature.getStrategy());
    }

    public void testThreadsThatCreateTheStrategyAtOnceGetTheSameOne() throws Exception {
        var feature = new CreatingFeature();
        // Each thread waits until the other one creates a strategy too, so neither finds the strategy of the other
        var bothCreating = new CyclicBarrier(2);
        feature.creation = () -> await(bothCreating);
        var first = CompletableFuture.supplyAsync(feature::getStrategy, executor);
        var second = CompletableFuture.supplyAsync(feature::getStrategy, executor);

        var strategy = first.get(TIMEOUT, TimeUnit.SECONDS);
        assertSame(strategy, second.get(TIMEOUT, TimeUnit.SECONDS));
        assertEquals(2, feature.created.size());
        assertSame(strategy, feature.getStrategy());
    }

    private static void await(@NotNull CountDownLatch latch) {
        try {
            assertTrue(latch.await(TIMEOUT, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static void await(@NotNull CyclicBarrier barrier) {
        try {
            barrier.await(TIMEOUT, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The workspace folder feature of a user-defined language server, whose strategies the test creates rather than
     * the settings, and which runs what the test gives before it creates one.
     */
    private static final class CreatingFeature extends UserDefinedWorkspaceFolderFeature {

        // The strategies that were created, in the order in which their creation ended
        final List<WorkspaceFolderStrategy> created = new CopyOnWriteArrayList<>();
        // Runs as each strategy is created, before it is
        volatile @Nullable Runnable creation;

        @Override
        protected @NotNull WorkspaceFolderStrategy createStrategy() {
            var beforeCreation = creation;
            if (beforeCreation != null) {
                beforeCreation.run();
            }
            var strategy = new ProjectWorkspaceFolderStrategy();
            created.add(strategy);
            return strategy;
        }
    }
}
