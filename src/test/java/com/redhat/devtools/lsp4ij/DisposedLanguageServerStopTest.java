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
package com.redhat.devtools.lsp4ij;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.mock.MockConnectionProvider;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import org.eclipse.lsp4j.DidCloseTextDocumentParams;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.jetbrains.annotations.NotNull;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * When its project closes, a language server is disposed, and its stop ends at once, on the EDT. It still writes to the
 * language server the notifications queued before the stop, as the didClose of the file closed last, then the
 * shutdown request and the exit notification, before it closes the connection, as LSP says (#2538).
 */
public class DisposedLanguageServerStopTest extends BasePlatformTestCase {

    private RecordingServerDefinition serverDefinition;
    private LanguageServerWrapper wrapper;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        MockLanguageServer.reset();
        serverDefinition = new RecordingServerDefinition();
        wrapper = new LanguageServerWrapper(getProject(), serverDefinition);
        Disposer.register(getTestRootDisposable(), wrapper);
    }

    public void testADisposedLanguageServerIsSentTheNotificationsQueuedBeforeItsStopThenTheShutdownAndTheExit() throws Exception {
        assertNotNull("the language server starts", wrapper.getInitializedServer().get(30, TimeUnit.SECONDS));
        // The dispatcher is still busy, as on a slow machine, when the didClose of the file closed last is queued and
        // the project closes. It is freed 200 ms later: well within the second that the stop waits for it
        var busy = new CompletableFuture<Void>();
        wrapper.sendNotification(server -> {
            busy.join();
            return server;
        });
        wrapper.sendNotification(server -> {
            server.getTextDocumentService().didClose(new DidCloseTextDocumentParams(new TextDocumentIdentifier("file:///last.foo")));
            return server;
        });
        busy.completeAsync(() -> null, CompletableFuture.delayedExecutor(200, TimeUnit.MILLISECONDS));
        try {
            // As when its project closes, on the EDT
            wrapper.dispose();
        } finally {
            busy.complete(null);
        }

        assertTrue("the dispose stops the connection", serverDefinition.writtenAtStop.isDone());
        String written = serverDefinition.writtenAtStop.get();
        int didClose = written.indexOf("\"method\":\"textDocument/didClose\"");
        int shutdown = written.indexOf("\"method\":\"shutdown\"");
        int exit = written.indexOf("\"method\":\"exit\"");
        assertTrue("the didClose is written before the connection closes: " + written, didClose >= 0);
        assertTrue("then the shutdown request: " + written, shutdown > didClose);
        assertTrue("then the exit notification: " + written, exit > shutdown);
    }

    /**
     * A definition of the mock language server whose connection keeps what LSP4IJ writes to the language server, and
     * gives what it wrote when it is stopped.
     */
    private static class RecordingServerDefinition extends MockLanguageServerDefinition {

        private final CompletableFuture<String> writtenAtStop = new CompletableFuture<>();

        RecordingServerDefinition() {
            super("test-server-disposed-stop", false);
        }

        @Override
        public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
            var written = new ByteArrayOutputStream();
            return new MockConnectionProvider(getServer()) {
                @Override
                public OutputStream getOutputStream() {
                    var output = super.getOutputStream();
                    return new OutputStream() {
                        @Override
                        public void write(int b) throws IOException {
                            output.write(b);
                            synchronized (written) {
                                written.write(b);
                            }
                        }

                        @Override
                        public void write(byte @NotNull [] b, int off, int len) throws IOException {
                            output.write(b, off, len);
                            synchronized (written) {
                                written.write(b, off, len);
                            }
                        }

                        @Override
                        public void flush() throws IOException {
                            output.flush();
                        }

                        @Override
                        public void close() throws IOException {
                            output.close();
                        }
                    };
                }

                @Override
                public synchronized void stop() {
                    synchronized (written) {
                        writtenAtStop.complete(written.toString(StandardCharsets.UTF_8));
                    }
                    super.stop();
                }
            };
        }
    }
}
