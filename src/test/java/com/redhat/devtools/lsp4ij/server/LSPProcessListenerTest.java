/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.server;

import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.process.NopProcessHandler;
import com.intellij.execution.process.ProcessEvent;
import com.intellij.execution.process.ProcessOutputTypes;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.installation.download.LogRecorder;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The output of the process of a language server which comes once LSP4IJ no longer reads it, as the answer to the
 * shutdown request at a project close, is no crash when LSP4IJ stopped the connection: it is dropped, and the process
 * isn't stopped again (#2538). Without a stop, it still is a crash.
 */
public class LSPProcessListenerTest extends BasePlatformTestCase {

    private static final String CRASH = "LSP process crashes.";

    public void testTheOutputOfAStoppedLanguageServerWhichNothingReadsIsNoCrash() throws Exception {
        var provider = new OSProcessStreamConnectionProvider(new GeneralCommandLine("java"));
        var listener = new LSPProcessListener(provider);
        var process = new RecordingProcessHandler();
        readOnceOnAThreadWhichEnds(listener, process);
        provider.stop();

        try (var log = new LogRecorder(LSPProcessListener.class.getName())) {
            listener.onTextAvailable(new ProcessEvent(process, "the answer to the shutdown"), ProcessOutputTypes.STDOUT);

            assertFalse(log.output(), log.lines().stream().anyMatch(line -> line.contains(CRASH)));
        }
        assertFalse("the stopped process isn't stopped again", process.destroyed.get());
    }

    public void testTheOutputOfALanguageServerWhichNothingReadsWithoutAStopIsACrash() throws Exception {
        var provider = new OSProcessStreamConnectionProvider(new GeneralCommandLine("java"));
        var listener = new LSPProcessListener(provider);
        var process = new RecordingProcessHandler();
        readOnceOnAThreadWhichEnds(listener, process);

        try (var log = new LogRecorder(LSPProcessListener.class.getName())) {
            listener.onTextAvailable(new ProcessEvent(process, "a message"), ProcessOutputTypes.STDOUT);

            assertTrue(log.output(), log.lines().stream().anyMatch(line -> line.contains(CRASH) && line.contains("Read end dead")));
        }
        // ExecutionManagerImpl.stopProcess stops the process in a coroutine, after it returns
        PlatformTestUtil.waitWithEventsDispatching("the process is stopped", process.destroyed::get, 30);
    }

    /**
     * Gives the listener the output of the process, which a thread reads, as LSP4IJ does, and which then ends, as the
     * reading of a stopped connection does: the listener then can't give the output to anyone.
     */
    private static void readOnceOnAThreadWhichEnds(@NotNull LSPProcessListener listener,
                                                   @NotNull RecordingProcessHandler process) throws InterruptedException {
        listener.onTextAvailable(new ProcessEvent(process, "a"), ProcessOutputTypes.STDOUT);
        var reader = new Thread(() -> {
            try {
                assertEquals('a', listener.getInputStream().read());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }, "LSP4IJ test reader");
        reader.start();
        reader.join(10_000);
        assertFalse("the reader has ended", reader.isAlive());
    }

    /**
     * A process handler which tells whether it was asked to stop its process.
     */
    private static class RecordingProcessHandler extends NopProcessHandler {

        private final AtomicBoolean destroyed = new AtomicBoolean();

        RecordingProcessHandler() {
            // A process handler is only stopped once it has started
            startNotify();
        }

        @Override
        protected void destroyProcessImpl() {
            destroyed.set(true);
            super.destroyProcessImpl();
        }

        @Override
        protected void detachProcessImpl() {
            destroyed.set(true);
            super.detachProcessImpl();
        }
    }
}
