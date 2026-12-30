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
package com.redhat.devtools.lsp4ij.installation;

import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.LSPNotificationConstants;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.download.LogRecorder;
import com.redhat.devtools.lsp4ij.internal.CancellationSupport;
import com.redhat.devtools.lsp4ij.internal.NotificationLinks;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Before each start of the process of a language server, the {@code start} of its installer checks that the runtime
 * which it needs runs, with the program of its command and in the directory where it starts (#2502). When it doesn't
 * run, the language server doesn't start: the notification which says so shows the message of the check, and its
 * actions; when it runs, the start goes on to the process.
 */
public class LanguageServerStartCheckTest extends BasePlatformTestCase {

    private static final int BOUND_SECONDS = 30;
    private static final String TITLE = "Java doesn't run";

    private final List<Notification> notifications = new CopyOnWriteArrayList<>();
    private final List<Path> directories = new ArrayList<>();
    private LanguageServerWrapper wrapper;
    private String serverName;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                notifications.add(notification);
            }
        });
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            if (wrapper != null) {
                wrapper.dispose();
            }
            notifications.forEach(Notification::expire);
            directories.forEach(directory -> FileUtil.delete(directory.toFile()));
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testALanguageServerWhoseRuntimeDoesNotRunWhereItStartsDoesNotStart() throws Exception {
        Path workingDirectory = createDirectory("lsp4ij-start-check");
        Path emptyClassPath = createDirectory("lsp4ij-no-classes");
        start(workingDirectory, "\\\"${server.command.program}\\\" -cp \\\"" + escape(emptyClassPath) + "\\\" LSP4IJNoSuchRuntime");

        PlatformTestUtil.waitWithEventsDispatching("the start fails", () -> wrapper.getServerError() != null, BOUND_SECONDS);
        var error = assertInstanceOf(wrapper.getServerError(), StartCheckFailedException.class);
        // The title in HTML, with the name of the runtime escaped, and the message as text
        assertEquals(StringUtil.escapeXmlEntities(TITLE), error.getFailure().title());
        assertTrue(error.getMessage(), error.getMessage().startsWith(TITLE + "\n"));

        PlatformTestUtil.waitWithEventsDispatching("a notification says that the language server can't start",
                () -> notifications.stream().anyMatch(this::saysThatThisStartFailed), BOUND_SECONDS);
        var notification = notifications.stream().filter(this::saysThatThisStartFailed).findFirst().orElseThrow();
        assertEquals(LSPNotificationConstants.LANGUAGE_SERVER_START_ERRORS_ID, notification.getGroupId());
        String content = notification.getContent();
        assertTrue(content, content.startsWith("<b>" + StringUtil.escapeXmlEntities(TITLE) + "</b><p>"));
        // So that a start which fails again with it doesn't show it anew
        assertEquals(CancellationSupport.getNotificationContent(error), content);
        assertTrue("the notification names the directory where the language server starts: " + content,
                content.contains("failed in <code>" + StringUtil.escapeXmlEntities(workingDirectory.toString()) + "</code>"));
    }

    public void testALanguageServerWhoseRuntimeRunsWhereItStartsStartsItsProcess() throws Exception {
        try (var log = new LogRecorder()) {
            start(createDirectory("lsp4ij-start-check"), "\\\"${server.command.program}\\\" -version");

            // The process of the language server of the test, a Java without its main class, ends at once
            PlatformTestUtil.waitWithEventsDispatching("the start goes on to the process", () -> wrapper.getServerError() != null,
                    BOUND_SECONDS);
            assertFalse("the check passed: " + wrapper.getServerError(),
                    wrapper.getServerError() instanceof StartCheckFailedException);
            // The notification that the start failed comes after the error, once the language server stopped: it must
            // come during this test, not during the next one, which shares the project
            PlatformTestUtil.waitWithEventsDispatching("the notification that the start failed",
                    () -> notifications.stream().anyMatch(this::saysThatThisStartFailed), BOUND_SECONDS);
            // The ended process shows as an unexpected stop, or, when the start sees first that it doesn't run, as a
            // process which can't start, whose stop then isn't unexpected: both show in the group of start errors, not
            // in the one of the messages of the language servers. The test below makes the unexpected stop for sure
            for (var failure : notifications.stream().filter(this::saysThatThisStartFailed).toList()) {
                assertEquals(failure.getContent(), LSPNotificationConstants.LANGUAGE_SERVER_START_ERRORS_ID,
                        failure.getGroupId());
            }
            // And it ran: an error of the check would end the start too
            assertTrue(log.output(), log.lines().stream().anyMatch(line -> line.endsWith("the check before the start passed")));
        }
    }

    public void testALanguageServerWhoseProcessEndsWhileItRunsShowsThatItStoppedUnexpectedly() throws Exception {
        // A process which runs until the test ends it, and which says when the initialize request comes: the start
        // sends it once it has seen that the process runs, so the start doesn't stop it any more
        String classes = Objects.requireNonNull(PathManager.getJarPathForClass(Sleeper.class));
        Path initialized = createDirectory("lsp4ij-initialize").resolve("initialize-came");
        create(createDirectory("lsp4ij-start-check"), "\\\"${server.command.program}\\\" -version",
                "\"" + javaExecutable() + "\" -cp \"" + classes + "\" " + Sleeper.class.getName() + " \"" + initialized + "\"");
        wrapper.start();
        PlatformTestUtil.waitWithEventsDispatching("the initialize request comes to the process",
                () -> Files.exists(initialized), BOUND_SECONDS);
        ProcessHandle process = ProcessHandle.of(wrapper.getCurrentProcessId()).orElseThrow();

        process.destroyForcibly();

        PlatformTestUtil.waitWithEventsDispatching("the notification that the start failed",
                () -> notifications.stream().anyMatch(this::saysThatThisStartFailed), BOUND_SECONDS);
        // The start saw the process run, so only its unexpected stop shows that the start failed
        var stop = notifications.stream().filter(this::saysThatThisStartFailed).findFirst().orElseThrow();
        assertEquals("The server was stopped unexpectedly.", stop.getContent());
        assertEquals(LSPNotificationConstants.LANGUAGE_SERVER_START_ERRORS_ID, stop.getGroupId());
    }

    public void testTheNotificationsOfAFailedStartKeepTheMessageAndTheActionsOfTheCheck() throws Exception {
        create(createDirectory("lsp4ij-start-check"), "java -version");
        var fix = new AnAction("Set Java 21 for This Project") {
            @Override
            public void actionPerformed(@NotNull AnActionEvent event) {
            }
        };
        var error = new StartCheckFailedException(new InstallerContext.StartFailure("Java doesn&#39;t run",
                "<p>It failed.</p>", List.of(fix)));

        // The notification which says that the language server can't start
        var shown = CancellationSupport.showNotificationStartError(wrapper, "Cannot start server", error);
        assertEquals(LSPNotificationConstants.LANGUAGE_SERVER_START_ERRORS_ID, shown.getGroupId());
        assertEquals("<b>Java doesn&#39;t run</b><p>It failed.</p>", shown.getContent());
        assertEquals("a start which fails again with it doesn't show it anew", shown.getContent(),
                CancellationSupport.getNotificationContent(error));
        assertContainsElements(shown.getActions(), fix);
        // And the one which says that the failed starts disabled it
        var disabled = CancellationSupport.showNotificationDisabled(wrapper, error, 20);
        assertEquals(LSPNotificationConstants.LANGUAGE_SERVER_START_ERRORS_ID, disabled.getGroupId());
        assertEquals(shown.getContent(), disabled.getContent());
        assertContainsElements(disabled.getActions(), fix);
        // And the one of a debug session
        assertContainsElements(error.getFailure().createNotification().getActions(), fix);
        // A message which isn't a paragraph starts on a line of its own
        assertEquals("<b>Title</b><br>Text", new InstallerContext.StartFailure("Title", "Text", List.of()).toHtml());
        shown.expire();
        disabled.expire();
    }

    /**
     * The links of what the check says are actions of the notifications of a failed start, after the ones of the check,
     * labelled with their text, which stays in the message (#2655): a balloon makes no link of its text clickable
     * without the deprecated listener. A start which fails again with it still doesn't show it anew.
     */
    public void testTheLinksOfTheMessageOfTheCheckAreActionsOfTheNotificationsOfAFailedStart() throws Exception {
        create(createDirectory("lsp4ij-start-check"), "java -version");
        var fix = new AnAction("Set Node.js 22 for This Project") {
            @Override
            public void actionPerformed(@NotNull AnActionEvent event) {
            }
        };
        var error = new StartCheckFailedException(new InstallerContext.StartFailure("Node.js doesn&#39;t run",
                "<p>Install <a href=\"https://nodejs.org/\">Node.js</a>, or set its version with "
                        + "<a href=\"https://mise.jdx.dev/\">mise</a>.</p>", List.of(fix)));
        String message = "<p>Install Node.js, or set its version with mise.</p>";
        List<String> links = List.of("Node.js -> https://nodejs.org/", "mise -> https://mise.jdx.dev/");

        // The notification which says that the language server can't start
        var shown = CancellationSupport.showNotificationStartError(wrapper, "Cannot start server", error);
        assertEquals("<b>Node.js doesn&#39;t run</b>" + message, shown.getContent());
        assertEquals("a start which fails again with it doesn't show it anew", shown.getContent(),
                CancellationSupport.getNotificationContent(error));
        assertSame(fix, shown.getActions().get(0));
        assertEquals(links, links(shown.getActions().subList(1, 3)));
        assertFalse("the links come before the actions of every start error", shown.getActions()
                .subList(3, shown.getActions().size()).stream().anyMatch(NotificationLinks.LinkAction.class::isInstance));
        // And the one which says that the failed starts disabled it
        var disabled = CancellationSupport.showNotificationDisabled(wrapper, error, 20);
        assertEquals(shown.getContent(), disabled.getContent());
        assertSame(fix, disabled.getActions().get(0));
        assertEquals(links, links(disabled.getActions().subList(1, 3)));
        // And the one of a debug session
        var debug = error.getFailure().createNotification();
        assertEquals("Node.js doesn&#39;t run", debug.getTitle());
        assertEquals(message, debug.getContent());
        assertSize(3, debug.getActions());
        assertSame(fix, debug.getActions().get(0));
        assertEquals(links, links(debug.getActions().subList(1, 3)));
        shown.expire();
        disabled.expire();
    }

    /**
     * Returns the label and the URL of each of the given actions, which open links.
     */
    private static @NotNull List<String> links(@NotNull List<AnAction> actions) {
        return actions.stream()
                .map(action -> action.getTemplateText() + " -> "
                        + assertInstanceOf(action, NotificationLinks.LinkAction.class).getUrl())
                .toList();
    }

    /**
     * Starts a language server, which runs in the given directory a Java without its main class, and whose installer
     * checks, before the start, with the given command, escaped for a JSON string.
     */
    private void start(@NotNull Path workingDirectory, @NotNull String check) throws Exception {
        create(workingDirectory, check);
        wrapper.start();
    }

    /**
     * Creates the language server which {@link #start} starts, without starting it.
     */
    private void create(@NotNull Path workingDirectory, @NotNull String check) throws Exception {
        Path emptyClassPath = createDirectory("lsp4ij-no-server");
        create(workingDirectory, check, "\"" + javaExecutable() + "\" -cp \"" + emptyClassPath + "\" LSP4IJNoSuchServer");
    }

    /**
     * Creates a language server which starts with the given command, without starting it.
     */
    private void create(@NotNull Path workingDirectory, @NotNull String check, @NotNull String command) throws Exception {
        String installer = """
                {
                  "name": "Test server with a start check",
                  "start": {
                    "checkRuntime": {
                      "name": "Check that Java runs",
                      "runtime": "Java",
                      "command": "%s"
                    }
                  }
                }""".formatted(check);
        String id = UUID.randomUUID().toString();
        // A name of its own, which the title of its notifications has
        serverName = "Test server with a start check " + id;
        var definition = new UserDefinedLanguageServerDefinition(id, null, serverName, null, null, command,
                workingDirectory.toString(), Map.of(), false, null, false, null, null, null, null, installer, null);
        wrapper = new LanguageServerWrapper(getProject(), definition);
    }

    /**
     * Returns whether the notification says that the start of this test's language server failed: the language servers
     * of the other tests, which share the project, show such notifications too, and one can come during this test.
     */
    private boolean saysThatThisStartFailed(@NotNull Notification notification) {
        return "Cannot start server".equals(notification.getSubtitle())
                && (serverName + " (language server)").equals(notification.getTitle());
    }

    /**
     * Returns a new directory, which the test deletes at its end.
     */
    private @NotNull Path createDirectory(@NotNull String prefix) throws IOException {
        Path directory = Files.createTempDirectory(prefix);
        directories.add(directory);
        return directory;
    }

    private static @NotNull String escape(@NotNull Path path) {
        return path.toString().replace("\\", "\\\\");
    }

    /**
     * Returns the Java executable of this test's JVM.
     */
    private static @NotNull String javaExecutable() {
        return ProcessHandle.current().info().command()
                .orElse(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    }

    /**
     * The process of a language server which runs, without answering, until the test ends it: it creates the file
     * which its argument names once the first request, the initialize one, comes.
     */
    public static final class Sleeper {
        public static void main(String[] args) throws IOException, InterruptedException {
            if (System.in.read() != -1) {
                Files.createFile(Path.of(args[0]));
            }
            Thread.sleep(Duration.ofMinutes(2).toMillis());
        }
    }
}
