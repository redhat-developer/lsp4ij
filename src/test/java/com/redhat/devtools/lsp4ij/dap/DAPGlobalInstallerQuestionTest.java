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

import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerInstaller;
import com.redhat.devtools.lsp4ij.installation.InstallQuestion;
import com.redhat.devtools.lsp4ij.installation.ServerInstallationStatus;
import com.redhat.devtools.lsp4ij.installation.ServerNotInstalledException;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTask;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerManager;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.function.Function;

/**
 * A debug adapter whose installer installs it into the user's environment outside LSP4IJ, as its
 * {@code "scope": "global"} says, asks the user at a debug run before it installs the debug adapter, and installs it
 * only on Install. With Not now, the debug session doesn't start, and says how to install the debug adapter; the next
 * debug run, which the user starts, asks again (#1958).
 */
public class DAPGlobalInstallerQuestionTest extends BasePlatformTestCase {

    private static final int TIMEOUT = 30;

    // A task of the installer of the tests, which records that it ran
    private static final String TASK = "dapGlobalInstallerQuestionTestTask";

    private static final String INSTALLER = """
            {
              "name": "Test debug adapter",
              "scope": "global",
              "check": {"%s": {"name": "check"}},
              "run": {"%s": {"name": "run"}}
            }""".formatted(TASK, TASK);

    // The tasks that ran, by name, in order
    private final List<String> runs = new CopyOnWriteArrayList<>();
    private final List<InstallQuestion> questions = new CopyOnWriteArrayList<>();
    private final Queue<Boolean> answers = new ConcurrentLinkedQueue<>();
    // The answers which wait, for the questions without a given answer
    private final List<CompletableFuture<Boolean>> waiting = new CopyOnWriteArrayList<>();
    // The projects in which the run of the installer ran
    private final List<Project> runProjects = new CopyOnWriteArrayList<>();
    private UserDefinedDebugAdapterServerDefinition debugAdapter;
    // A run which waits until it's released, as an installation which takes time, when blockRun is set
    private volatile boolean blockRun;
    private final CompletableFuture<Void> runStarted = new CompletableFuture<>();
    private final CompletableFuture<Void> runRelease = new CompletableFuture<>();

    private UserDefinedDebugAdapterServerInstaller installer;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        ServerInstallerManager.getInstance().registerFactory(TASK, (json, descriptor) -> {
            String name = json.get("name").getAsString();
            return new InstallerTask(null, name, null, null, descriptor) {
                @Override
                public boolean run(@NotNull InstallerContext context) {
                    runs.add(name);
                    if ("run".equals(name)) {
                        runProjects.add(context.getProject());
                        if (blockRun) {
                            runStarted.complete(null);
                            runRelease.join();
                        }
                    }
                    // The check fails: the debug adapter isn't installed
                    return !"check".equals(name);
                }
            };
        });
        // Answers the questions without UI
        InstallQuestion.setAsker((question, project) -> {
            questions.add(question);
            Boolean answer = answers.poll();
            if (answer != null) {
                return CompletableFuture.completedFuture(answer);
            }
            var pending = new CompletableFuture<Boolean>();
            waiting.add(pending);
            return pending;
        }, getTestRootDisposable());
        debugAdapter = new UserDefinedDebugAdapterServerDefinition(UUID.randomUUID().toString(),
                "Test debug adapter",
                "test-debug-adapter",
                List.of(),
                List.of());
        debugAdapter.setInstallerConfiguration(INSTALLER);
        installer = new UserDefinedDebugAdapterServerInstaller(debugAdapter);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            runRelease.complete(null);
            ServerInstallerManager.getInstance().unregisterFactory(TASK);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testADebugRunAsksBeforeItInstallsTheDebugAdapterAndInstallsItOnInstall() throws Exception {
        answers.add(true);

        var installation = debugRun();

        assertEquals(ServerInstallationStatus.INSTALLED, installation.get());
        assertEquals(List.of("check", "run"), runs);
        assertSize(1, questions);
        assertEquals("Test debug adapter", questions.get(0).serverName());
    }

    public void testNotNowDoesNotInstallTheDebugAdapterAndTheNextDebugRunAsksAgain() throws Exception {
        answers.add(false);

        var installation = debugRun();

        try {
            installation.get();
            fail("The installation must end with the error which says that the debug adapter isn't installed");
        } catch (ExecutionException e) {
            assertInstanceOf(e.getCause(), ServerNotInstalledException.class);
            assertEquals(DAPBundle.message("dap.installer.not.installed", "Test debug adapter"),
                    e.getCause().getMessage());
        }
        assertEquals("The run must not run", List.of("check"), runs);
        assertEquals(ServerInstallationStatus.NOT_INSTALLED, installer.getStatus());

        // The next debug run, which the user starts, asks again
        answers.add(true);
        var next = debugRun();

        assertEquals(ServerInstallationStatus.INSTALLED, next.get());
        assertSize(2, questions);
        assertEquals(List.of("check", "check", "run"), runs);
    }

    public void testADebugRunOfAnotherProjectWhileTheQuestionWaitsDoesNotMoveTheInstallationToItsProject() throws Exception {
        var installation = DAPDebugRunner.checkInstallation(installer, getProject());
        PlatformTestUtil.waitWithEventsDispatching("The installer must ask", () -> !waiting.isEmpty(), TIMEOUT);

        // A debug run of the same debug adapter in another project, while the question for this one waits
        var other = DAPDebugRunner.checkInstallation(installer, ProjectManager.getInstance().getDefaultProject());
        assertSame("The other debug run waits for the same installation", installation, other);
        waiting.get(0).complete(true);
        PlatformTestUtil.waitWithEventsDispatching("The installation must end", installation::isDone, TIMEOUT);

        assertEquals(ServerInstallationStatus.INSTALLED, installation.get());
        assertEquals("The installation which the user approved runs in the project which asked",
                List.of(getProject()), runProjects);
        assertSize(1, questions);
    }

    public void testADebugRunOfAnotherProjectWhileTheDebugAdapterInstallsLeavesTheInstallerInItsProject() throws Exception {
        var shared = new UserDefinedDebugAdapterServerInstaller(debugAdapter) {
            @Nullable
            Project project() {
                return getProject();
            }
        };
        blockRun = true;
        answers.add(true);
        var installation = CompletableFuture.supplyAsync(() -> DAPDebugRunner.checkInstallation(shared, getProject()),
                        AppExecutorUtil.getAppExecutorService())
                .thenCompose(Function.identity());
        PlatformTestUtil.waitWithEventsDispatching("The installation must run", runStarted::isDone, TIMEOUT);

        // A debug run of the same debug adapter in another project, while the one which the user approved runs
        var other = DAPDebugRunner.checkInstallation(shared, ProjectManager.getInstance().getDefaultProject());

        assertSame("The installer stays in the project which the user approved the installation for", getProject(),
                shared.project());
        runRelease.complete(null);
        PlatformTestUtil.waitWithEventsDispatching("The installation must end", installation::isDone, TIMEOUT);
        assertEquals(ServerInstallationStatus.INSTALLED, installation.get());
        assertTrue(other.isDone());
    }

    public void testAnInstallationWhichEndsWithoutAskingLetsGoOfWhatWaitsForItsQuestion() throws Exception {
        // Without "scope": "global", and with a check which fails, as the run installs: the installer doesn't ask
        debugAdapter.setInstallerConfiguration(INSTALLER.replace("\"scope\": \"global\",", ""));
        var withoutQuestion = new UserDefinedDebugAdapterServerInstaller(debugAdapter);
        var installation = DAPDebugRunner.checkInstallation(withoutQuestion, getProject());
        // As a debug run, which ends if the installation asks (#2866)
        var asking = withoutQuestion.whenAsking(installation);
        PlatformTestUtil.waitWithEventsDispatching("The installation must end", installation::isDone, TIMEOUT);

        assertEquals(ServerInstallationStatus.INSTALLED, installation.get());
        assertEmpty(questions);
        assertTrue("What waits for the question is let go, with the debug run which it keeps",
                asking.isCompletedExceptionally());
        // And for an installation which isn't the one of the installer
        assertTrue(withoutQuestion.whenAsking(new CompletableFuture<>()).isCancelled());
    }

    /**
     * Checks the installation of the debug adapter as a debug run of a DAP run configuration of the project does, and
     * waits for its end.
     */
    private @NotNull CompletableFuture<ServerInstallationStatus> debugRun() {
        var installation = DAPDebugRunner.checkInstallation(installer, getProject());
        PlatformTestUtil.waitWithEventsDispatching("The installation must end", installation::isDone, TIMEOUT);
        return installation;
    }
}
