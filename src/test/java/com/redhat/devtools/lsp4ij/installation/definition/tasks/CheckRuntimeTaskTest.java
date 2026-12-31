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
package com.redhat.devtools.lsp4ij.installation.definition.tasks;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.progress.ProgressManagerListener;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.ProjectUtil;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.util.EnvironmentUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.installation.ServerInstallerBase;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTask;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTaskRegistry;
import com.redhat.devtools.lsp4ij.installation.definition.PrintOutput;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerManager;
import com.redhat.devtools.lsp4ij.installation.download.AssetFetcher;
import com.redhat.devtools.lsp4ij.installation.download.InstalledRuntimes;
import com.redhat.devtools.lsp4ij.installation.download.NodejsInstallation;
import com.redhat.devtools.lsp4ij.installation.download.Reporter;
import com.redhat.devtools.lsp4ij.internal.NotificationLinks;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/**
 * A {@code checkRuntime} task checks that a runtime which the server needs runs (#2502): before a start, in the
 * directory where the server starts, and with the program of the server's command when its command says so. When the
 * runtime doesn't run, the task says so, with the command and the directory: before a start, the start reports it; in
 * an installation, a notification shows it, as a {@code showMessage} without actions does; with an {@code onFail}, that
 * says it instead. When the program is a shim of mise or asdf, the message offers to set the newest version of the tool
 * which the version manager has for the project, which then starts the server again (#2501).
 */
public class CheckRuntimeTaskTest extends HeavyPlatformTestCase {

    private static final int BOUND_SECONDS = 30;
    private static final String SERVER = "test-server";
    private static final List<String> NODE = List.of("node", "nodejs");
    // The name of the PATH as the OS spells it in the environment of a process, as Path on Windows, whatever its case
    private static final String PATH_NAME = SystemInfo.isWindows ? "Path" : "PATH";

    private final List<Notification> notifications = new CopyOnWriteArrayList<>();
    // An empty directory, a class path without the main class of the Java which fails
    private Path emptyClassPath;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        emptyClassPath = getTempDir().createDir();
        // The directory of the project, which a version is set for
        var projectDir = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(getTempDir().createDir());
        assertNotNull(projectDir);
        PsiTestUtil.addContentRoot(getModule(), projectDir);
        // Notifications of the project are published on its bus
        getProject().getMessageBus().connect(getTestRootDisposable())
                .subscribe(Notifications.TOPIC, new Notifications() {
                    @Override
                    public void notify(@NotNull Notification notification) {
                        notifications.add(notification);
                    }
                });
    }

    public void testARuntimeWhichRunsPasses() {
        var context = context(InstallerContext.InstallerAction.START);

        assertTrue(task(List.of(java(), "-version"), Map.of(), null).run(context));

        assertNull(context.getStartFailure());
        assertNoNotification();
    }

    public void testBeforeAStartTheFailureIsRecordedForTheStartToReport() throws IOException {
        Path directory = getTempDir().createDir();
        var context = context(InstallerContext.InstallerAction.START);
        context.putProperty(InstallerContext.SERVER_WORKING_DIR_PROPERTY, directory.toString());

        assertFalse(task(failingJava(), Map.of(), null).run(context));

        var failure = context.getStartFailure();
        assertNotNull("the start reports why", failure);
        assertEquals("Java doesn&#39;t run", failure.title());
        String content = failure.content();
        assertTrue(content, content.contains("<code>" + StringUtil.escapeXmlEntities(String.join(" ", failingJava()))
                + "</code> failed in <code>" + StringUtil.escapeXmlEntities(directory.toString())
                + "</code>, where <code>" + SERVER + "</code> starts"));
        assertTrue(content, content.contains("<a href=\"https://adoptium.net/\">Java</a>"));
        assertTrue(content, content.contains("make sure that <code>" + StringUtil.escapeXmlEntities(java()) + "</code> is in your PATH"));
        assertEquals("no version manager offers a version", List.of(), failure.actions());
        assertNoNotification();
    }

    public void testInAnInstallationTheFailureIsShownAsByAShowMessageWithoutActions() {
        var context = context(InstallerContext.InstallerAction.RUN);

        assertFalse(task(failingJava(), Map.of(), null).run(context));

        assertNull(context.getStartFailure());
        assertTrue("a notification says why, as the one of a showMessage without actions", context.isMessageShown());
        assertFalse("no second notification says that the installation failed", context.isShowNotification());
        PlatformTestUtil.waitWithEventsDispatching("a notification shows the message",
                () -> notifications.stream().anyMatch(n -> "Java doesn&#39;t run".equals(n.getTitle())), BOUND_SECONDS);
        var notification = notifications.stream().filter(n -> "Java doesn&#39;t run".equals(n.getTitle()))
                .findFirst().orElseThrow();
        String content = notification.getContent();
        assertTrue(content, content.contains("where the installer runs it"));
        // The links of the message are actions, labelled with their text, which stays in the message (#2655)
        assertFalse(content, content.contains("<a "));
        assertTrue(content, content.contains("needs Java. Install it"));
        assertTrue(content, content.contains("With a version manager such as mise or asdf, whose"));
        assertEquals(List.of("Java -> https://adoptium.net/", "mise -> https://mise.jdx.dev/",
                        "asdf -> https://asdf-vm.com/"),
                notification.getActions().stream()
                        .map(action -> action.getTemplateText() + " -> "
                                + assertInstanceOf(action, NotificationLinks.LinkAction.class).getUrl())
                        .toList());
    }

    public void testTheFailureWhichEndsAnInstallationHasTheActionsOfItsEnd() {
        var context = context(InstallerContext.InstallerAction.RUN);
        AnAction showOutput = new AnAction("Show Installer Output") {
            @Override
            public void actionPerformed(@NotNull AnActionEvent e) {
            }
        };
        context.addNotificationAction(showOutput);
        // As the page of the Settings which started the installation, whose balloon shows the notification
        List<Notification> prepared = new CopyOnWriteArrayList<>();
        List<Notification> listened = new CopyOnWriteArrayList<>();
        context.setNotificationPreparer(n -> {
            assertFalse("a notification is prepared before it is published", notifications.contains(n));
            prepared.add(n);
        });
        context.setNotificationListener(listened::add);

        assertFalse(task(failingJava(), Map.of(), null).run(context));

        PlatformTestUtil.waitWithEventsDispatching("a notification shows the message",
                () -> notifications.stream().anyMatch(n -> "Java doesn&#39;t run".equals(n.getTitle())), BOUND_SECONDS);
        var notification = notifications.stream().filter(n -> "Java doesn&#39;t run".equals(n.getTitle()))
                .findFirst().orElseThrow();
        var actions = notification.getActions();
        assertSame("after the links of the message: " + actions, showOutput, actions.get(actions.size() - 1));
        assertEquals(List.of(notification), prepared);
        assertEquals(List.of(notification), listened);
    }

    public void testTheOnFailOfTheTaskSaysWhyInsteadOfIt() {
        var context = context(InstallerContext.InstallerAction.START);
        var onFailRuns = new AtomicInteger();
        var onFail = new InstallerTask(null, "message of the template", null, null, descriptor()) {
            @Override
            public boolean run(@NotNull InstallerContext context) {
                onFailRuns.incrementAndGet();
                return false;
            }
        };

        assertFalse(task(failingJava(), Map.of(), onFail).execute(context));

        assertEquals(1, onFailRuns.get());
        assertNull("the onFail says why", context.getStartFailure());
        assertNoNotification();
    }

    public void testTheStartOfAnInstallerRunsWithTheProgramOfTheServerInTheDirectoryWhereItStarts() throws IOException {
        Path directory = getTempDir().createDir();
        var installer = ServerInstallerManager.getInstance().loadInstaller("""
                {
                  "name": "%s",
                  "start": {
                    "checkRuntime": {
                      "name": "Check that Java runs",
                      "runtime": "Java",
                      "command": "\\"${server.command.program}\\" -version"
                    }
                  }
                }""".formatted(SERVER));
        assertInstanceOf(installer.getStart(), CheckRuntimeTask.class);

        var started = context(InstallerContext.InstallerAction.START);
        assertTrue(ServerInstallerManager.getInstance().start(installer,
                "\"" + java() + "\" -jar server.jar --stdio", directory.toString(), started));
        assertEquals(directory.toString(), started.getProperty(InstallerContext.SERVER_WORKING_DIR_PROPERTY));
        assertEquals(java(), started.getProperty(InstallerContext.SERVER_COMMAND_PROGRAM_PROPERTY));

        // A command whose program doesn't exist
        String missing = directory.resolve("no-such-jdk").resolve("bin").resolve("java").toString();
        var failed = context(InstallerContext.InstallerAction.START);
        assertFalse(ServerInstallerManager.getInstance().start(installer, "\"" + missing + "\" -jar server.jar",
                directory.toString(), failed));
        var failure = failed.getStartFailure();
        assertNotNull(failure);
        assertTrue(failure.content(), failure.content().contains(StringUtil.escapeXmlEntities(missing)));
        assertTrue(failure.content(), failure.content().contains("failed in <code>"
                + StringUtil.escapeXmlEntities(directory.toString()) + "</code>"));
        assertNoNotification();
    }

    public void testACommandBeforeAStartWithoutADirectoryOfItsOwnRunsWhereTheServerStarts() throws IOException {
        var installer = ServerInstallerManager.getInstance().loadInstaller("""
                {
                  "name": "%s",
                  "start": {
                    "exec": {
                      "name": "Check that Java runs",
                      "command": "\\"${server.command.program}\\" -version",
                      "ignoreStderr": true
                    }
                  }
                }""".formatted(SERVER));
        String command = "\"" + java() + "\" -jar server.jar";

        // A server without a directory on disk starts in the IDE's working directory, where a version manager can
        // choose another version of its runtime than in the directory of the project
        var withoutDirectory = context(InstallerContext.InstallerAction.START);
        assertTrue(ServerInstallerManager.getInstance().start(installer, command, null, withoutDirectory));
        String ideDirectory = System.getProperty("user.dir");
        assertEquals(ideDirectory, withoutDirectory.getProperty(InstallerContext.SERVER_WORKING_DIR_PROPERTY));
        assertEquals(Path.of(ideDirectory), ExecTask.getWorkingDir(null, withoutDirectory));

        // A command without a directory of its own runs where the server starts, and one with a directory there
        Path directory = getTempDir().createDir();
        var started = context(InstallerContext.InstallerAction.START);
        assertTrue(ServerInstallerManager.getInstance().start(installer, command, directory.toString(), started));
        assertEquals(directory, ExecTask.getWorkingDir(null, started));
        assertEquals(directory.resolve("tool"), ExecTask.getWorkingDir(directory.resolve("tool").toString(), started));

        // An installation runs in the directory of the project
        var projectDir = ProjectUtil.guessProjectDir(getProject());
        assertNotNull(projectDir);
        assertEquals(projectDir.toNioPath(), ExecTask.getWorkingDir(null, context(InstallerContext.InstallerAction.RUN)));
    }

    public void testARuntimeWhichStillRunsAtTheTimeoutDoesNotRun() throws URISyntaxException {
        // As a shim which waits for an answer, which never comes: the timeout counts from when the task starts to wait,
        // after the process has started, so a command which can end in time, as java -version, may have ended by then
        var context = context(InstallerContext.InstallerAction.START);
        var task = new CheckRuntimeTask(null, "Check that Java runs", null, null, "Java", null, List.of(),
                waitingJava(), null, 1, Map.of(), descriptor());

        assertFalse(task.run(context));

        var failure = context.getStartFailure();
        assertNotNull("the start reports why", failure);
        assertTrue(failure.content(), failure.content().contains(": it still ran after 1 ms."));
    }

    public void testTheProgramOfTheRuntimeIsTheOneOfTheCommandOfTheServerWhenItIsTheRuntimes() throws IOException {
        Map<String, String> noRuntime = withPath(getTempDir().createDir().toString());
        // A command which starts a node of its own, as /opt/node/bin/node, is checked with it
        assertEquals("/opt/node/bin/node", CheckRuntimeTask.getRuntimeProgram(NODE, "/opt/node/bin/node", noRuntime));
        assertEquals("C:\\Program Files\\nodejs\\node.exe",
                CheckRuntimeTask.getRuntimeProgram(NODE, "C:\\Program Files\\nodejs\\node.exe", noRuntime));
        assertEquals("node", CheckRuntimeTask.getRuntimeProgram(NODE, "node", noRuntime));
        // Or its nodejs, as Debian names it
        assertEquals("/usr/bin/nodejs", CheckRuntimeTask.getRuntimeProgram(NODE, "/usr/bin/nodejs", noRuntime));
        assertEquals("nodejs", CheckRuntimeTask.getRuntimeProgram(NODE, "nodejs", noRuntime));
        // Otherwise, as an npm script which starts with #!/usr/bin/env node, the first of them which the PATH finds, or
        // the first one if it finds none
        assertEquals("node", CheckRuntimeTask.getRuntimeProgram(NODE, "typescript-language-server", noRuntime));
        assertEquals("node", CheckRuntimeTask.getRuntimeProgram(NODE, "/opt/node/bin/nodemon", noRuntime));
        assertEquals("java", CheckRuntimeTask.getRuntimeProgram(List.of("java"), null, noRuntime));
        Path bin = getTempDir().createDir();
        script(bin.resolve("nodejs"), "exit 0", "@exit /b 0");
        assertEquals("nodejs", CheckRuntimeTask.getRuntimeProgram(NODE, "typescript-language-server",
                withPath(bin.toString())));
    }

    public void testTheRuntimeProgramOfAStartIsTheOneOfTheServerOrElseTheOneWhichItsPathFinds() throws IOException {
        var installer = ServerInstallerManager.getInstance().loadInstaller("""
                {
                  "name": "%s",
                  "start": {
                    "checkRuntime": {
                      "name": "Check that Java runs",
                      "runtime": "Java",
                      "program": "java",
                      "command": "\\"${runtime.program}\\" -version"
                    }
                  }
                }""".formatted(SERVER));
        String directory = getTempDir().createDir().toString();

        // A PATH without a java: the check runs the java of the server's command
        var ownJava = context(InstallerContext.InstallerAction.START);
        ownJava.setEnvironment(withPath(getTempDir().createDir().toString()));
        assertTrue(ServerInstallerManager.getInstance().start(installer, "\"" + java() + "\" -jar server.jar", directory,
                ownJava));
        assertEquals(java(), ownJava.getProperty(CheckRuntimeTask.RUNTIME_PROGRAM_PROPERTY));

        // A server whose command runs none of them: the first of them which its PATH finds, with programs which only
        // the PATH of the server has, as a lookup falls back to the IDE's PATH, which has a java
        var fakeRuntime = ServerInstallerManager.getInstance().loadInstaller("""
                {
                  "name": "%s",
                  "start": {
                    "checkRuntime": {
                      "name": "Check that FakeRuntime runs",
                      "runtime": "FakeRuntime",
                      "program": ["lsp4ij-test-runtime-a", "lsp4ij-test-runtime-b"],
                      "command": "\\"${runtime.program}\\" --version"
                    }
                  }
                }""".formatted(SERVER));
        Path bin = getTempDir().createDir();
        script(bin.resolve("lsp4ij-test-runtime-b"), "exit 0", "@exit /b 0");
        var found = context(InstallerContext.InstallerAction.START);
        found.setEnvironment(withPath(bin.toString()));
        assertTrue(ServerInstallerManager.getInstance().start(fakeRuntime, "other-server --stdio", directory, found));
        assertEquals("lsp4ij-test-runtime-b", found.getProperty(CheckRuntimeTask.RUNTIME_PROGRAM_PROPERTY));

        // Or the first of them if it finds none, whose check then fails
        var none = context(InstallerContext.InstallerAction.START);
        none.setEnvironment(withPath(getTempDir().createDir().toString()));
        assertFalse(ServerInstallerManager.getInstance().start(fakeRuntime, "other-server --stdio", directory, none));
        assertEquals("lsp4ij-test-runtime-a", none.getProperty(CheckRuntimeTask.RUNTIME_PROGRAM_PROPERTY));
        var failure = none.getStartFailure();
        assertNotNull(failure);
        assertTrue(failure.content(), failure.content().contains("make sure that <code>lsp4ij-test-runtime-a</code> is in your PATH"));
    }

    public void testTheRuntimeRunsInTheEnvironmentOfTheServer() throws IOException {
        // The PATH of the server, as the environment variables of its run configuration give it, finds the runtime or
        // not: a program which only that PATH has, as the one of a version manager which the server's PATH selects
        Path bin = getTempDir().createDir();
        script(bin.resolve("lsp4ij-test-runtime"), "exit 0", "@exit /b 0");
        var task = task(List.of("lsp4ij-test-runtime", "--version"), Map.of(), null);

        var found = context(InstallerContext.InstallerAction.START);
        found.setEnvironment(withPath(bin.toString()));
        assertTrue(task.run(found));

        var notFound = context(InstallerContext.InstallerAction.START);
        notFound.setEnvironment(withPath(getTempDir().createDir().toString()));
        assertFalse(task.run(notFound));
        assertNotNull(notFound.getStartFailure());
    }

    public void testAStartDoesNotCompareTheVersionWithTheRangeOfTheInstaller() throws IOException {
        // Only the list of the runtimes does (#3007)
        Path bin = getTempDir().createDir();
        script(bin.resolve("lsp4ij-test-runtime"), "echo v1.0.0", "@echo v1.0.0");
        for (String range : List.of(">=99", "^22")) {
            var installer = ServerInstallerManager.getInstance().loadInstaller("""
                    {
                      "name": "%s",
                      "start": {
                        "checkRuntime": { "command": "lsp4ij-test-runtime --version", "version": "%s" }
                      }
                    }""".formatted(SERVER, range));
            var started = context(InstallerContext.InstallerAction.START);
            started.setEnvironment(withPath(bin.toString()));

            assertTrue(range, ServerInstallerManager.getInstance().start(installer, "server --stdio",
                    bin.toString(), started));
            assertNull(range, started.getStartFailure());
        }
        assertNoNotification();
    }

    public void testAServerGetsTheInstalledNodejsWhenTheOneOfItsPathDoesNotRunOrIsNotSupported() throws IOException {
        Path none = brokenNode();
        Path old = node(getTempDir().createDir(), "20.1.0");
        Path supported = node(getTempDir().createDir(), "24.0.0");
        Path runtimes = getTempDir().createDir();
        InstalledRuntimes.setDirectory(runtimes, getTestRootDisposable());

        // Without an installed one, as before: only one which doesn't run fails
        assertNotNull(startPath(none, "server --stdio").failure());
        assertEquals(new Started(null, null), startPath(old, "server --stdio"));

        // One which the server doesn't support isn't used
        installNode(runtimes, "21.0.0");
        assertNotNull(startPath(none, "server --stdio").failure());
        assertEquals(new Started(null, null), startPath(old, "server --stdio"));

        Path bin = installNode(runtimes, "26.15.1");
        for (Path path : List.of(none, old)) {
            assertEquals(new Started(null, bin + File.pathSeparator + path), startPath(path, "server --stdio"));
        }
        assertEquals("the user's comes first", new Started(null, null), startPath(supported, "server --stdio"));
        // The command says which one runs
        Path oldNode = old.resolve(SystemInfo.isWindows ? "node.cmd" : "node");
        assertEquals(new Started(null, null), startPath(none, "\"" + oldNode + "\" server.js"));
        assertNoNotification();
    }

    public void testAnInstalledNodejsWhichDoesNotRunIsNotUsed() throws IOException {
        Path none = brokenNode();
        Path runtimes = getTempDir().createDir();
        InstalledRuntimes.setDirectory(runtimes, getTestRootDisposable());
        Path bin = installNode(runtimes, "26.15.1");
        script(bin.resolve("node"), "exit 1", "@exit /b 1");

        var started = startPath(none, "server --stdio");

        assertNull(started.path());
        assertNotNull("the message is the one about the user's PATH", started.failure());
        assertTrue(started.failure().content(), started.failure().content().contains("is in your PATH"));
    }

    public void testTheListOfTheRuntimesHasTheNodejsWhichTheServerStartsWith() throws IOException {
        Path runtimes = getTempDir().createDir();
        InstalledRuntimes.setDirectory(runtimes, getTestRootDisposable());
        Path none = brokenNode();
        assertEquals(RuntimeLookup.State.DOES_NOT_RUN, lookUpNode(none).state());

        Path bin = installNode(runtimes, "26.15.1");

        for (Path path : List.of(none, node(getTempDir().createDir(), "20.1.0"))) {
            var installed = lookUpNode(path);
            assertEquals(RuntimeLookup.State.FOUND, installed.state());
            assertEquals("26.15.1", installed.version());
            assertEquals(bin, installed.path().getParent());
        }
        assertEquals("the user's comes first", "24.0.0",
                lookUpNode(node(getTempDir().createDir(), "24.0.0")).version());
    }

    private @NotNull RuntimeLookup lookUpNode(@NotNull Path path) throws IOException {
        var installer = nodeInstaller();
        var context = ServerInstallerManager.createLookupContext(installer, getProject(), "server --stdio",
                getTempDir().createDir().toString(), nodePath(path));
        return assertInstanceOf(installer.getStart(), CheckRuntimeTask.class)
                .lookUp(context, new RuntimeLookup.Cache(), true);
    }

    public void testTheCommandsOfAnInstallationFindTheInstalledNodejs() throws IOException {
        Path none = brokenNode();
        Path supported = node(getTempDir().createDir(), "24.0.0");
        Path runtimes = getTempDir().createDir();
        InstalledRuntimes.setDirectory(runtimes, getTestRootDisposable());
        Path bin = installNode(runtimes, "26.15.1");
        // As the npm of its folder
        script(bin.resolve("lsp4ij-test-npm"), "exit 0", "@exit /b 0");

        var context = context(InstallerContext.InstallerAction.RUN);
        context.setShowNotification(false);
        context.setEnvironment(nodePath(none));
        assertTrue(ServerInstallerManager.getInstance().install(nodeInstaller(), context));
        assertEquals(bin + File.pathSeparator + none, context.getRuntimePath());

        // The user's Node.js is supported, and has no such program
        var own = context(InstallerContext.InstallerAction.RUN);
        own.setShowNotification(false);
        own.setEnvironment(nodePath(supported));
        assertFalse(ServerInstallerManager.getInstance().install(nodeInstaller(), own));
        assertNull(own.getRuntimePath());
    }

    public void testAStartWithoutNodejsOffersItsDownloadAndStartsTheServerAgain() throws Exception {
        Path runtimes = getTempDir().createDir();
        InstalledRuntimes.setDirectory(runtimes, getTestRootDisposable());
        List<String> questions = new CopyOnWriteArrayList<>();
        var agree = new AtomicBoolean();
        offerNodejs(questions, () -> {
            if (agree.get()) {
                installNode(runtimes, "26.15.1");
            }
            return agree.get();
        });
        var startedAgain = new CompletableFuture<@Nullable Void>();
        var failure = startFailure(brokenNode(), "server --stdio", () -> startedAgain.complete(null));
        var notification = failure.createNotification();
        String download = LanguageServerBundle.message("runtimes.download.action");

        // Not Now: the notification stays
        var asked = invokeDownload(notification, download);
        PlatformTestUtil.waitWithEventsDispatching("the question is answered",
                () -> questions.size() == 1 && asked.isDone(), 30);
        assertFalse(notification.isExpired());
        assertFalse(startedAgain.isDone());

        agree.set(true);
        invokeDownload(notification, download);
        PlatformTestUtil.waitWithEventsDispatching("the server starts again", startedAgain::isDone, 30);

        assertTrue(notification.isExpired());
        String question = "Download Node.js 26.15.1 from nodejs.org for LSP4IJ? / "
                + LanguageServerBundle.message("runtimes.download.reason.missing",
                nodeInstaller().getNameWithKind());
        assertEquals(List.of(question, question), questions);
        assertNull("the next start uses it", startPath(brokenNode(), "server --stdio").failure());
        assertNoNotification();
    }

    public void testAnInstallationWhichFailedWithoutNodejsRunsAgainOnceItIsDownloaded() throws Exception {
        Path runtimes = getTempDir().createDir();
        InstalledRuntimes.setDirectory(runtimes, getTestRootDisposable());
        offerNodejs(new CopyOnWriteArrayList<>(), () -> {
            installNode(runtimes, "26.15.1");
            return true;
        });
        var runs = new AtomicInteger();
        String type = "lsp4ijTestFailingRun";
        ServerInstallerManager.getInstance().registerFactory(type, (json, descriptor) ->
                new InstallerTask(null, "Fail", null, null, descriptor) {
                    @Override
                    public boolean run(@NotNull InstallerContext context) {
                        runs.incrementAndGet();
                        return false;
                    }
                });
        Disposer.register(getTestRootDisposable(), () -> ServerInstallerManager.getInstance().unregisterFactory(type));
        String installerJson = """
                {
                  "name": "%s",
                  "check": { "%s": {} },
                  "run": { "%s": {} },
                  "start": {
                    "checkRuntime": {
                      "runtime": "Node.js",
                      "program": "node",
                      "command": "\\"${runtime.program}\\" --version",
                      "version": ">=22"
                    }
                  }
                }""".formatted(SERVER, type, type);
        var definition = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), null, SERVER, null, null,
                "server --stdio", null, Map.of(), false, null, false, null, null, null, null, installerJson, null);
        var registry = LanguageServersRegistry.getInstance();
        registry.addServerDefinition(getProject(), definition, List.of());
        Disposer.register(getTestRootDisposable(), () -> registry.removeServerDefinition(getProject(), definition));
        var installer = assertInstanceOf(definition.getServerInstaller(), ServerInstallerBase.class);
        var first = installer.checkInstallation();
        PlatformTestUtil.waitWithEventsDispatching("the installation fails", first::isDone, 30);
        int before = runs.get();
        assertSame("a start doesn't install again by itself", first.get(), installer.checkInstallation().get());
        assertEquals(before, runs.get());

        var restarts = new AtomicInteger();
        var failure = Objects.requireNonNull(installer.checkStart(getProject(), "server --stdio",
                getTempDir().createDir().toString(), nodePath(brokenNode()),
                restarts::incrementAndGet, runtimePath -> {
                }));
        var notification = failure.createNotification();
        invokeDownload(notification, LanguageServerBundle.message("runtimes.download.action"));
        PlatformTestUtil.waitWithEventsDispatching("the installation runs again, and then the server starts",
                () -> LanguageServiceAccessor.getInstance(getProject()).getStartedServers().stream()
                        .anyMatch(server -> server.getServerDefinition() == definition
                                && server.getServerError() != null), 30);

        assertTrue("the installation ran again: " + runs.get(), runs.get() > before);
        assertEquals("a restart alone doesn't install the server", 0, restarts.get());
        notifications.clear();
    }

    public void testNoDownloadIsOfferedWhenItWouldNotHelp() throws IOException {
        Path runtimes = getTempDir().createDir();
        InstalledRuntimes.setDirectory(runtimes, getTestRootDisposable());
        Path broken = brokenNode();
        String download = LanguageServerBundle.message("runtimes.download.action");
        assertTrue(hasAction(startFailure(broken, "server --stdio", null), download));

        // The command says which one runs
        String own = broken.resolve(SystemInfo.isWindows ? "node.cmd" : "node").toString();
        assertFalse(hasAction(startFailure(broken, "\"" + own + "\" server.js", null), download));

        // One is installed, and doesn't run either
        script(installNode(runtimes, "26.15.1").resolve("node"), "exit 1", "@exit /b 1");
        assertFalse(hasAction(startFailure(broken, "server --stdio", null), download));
    }

    public void testAnInstallationAsksForNodejsAndGoesOnWithIt() throws IOException {
        for (Path path : List.of(brokenNode(), node(getTempDir().createDir(), "20.1.0"))) {
            Path runtimes = getTempDir().createDir();
            InstalledRuntimes.setDirectory(runtimes, getTestRootDisposable());
            List<String> questions = new CopyOnWriteArrayList<>();
            offerNodejs(questions, () -> {
                script(installNode(runtimes, "26.15.1").resolve("lsp4ij-test-npm"), "exit 0", "@exit /b 0");
                return true;
            });

            var context = installation(path, InstallerContext.InstallerAction.RUN);
            assertTrue(ServerInstallerManager.getInstance().install(nodeInstaller(), context));

            assertSize(1, questions);
            assertTrue(Objects.requireNonNull(context.getRuntimePath()).startsWith(runtimes.toString()));
        }
        assertNoNotification();
    }

    public void testAnInstallationWithoutTheDownloadGoesOnAsBefore() throws IOException {
        InstalledRuntimes.setDirectory(getTempDir().createDir(), getTestRootDisposable());
        List<String> questions = new CopyOnWriteArrayList<>();
        offerNodejs(questions, () -> false);
        Path broken = brokenNode();

        var context = installation(broken, InstallerContext.InstallerAction.RUN);
        assertFalse(ServerInstallerManager.getInstance().install(nodeInstaller(), context));
        assertSize(1, questions);
        assertNull(context.getRuntimePath());

        // Neither a check nor a supported Node.js asks
        ServerInstallerManager.getInstance().install(nodeInstaller(),
                installation(broken, InstallerContext.InstallerAction.CHECK));
        ServerInstallerManager.getInstance().install(nodeInstaller(),
                installation(node(getTempDir().createDir(), "24.0.0"), InstallerContext.InstallerAction.RUN));
        assertSize(1, questions);
        assertNoNotification();
    }

    public void testAnInstallationWhichTheUserDidNotStartOffersTheDownloadOnlyInItsNotification() throws IOException {
        InstalledRuntimes.setDirectory(getTempDir().createDir(), getTestRootDisposable());
        List<String> questions = new CopyOnWriteArrayList<>();
        offerNodejs(questions, () -> false);

        var context = installation(brokenNode(), InstallerContext.InstallerAction.RUN);
        context.setUserInitiated(false);
        assertFalse(ServerInstallerManager.getInstance().install(nodeInstaller(), context));

        assertEmpty(questions);
        assertEquals(LanguageServerBundle.message("runtimes.download.action"),
                assertOneElement(context.getFailureNotificationActions()).getTemplateText());
    }

    private @NotNull InstallerContext installation(@NotNull Path path,
                                                  @NotNull InstallerContext.InstallerAction action) {
        var context = context(action);
        context.setShowNotification(false);
        context.setEnvironment(nodePath(path));
        context.setUserInitiated(true);
        return context;
    }

    /**
     * Offers a release of Node.js, whose question the given answer gets, which installs it in place of the download.
     */
    private void offerNodejs(@NotNull List<String> questions,
                             @NotNull ThrowableComputable<Boolean, IOException> answer) {
        // No server listens there, so the question has no size
        NodejsInstallation.set(range -> new AssetFetcher() {
            @Override
            public @Nullable String getDownloadUrl(@NotNull Function<JsonObject, Boolean> releaseMatcher,
                                                   @NotNull Function<JsonObject, Boolean> assetMatcher,
                                                   @NotNull Reporter reporter) {
                return null;
            }

            @Override
            public @NotNull FoundAsset findAsset(@NotNull Function<JsonObject, Boolean> releaseMatcher,
                                                 @NotNull Function<JsonObject, Boolean> assetMatcher,
                                                 @NotNull Reporter reporter) {
                assertEquals(">=22", range);
                return new FoundAsset("http://127.0.0.1:1/node.zip", "26.15.1", null, "0".repeat(64));
            }
        }, (question, reason) -> {
            questions.add(question + " / " + reason);
            try {
                return answer.compute();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }, getTestRootDisposable());
    }

    private @NotNull InstallerContext.StartFailure startFailure(@NotNull Path path,
                                                                @NotNull String command,
                                                                @Nullable Runnable startAgain) throws IOException {
        return Objects.requireNonNull(ServerInstallerManager.checkStart(nodeInstaller(), getProject(), command,
                getTempDir().createDir().toString(), nodePath(path), startAgain, runtimePath -> {
                }, List::of));
    }

    private static boolean hasAction(@NotNull InstallerContext.StartFailure failure, @NotNull String text) {
        return failure.actions().stream().anyMatch(action -> text.equals(action.getTemplateText()));
    }

    /**
     * Downloads with the action of the notification, and returns a future which ends with its task.
     */
    private @NotNull CompletableFuture<@Nullable Void> invokeDownload(@NotNull Notification notification,
                                                                      @NotNull String text) {
        var done = new CompletableFuture<@Nullable Void>();
        var connection = ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable());
        connection.subscribe(ProgressManagerListener.TOPIC, new ProgressManagerListener() {
            @Override
            public void afterTaskFinished(@NotNull Task task) {
                if (task.getTitle().equals(LanguageServerBundle.message("runtimes.download.title"))) {
                    connection.disconnect();
                    done.complete(null);
                }
            }
        });
        var action = notification.getActions().stream()
                .filter(candidate -> text.equals(candidate.getTemplateText())).findFirst().orElseThrow();
        Notification.fire(notification, action, null);
        return done;
    }

    /**
     * How a check before a start ended: why the server can't start, and the PATH which it has to start with.
     */
    private record Started(@Nullable InstallerContext.StartFailure failure, @Nullable String path) {
    }

    private @NotNull Started startPath(@NotNull Path path, @NotNull String command) throws IOException {
        var runtimePath = new AtomicReference<@Nullable String>();
        var failure = ServerInstallerManager.checkStart(nodeInstaller(), getProject(), command,
                getTempDir().createDir().toString(), nodePath(path), null, runtimePath::set, List::of);
        return new Started(failure, runtimePath.get());
    }

    private static @NotNull ServerInstallerDescriptor nodeInstaller() {
        return ServerInstallerManager.getInstance().loadInstaller("""
                {
                  "name": "%s",
                  "run": { "exec": { "command": "lsp4ij-test-npm install" } },
                  "start": {
                    "checkRuntime": {
                      "runtime": "Node.js",
                      "program": ["node", "nodejs"],
                      "command": "\\"${runtime.program}\\" --version",
                      "version": ">=22"
                    }
                  }
                }""".formatted(SERVER));
    }

    /**
     * Returns an environment with the given PATH, in which Windows finds a script as {@code node} before the
     * {@code node.exe} of an installed version, which is no program here.
     */
    private static @NotNull Map<String, String> nodePath(@NotNull Path path) {
        Map<String, String> environment = new HashMap<>(withPath(path.toString()));
        if (SystemInfo.isWindows) {
            environment.keySet().removeIf("PATHEXT"::equalsIgnoreCase);
            environment.put("PATHEXT", ".CMD;.EXE");
        }
        return environment;
    }

    /**
     * Returns a folder whose Node.js doesn't run. Not one without it, as a lookup then falls back to the PATH of the
     * IDE, where the computer which runs the test can have one.
     */
    private @NotNull Path brokenNode() throws IOException {
        Path directory = getTempDir().createDir();
        script(directory.resolve("node"), "exit 1", "@exit /b 1");
        return directory;
    }

    private static @NotNull Path node(@NotNull Path directory, @NotNull String version) throws IOException {
        script(directory.resolve("node"), "echo v" + version, "@echo v" + version);
        return directory;
    }

    /**
     * Installs a script as the given version of Node.js, and returns the folder of its programs.
     */
    private static @NotNull Path installNode(@NotNull Path runtimes, @NotNull String version) throws IOException {
        Path home = Files.createDirectories(runtimes.resolve(version));
        if (SystemInfo.isWindows) {
            Files.createFile(home.resolve("node.exe"));
            return node(home, version);
        }
        return node(Files.createDirectories(home.resolve("bin")), version);
    }

    public void testAnInstallerWithoutStartLetsTheServerStart() {
        var installer = ServerInstallerManager.getInstance().loadInstaller("{\"name\": \"" + SERVER + "\"}");

        assertTrue(ServerInstallerManager.getInstance().start(installer, "server", null,
                context(InstallerContext.InstallerAction.START)));
    }

    public void testAShowMessageWithoutActionsBeforeAStartIsRecordedForTheStartToReport() {
        var installer = ServerInstallerManager.getInstance().loadInstaller("""
                {
                  "name": "%s",
                  "start": {"showMessage": {"name": "Tool missing", "content": "Install the tool."}}
                }""".formatted(SERVER));
        var context = context(InstallerContext.InstallerAction.START);

        assertFalse(ServerInstallerManager.getInstance().start(installer, "server", null, context));

        var failure = context.getStartFailure();
        assertNotNull(failure);
        assertEquals("Tool missing", failure.title());
        assertEquals("Install the tool.", failure.content());
        assertNoNotification();
    }

    public void testAStartWhichFailsWithoutSayingWhyGetsTheMessageOfTheCheck() {
        var installer = ServerInstallerManager.getInstance().loadInstaller("""
                {
                  "name": "%s",
                  "start": {"exec": {"name": "Check the tool", "command": %s}}
                }""".formatted(SERVER, new Gson().toJson(failingJava())));
        var context = context(InstallerContext.InstallerAction.START);

        assertFalse(ServerInstallerManager.getInstance().start(installer, "server", null, context));

        var failure = context.getStartFailure();
        assertNotNull(failure);
        assertEquals(SERVER + " can't start", failure.getPlainTitle());
        assertTrue(failure.content(), failure.content().contains("<i>Check the tool</i>"));
        assertNoNotification();
    }

    public void testAShowMessageWithActionsBeforeAStartIsRecordedWithoutThemAndWithoutWaiting() {
        // The start of a language server can't wait for a click
        var installer = ServerInstallerManager.getInstance().loadInstaller("""
                {
                  "name": "%s",
                  "start": {
                    "showMessage": {
                      "name": "Tool <missing>",
                      "content": "Install the tool.",
                      "actions": [{"exec": {"name": "Install it", "command": %s}}]
                    }
                  }
                }""".formatted(SERVER, new Gson().toJson(failingJava())));
        var context = context(InstallerContext.InstallerAction.START);

        assertFalse(ServerInstallerManager.getInstance().start(installer, "server", null, context));

        var failure = context.getStartFailure();
        assertNotNull(failure);
        assertEquals("the title from the installer is escaped", "Tool &lt;missing&gt;", failure.title());
        assertEquals("Install the tool.", failure.content());
        assertEquals(List.of(), failure.actions());
        assertNoNotification();
    }

    public void testAStartInADirectoryWhichDoesNotExistIsNotChecked() throws IOException {
        // The start fails, and says that the directory doesn't exist, which a check there would hide, or create
        var installer = ServerInstallerManager.getInstance().loadInstaller("""
                {
                  "name": "%s",
                  "start": {"exec": {"name": "Check the tool", "command": %s}}
                }""".formatted(SERVER, new Gson().toJson(failingJava())));
        Path missing = getTempDir().createDir().resolve("no-such-directory");
        var context = context(InstallerContext.InstallerAction.START);

        assertTrue(ServerInstallerManager.getInstance().start(installer, "server", missing.toString(), context));

        assertNull(context.getStartFailure());
        assertFalse("the check doesn't create the directory", Files.exists(missing));
    }

    public void testTheMessageSaysHowTheCommandFailedWithTheEndOfWhatItPrinted() throws IOException {
        // As a shim of a version manager which says that no version is set for the directory
        Path shim = script(getTempDir().createDir().resolve("fakeruntime"),
                "echo 'fakeruntime: no version is set for this directory' >&2\nexit 3",
                "@echo off\necho fakeruntime: no version is set for this directory>&2\nexit /b 3");
        var context = context(InstallerContext.InstallerAction.START);

        assertFalse(task(List.of(shim.toString(), "--version"), Map.of(), null).run(context));

        var failure = context.getStartFailure();
        assertNotNull(failure);
        assertTrue(failure.content(), failure.content().contains(": it exited with 3.</p>"));
        assertTrue(failure.content(), failure.content().contains(
                "<p>It printed:<br><code>fakeruntime: no version is set for this directory</code></p>"));
    }

    public void testACheckWhichCanNotRunIsAnErrorOfTheInstallerAndNotOfTheRuntime() {
        // ${runtime.program} without a program, which no command for this OS
        var unknownProperty = new CheckRuntimeTask(null, "Check that Java runs", null, null, "Java", null, List.of(),
                List.of("${runtime.program}", "-version"), null, null, Map.of(), descriptor());
        var start = context(InstallerContext.InstallerAction.START);

        assertFalse(unknownProperty.run(start));

        var failure = start.getStartFailure();
        assertNotNull(failure);
        assertEquals("The installer of " + SERVER + " has an error", failure.title());
        assertTrue(failure.content(), failure.content().contains("<i>Check that Java runs</i> can't run: its command has "
                + "${runtime.program}, which the installer doesn&#39;t have"));
        assertNoNotification();

        // Other text in ${}, as the syntax of a shell, is the command's
        var shellSyntax = new CheckRuntimeTask(null, "Check that Java runs", null, null, "Java", null, List.of(),
                List.of(java(), "-cp", "${NOT_A_PROPERTY_OF_LSP4IJ}", "-version"), null, null, Map.of(), descriptor());
        assertTrue(shellSyntax.run(context(InstallerContext.InstallerAction.START)));

        // In an installation, a notification says it
        var noCommand = new CheckRuntimeTask(null, "Check that Java runs", null, null, "Java", null, List.of(),
                List.of(), null, null, Map.of(), descriptor());
        assertFalse(noCommand.run(context(InstallerContext.InstallerAction.RUN)));
        PlatformTestUtil.waitWithEventsDispatching("a notification says that the installer has an error", () -> notifications
                .stream().anyMatch(n -> ("The installer of " + SERVER + " has an error").equals(n.getTitle())
                        && n.getContent().contains("it has no command for this OS")), BOUND_SECONDS);
    }

    public void testTheNewestVersionOfMiseIsSetForTheProjectAndTheServerStartsAgain() throws IOException {
        Path tools = getTempDir().createDir();
        Path shim = script(tools.resolve(".local/share/mise/shims/fakeruntime"), "exit 1", "@exit /b 1");
        script(tools.resolve("bin/mise"), """
                case "$1" in
                  ls) echo '[{"version": "1.9.2"}, {"version": "1.10.0"}]' ;;
                  use) echo "$@" > mise-use.txt ;;
                  *) exit 2 ;;
                esac""", """
                @echo off
                if "%1"=="ls" echo [{"version": "1.9.2"}, {"version": "1.10.0"}]& exit /b 0
                if "%1"=="use" echo %*> mise-use.txt& exit /b 0
                exit /b 2""");

        assertVersionIsSetAndTheServerStartsAgain(shim, environment(tools.resolve("bin")),
                Map.of("mise", "fakeruntime", "asdf", "fake-runtime"),
                RuntimeVersionManager.MISE, List.of("mise", "use", "fakeruntime@1.10.0"),
                "mise-use.txt", "use fakeruntime@1.10.0");
    }

    public void testTheNewestVersionOfAsdfIsSetForTheProjectWithItsNameOfTheTool() throws IOException {
        Path tools = getTempDir().createDir();
        Path shim = script(tools.resolve(".asdf/shims/fakeruntime"), "exit 1", "@exit /b 1");
        script(tools.resolve("bin/asdf"), """
                case "$1" in
                  --version) echo 'asdf version 0.16.7 (revision 9ad1a2d)' ;;
                  list) printf '  1.9.2\\n *1.10.0\\n' ;;
                  set) echo "$@" > asdf-set.txt ;;
                  *) exit 2 ;;
                esac""", """
                @echo off
                if "%1"=="--version" echo asdf version 0.16.7 (revision 9ad1a2d)& exit /b 0
                if "%1"=="list" (echo   1.9.2& echo  *1.10.0& exit /b 0)
                if "%1"=="set" echo %*> asdf-set.txt& exit /b 0
                exit /b 2""");

        assertVersionIsSetAndTheServerStartsAgain(shim, environment(tools.resolve("bin")),
                Map.of("mise", "fakeruntime", "asdf", "fake-runtime"),
                RuntimeVersionManager.ASDF, List.of("asdf", "set", "fake-runtime", "1.10.0"),
                "asdf-set.txt", "set fake-runtime 1.10.0");
    }

    public void testAShimOfAVersionManagerWhichTheTaskDoesNotNameGetsNoAction() throws IOException {
        Path tools = getTempDir().createDir();
        Path shim = script(tools.resolve(".asdf/shims/fakeruntime"), "exit 1", "@exit /b 1");
        script(tools.resolve("bin/asdf"), "printf '  1.10.0\\n'", "@echo   1.10.0");
        var context = context(InstallerContext.InstallerAction.START);
        context.setEnvironment(environment(tools.resolve("bin")));

        assertFalse(task(List.of(shim.toString(), "--version"), Map.of("mise", "fakeruntime"), null).run(context));

        assertNotNull(context.getStartFailure());
        assertEquals(List.of(), context.getStartFailure().actions());
    }

    public void testAVersionWhichCanNotBeSetSaysWhyAndTheServerDoesNotStartAgain() throws IOException {
        Path mise = script(getTempDir().createDir().resolve("mise"),
                "echo 'mise ERROR the config of the project is not trusted' >&2\nexit 1",
                "@echo off\necho mise ERROR the config of the project is not trusted>&2\nexit /b 1");
        var projectDirectory = ProjectUtil.guessProjectDir(getProject());
        assertNotNull(projectDirectory);
        var fix = new CheckRuntimeTask.VersionFix(RuntimeVersionManager.MISE, "1.10.0",
                List.of(mise.toString(), "use", "fakeruntime@1.10.0"), projectDirectory.toNioPath(),
                EnvironmentUtil.getEnvironmentMap());
        var startedAgain = new AtomicBoolean();

        assertFalse(CheckRuntimeTask.setVersion(fix, "FakeRuntime", () -> () -> startedAgain.set(true), getProject()));

        PlatformTestUtil.waitWithEventsDispatching("a notification says why the version isn't set", () -> notifications
                .stream().anyMatch(n -> "FakeRuntime 1.10.0 isn&#39;t set for the project".equals(n.getTitle())
                        && n.getContent().contains("<code>mise use fakeruntime@1.10.0</code> failed")
                        && n.getContent().contains("it exited with 1:<br>mise ERROR the config of the project is not trusted")),
                BOUND_SECONDS);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertFalse("the server doesn't start again", startedAgain.get());
    }

    public void testAProgramWhichWaitsForItsClientRunsOnlyOnceForAVersion() throws IOException {
        Path tools = getTempDir().createDir();
        script(tools.resolve("bin/mise"), "echo '[]'", "@echo []");
        Map<String, String> environment = environment(tools.resolve("bin"));
        var task = task(List.of("fakeruntime", "--version"), Map.of("mise", "fakeruntime"), null);
        String notSet = "mise ERROR No version is set for shim: NAME. Run `mise use -g fakeruntime@1.10.0`";
        String failsInShell = "echo '" + notSet + "' >&2\nexit 1";
        String failsOnWindows = "@echo off\necho " + notSet + ">&2\nexit /b 1";
        Path shims = tools.resolve(".local/share/mise/shims");
        Path fails = script(shims.resolve("fails"), failsInShell, failsOnWindows);
        assertNotNull(task.findVersionFixOfUnsetVersion(fails.toString(), null, getProject(), environment,
                RuntimeVersionManager.TIMEOUT_MILLIS));
        // As a server which doesn't know --version, and waits for its client
        Path waits = script(shims.resolve("waits"), "read line", "@set /p line=");

        assertNull(task.findVersionFixOfUnsetVersion(waits.toString(), null, getProject(), environment, 500));

        script(shims.resolve("waits"), failsInShell, failsOnWindows);
        assertNull("It doesn't delay each start", task.findVersionFixOfUnsetVersion(waits.toString(), null,
                getProject(), environment, RuntimeVersionManager.TIMEOUT_MILLIS));
    }

    public void testAServerWhichStartsOutsideTheProjectGetsNoVersionForTheProject() throws IOException {
        // A version set for the project doesn't apply outside it
        Path tools = getTempDir().createDir();
        Path shim = script(tools.resolve(".local/share/mise/shims/fakeruntime"), "exit 1", "@exit /b 1");
        script(tools.resolve("bin/mise"), "echo '[{\"version\": \"1.10.0\"}]'", "@echo [{\"version\": \"1.10.0\"}]");
        var task = task(List.of(shim.toString(), "--version"), Map.of("mise", "fakeruntime"), null);
        var projectDirectory = ProjectUtil.guessProjectDir(getProject());
        assertNotNull(projectDirectory);
        Map<String, String> environment = environment(tools.resolve("bin"));

        assertNull(task.findVersionFix(shim.toString(), getTempDir().createDir(), getProject(), environment));
        assertNotNull("in the project, it gets one", task.findVersionFix(shim.toString(), projectDirectory.toNioPath(),
                getProject(), environment));
    }

    /**
     * Asserts that a check of the given shim, which fails, offers to set version 1.10.0 with the given version manager,
     * whose command, run in the project's directory, writes the given file with the given arguments, and that the
     * server then starts again.
     */
    private void assertVersionIsSetAndTheServerStartsAgain(@NotNull Path shim,
                                                           @NotNull Map<String, String> environment,
                                                           @NotNull Map<String, String> versionManagers,
                                                           @NotNull RuntimeVersionManager manager,
                                                           @NotNull List<String> shownCommand,
                                                           @NotNull String writtenFile,
                                                           @NotNull String writtenArguments) throws IOException {
        var projectDirectory = ProjectUtil.guessProjectDir(getProject());
        assertNotNull("the project has a directory", projectDirectory);
        Path projectDir = projectDirectory.toNioPath();
        var context = context(InstallerContext.InstallerAction.START);
        context.putProperty(InstallerContext.SERVER_WORKING_DIR_PROPERTY, projectDir.toString());
        context.setEnvironment(environment);
        var startedAgain = new AtomicBoolean();
        context.setStartAgain(() -> startedAgain.set(true));
        var task = task(List.of(shim.toString(), "--version"), versionManagers, null);

        assertFalse(task.run(context));

        var failure = context.getStartFailure();
        assertNotNull(failure);
        assertSize(1, failure.actions());
        assertEquals("Set FakeRuntime 1.10.0 for This Project", failure.actions().get(0).getTemplateText());
        assertTrue(failure.content(), failure.content().contains("<code>" + String.join(" ", shownCommand) + "</code>"));

        var fix = task.findVersionFix(shim.toString(), projectDir, getProject(), environment);
        assertNotNull(fix);
        assertEquals(manager, fix.manager());
        assertEquals("1.10.0", fix.version());
        assertTrue(CheckRuntimeTask.setVersion(fix, "FakeRuntime", context::getStartAgain, getProject()));

        String written = Files.readString(projectDir.resolve(writtenFile)).strip();
        // A batch file of Windows gets an argument with an @ in quotes, which the real mise.exe doesn't see
        assertEquals(writtenArguments, SystemInfo.isWindows ? written.replace("\"", "") : written);
        PlatformTestUtil.waitWithEventsDispatching("the server starts again", startedAgain::get, BOUND_SECONDS);
        PlatformTestUtil.waitWithEventsDispatching("a notification says that the version is set", () -> notifications
                .stream().anyMatch(n -> "FakeRuntime 1.10.0 is set for the project".equals(n.getTitle())), BOUND_SECONDS);
    }

    private @NotNull CheckRuntimeTask task(@NotNull List<String> command,
                                           @NotNull Map<String, String> versionManagers,
                                           @Nullable InstallerTask onFail) {
        String runtime = versionManagers.isEmpty() ? "Java" : "FakeRuntime";
        return new CheckRuntimeTask(null, "Check that " + runtime + " runs", onFail, null, runtime,
                versionManagers.isEmpty() ? "https://adoptium.net/" : null, List.of(), command, null, null, versionManagers,
                descriptor());
    }

    private @NotNull InstallerContext context(@NotNull InstallerContext.InstallerAction action) {
        return new InstallerContext(getProject(), action);
    }

    private static @NotNull ServerInstallerDescriptor descriptor() {
        return new ServerInstallerDescriptor(SERVER, false, new InstallerTaskRegistry());
    }

    private void assertNoNotification() {
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals(List.of(), notifications.stream().map(Notification::getTitle).toList());
    }

    /**
     * Returns the Java of this test's JVM, which runs on every platform.
     */
    private static @NotNull String java() {
        return ProcessHandle.current().info().command().orElseThrow();
    }

    /**
     * Returns a command of the Java of this test's JVM which fails, as its main class isn't there: an option that the
     * JVM doesn't know would be ignored, as the JVM of the tests gets -XX:+IgnoreUnrecognizedVMOptions.
     */
    private @NotNull List<String> failingJava() {
        return List.of(java(), "-cp", emptyClassPath.toString(), "LSP4IJNoSuchRuntime");
    }

    /**
     * Returns a command of the Java of this test's JVM which runs until the task stops it: {@link PrintOutput}, which
     * waits for its standard input to end.
     */
    private static @NotNull List<String> waitingJava() throws URISyntaxException {
        // The directory of the compiled test classes, above the folders of the package of PrintOutput
        Path classes = Path.of(Objects.requireNonNull(PrintOutput.class.getResource("PrintOutput.class")).toURI());
        for (int i = PrintOutput.class.getName().split("\\.").length; i > 0; i--) {
            classes = classes.getParent();
        }
        return List.of(java(), "-cp", classes.toString(), PrintOutput.class.getName(), "wait");
    }

    /**
     * Returns the environment of the IDE, whose PATH is only the given directory, under the name that the OS gives it,
     * as {@code Path} on Windows.
     */
    private static @NotNull Map<String, String> withPath(@NotNull String path) {
        Map<String, String> environment = new HashMap<>(EnvironmentUtil.getEnvironmentMap());
        environment.keySet().removeIf(name -> name.equalsIgnoreCase("PATH"));
        environment.put(PATH_NAME, path);
        return environment;
    }

    /**
     * Returns the environment of the IDE, whose PATH starts with the given directory, under the name that the OS gives
     * it, as {@code Path} on Windows.
     */
    private static @NotNull Map<String, String> environment(@NotNull Path bin) {
        Map<String, String> environment = new HashMap<>(EnvironmentUtil.getEnvironmentMap());
        String path = Objects.requireNonNullElse(CommandUtils.getVariable(environment, "PATH"), "");
        environment.keySet().removeIf(name -> name.equalsIgnoreCase("PATH"));
        environment.put(PATH_NAME, bin + File.pathSeparator + path);
        return environment;
    }

    /**
     * Writes a program of the tests: a shell script with the given body, or on Windows a batch file with the other one,
     * whose name has the extension {@code .cmd}, as a mise shim of Windows has. Returns its file.
     */
    private static @NotNull Path script(@NotNull Path file, @NotNull String shellBody, @NotNull String windowsBody)
            throws IOException {
        Files.createDirectories(file.getParent());
        if (SystemInfo.isWindows) {
            Path batch = file.resolveSibling(file.getFileName() + ".cmd");
            Files.writeString(batch, windowsBody.replace("\n", "\r\n") + "\r\n");
            return batch;
        }
        Files.writeString(file, "#!/bin/sh\n" + shellBody + "\n");
        assertTrue(file.toFile().setExecutable(true));
        return file;
    }
}
