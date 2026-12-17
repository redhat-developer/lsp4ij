/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.internal;

import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.ServerMessageHandler;
import com.redhat.devtools.lsp4ij.features.documentation.MarkdownConverter;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.settings.ErrorReportingKind;
import com.redhat.devtools.lsp4ij.settings.ProjectLanguageServerSettings;
import org.eclipse.lsp4j.MessageParams;
import org.eclipse.lsp4j.MessageType;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * The error that a language server answers to a request is reported as its *Error reporting* setting says. *In log*
 * writes it to the log as a warning. IntelliJ shows each record of level SEVERE in the IDE as an error, with
 * `DialogAppender`, so an error in the log would be an IDE error, which comes back each time the server answers with
 * it (#1384). LSP4IJ logs with SLF4J, which IntelliJ binds to java.util.logging.
 */
public class LanguageServerErrorReportingTest extends LSPCodeInsightFixtureTestCase {

    public LanguageServerErrorReportingTest() {
        super("*.foo");
    }

    public void testWindowShowMessageUsesItsNotificationGroup() {
        var notifications = new CopyOnWriteArrayList<Notification>();
        myFixture.getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                notifications.add(notification);
            }
        });

        ServerMessageHandler.showMessage("Server", new MessageParams(MessageType.Info, "Message"), myFixture.getProject());

        assertEquals(1, notifications.size());
        assertEquals(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID, notifications.get(0).getGroupId());
    }

    /**
     * The links of a window/showMessage are actions under its notification, labelled with their text, which stays in
     * the message (#2655): a balloon makes no link of its text clickable without the deprecated listener.
     */
    public void testTheLinksOfAWindowShowMessageAreActionsOfItsNotification() {
        var notifications = new CopyOnWriteArrayList<Notification>();
        myFixture.getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                notifications.add(notification);
            }
        });

        ServerMessageHandler.showMessage("Rust Analyzer", new MessageParams(MessageType.Error,
                "Failed to discover workspace.\nConsider adding the `Cargo.toml` of the workspace to the "
                        + "[`linkedProjects`](https://rust-analyzer.github.io/manual.html#rust-analyzer.linkedProjects) "
                        + "setting, or see [the log](file:///tmp/rust-analyzer.log). "
                        + "[Reload](command:rust-analyzer.reloadWorkspace) once done."), myFixture.getProject());
        ServerMessageHandler.showMessage("Rust Analyzer", new MessageParams(MessageType.Info, "Workspace loaded."),
                myFixture.getProject());

        assertSize(2, notifications);
        var withLinks = notifications.get(0);
        assertEquals("Rust Analyzer", withLinks.getTitle());
        assertEquals(NotificationType.ERROR, withLinks.getType());
        assertEquals("<p>Failed to discover workspace.\nConsider adding the <code>Cargo.toml</code> of the workspace to "
                        + "the <code>linkedProjects</code> setting, or see the log. Reload once done.</p>\n",
                withLinks.getContent());
        // A command of VS Code, which the listener couldn't open either, stays text
        assertEquals(List.of("linkedProjects -> https://rust-analyzer.github.io/manual.html#rust-analyzer.linkedProjects",
                        "the log -> file:///tmp/rust-analyzer.log"),
                withLinks.getActions().stream()
                        .map(action -> action.getTemplateText() + " -> " + ((NotificationLinks.LinkAction) action).getUrl())
                        .toList());
        var withoutLinks = notifications.get(1);
        assertEquals("<p>Workspace loaded.</p>\n", withoutLinks.getContent());
        assertEmpty(withoutLinks.getActions());
    }

    /**
     * A file of another host in the Markdown of a window/showMessage, which LSPLinkResolver makes a file:////host URL
     * of, stays text without an action (#2655): on Windows it is a UNC path, which opens over SMB and sends the hash of
     * the user's password to that host.
     */
    public void testAFileOfAnotherHostInAWindowShowMessageStaysText() {
        var notifications = new CopyOnWriteArrayList<Notification>();
        myFixture.getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                notifications.add(notification);
            }
        });
        String message = "See [the shared log](file://host/share/server.log) or [the log](file:///tmp/server.log).";
        assertTrue("LSPLinkResolver makes a UNC URL of a file of another host",
                MarkdownConverter.getInstance(myFixture.getProject()).toHtml(message)
                        .contains("href=\"file:////host/share/server.log\""));

        ServerMessageHandler.showMessage("Server", new MessageParams(MessageType.Warning, message), myFixture.getProject());

        assertSize(1, notifications);
        assertEquals("<p>See the shared log or the log.</p>\n", notifications.get(0).getContent());
        assertEquals(List.of("the log -> file:///tmp/server.log"), notifications.get(0).getActions().stream()
                .map(action -> action.getTemplateText() + " -> " + ((NotificationLinks.LinkAction) action).getUrl())
                .toList());
    }

    public void testRequestErrorUsesItsWindowShowMessageNotificationGroup() throws Exception {
        var languageServer = languageServerOf("main.foo");
        var notifications = new CopyOnWriteArrayList<Notification>();
        myFixture.getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                notifications.add(notification);
            }
        });

        new CancellationSupport().execute(CompletableFuture.failedFuture(new ResponseErrorException(
                new ResponseError(ResponseErrorCode.InternalError, "The server failed", null))),
                languageServer, "textDocument/hover");

        var reported = notifications.stream()
                .filter(notification -> "textDocument/hover".equals(notification.getSubtitle()))
                .toList();
        assertSize(1, reported);
        assertEquals(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID, reported.get(0).getGroupId());
    }

    public void testAnErrorReportedInTheLogIsAWarningAndNoIdeError() throws Exception {
        var languageServer = languageServerOf("main.foo");
        var settings = new ProjectLanguageServerSettings.LanguageServerDefinitionSettings();
        settings.setErrorReportingKind(ErrorReportingKind.in_log);
        var projectSettings = ProjectLanguageServerSettings.getInstance(myFixture.getProject());
        String id = languageServer.getServerDefinition().getId();
        projectSettings.updateSettings(id, settings);
        List<LogRecord> records = new CopyOnWriteArrayList<>();
        var handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                records.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        var logger = Logger.getLogger(CancellationSupport.class.getName());
        logger.addHandler(handler);
        try {
            CompletableFuture<Object> answer = CompletableFuture.failedFuture(new ResponseErrorException(
                    new ResponseError(ResponseErrorCode.InternalError, "The server failed", null)));

            var response = new CancellationSupport().execute(answer, languageServer, "textDocument/hover");

            assertNull("The request must give no response, and no error", response.get(1, TimeUnit.HOURS));
            assertEquals("No record must be an IDE error", List.of(),
                    records.stream().filter(record -> record.getLevel().intValue() >= Level.SEVERE.intValue()).toList());
            assertEquals("The error must be in the log as a warning", List.of(Level.WARNING),
                    records.stream().map(LogRecord::getLevel).toList());
            assertTrue(records.get(0).getMessage(), records.get(0).getMessage().contains("textDocument/hover"));
        } finally {
            logger.removeHandler(handler);
            projectSettings.getLanguageServerSettings(id).setErrorReportingKind(null);
        }
    }

    private @NotNull LanguageServerItem languageServerOf(@NotNull String fileName) throws Exception {
        var file = myFixture.configureByText(fileName, "main");
        // The bound only ends a hang
        return LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(file, null, null).get(1, TimeUnit.HOURS).get(0);
    }
}
