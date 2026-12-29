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
package com.redhat.devtools.lsp4ij.dap;

import com.google.gson.JsonObject;
import com.intellij.execution.CantRunException;
import com.intellij.execution.ExecutionException;
import com.intellij.execution.ExecutionListener;
import com.intellij.execution.ExecutionManager;
import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.filters.Filter;
import com.intellij.execution.configurations.PathEnvironmentVariableUtil;
import com.intellij.execution.filters.HyperlinkInfo;
import com.intellij.execution.filters.TextConsoleBuilder;
import com.intellij.execution.filters.TextConsoleBuilderFactory;
import com.intellij.execution.impl.ConsoleViewImpl;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.execution.ui.ConsoleView;
import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.ServiceContainerUtil;
import com.intellij.util.ThrowableRunnable;
import com.redhat.devtools.lsp4ij.LSPNotificationConstants;
import com.redhat.devtools.lsp4ij.ServerMessageHandler;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterServerListener;
import com.redhat.devtools.lsp4ij.installation.InstallQuestion;
import com.redhat.devtools.lsp4ij.installation.ServerInstallerBase;
import com.redhat.devtools.lsp4ij.installation.ServerNotInstalledException;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTask;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTaskFactoryBase;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerManager;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

/**
 * A debug run whose debug adapter isn't installed, and whose installer asks before it installs it, as one with
 * {@code "scope": "global"} does (#1958), ends as the installer asks, rather than wait for the answer with the Run
 * button spinning and without a Stop button (#2866): its console says that the debug session doesn't start, with a link
 * which installs the debug adapter, and Install, in the question or the link, starts the configuration again once the
 * debug adapter is installed. Not now adds no balloon, and a run of the configuration while the debug adapter installs
 * starts it once.
 */
public class DAPInstallQuestionRunTest extends HeavyPlatformTestCase {

    private static final int BOUND_SECONDS = 60;

    // A task of the installer of the tests: the check fails until the run ran, and the check before the start fails,
    // so that a run which gets there, as one which starts again once the debug adapter is installed, says so, and
    // starts no debug adapter
    private static final String TASK = "dapInstallQuestionRunTestTask";
    private static final String NAME = "Test debug adapter which asks";
    private static final String STARTS = "The debug session would start";

    private static final String INSTALLER = """
            {
              "name": "%s",
              "scope": "global",
              "check": {"%s": {"name": "check"}},
              "run": {"%s": {"name": "run"}},
              "start": {"%s": {"name": "start"}}
            }""".formatted(NAME, TASK, TASK, TASK);

    private final List<String> runs = new CopyOnWriteArrayList<>();
    private final List<CompletableFuture<Boolean>> questions = new CopyOnWriteArrayList<>();
    private final List<InstallQuestion> askedQuestions = new CopyOnWriteArrayList<>();
    private final List<Notification> notifications = new CopyOnWriteArrayList<>();
    private final List<ConsoleView> consoles = new CopyOnWriteArrayList<>();
    private final List<ExecutionEnvironment> scheduled = new CopyOnWriteArrayList<>();
    private final List<Throwable> notStartedCauses = new CopyOnWriteArrayList<>();
    // The run of the installer waits until it is released, as an installation which takes time, when set
    private volatile @Nullable CompletableFuture<Void> runRelease;
    private final CompletableFuture<Void> runStarted = new CompletableFuture<>();
    private volatile boolean installed;
    // A check waits until it is released, after it read whether the debug adapter is installed, when set
    private volatile @Nullable CompletableFuture<Void> checkRelease;
    // The run of the installer fails, and installs nothing, when set
    private volatile boolean runFails;
    // The answer to the questions, which the user gives as soon as they are asked, before a run ends at them, when set
    private volatile @Nullable Boolean answerAtOnce;
    // What happens as the first question is asked, before a run ends at it, when set
    private volatile @Nullable Runnable atFirstQuestion;
    private UserDefinedDebugAdapterServerDefinition debugAdapter;
    private DAPRunConfiguration configuration;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        ServerInstallerManager.getInstance().registerFactory(TASK, new InstallerTaskFactoryBase() {
            @Override
            protected @NotNull InstallerTask create(@Nullable String id,
                                                    @Nullable String name,
                                                    @Nullable InstallerTask onFail,
                                                    @Nullable InstallerTask onSuccess,
                                                    @NotNull JsonObject json,
                                                    @NotNull ServerInstallerDescriptor descriptor) {
                return new InstallerTask(id, name, onFail, onSuccess, descriptor) {
                    @Override
                    public boolean run(@NotNull InstallerContext context) {
                        String name = String.valueOf(getName());
                        runs.add(name);
                        switch (name) {
                            case "run" -> {
                                runStarted.complete(null);
                                var release = runRelease;
                                if (release != null) {
                                    release.join();
                                }
                                installed = !runFails;
                                return installed;
                            }
                            case "start" -> {
                                context.setStartFailure(new InstallerContext.StartFailure(STARTS, "The test ends here.",
                                        List.of()));
                                return false;
                            }
                            default -> {
                                boolean passes = installed;
                                var release = checkRelease;
                                if (release != null) {
                                    release.join();
                                }
                                return passes;
                            }
                        }
                    }
                };
            }
        });
        // The questions wait for the answer which a test gives, without UI
        InstallQuestion.setAsker((question, project) -> {
            var answer = new CompletableFuture<Boolean>();
            askedQuestions.add(question);
            questions.add(answer);
            var atFirst = atFirstQuestion;
            if (atFirst != null && questions.size() == 1) {
                atFirst.run();
            }
            var atOnce = answerAtOnce;
            if (atOnce != null) {
                answer.complete(atOnce);
            }
            return answer;
        }, getTestRootDisposable());
        var factory = TextConsoleBuilderFactory.getInstance();
        ServiceContainerUtil.replaceService(ApplicationManager.getApplication(), TextConsoleBuilderFactory.class,
                new TextConsoleBuilderFactory() {
                    @Override
                    public @NotNull TextConsoleBuilder createBuilder(@NotNull Project project) {
                        return recording(factory.createBuilder(project));
                    }

                    @Override
                    public @NotNull TextConsoleBuilder createBuilder(@NotNull Project project,
                                                                     @NotNull GlobalSearchScope scope) {
                        return recording(factory.createBuilder(project, scope));
                    }
                }, getTestRootDisposable());
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(ExecutionManager.EXECUTION_TOPIC,
                new ExecutionListener() {
                    @Override
                    public void processStartScheduled(@NotNull String executorId,
                                                      @NotNull ExecutionEnvironment environment) {
                        scheduled.add(environment);
                    }

                    @Override
                    public void processNotStarted(@NotNull String executorId, @NotNull ExecutionEnvironment environment,
                                                  @Nullable Throwable cause) {
                        notStartedCauses.add(cause != null ? cause : new AssertionError("no cause"));
                    }
                });
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC,
                new Notifications() {
                    @Override
                    public void notify(@NotNull Notification notification) {
                        notifications.add(notification);
                    }
                });
        debugAdapter = new UserDefinedDebugAdapterServerDefinition(UUID.randomUUID().toString(), NAME,
                "never-started-debug-adapter", List.of(), List.of());
        debugAdapter.setInstallerConfiguration(INSTALLER);
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(debugAdapter);
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var settings = RunManager.getInstance(getProject()).createConfiguration("install-question",
                type.getConfigurationFactories()[0]);
        configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setServerId(debugAdapter.getId());
        configuration.setDebugMode(DebugMode.LAUNCH);
        configuration.setDapParameters("{\"request\": \"launch\"}");
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            for (var release : Arrays.asList(runRelease, checkRelease)) {
                if (release != null) {
                    release.complete(null);
                }
            }
            questions.forEach(question -> question.complete(false));
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            // The consoles of the runs, which the Debug tool window disposes as their tabs close, or as a run replaces
            // one: the tests have no tool window
            consoles.stream().filter(console -> !Disposer.isDisposed(console)).forEach(Disposer::dispose);
            DebugAdapterManager.getInstance().removeDebugAdapterServer(debugAdapter);
            ServerInstallerManager.getInstance().unregisterFactory(TASK);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheRunEndsAtTheQuestionAndInstallStartsTheConfigurationAgain() throws Throwable {
        inBackground(() -> {
            debug();

            endsAtTheQuestion();
            assertEquals("The installation doesn't run before the answer", List.of("check"), runs);

            questions.get(0).complete(true);

            startsAgainOnce();
            assertSize(1, questions);
        });
    }

    public void testTheLinkInTheConsoleInstallsAndStartsTheConfigurationAgain() throws Throwable {
        inBackground(() -> {
            debug();
            endsAtTheQuestion();

            link().navigate(getProject());

            assertTrue("The link answers the question with Install", questions.get(0).getNow(false));
            startsAgainOnce();
        });
    }

    public void testACommandWhichIsInstalledStartsTheConfigurationAgain() throws Throwable {
        inBackground(() -> {
            debug();
            endsAtTheQuestion();

            // As with the command of a debug adapter which is installed somewhere else (#2924)
            installed = true;
            change(true, false);

            startsAgainOnce(List.of("check", "check", "start"));
            assertTrue("The question goes", questions.get(0).isDone());
            assertSize(1, questions);
        });
    }

    public void testAChangedInstallerAsksAgainAndInstallStartsTheConfigurationAgain() throws Throwable {
        inBackground(() -> {
            debug();
            endsAtTheQuestion();

            change(false, true);

            PlatformTestUtil.waitWithEventsDispatching("the changed installer asks", () -> questions.size() == 2,
                    BOUND_SECONDS);
            assertTrue("The question of the old installer goes", questions.get(0).isDone());
            questions.get(1).complete(true);
            startsAgainOnce(List.of("check", "check", "run", "start"));
        });
    }

    public void testARunWhichStartsWhileTheChangedCommandIsCheckedEndsAtItsQuestion() throws Throwable {
        inBackground(() -> {
            debug();
            endsAtTheQuestion();
            var release = new CompletableFuture<Void>();
            checkRelease = release;
            change(true, false);

            // As the user debugs right after OK in the settings
            debug();
            PlatformTestUtil.waitWithEventsDispatching("The second run starts", () -> scheduled.size() == 2,
                    BOUND_SECONDS);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertSize(1, notStartedCauses);
            release.complete(null);

            PlatformTestUtil.waitWithEventsDispatching("The second run ends, rather than wait for the answer",
                    () -> questions.size() == 2 && notStartedCauses.size() == 2, BOUND_SECONDS);
            assertFalse("The question waits for the answer", questions.get(1).isDone());
        });
    }

    public void testARunWhoseQuestionGoesBeforeItEndsAtItEndsAtTheNextOne() throws Throwable {
        inBackground(() -> {
            var release = new CompletableFuture<Void>();
            // As a change in the settings, which are modal, so that the run hears of the question only after them
            atFirstQuestion = () -> {
                checkRelease = release;
                change(true, false);
            };

            debug();
            PlatformTestUtil.waitWithEventsDispatching("The changed command is checked", () -> runs.size() == 2,
                    BOUND_SECONDS);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertEmpty("No question waits for its answer", notStartedCauses);
            release.complete(null);

            PlatformTestUtil.waitWithEventsDispatching("The run ends, rather than wait for the answer",
                    () -> questions.size() == 2 && notStartedCauses.size() == 1, BOUND_SECONDS);
            assertFalse("The question waits for the answer", questions.get(1).isDone());
        });
    }

    public void testARemovedDebugAdapterWithdrawsTheQuestionWithoutAnotherRun() throws Throwable {
        inBackground(() -> {
            debug();
            endsAtTheQuestion();

            DebugAdapterManager.getInstance().removeDebugAdapterServer(debugAdapter);

            assertTrue("The question goes", questions.get(0).isDone());
            PlatformTestUtil.waitWithEventsDispatching("The installation ends", () -> !isInstalling(), BOUND_SECONDS);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertSize(1, scheduled);
            assertSize(1, questions);
            assertNoBalloon();
        });
    }

    /**
     * Tells that the user changed the command or the installer of the debug adapter in its settings.
     */
    private void change(boolean command, boolean installer) {
        DebugAdapterManager.getInstance().handleChangeEvent(new DebugAdapterServerListener.ChangedEvent(debugAdapter,
                false, command, false, false, false, false, false, false, false, false, false, installer));
    }

    public void testTheLinkWhichSetsTheVersionOfTheRuntimeStartsTheConfigurationAgain() throws Throwable {
        assertTheLinkSetsTheVersionAndStartsTheConfigurationAgain(false);
    }

    public void testNotNowBeforeTheRunEndsKeepsTheLinkWhichSetsTheVersionOfTheRuntime() throws Throwable {
        answerAtOnce = false;
        assertTheLinkSetsTheVersionAndStartsTheConfigurationAgain(false);
    }

    public void testAfterNotNowTheLinkSetsTheVersionOfTheRuntimeToo() throws Throwable {
        assertTheLinkSetsTheVersionAndStartsTheConfigurationAgain(true);
    }

    private void assertTheLinkSetsTheVersionAndStartsTheConfigurationAgain(boolean afterNotNow) throws Throwable {
        if (SystemInfo.isWindows || PathEnvironmentVariableUtil.findInPath("mise") != null) {
            // The mise in the home of the user is a mise.exe on Windows, which no script can be, and a real one of the
            // PATH comes first, which must not set a version. InstallQuestionVersionOfferTest has the rest of it
            return;
        }
        Path home = getTempDir().createDir();
        var directory = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(getTempDir().createDir());
        assertNotNull(directory);
        PsiTestUtil.addContentRoot(getModule(), directory);
        // The debug adapter is a shim of mise, which runs once a version is set for the project
        script(home.resolve(".local/bin/mise"), "[ \"$1\" = ls ] && echo '[]' || echo \"$@\" > version-is-set.txt");
        Path shim = script(home.resolve(".local/share/mise/shims/fake-dap"), """
                [ -f version-is-set.txt ] && exit 0
                echo 'mise ERROR No version is set for shim: fake-dap. Run `mise use -g ruby@4.0.9` to set a default' >&2
                exit 1""");
        debugAdapter.setCommandLine("\"" + shim + "\"");
        debugAdapter.setInstallerConfiguration("""
                {
                  "name": "%s",
                  "scope": "global",
                  "check": {"exec": {"name": "check", "command": "\\"${server.command.program}\\" --version"}},
                  "run": {"%s": {"name": "run"}},
                  "start": {"checkRuntime": {
                    "name": "Ruby runs", "runtime": "Ruby", "program": "true", "command": "true",
                    "versionManagers": {"mise": "ruby"},
                    "onSuccess": {"%s": {"name": "start"}}
                  }}
                }""".formatted(NAME, TASK, TASK));
        // IntelliJ takes the value of $USER_HOME$ from the home of the user once, for all the tests after this one:
        // have it do so before this test changes the home
        CommandUtils.resolveCommandLine("$USER_HOME$", getProject());
        PlatformTestUtil.withSystemProperty("user.home", home.toString(), () -> inBackground(() -> {
            debug();
            endsAtTheQuestion(answerAtOnce != null, DAPBundle.message("dap.installer.question.version.not.set",
                    NAME + " doesn't run in the project '" + getProject().getName()
                            + "': mise has no Ruby version set for it.")
                    + " Set Ruby 4.0.9 for This Project " + DAPBundle.message("dap.installer.question.install"));

            if (afterNotNow) {
                questions.get(0).complete(false);
                PlatformTestUtil.waitWithEventsDispatching("Not now ends the installation", () -> !isInstalling(),
                        BOUND_SECONDS);
            }

            link("Set Ruby 4.0.9 for This Project").navigate(getProject());

            PlatformTestUtil.waitWithEventsDispatching(
                    () -> "The configuration starts again, and gets to the start of the debug session: " + runs,
                    () -> scheduled.size() == 2 && runs.contains("start"), BOUND_SECONDS);
            assertEquals("Nothing is installed", List.of("start"), runs);
            assertSize(1, questions);
            String set = Files.readString(directory.toNioPath().resolve("version-is-set.txt"));
            assertTrue(set, set.contains("use ruby@4.0.9"));
        }));
    }

    public void testTheConsoleSaysThatADebugAdapterWhichIsInNoVersionIsNotInstalled() throws Throwable {
        if (SystemInfo.isWindows || PathEnvironmentVariableUtil.findInPath("mise") != null) {
            // As above
            return;
        }
        Path home = getTempDir().createDir();
        var directory = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(getTempDir().createDir());
        assertNotNull(directory);
        PsiTestUtil.addContentRoot(getModule(), directory);
        script(home.resolve(".local/bin/mise"),
                "[ \"$2\" = --installed ] && echo '[{\"version\": \"4.0.9\"}]' || echo '[]'");
        Path gem = script(home.resolve(".local/share/mise/shims/gem"), "exit 0");
        debugAdapter.setInstallerConfiguration("""
                {
                  "name": "%s",
                  "scope": "global",
                  "check": {"exec": {"name": "check", "command": "\\"${server.command.program}\\" --version"}},
                  "run": {"exec": {"name": "run", "command": "\\"%s\\" install fake-dap"}},
                  "start": {"checkRuntime": {
                    "name": "Ruby runs", "runtime": "Ruby", "program": "true", "command": "true",
                    "versionManagers": {"mise": "ruby"}
                  }}
                }""".formatted(NAME, gem));
        CommandUtils.resolveCommandLine("$USER_HOME$", getProject());
        PlatformTestUtil.withSystemProperty("user.home", home.toString(), () -> inBackground(() -> {
            debug();

            // With the link which installs it, and without the one which sets a version, which wouldn't start it
            endsAtTheQuestion();
            var offer = askedQuestions.get(0).versionOffer();
            assertNotNull("The question itself offers the version", offer);
            assertTrue(offer.isBeforeInstall());
        }));
    }

    private static @NotNull Path script(@NotNull Path file, @NotNull String body) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, "#!/bin/sh\n" + body + "\n");
        assertTrue(file.toFile().setExecutable(true));
        return file;
    }

    public void testNotNowAfterTheRunEndedShowsNoBalloonAndTheLinkAsksAgain() throws Throwable {
        inBackground(() -> {
            debug();
            endsAtTheQuestion();

            questions.get(0).complete(false);
            // Once the answer went through: the next events, as those of the installation, ran
            PlatformTestUtil.waitWithEventsDispatching("Not now ends the installation", () -> !isInstalling(),
                    BOUND_SECONDS);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

            assertEquals("The configuration doesn't start again", 1, scheduled.size());
            assertEquals(List.of("check"), runs);
            assertNoBalloon();
            assertFalse(getRunConsoleText(), getRunConsoleText().contains(
                    DAPBundle.message("dap.installer.not.installed", NAME)));

            // The link starts the configuration again, which asks again
            link().navigate(getProject());

            PlatformTestUtil.waitWithEventsDispatching("The link starts the configuration again, which asks again",
                    () -> scheduled.size() == 2 && questions.size() == 2 && notStartedCauses.size() == 2,
                    BOUND_SECONDS);
        });
    }

    public void testNotNowBeforeTheRunEndsAtTheQuestionEndsItAsNotNowAfterIt() throws Throwable {
        // The answer comes before the run ends at the question, which then no longer waits for it
        answerAtOnce = false;
        inBackground(() -> {
            debug();
            PlatformTestUtil.waitWithEventsDispatching("The run ends at Not now",
                    () -> questions.size() == 1 && notStartedCauses.size() == 1, BOUND_SECONDS);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

            // As after Not now which comes once the run ended: no balloon, and the link, which asks again
            var cause = notStartedCauses.get(0);
            assertInstanceOf(cause, CantRunException.CustomProcessedCantRunException.class);
            assertInstanceOf(cause.getCause(), ServerNotInstalledException.class);
            String ended = "❌ " + DAPBundle.message("dap.installer.question.asked", NAME) + " "
                    + DAPBundle.message("dap.installer.question.install");
            PlatformTestUtil.waitWithEventsDispatching(() -> "The console says why, with the link, not:\n"
                    + getRunConsoleText(), () -> getRunConsoleText().contains(ended), BOUND_SECONDS);
            assertNoBalloon();
            assertFalse("Nothing is installed, which would start the configuration again",
                    DAPDebugRunner.startsAgainOnceInstalled(scheduled.get(0)));
            assertEquals(List.of("check"), runs);
        });
    }

    public void testInstallBeforeTheRunEndsAtTheQuestionLetsItWaitForTheInstallation() throws Throwable {
        // The answer comes before the run ends at the question: the run waits for the installation, as without one
        answerAtOnce = true;
        inBackground(() -> {
            debug();
            PlatformTestUtil.waitWithEventsDispatching(() -> "The run gets to the start of the debug session: " + runs,
                    () -> notStartedCauses.size() == 1 && startNotifications() == 1, BOUND_SECONDS);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

            assertEquals(List.of("check", "run", "start"), runs);
            assertEquals("The configuration doesn't start again", 1, scheduled.size());
            assertFalse(getRunConsoleText(), getRunConsoleText().contains(
                    DAPBundle.message("dap.installer.question.install")));
        });
    }

    public void testAFailedRunOfTheInstallerStartsTheConfigurationAgainWithoutAskingAgain() throws Throwable {
        // A run of the installer which reports a failure, as for a warning on its standard error, ends its
        // installation as one which installed the debug adapter, whose debug session starts, as when the run waited
        // for it (#2498): the configuration which starts again doesn't check the installation again, which would ask
        // again here
        runFails = true;
        inBackground(() -> {
            debug();
            endsAtTheQuestion();

            questions.get(0).complete(true);

            startsAgainOnce();
            assertSize(1, questions);
        });
    }

    public void testARunOfTheConfigurationWhileTheDebugAdapterInstallsStartsItOnce() throws Throwable {
        inBackground(() -> {
            var release = new CompletableFuture<Void>();
            runRelease = release;
            debug();
            endsAtTheQuestion();
            var first = scheduled.get(0);
            assertTrue("The first run starts again once installed", DAPDebugRunner.startsAgainOnceInstalled(first));
            questions.get(0).complete(true);
            PlatformTestUtil.waitWithEventsDispatching("The installation runs", runStarted::isDone, BOUND_SECONDS);

            // The user debugs the configuration again while the debug adapter installs: this run waits for the
            // installation, as nothing is asked, and starts the debug session itself, so the first run doesn't start
            // the configuration again. IntelliJ wouldn't start it while the second run starts, but would stop the debug
            // session of the second run, once it started, to start it again
            debug();
            PlatformTestUtil.waitWithEventsDispatching("The second run takes over from the first",
                    () -> scheduled.size() == 2 && !DAPDebugRunner.startsAgainOnceInstalled(first), BOUND_SECONDS);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertEquals("The second run waits for the installation", 1, notStartedCauses.size());

            release.complete(null);

            // The second run gets to the start of the debug session, and the first one doesn't start the configuration
            // again
            startsAgainOnce();
            assertSize(1, questions);
        });
    }

    /**
     * Waits until the first run ended while its question waits for the answer: its console says that the debug
     * session doesn't start, with the link, and IntelliJ shows no balloon of its own.
     */
    private void endsAtTheQuestion() {
        endsAtTheQuestion(false, DAPBundle.message("dap.installer.question.asked", NAME) + " "
                + DAPBundle.message("dap.installer.question.install"));
    }

    private void endsAtTheQuestion(boolean answered, @NotNull String message) {
        PlatformTestUtil.waitWithEventsDispatching("The run ends while the question waits",
                () -> questions.size() == 1 && notStartedCauses.size() == 1, BOUND_SECONDS);
        assertEquals("The question waits for the answer, unless it has one", answered, questions.get(0).isDone());
        assertSize(1, scheduled);
        var cause = notStartedCauses.get(0);
        assertInstanceOf(cause, CantRunException.CustomProcessedCantRunException.class);
        assertInstanceOf(cause.getCause(), ServerNotInstalledException.class);
        PlatformTestUtil.waitWithEventsDispatching(() -> "The console says why, with the link, not:\n"
                + getRunConsoleText(), () -> getRunConsoleText().contains("❌ " + message), BOUND_SECONDS);
    }

    /**
     * Waits until a second run got to the start of the debug session, once the debug adapter was installed, and checks
     * that no third one comes.
     */
    private void startsAgainOnce() {
        startsAgainOnce(List.of("check", "run", "start"));
    }

    private void startsAgainOnce(@NotNull List<String> expectedRuns) {
        PlatformTestUtil.waitWithEventsDispatching(() -> "A second run gets to the start of the debug session: " + runs,
                () -> notStartedCauses.size() == 2 && startNotifications() == 1, BOUND_SECONDS);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals(expectedRuns, runs);
        assertEquals("The configuration starts once again", 2, scheduled.size());
        assertEquals(1, startNotifications());
    }

    /**
     * Checks that no balloon says again that the debug session doesn't start, as the console says it.
     */
    private void assertNoBalloon() {
        var groups = Set.of(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID,
                LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID);
        assertEquals("No balloon says again that the debug session doesn't start", List.of(), notifications.stream()
                .filter(notification -> groups.contains(notification.getGroupId()))
                .map(Notification::getTitle)
                .toList());
    }

    private long startNotifications() {
        return notifications.stream().filter(notification -> STARTS.equals(notification.getTitle())).count();
    }

    private boolean isInstalling() {
        var installer = debugAdapter.getServerInstaller();
        return installer instanceof ServerInstallerBase base
                && base.isInstallationInProgress();
    }

    private void debug() throws ExecutionException {
        ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(),
                configuration).buildAndExecute();
    }

    /**
     * Runs the given test with the installer in background tasks, as outside the tests.
     */
    private static void inBackground(@NotNull ThrowableRunnable<Throwable> test) throws Throwable {
        PlatformTestUtil.withSystemProperty("intellij.progress.task.ignoreHeadless", "true", test);
    }

    /**
     * Returns the link of the console of the first run, which says that the debug session doesn't start.
     */
    private @NotNull HyperlinkInfo link() {
        return link(DAPBundle.message("dap.installer.question.install"));
    }

    private @NotNull HyperlinkInfo link(@NotNull String text) {
        for (var console : consoles) {
            if (console instanceof ConsoleViewImpl consoleView) {
                String consoleText = text(consoleView);
                int offset = consoleText.indexOf(text);
                if (offset >= 0) {
                    var link = consoleView.getHyperlinks().getHyperlinkAt(offset + 1);
                    assertNotNull("The text of the link is a link", link);
                    return link;
                }
            }
        }
        throw new AssertionError("No console has the link: " + getRunConsoleText());
    }

    /**
     * Returns the text of the consoles which the runs created, as the console {@code DAP Debugger (initializing)}.
     */
    private @NotNull String getRunConsoleText() {
        return consoles.stream()
                .map(console -> console instanceof ConsoleViewImpl consoleView ? text(consoleView) : "")
                .collect(Collectors.joining("\n"));
    }

    /**
     * Records the consoles which the given builder creates.
     */
    private @NotNull TextConsoleBuilder recording(@NotNull TextConsoleBuilder builder) {
        return new TextConsoleBuilder() {
            @Override
            public @NotNull ConsoleView getConsole() {
                var console = builder.getConsole();
                consoles.add(console);
                return console;
            }

            @Override
            public void addFilter(@NotNull Filter filter) {
                builder.addFilter(filter);
            }

            @Override
            public void setViewer(boolean isViewer) {
                builder.setViewer(isViewer);
            }
        };
    }

    private static @NotNull String text(@NotNull ConsoleViewImpl console) {
        // The console's editor exists once its component does
        console.getComponent();
        // The console shows what it got once its requests ran, in their order
        console.waitAllRequests();
        var editor = console.getEditor();
        return editor != null ? editor.getDocument().getText() : "";
    }
}
