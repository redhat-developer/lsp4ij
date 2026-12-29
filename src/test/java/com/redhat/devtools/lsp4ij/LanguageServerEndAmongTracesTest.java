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
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.lifecycle.LanguageServerLifecycleManager;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.CannotStartProcessException;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.ProjectLanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.eclipse.lsp4j.MessageParams;
import org.eclipse.lsp4j.MessageType;
import org.eclipse.lsp4j.jsonrpc.RemoteEndpoint;
import org.eclipse.lsp4j.jsonrpc.messages.NotificationMessage;
import org.eclipse.lsp4j.jsonrpc.services.GenericEndpoint;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * The end of a language server has its place among the traces, and among the log lines, which the LSP console hasn't
 * shown yet, so that what shows them, at any time, shows it after those from before it and before those of the next
 * start (#2921).
 */
public class LanguageServerEndAmongTracesTest extends LSPCodeInsightFixtureTestCase {

    private MockLanguageServerDefinition definition;
    private LanguageServerWrapper languageServer;
    private boolean startFails;

    public LanguageServerEndAmongTracesTest() {
        super("*.ts");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        definition = new MockLanguageServerDefinition("end-among-traces-server", false) {
            @Override
            public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
                if (startFails) {
                    throw new IllegalStateException("The connection failed");
                }
                return super.createConnectionProvider(project);
            }
        };
        var project = myFixture.getProject();
        LanguageServersRegistry.getInstance().addServerDefinition(project, definition,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.endamongtraces"),
                        "plaintext")));
        setTrace(ServerTrace.messages);
        languageServer = LanguageServiceAccessor.getInstance(project).forceCreateServer(definition);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            languageServer.setServerError(null);
            languageServer.updateStatus(ServerStatus.stopped);
            languageServer.stop();
            setTrace(ServerTrace.off);
            LanguageServersRegistry.getInstance().removeServerDefinition(myFixture.getProject(), definition);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testEachEndComesInItsPlace() {
        trace("test/first");
        trace("test/last");
        languageServer.addServerEnd(new CannotStartProcessException("end 1"));
        startAgain();
        trace("test/secondStart");
        languageServer.addServerEnd(new CannotStartProcessException("end 2"));
        startAgain();
        languageServer.addServerEnd(new CannotStartProcessException("end 3"));

        assertEquals(List.of("test/first", "test/last", "end 1", "test/secondStart", "end 2", "end 3"), show());
        assertFalse(languageServer.hasTraces());
    }

    public void testAnEndComesInItsPlaceWhileTheTracesAreShown() {
        trace("test/last");
        // What shows the traces has begun already as the language server ends, and as it starts again
        assertEquals("test/last", describe(languageServer.pollTraceMessage()));
        languageServer.addServerEnd(new CannotStartProcessException("end"));
        startAgain();
        trace("test/nextStart");

        assertEquals(List.of("end", "test/nextStart"), show());
    }

    public void testTheTracesOfAStartWhileTheStopStillRunsWaitForTheEnd() {
        trace("test/last");
        var end = languageServer.beginServerEnd(new CannotStartProcessException("end"),
                languageServer.getStartNumber());
        // It stops, and another start sends its first message, while the traces are shown
        startAgain();
        trace("test/nextStart");
        assertEquals("The next start waits", List.of("test/last"), show());

        end.complete = true;

        assertEquals(List.of("end", "test/nextStart"), show());
    }

    public void testAnEndWhichIsKnownOnlyAfterARestartComesBeforeTheMessagesOfThatOne() {
        int start = languageServer.getStartNumber();
        trace("test/last");
        log("A");
        // The user restarts it as it crashes, before the crash is handled
        startAgain();
        trace("test/nextStart");
        log("B");

        languageServer.beginServerEnd(new CannotStartProcessException("end"), start).complete = true;

        assertEquals(List.of("test/last", "end", "test/nextStart"), show());
        assertEquals(List.of("A", "end", "B"), showLogs());
    }

    public void testTheLastMessagesWhichComeWhileTheStopStillRunsComeBeforeTheEnd() {
        trace("test/last");
        var end = languageServer.beginServerEnd(new CannotStartProcessException("end"),
                languageServer.getStartNumber());
        assertEquals("The end isn't there yet", List.of("test/last"), show());
        trace("test/veryLast");
        assertEquals(List.of("test/veryLast"), show());

        end.complete = true;

        assertEquals(List.of("end"), show());
    }

    public void testAnEndStaysWhileTheOldestTracesGo() {
        trace("test/last");
        languageServer.addServerEnd(new CannotStartProcessException("end"));
        startAgain();
        for (int i = 0; i < LanguageServerWrapper.MAX_PENDING_TRACES; i++) {
            trace("test/nextStart");
        }

        var shown = show();
        assertEquals("The oldest trace went, but not the end", "end", shown.get(0));
        assertSize(LanguageServerWrapper.MAX_PENDING_TRACES + 1, shown);
    }

    public void testTheEndsHaveTheirPlacesAmongTheLogLinesToo() {
        log("A");
        var end = languageServer.beginServerEnd(new CannotStartProcessException("end 1"),
                languageServer.getStartNumber());
        startAgain();
        log("B");
        assertEquals("The next start waits", List.of("A"), showLogs());
        end.complete = true;
        languageServer.addServerEnd(new CannotStartProcessException("end 2"));

        assertEquals(List.of("end 1", "B", "end 2"), showLogs());
        // Each tab shows them
        assertEquals(List.of("end 1", "end 2"), show());
    }

    public void testAStartWhichFailsIsAnEndWithItsOwnReason() throws Exception {
        startFails = true;
        languageServer.start();
        try {
            languageServer.getInitializedServer().get(10, TimeUnit.SECONDS);
            fail("The start must fail");
        } catch (ExecutionException expected) {
            // With the error which the language server keeps
        }

        assertContainsElements(show(), "The connection failed");
    }

    private void setTrace(@NotNull ServerTrace trace) {
        ProjectLanguageServerSettings.getInstance(myFixture.getProject()).updateSettings(definition.getId(),
                new LanguageServerSettings.LanguageServerDefinitionSettings().setServerTrace(trace));
    }

    private void trace(@NotNull String method) {
        var notification = new NotificationMessage();
        notification.setMethod(method);
        LanguageServerLifecycleManager.getInstance(myFixture.getProject()).logLSPMessage(notification,
                new RemoteEndpoint(message -> {
                }, new GenericEndpoint(new Object())), languageServer);
    }

    /**
     * Starts the language server again, as its status says, without a process.
     */
    private void startAgain() {
        languageServer.updateStatus(ServerStatus.stopped);
        languageServer.updateStatus(ServerStatus.starting);
    }

    private void log(@NotNull String line) {
        languageServer.addPendingLog(new MessageParams(MessageType.Info, line), false);
    }

    private @NotNull List<String> showLogs() {
        var shown = new ArrayList<String>();
        LanguageServerWrapper.LSPLogMessage log;
        while ((log = languageServer.pollPendingLog()) != null) {
            shown.add(log.serverEnd() != null ? log.serverEnd().getMessage() : log.params().getMessage());
        }
        return shown;
    }

    /**
     * Returns what the LSP console would show: the methods of the messages, and the reasons of the ends.
     */
    private @NotNull List<String> show() {
        var shown = new ArrayList<String>();
        LanguageServerWrapper.LSPTraceMessage trace;
        while ((trace = languageServer.pollTraceMessage()) != null) {
            shown.add(describe(trace));
        }
        return shown;
    }

    private static @NotNull String describe(LanguageServerWrapper.LSPTraceMessage trace) {
        assertNotNull(trace);
        if (trace.serverEnd() != null) {
            return trace.serverEnd().getMessage();
        }
        int start = trace.text().indexOf('\'') + 1;
        return trace.text().substring(start, trace.text().indexOf('\'', start));
    }
}
