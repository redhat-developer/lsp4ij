/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.settings;

import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerSettings;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * The settings page of a user-defined language server reads its command, its transport and its inputs as one snapshot,
 * under the lock under which an installer writes them together (UICommandLineUpdater): an installer update which lands
 * while the page resets can't leave the old command with the new transport, which the baseline of the installer updates
 * would then record (#2657).
 */
public class LanguageServerViewResetSnapshotTest extends BasePlatformTestCase {

    private static final long BOUND_MILLIS = TimeUnit.SECONDS.toMillis(30);
    // How long the installer waits for the reset to wait for it, before it ends its write all the same
    private static final long WAIT_MILLIS = TimeUnit.SECONDS.toMillis(5);
    private static final String INSTALLED_COMMAND = "server --port ${port}";
    private static final UserDefinedTransport INSTALLED_TRANSPORT =
            UserDefinedTransport.of(UserDefinedTransport.Mode.START_AND_CONNECT, null, 0);

    private UserDefinedLanguageServerDefinition definition;
    private @Nullable LanguageServerView view;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        definition = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), null, "Test server", null,
                null, "server --stdio", null, Map.of(), false, null, false, null, null, null, null,
                null, null);
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), definition, List.of());
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            if (view != null) {
                Disposer.dispose(view);
            }
            LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), definition);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheCommandAndTheTransportOfAResetAreThoseOfOneWriteOfAnInstaller() throws Exception {
        var settings = Objects.requireNonNull(UserDefinedLanguageServerSettings.getInstance()
                .getUserDefinedLanguageServerSettings(definition.getId()));
        assertEquals(UserDefinedTransport.STDIO, settings.getTransport());
        view = new LanguageServerView(definition, null, false, getProject());
        Thread edt = Thread.currentThread();
        var halfWritten = new CountDownLatch(1);
        // An installer writes the command, and then the transport, under the lock of the definition
        var installer = new Thread(() -> {
            synchronized (definition) {
                settings.setCommandLine(INSTALLED_COMMAND);
                halfWritten.countDown();
                // Until the reset waits for the lock, or for a while if it doesn't
                waitUntilBlockedBy(edt, Thread.currentThread());
                settings.setTransport(INSTALLED_TRANSPORT);
            }
        }, "Installer");
        installer.start();
        assertTrue(halfWritten.await(BOUND_MILLIS, TimeUnit.MILLISECONDS));

        view.reset();
        installer.join(BOUND_MILLIS);

        assertEquals(INSTALLED_COMMAND, view.getCommandLine());
        assertEquals("the transport of the same write as the command, not the one before it",
                INSTALLED_TRANSPORT, view.getTransport());
    }

    /**
     * Waits until the given thread is blocked on a lock which the given owner holds, for {@link #WAIT_MILLIS} at most.
     */
    private static void waitUntilBlockedBy(@NotNull Thread thread, @NotNull Thread owner) {
        var threads = ManagementFactory.getThreadMXBean();
        long end = System.currentTimeMillis() + WAIT_MILLIS;
        while (System.currentTimeMillis() < end) {
            if (thread.getState() == Thread.State.BLOCKED) {
                var info = threads.getThreadInfo(thread.threadId());
                if (info != null && info.getLockOwnerId() == owner.threadId()) {
                    return;
                }
            }
            try {
                Thread.sleep(1);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
