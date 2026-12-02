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
package com.redhat.devtools.lsp4ij.dap.client.variables.providers;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.internal.CancellationSupport;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockTextDocumentService;
import org.eclipse.lsp4j.InlineValue;
import org.eclipse.lsp4j.InlineValueContext;
import org.eclipse.lsp4j.InlineValueParams;
import org.eclipse.lsp4j.InlineValueText;
import org.eclipse.lsp4j.InlineValueVariableLookup;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;

import java.net.URI;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The language server of a file is asked for the inline values with 'textDocument/inlineValue', with the DAP frame and
 * the stopped location as context, only when it supports them (inlineValueProvider). A file that no editor shows is
 * connected for the request only (#2341).
 */
public class LSPInlineValueRequestTest extends LSPCodeInsightFixtureTestCase {

    private static final Range RANGE = new Range(new Position(0, 0), new Position(1, 8));
    private static final Range STOPPED_LOCATION = new Range(new Position(1, 0), new Position(1, 0));

    public LSPInlineValueRequestTest() {
        super("*.foo");
    }

    public void testALanguageServerWhichSupportsInlineValuesIsAskedForThem() throws Exception {
        serverSupportsInlineValues(true);
        var count = new InlineValueVariableLookup(new Range(new Position(1, 6), new Position(1, 11)), true, "count");
        var text = new InlineValueText(new Range(new Position(0, 0), new Position(0, 3)), "var");
        MockLanguageServer.INSTANCE.getTextDocumentService().setMockInlineValues(List.of(new InlineValue(count), new InlineValue(text)));
        var file = open();

        var lookups = LSPDebugVariablePositionProvider.getVariableLookups(file, RANGE, new InlineValueContext(7, STOPPED_LOCATION),
                new CancellationSupport()).get(10, TimeUnit.SECONDS);

        // the variable lookups, as the language server sent them
        assertEquals(List.of(count), lookups);
        List<InlineValueParams> requests = MockLanguageServer.INSTANCE.getTextDocumentService().getInlineValueRequests();
        assertEquals(1, requests.size());
        var request = requests.get(0);
        assertEquals(LSPIJUtils.toUriAsString(file), request.getTextDocument().getUri());
        assertEquals(RANGE, request.getRange());
        assertEquals(7, request.getContext().getFrameId());
        assertEquals(STOPPED_LOCATION, request.getContext().getStoppedLocation());
    }

    public void testALanguageServerWhichDoesNotSupportInlineValuesIsNotAsked() throws Exception {
        serverSupportsInlineValues(false);
        var file = open();

        var lookups = LSPDebugVariablePositionProvider.getVariableLookups(file, RANGE, new InlineValueContext(7, STOPPED_LOCATION),
                new CancellationSupport()).get(10, TimeUnit.SECONDS);

        // the highlighter gives the positions
        assertEmpty(lookups);
        assertEmpty(MockLanguageServer.INSTANCE.getTextDocumentService().getInlineValueRequests());
    }

    public void testALanguageServerWhichAnswersNullNamesNoVariable() throws Exception {
        serverSupportsInlineValues(true);
        var file = open();

        var lookups = LSPDebugVariablePositionProvider.getVariableLookups(file, RANGE, new InlineValueContext(7, STOPPED_LOCATION),
                new CancellationSupport()).get(10, TimeUnit.SECONDS);

        assertEmpty(lookups);
        assertEquals(1, MockLanguageServer.INSTANCE.getTextDocumentService().getInlineValueRequests().size());
    }

    public void testAFileThatNoEditorShowsIsDisconnectedOnceTheLanguageServerAnswered() throws Exception {
        serverSupportsInlineValues(true);
        open();
        // The editor of the file was closed while the session was stopped
        var closed = myFixture.addFileToProject("closed.foo", "var count = 0\nprint(count)\n");
        var uri = URI.create(LSPIJUtils.toUriAsString(closed));

        LSPDebugVariablePositionProvider.getVariableLookups(closed, RANGE, new InlineValueContext(7, STOPPED_LOCATION),
                new CancellationSupport()).get(10, TimeUnit.SECONDS);

        assertEquals(1, MockLanguageServer.INSTANCE.getTextDocumentService().getInlineValueRequests().size());
        // Connected for the request, and disconnected once the language server answered
        PlatformTestUtil.waitWithEventsDispatching("the file that no editor shows must be disconnected",
                () -> openCloseNotifications(uri).equals(List.of(true, false)), IN_MEMORY_TIMEOUT_SECONDS);
    }

    public void testATimeOutEndsTheConnectionOfTheFileWhileItsLanguageServerStarts() throws Exception {
        serverSupportsInlineValues(true);
        var notifications = MockLanguageServer.INSTANCE.getNotifications();
        int initializes = Collections.frequency(notifications, "initialize");
        var file = myFixture.addFileToProject("starting.foo", "var count = 0\nprint(count)\n");
        var initialize = MockLanguageServer.INSTANCE.holdInitialize();
        try {
            var cancellation = new CancellationSupport();
            var lookups = LSPDebugVariablePositionProvider.getVariableLookups(file, RANGE,
                    new InlineValueContext(7, STOPPED_LOCATION), cancellation);
            PlatformTestUtil.waitWithEventsDispatching("the request must start the language server",
                    () -> Collections.frequency(notifications, "initialize") > initializes, IN_MEMORY_TIMEOUT_SECONDS);

            // The language server doesn't answer in time, as it still starts
            var answered = LSPDebugVariablePositionProvider.waitForVariableLookups(lookups, Duration.ofMillis(100), cancellation);
            PlatformTestUtil.waitWithEventsDispatching("the request must time out", answered::isDone, IN_MEMORY_TIMEOUT_SECONDS);
            assertEmpty(answered.get());

            // Which ends the request, and so the connection of the file, which the language server then doesn't keep
            // once it has started, also when another language server of the file would have connected it meanwhile
            assertTrue("The time-out must end the request", lookups.isDone());
        } finally {
            initialize.complete(null);
        }
    }

    public void testAFileThatAnEditorShowsStaysConnected() throws Exception {
        serverSupportsInlineValues(true);
        var file = open();
        var uri = URI.create(LSPIJUtils.toUriAsString(file));

        LSPDebugVariablePositionProvider.getVariableLookups(file, RANGE, new InlineValueContext(7, STOPPED_LOCATION),
                new CancellationSupport()).get(10, TimeUnit.SECONDS);
        // The end of the request disconnects on the EDT, before this runnable, posted after it
        var dispatched = new AtomicBoolean();
        ApplicationManager.getApplication().invokeLater(() -> dispatched.set(true), ModalityState.any());
        PlatformTestUtil.waitWithEventsDispatching("the EDT must run the end of the request",
                dispatched::get, IN_MEMORY_TIMEOUT_SECONDS);

        assertEquals(List.of(true), openCloseNotifications(uri));
    }

    /**
     * Returns the didOpen (true) and didClose (false) notifications that the language server read for the given URI.
     */
    private static List<Boolean> openCloseNotifications(URI uri) {
        return MockLanguageServer.INSTANCE.getTextDocumentService().getOpenCloseNotifications().stream()
                .filter(notification -> notification.uri().equals(uri))
                .map(MockTextDocumentService.OpenCloseNotification::open)
                .toList();
    }

    private static void serverSupportsInlineValues(boolean inlineValueProvider) {
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            if (inlineValueProvider) {
                capabilities.setInlineValueProvider(true);
            }
            return capabilities;
        });
    }

    private PsiFile open() throws Exception {
        var file = myFixture.configureByText("main.foo", "var count = 0\nprint(count)\n");
        LanguageServiceAccessor.getInstance(myFixture.getProject()).getLanguageServers(file, null, null).get(30, TimeUnit.SECONDS);
        return file;
    }
}
