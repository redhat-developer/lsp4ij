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

import com.intellij.ide.actions.ShowSettingsUtilImpl;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.util.ProgressIndicatorUtils;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.popup.Balloon;
import com.intellij.openapi.ui.popup.JBPopupListener;
import com.intellij.openapi.ui.popup.LightweightWindowEvent;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.wm.IdeFrame;
import com.intellij.testFramework.LightVirtualFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.ServiceContainerUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServerManager;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.LSPNotificationConstants;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTask;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerManager;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerSettings;
import com.redhat.devtools.lsp4ij.lifecycle.LanguageServerLifecycleListener;
import com.redhat.devtools.lsp4ij.lifecycle.LanguageServerLifecycleManager;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener.LanguageServerChangedEvent;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener.LanguageServerDefinitionEvent.UpdatedBy;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerInstaller;
import com.redhat.devtools.lsp4ij.settings.LanguageServerEnablement;
import com.redhat.devtools.lsp4ij.settings.LanguageServerListConfigurable;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.eclipse.lsp4j.jsonrpc.MessageConsumer;
import org.eclipse.lsp4j.jsonrpc.messages.Message;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * An installer which installs its language server into the user's environment outside LSP4IJ, as its
 * {@code "scope": "global"} says, asks the user before it installs the language server by itself, at its start, and
 * installs it only on Install. With Not now, the language server isn't installed, doesn't start, and says why, and the
 * question isn't asked again until the user starts or installs the language server. An installer without the scope,
 * and an installation which the user asked for, as with the Install actions of the LSP console, don't ask (#1958).
 */
public class GlobalInstallerQuestionTest extends BasePlatformTestCase {

    private static final int TIMEOUT = 30;

    // A task of the installers of the tests, which records that it ran
    private static final String TASK = "globalInstallerQuestionTestTask";

    private static final String SERVER_NAME = "Test server";

    // The tasks that ran, by name, in order
    private final List<String> runs = new CopyOnWriteArrayList<>();
    // The questions which the installers asked, in order
    private final List<InstallQuestion> questions = new CopyOnWriteArrayList<>();
    // The answers to the questions, in order: the given ones, and those which wait, for the questions without one
    private final Queue<Boolean> givenAnswers = new ConcurrentLinkedQueue<>();
    private final List<CompletableFuture<Boolean>> answers = new CopyOnWriteArrayList<>();
    // The notifications of the IDE and of the project
    private final Set<Notification> notifications = new CopyOnWriteArraySet<>();
    private volatile boolean checkPasses;
    // What happens while the next check runs, after it read the settings: the check fails or passes as it did before
    private volatile @Nullable Runnable duringCheck;
    // The first run of a "slow" task waits until it is cancelled: whether it started, and whether it was cancelled
    private final CompletableFuture<Void> slowRunStarted = new CompletableFuture<>();
    private final CompletableFuture<Void> slowRunCancelled = new CompletableFuture<>();
    // The first run of a "stubborn" task ignores its cancellation until it is released, as a step which checks it late
    private final CompletableFuture<Void> stubbornRunStarted = new CompletableFuture<>();
    private final CompletableFuture<Void> stubbornRelease = new CompletableFuture<>();
    private final List<UserDefinedLanguageServerDefinition> otherDefinitions = new CopyOnWriteArrayList<>();

    private UserDefinedLanguageServerDefinition definition;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        ServerInstallerManager.getInstance().registerFactory(TASK, (json, descriptor) -> {
            String name = json.get("name").getAsString();
            return new InstallerTask(null, name, null, null, descriptor) {
                @Override
                public boolean run(@NotNull InstallerContext context) {
                    runs.add(name);
                    if ("slow".equals(name) && slowRunStarted.complete(null)) {
                        try {
                            ProgressIndicatorUtils.awaitWithCheckCanceled(new CompletableFuture<Void>(), context.getProgressIndicator());
                        } catch (ProcessCanceledException e) {
                            slowRunCancelled.complete(null);
                            throw e;
                        }
                    }
                    if ("stubborn".equals(name) && stubbornRunStarted.complete(null)) {
                        stubbornRelease.join();
                    }
                    boolean passes = checkPasses;
                    var during = duringCheck;
                    if ("check".equals(name) && during != null) {
                        duringCheck = null;
                        during.run();
                    }
                    return !"check".equals(name) || passes;
                }
            };
        });
        // Answers the questions without UI
        InstallQuestion.setAsker((question, project) -> {
            questions.add(question);
            Boolean given = givenAnswers.poll();
            var answer = given != null ? CompletableFuture.completedFuture(given) : new CompletableFuture<Boolean>();
            answers.add(answer);
            return answer;
        }, getTestRootDisposable());
        Notifications recorder = new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                notifications.add(notification);
            }
        };
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(Notifications.TOPIC, recorder);
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, recorder);
        definition = addDefinition(true);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            // A test which failed before it released its stubborn task doesn't leave a thread waiting
            stubbornRelease.complete(null);
            LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), definition);
            otherDefinitions.forEach(other -> LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), other));
            ServerInstallerManager.getInstance().unregisterFactory(TASK);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testAGlobalInstallerAsksBeforeItInstallsTheServerAndInstallsItOnInstall() throws Exception {
        givenAnswers.add(true);
        var installer = new UserDefinedLanguageServerInstaller(definition);

        var installation = end(installer.checkInstallation());

        assertEquals(ServerInstallationStatus.INSTALLED, installation.get());
        assertEquals(List.of("check", "run"), runs);
        assertSize(1, questions);
        assertEquals(SERVER_NAME, questions.get(0).serverName());
        assertTrue("An installation which the user chose is done", settings().isInstallAlreadyDone());
    }

    public void testInstallInTheNotificationInstallsTheServer() throws Exception {
        var installation = askWithTheNotification();
        var question = questionNotification();

        Notification.fire(question, question.getActions().get(0), null);

        assertEquals(ServerInstallationStatus.INSTALLED, end(installation).get());
        assertEquals(List.of("check", "run"), runs);
        assertTrue("The answer expires the notification", question.isExpired());
    }

    public void testNotNowInTheNotificationDoesNotInstallTheServer() {
        var installation = askWithTheNotification();
        var question = questionNotification();

        Notification.fire(question, question.getActions().get(1), null);

        assertNotInstalled(end(installation));
        assertEquals(List.of("check"), runs);
        assertTrue("The answer expires the notification", question.isExpired());
    }

    public void testANotificationDismissedWithoutAnAnswerCountsAsNotNow() {
        var installation = askWithTheNotification();

        // As when the user clears the notifications
        questionNotification().expire();

        assertNotInstalled(end(installation));
        assertEquals(List.of("check"), runs);
    }

    public void testAQuestionWhichFailsEndsTheInstallationWithItsErrorRatherThanAsNotNow() {
        var error = new IllegalStateException("The question couldn't be asked");
        InstallQuestion.setAsker((question, project) -> CompletableFuture.failedFuture(error), getTestRootDisposable());
        var installer = new UserDefinedLanguageServerInstaller(definition);

        var installation = end(installer.checkInstallation());

        try {
            installation.join();
            fail("The installation must end with the error of the question");
        } catch (CompletionException e) {
            assertSame(error, e.getCause());
        }
        assertFalse("The user didn't answer Not now", installer.isInstallationDeclined());
        assertEquals(List.of("check"), runs);
    }

    public void testAnErrorAfterTheAnswerEndsTheInstallationRatherThanLeaveItWaiting() {
        var error = new IllegalStateException("No message");
        var installer = new UserDefinedLanguageServerInstaller(definition) {
            @Override
            protected @NotNull String getNotInstalledMessage() {
                throw error;
            }
        };
        givenAnswers.add(false);

        var installation = end(installer.checkInstallation());

        try {
            installation.join();
            fail("The installation must end with the error");
        } catch (CompletionException e) {
            assertSame(error, e.getCause());
        }
        assertFalse("The question no longer waits", installer.isAskingToInstall());
    }

    public void testAQuestionIsAskedOnceWhileItWaitsAndTheServerInstallsOnInstall() throws Exception {
        var installer = new UserDefinedLanguageServerInstaller(definition);

        var installation = installer.checkInstallation();
        PlatformTestUtil.waitWithEventsDispatching("The installer must ask", () -> !questions.isEmpty(), TIMEOUT);
        // The next files of the language server, while the question waits
        for (int i = 0; i < 3; i++) {
            assertSame(installation, installer.checkInstallation());
        }

        assertFalse("The installation waits for the answer", installation.isDone());
        assertEquals(List.of("check"), runs);
        assertEquals(ServerInstallationStatus.NOT_INSTALLED, installer.getStatus());
        assertSize(1, questions);

        answers.get(0).complete(true);

        assertEquals(ServerInstallationStatus.INSTALLED, end(installation).get());
        assertEquals(List.of("check", "run"), runs);
        assertSize(1, questions);
    }

    public void testNotNowNeitherInstallsTheServerNorAsksAgainForItsNextFiles() throws Exception {
        givenAnswers.add(false);
        var installer = new UserDefinedLanguageServerInstaller(definition);

        var installation = end(installer.checkInstallation());

        try {
            installation.get();
            fail("The installation must end with the error which says that the server isn't installed");
        } catch (ExecutionException e) {
            assertInstanceOf(e.getCause(), ServerNotInstalledException.class);
            assertEquals(LanguageServerBundle.message("server.installer.lsp.not.installed", SERVER_NAME),
                    e.getCause().getMessage());
        }
        assertEquals("The run must not run", List.of("check"), runs);
        assertEquals(ServerInstallationStatus.NOT_INSTALLED, installer.getStatus());
        assertTrue(installer.isInstallationDeclined());
        assertFalse("The next IDE session asks again", settings().isInstallAlreadyDone());

        // The next files of the language server
        for (int i = 0; i < 3; i++) {
            assertSame(installation, installer.checkInstallation());
        }
        assertEquals(List.of("check"), runs);
        assertSize(1, questions);
    }

    public void testAnInstallerWithoutTheGlobalScopeInstallsWithoutAsking() throws Exception {
        LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), definition);
        definition = addDefinition(false);

        var installation = end(new UserDefinedLanguageServerInstaller(definition).checkInstallation());

        assertEquals(ServerInstallationStatus.INSTALLED, installation.get());
        assertEquals(List.of("check", "run"), runs);
        assertEmpty(questions);
    }

    public void testAGlobalInstallerWhoseCheckPassesDoesNotAsk() throws Exception {
        checkPasses = true;

        var installation = end(new UserDefinedLanguageServerInstaller(definition).checkInstallation());

        assertEquals(ServerInstallationStatus.INSTALLED, installation.get());
        assertEquals(List.of("check"), runs);
        assertEmpty(questions);
    }

    public void testTheInstallAndReinstallActionsOfTheSettingsPageDoNotAsk() {
        var installer = (ServerInstallerBase) definition.getServerInstaller();
        assertNotNull(installer);

        // As Install if Needed does
        installFromTheSettings(false);
        PlatformTestUtil.waitWithEventsDispatching("The installation must end",
                () -> installer.getStatus() == ServerInstallationStatus.INSTALLED, TIMEOUT);
        assertEquals(List.of("check", "run"), runs);

        // As Reinstall does
        installFromTheSettings(true);
        PlatformTestUtil.waitWithEventsDispatching("The reinstallation must end",
                () -> runs.size() == 3 && installer.getStatus() == ServerInstallationStatus.INSTALLED, TIMEOUT);
        assertEquals(List.of("check", "run", "run"), runs);
        assertEmpty(questions);
    }

    public void testTheInstallActionOfTheSettingsPageInstallsWithoutAskingAfterNotNow() {
        givenAnswers.add(false);
        var installer = (ServerInstallerBase) definition.getServerInstaller();
        assertNotNull(installer);
        end(installer.checkInstallation());
        assertTrue(installer.isInstallationDeclined());

        installFromTheSettings(false);
        PlatformTestUtil.waitWithEventsDispatching("The installation must end",
                () -> installer.getStatus() == ServerInstallationStatus.INSTALLED, TIMEOUT);

        assertEquals(List.of("check", "check", "run"), runs);
        assertSize(1, questions);
        assertFalse(installer.isInstallationDeclined());
    }

    public void testTheInstallActionOfTheSettingsPageWithdrawsAQuestionWhichWaits() {
        var installer = (ServerInstallerBase) definition.getServerInstaller();
        assertNotNull(installer);
        var installation = installer.checkInstallation();
        PlatformTestUtil.waitWithEventsDispatching("The installer must ask", () -> !questions.isEmpty(), TIMEOUT);

        installFromTheSettings(false);
        PlatformTestUtil.waitWithEventsDispatching("The installation must end",
                () -> installer.getStatus() == ServerInstallationStatus.INSTALLED, TIMEOUT);

        assertTrue("The question is withdrawn", answers.get(0).isCancelled());
        assertTrue("The installation which waited for the answer ends", installation.isCancelled());
        assertEquals(List.of("check", "check", "run"), runs);
        assertSize(1, questions);
        assertFalse(installer.isInstallationDeclined());
        assertEmpty("A withdrawn question isn't a Not now", notInstalledNotifications());
        assertFalse("The withdrawn installation isn't one which is done", settings().isInstallAlreadyDone());
    }

    public void testAResetWhileTheQuestionIsAskedWithdrawsItsInstallation() {
        var installer = new UserDefinedLanguageServerInstaller(definition);
        var answer = new CompletableFuture<Boolean>();
        // A reset, as Install if Needed does, comes while the question is asked, before the installer has its answer
        InstallQuestion.setAsker((question, project) -> {
            questions.add(question);
            installer.reset();
            return answer;
        }, getTestRootDisposable());

        var installation = installer.checkInstallation();
        PlatformTestUtil.waitWithEventsDispatching("The installer must ask", () -> !questions.isEmpty(), TIMEOUT);
        answer.complete(true);

        assertTrue("The installation which the reset withdrew ends", end(installation).isCancelled());
        assertTrue("The question is withdrawn", answer.isCancelled());
        assertEquals("Install doesn't install the server beside the installation after the reset", List.of("check"), runs);
    }

    public void testAResetWhileTheServerInstallsCancelsThatInstallationAndTheNextOneRunsAfterIt() throws Exception {
        var slow = addDefinition(false, "slow");
        otherDefinitions.add(slow);
        var installer = new UserDefinedLanguageServerInstaller(slow);
        var first = installFromAPooledThread(installer);
        PlatformTestUtil.waitWithEventsDispatching("The installation must run", slowRunStarted::isDone, TIMEOUT);

        // As Install if Needed and Reinstall do
        installer.reset();

        try {
            end(first).join();
            fail("The installation which runs must end, cancelled");
        } catch (CompletionException e) {
            assertInstanceOf(e.getCause(), CancellationException.class);
        }
        PlatformTestUtil.waitWithEventsDispatching("Its task must stop", slowRunCancelled::isDone, TIMEOUT);
        var second = end(installFromAPooledThread(installer));
        assertEquals(ServerInstallationStatus.INSTALLED, second.get());
        assertEquals("The next installation runs after it", List.of("check", "slow", "check", "slow"), runs);
    }

    public void testTheNextInstallationWaitsUntilTheInstallationWhichAResetCancelledEndedAlsoAfterASecondReset() throws Exception {
        var stubborn = addDefinition(false, "stubborn");
        otherDefinitions.add(stubborn);
        ServerInstallerBase installer = new UserDefinedLanguageServerInstaller(stubborn);
        var first = installFromAPooledThread(installer);
        PlatformTestUtil.waitWithEventsDispatching("The installation must run", stubbornRunStarted::isDone, TIMEOUT);

        // As Install if Needed does, while the step of the installation doesn't check its cancellation yet
        installer.reset();
        var second = installFromAPooledThread(installer);
        PlatformTestUtil.waitWithEventsDispatching("The next installation must wait for the first one",
                installer::isWaitingForAnEndingTask, TIMEOUT);
        assertEquals("The next installation doesn't run beside the first one", List.of("check", "stubborn"), runs);

        // Again, while the next installation waits: the one after it waits for the first one too
        installer.reset();
        assertTrue("The installation which waited ends, cancelled", end(second).isCompletedExceptionally());
        PlatformTestUtil.waitWithEventsDispatching("The cancelled installation must stop waiting",
                () -> !installer.isWaitingForAnEndingTask(), TIMEOUT);
        var third = installFromAPooledThread(installer);
        PlatformTestUtil.waitWithEventsDispatching("The third installation must wait, or run",
                () -> installer.isWaitingForAnEndingTask() || runs.size() > 2, TIMEOUT);
        assertEquals("The third installation doesn't run beside the first one", List.of("check", "stubborn"), runs);

        stubbornRelease.complete(null);
        assertEquals(ServerInstallationStatus.INSTALLED, end(third).get());
        assertEquals(List.of("check", "stubborn", "check", "stubborn"), runs);
        assertTrue("The installation which the reset ended stays cancelled", end(first).isCompletedExceptionally());
    }

    public void testSecondInstallationWaitingForFirstPreservesActiveInstallationContext() throws Exception {
        String contextRaceTask = "consecutiveContextRaceTask";
        CompletableFuture<Void> firstStarted = new CompletableFuture<>();
        CompletableFuture<Void> releaseFirst = new CompletableFuture<>();
        ServerInstallerManager.getInstance().registerFactory(contextRaceTask, (json, descriptor) ->
                new InstallerTask(null, "Consecutive Context Task", null, null, descriptor) {
            @Override
            public boolean run(@NotNull InstallerContext context) {
                if (firstStarted.complete(null)) {
                    releaseFirst.join();
                    return true;
                }
                var listener = context.getNotificationListener();
                if (listener != null) {
                    listener.accept(new Notification(
                            LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                            "Second context check",
                            "Context preserved",
                            NotificationType.INFORMATION));
                }
                return true;
            }
        });
        try {
            var serverDefinition = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(),
                    null,
                    "Consecutive Context Server",
                    null,
                    null,
                    "cmd",
                    null,
                    Map.of(),
                    false,
                    null,
                    false,
                    null,
                    null,
                    null,
                    null,
                    """
                            {
                              "name": "Consecutive Context Installer",
                              "check": {
                                "globalInstallerQuestionTestTask": { "name": "check" }
                              },
                              "run": {
                                "consecutiveContextRaceTask": {}
                              }
                            }""",
                    null);
            otherDefinitions.add(serverDefinition);
            LanguageServersRegistry.getInstance().addServerDefinition(getProject(), serverDefinition, List.of());
            ServerInstallerBase installer = new UserDefinedLanguageServerInstaller(serverDefinition);

            var first = installFromAPooledThread(installer);
            PlatformTestUtil.waitWithEventsDispatching("The first installation must run and block",
                    firstStarted::isDone, TIMEOUT);

            installer.reset();
            List<Notification> secondFeedback = new CopyOnWriteArrayList<>();
            var secondContext = new ServerInstallationContext()
                    .setForceInstall(true)
                    .setUserInitiated(true)
                    .setNotificationListener(secondFeedback::add);
            var second = CompletableFuture.supplyAsync(() -> installer.checkInstallation(secondContext),
                            AppExecutorUtil.getAppExecutorService())
                    .thenCompose(Function.identity());
            PlatformTestUtil.waitWithEventsDispatching("The second installation must enter waitForTheEndOf",
                    installer::isWaitingForAnEndingTask, TIMEOUT);

            releaseFirst.complete(null);
            assertTrue("The first installation must end cancelled", end(first).isCompletedExceptionally());
            assertEquals(ServerInstallationStatus.INSTALLED, end(second).get());
            assertTrue("Second installation must preserve activeInstallationContext and deliver feedback",
                    secondFeedback.stream().anyMatch(n -> "Second context check".equals(n.getTitle())));
        } finally {
            releaseFirst.complete(null);
            ServerInstallerManager.getInstance().unregisterFactory(contextRaceTask);
        }
    }

    public void testACheckDoesNotTakeTheServerForInstalledWhileAReinstallWaits() throws Exception {
        var stubborn = addDefinition(false, "stubborn");
        otherDefinitions.add(stubborn);
        ServerInstallerBase installer = new UserDefinedLanguageServerInstaller(stubborn);
        var first = installFromAPooledThread(installer);
        PlatformTestUtil.waitWithEventsDispatching("The installation must run", stubbornRunStarted::isDone, TIMEOUT);

        // As Reinstall does, while the step of the installation doesn't check its cancellation yet, which then says
        // installed after the reset
        installer.reset();
        installer.updateStatus(ServerInstallationStatus.INSTALLED);
        var reinstall = CompletableFuture.supplyAsync(
                        () -> installer.checkInstallation(new ServerInstallationContext().setForceInstall(true)),
                        AppExecutorUtil.getAppExecutorService())
                .thenCompose(Function.identity());
        PlatformTestUtil.waitWithEventsDispatching("The reinstall must wait for the first installation",
                installer::isWaitingForAnEndingTask, TIMEOUT);

        // As the start of the language server checks the installation
        var check = installer.checkInstallation(new ServerInstallationContext());

        assertFalse("A check waits for the reinstall, rather than take the server for installed", check.isDone());
        stubbornRelease.complete(null);
        assertEquals(ServerInstallationStatus.INSTALLED, end(reinstall).get());
        assertEquals(ServerInstallationStatus.INSTALLED, end(check).get());
        assertTrue(end(first).isCompletedExceptionally());
    }

    public void testAReinstallInstallsAlsoWhenTheServerSaysInstalled() throws Exception {
        var notGlobal = addDefinition(false);
        otherDefinitions.add(notGlobal);
        var installer = new UserDefinedLanguageServerInstaller(notGlobal);
        assertEquals(ServerInstallationStatus.INSTALLED, end(installFromAPooledThread(installer)).get());

        // As Reinstall does, while an installation which the reset withdrew at its end says installed
        installer.reset();
        installer.updateStatus(ServerInstallationStatus.INSTALLED);
        var reinstall = CompletableFuture.supplyAsync(
                        () -> installer.checkInstallation(new ServerInstallationContext().setForceInstall(true)),
                        AppExecutorUtil.getAppExecutorService())
                .thenCompose(Function.identity());

        assertEquals(ServerInstallationStatus.INSTALLED, end(reinstall).get());
        assertEquals("The reinstall runs the installation again", List.of("check", "run", "run"), runs);
    }

    public void testNotNowSaysThatTheLanguageServerIsNotInstalledAndItDoesNotStartUntilARestartAsksAgain() {
        var languageServer = LanguageServiceAccessor.getInstance(getProject()).forceCreateServer(definition);
        var installer = definition.getServerInstaller();
        assertNotNull(installer);
        givenAnswers.add(false);

        end(installer.checkInstallation());

        // As a start which fails says why: the "Cannot start server" notification
        PlatformTestUtil.waitWithEventsDispatching("The language server must say that it isn't installed",
                () -> !notInstalledNotifications().isEmpty(), TIMEOUT);
        var notification = notInstalledNotifications().get(0);
        assertEquals("Cannot start server", notification.getSubtitle());
        assertEquals(SERVER_NAME + " (language server)", notification.getTitle());
        assertEquals(LSPNotificationConstants.LANGUAGE_SERVER_START_ERRORS_ID, notification.getGroupId());
        assertEquals(ServerStatus.not_installed, languageServer.getServerStatus());

        // A feature which asks for the language server, as for a file, doesn't start it, nor counts a restart
        for (int i = 0; i < 3; i++) {
            var server = languageServer.getInitializedServer();
            assertTrue(server.isDone());
            assertNull(server.getNow(null));
        }
        assertEquals(ServerStatus.not_installed, languageServer.getServerStatus());
        assertEquals(0, languageServer.getNumberOfRestartAttempts());
        assertSize(1, questions);
        assertSize(1, notInstalledNotifications());

        // A restart, which the user asks for, asks again
        givenAnswers.add(false);
        languageServer.restart();
        PlatformTestUtil.waitWithEventsDispatching("The restart must ask again", () -> questions.size() == 2, TIMEOUT);
        assertEquals(List.of("check", "check"), runs);
    }

    public void testARestartWhileTheQuestionWaitsAsksItAgainAsAReminderWhoseAnswerAnswersIt() throws Exception {
        var languageServer = LanguageServiceAccessor.getInstance(getProject()).forceCreateServer(definition);
        var installer = (ServerInstallerBase) definition.getServerInstaller();
        assertNotNull(installer);
        var installation = installer.checkInstallation();
        PlatformTestUtil.waitWithEventsDispatching("The installer must ask", installer::isAskingToInstall, TIMEOUT);

        // A feature which asks for the language server, as for a file, doesn't start it while the question waits
        var server = languageServer.getInitializedServer();
        assertTrue(server.isDone());
        assertNull(server.getNow(null));
        assertEquals(0, languageServer.getNumberOfRestartAttempts());

        // As when the user lost the question: its balloon went to the Notifications tool window
        languageServer.restart();

        PlatformTestUtil.waitWithEventsDispatching("The restart must ask again", () -> answers.size() == 2, TIMEOUT);
        assertSize(2, questions);
        assertFalse("The question which waits isn't withdrawn", answers.get(0).isDone());
        assertFalse("Nor its installation", installation.isDone());
        answers.get(1).complete(true);

        assertEquals("Install in the reminder answers the question", ServerInstallationStatus.INSTALLED,
                end(installation).get());
        assertEquals(Boolean.TRUE, answers.get(0).getNow(null));
        assertEquals(List.of("check", "run"), runs);
        assertFalse(installer.isAskingToInstall());
    }

    public void testNotNowInTheReminderAnswersTheQuestion() {
        var installer = new UserDefinedLanguageServerInstaller(definition);
        var installation = installer.checkInstallation();
        PlatformTestUtil.waitWithEventsDispatching("The installer must ask", installer::isAskingToInstall, TIMEOUT);

        assertTrue(installer.askAgainIfAsking());
        answers.get(1).complete(false);

        assertNotInstalled(end(installation));
        assertTrue(installer.isInstallationDeclined());
        assertEquals(List.of("check"), runs);
    }

    public void testAnAnswerToTheQuestionWithdrawsItsReminder() throws Exception {
        var installer = new UserDefinedLanguageServerInstaller(definition);
        var installation = installer.checkInstallation();
        PlatformTestUtil.waitWithEventsDispatching("The installer must ask", installer::isAskingToInstall, TIMEOUT);
        assertTrue(installer.askAgainIfAsking());

        // The user chooses Install in the question, rather than in its reminder
        answers.get(0).complete(true);

        assertEquals(ServerInstallationStatus.INSTALLED, end(installation).get());
        assertTrue("The reminder is withdrawn", answers.get(1).isCancelled());
        assertEquals(List.of("check", "run"), runs);
        assertFalse("A question which no longer waits isn't asked again", installer.askAgainIfAsking());
        assertSize(2, questions);
    }

    public void testAChangedInstallerAsksANewQuestionWithItsOwnCommands() throws Exception {
        LanguageServiceAccessor.getInstance(getProject()).forceCreateServer(definition);
        var installer = installerOf(definition);
        var installation = installer.checkInstallation();
        PlatformTestUtil.waitWithEventsDispatching("The installer must ask", installer::isAskingToInstall, TIMEOUT);
        assertEquals(List.of(), questions.get(0).commands());
        assertEquals(settingsPage(), questions.get(0).settings());

        definition.setInstallerConfigurationContent("""
                {
                  "name": "Test server",
                  "scope": "global",
                  "check": {"%s": {"name": "check"}},
                  "run": {"exec": {"name": "New", "command": "install-the-new-one"}}
                }""".formatted(TASK));
        change(false, true);

        PlatformTestUtil.waitWithEventsDispatching("The changed installer must ask", () -> questions.size() == 2,
                TIMEOUT);
        assertTrue("The question of the old installer goes", answers.get(0).isDone());
        assertEquals("Install runs these", List.of("install-the-new-one"), questions.get(1).commands());
        PlatformTestUtil.waitWithEventsDispatching("It waits for its answer", installer::isAskingToInstall, TIMEOUT);
        assertFalse("What waits for the installation goes on waiting", installation.isDone());
        assertEquals(List.of("check", "check"), runs);
        assertEmpty(notInstalledNotifications());

        answers.get(1).complete(false);
        assertNotInstalled(end(installation));
        assertSize(2, questions);
    }

    public void testACommandWhichIsInstalledAnswersTheQuestion() throws Exception {
        LanguageServiceAccessor.getInstance(getProject()).forceCreateServer(definition);
        var installer = installerOf(definition);
        var installation = installer.checkInstallation();
        PlatformTestUtil.waitWithEventsDispatching("The installer must ask", installer::isAskingToInstall, TIMEOUT);

        // As with the command of a server which is installed somewhere else
        checkPasses = true;
        var changed = LanguageServersRegistry.getInstance().updateServerDefinition(
                new LanguageServersRegistry.UpdateServerDefinitionRequest(getProject(), definition, SERVER_NAME, null,
                        "/installed/elsewhere --stdio", null, Map.of(), false, List.of(), null,
                        definition.getInstallerConfigurationContent(), null, definition.getTransport()), false);
        assertNotNull(changed);
        assertTrue(changed.changesInstallation());
        LanguageServersRegistry.getInstance().handleChangeEvent(changed);

        assertEquals(ServerInstallationStatus.INSTALLED, end(installation).get());
        assertEquals("Nothing is installed", List.of("check", "check"), runs);
        assertTrue("The question goes", answers.get(0).isDone());
        assertSize(1, questions);
    }

    public void testAChangedCommandWhichIsNotInstalledAsksOnceRatherThanForTheRestartToo() {
        LanguageServiceAccessor.getInstance(getProject()).forceCreateServer(definition);
        var installer = installerOf(definition);
        installer.checkInstallation();
        PlatformTestUtil.waitWithEventsDispatching("The installer must ask", installer::isAskingToInstall, TIMEOUT);

        // Which restarts a language server that runs
        change(true, false);

        PlatformTestUtil.waitWithEventsDispatching("The change must ask again", () -> questions.size() == 2, TIMEOUT);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertSize(2, questions);
        assertEquals(List.of("check", "check"), runs);
        assertTrue(installer.isAskingToInstall());
        assertEmpty(notInstalledNotifications());
    }

    public void testAChangeWhileTheCheckRunsChecksAgainBeforeItAsks() throws Exception {
        LanguageServiceAccessor.getInstance(getProject()).forceCreateServer(definition);
        var installer = installerOf(definition);
        // As another command, applied right after one with a typo
        duringCheck = () -> {
            checkPasses = true;
            change(true, false);
        };

        var installation = end(installer.checkInstallation());

        assertEquals(ServerInstallationStatus.INSTALLED, installation.get());
        assertEquals(List.of("check", "check"), runs);
        assertEmpty(questions);
    }

    public void testACheckWhichPassesForTheCommandFromBeforeAChangeRunsAgain() {
        var installer = installerOf(definition);
        checkPasses = true;
        duringCheck = () -> {
            checkPasses = false;
            change(true, false);
        };

        installer.checkInstallation();

        PlatformTestUtil.waitWithEventsDispatching("The new command isn't installed", installer::isAskingToInstall,
                TIMEOUT);
        assertEquals(List.of("check", "check"), runs);
        assertSize(1, questions);
    }

    public void testALanguageServerDisabledWhileTheCheckRunsDoesNotAsk() {
        LanguageServiceAccessor.getInstance(getProject()).forceCreateServer(definition);
        var installer = installerOf(definition);
        duringCheck = () -> enable(false);
        try {
            var installation = installer.checkInstallation();

            assertNotInstalled(end(installation));
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertEmpty(questions);
            assertFalse("It isn't Not now", installer.isInstallationDeclined());
        } finally {
            enable(true);
        }
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        installer.checkInstallation();
        PlatformTestUtil.waitWithEventsDispatching("Once it is enabled, it asks", installer::isAskingToInstall,
                TIMEOUT);
        assertSize(1, questions);
    }

    public void testALanguageServerDisabledAndEnabledWhileTheCheckRunsAsks() {
        var installer = installerOf(definition);
        duringCheck = () -> {
            enable(false);
            enable(true);
        };

        installer.checkInstallation();

        PlatformTestUtil.waitWithEventsDispatching("It is enabled, so it asks", installer::isAskingToInstall, TIMEOUT);
        assertSize(1, questions);
    }

    public void testALanguageServerRemovedWhileTheCheckRunsDoesNotAsk() {
        var other = addOtherDefinition();
        duringCheck = () -> LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), other);

        var installation = installerOf(other).checkInstallation();

        assertNotInstalled(end(installation));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEmpty(questions);
    }

    public void testTheServersOfOtherProjectsDoNotWaitForACheckWhichStartsNone() throws Exception {
        checkPasses = true;
        ServerInstallerBase installer = new UserDefinedLanguageServerInstaller(definition);
        List<Boolean> waitedFor = new CopyOnWriteArrayList<>();
        duringCheck = () -> waitedFor.add(installer.isCheckingOrAsking());

        // As Install if Needed, which starts only the language server of its project again
        end(installer.checkInstallation(new ServerInstallationContext().setStartServerAfterInstallation(false))).get();
        assertEquals(List.of(false), waitedFor);

        installer.reset();
        duringCheck = () -> waitedFor.add(installer.isCheckingOrAsking());
        end(installer.checkInstallation()).get();
        assertEquals(List.of(false, true), waitedFor);
    }

    public void testAChangeOfADisabledLanguageServerAfterNotNowDoesNotAsk() {
        var installer = installerOf(definition);
        givenAnswers.add(false);
        end(installer.checkInstallation());
        assertTrue(installer.isInstallationDeclined());
        enable(false);
        try {
            change(false, true);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

            assertSize(1, questions);
            assertEquals(List.of("check"), runs);
        } finally {
            enable(true);
        }
    }

    public void testInstallWhichTheUserChoseWinsOverAChange() throws Exception {
        var installer = installerOf(definition);
        givenAnswers.add(true);
        var installation = end(installer.checkInstallation());

        change(true, false);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertEquals(ServerInstallationStatus.INSTALLED, installation.get());
        assertEquals("Nothing is checked again", List.of("check", "run"), runs);
        assertSize(1, questions);
    }

    public void testAChangeAfterNotNowChecksAgainAndAsksOnce() {
        LanguageServiceAccessor.getInstance(getProject()).forceCreateServer(definition);
        var installer = installerOf(definition);
        givenAnswers.add(false);
        end(installer.checkInstallation());
        PlatformTestUtil.waitWithEventsDispatching("The language server must say that it isn't installed",
                () -> !notInstalledNotifications().isEmpty(), TIMEOUT);

        var notInstalled = notInstalledNotifications().get(0);

        // Also a change of the installer only, which restarts no language server
        change(false, true);

        PlatformTestUtil.waitWithEventsDispatching("The change must ask again", installer::isAskingToInstall, TIMEOUT);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertSize(2, questions);
        assertEquals(List.of("check", "check"), runs);
        assertTrue("The question replaces the notification", notInstalled.isExpired());
    }

    public void testAChangeByTheInstallerItselfDoesNotCheckAgain() {
        var installer = installerOf(definition);
        installer.checkInstallation();
        PlatformTestUtil.waitWithEventsDispatching("The installer must ask", installer::isAskingToInstall, TIMEOUT);

        LanguageServersRegistry.getInstance().handleChangeEvent(changeEvent(UpdatedBy.INSTALLER, true, false));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertFalse(answers.get(0).isDone());
        assertEquals(List.of("check"), runs);
    }

    public void testADisabledLanguageServerWithdrawsTheQuestionAndAsksAgainOnceItIsEnabled() {
        LanguageServiceAccessor.getInstance(getProject()).forceCreateServer(definition);
        var installer = installerOf(definition);
        var installation = installer.checkInstallation();
        PlatformTestUtil.waitWithEventsDispatching("The installer must ask", installer::isAskingToInstall, TIMEOUT);

        enable(false);
        try {
            assertTrue("The question goes", answers.get(0).isDone());
            assertFalse(installer.isAskingToInstall());
            assertNotInstalled(end(installation));
            assertFalse("It isn't Not now", installer.isInstallationDeclined());
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertEmpty(notInstalledNotifications());
            assertFalse("The installation isn't done, so that it asks again", settings().isInstallAlreadyDone());
        } finally {
            enable(true);
        }

        installer.checkInstallation();
        PlatformTestUtil.waitWithEventsDispatching("The installer must ask again", installer::isAskingToInstall,
                TIMEOUT);
        assertSize(2, questions);
    }

    public void testARemovedLanguageServerWithdrawsTheQuestion() {
        var other = addOtherDefinition();
        LanguageServiceAccessor.getInstance(getProject()).forceCreateServer(other);
        var installer = installerOf(other);
        var installation = installer.checkInstallation();
        PlatformTestUtil.waitWithEventsDispatching("The installer must ask", installer::isAskingToInstall, TIMEOUT);

        LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), other);

        assertTrue("The question goes", answers.get(0).isDone());
        assertNotInstalled(end(installation));
        assertFalse("It isn't Not now", installer.isInstallationDeclined());
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEmpty(notInstalledNotifications());
    }

    /**
     * Adds another language server, which the test removes, or the end of the test.
     */
    private @NotNull UserDefinedLanguageServerDefinition addOtherDefinition() {
        var other = addDefinition(true);
        otherDefinitions.add(other);
        return other;
    }

    private void enable(boolean enabled) {
        LanguageServerEnablement.setEnabled(definition, LanguageServerEnablement.Scope.PROJECT, enabled, getProject());
    }

    public void testABalloonWhichTheSettingsCloseLeavesTheQuestionOpen() throws Exception {
        var closings = new ArrayList<Runnable>();
        var balloon = balloon(closings);
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(Notifications.TOPIC, new Notifications() {
                    @Override
                    public void notify(@NotNull Notification notification) {
                        if (notification.getActions().size() == 3) {
                            notification.setBalloon(balloon);
                        }
                    }
                });
        recordSettings(() -> closings.forEach(Runnable::run));
        // Of no project, whose question comes over the message bus of the IDE
        var answer = InstallQuestion.notify(new InstallQuestion("Test server", List.of(), settingsPage()), null);
        PlatformTestUtil.waitWithEventsDispatching("The balloon must show", () -> !closings.isEmpty(), TIMEOUT);

        fire(questionNotification(), 2);
        dispatchTheNextEvents();
        assertFalse("The settings closed the balloon, not the user", answer.isDone());

        closings.forEach(Runnable::run);
        PlatformTestUtil.waitWithEventsDispatching("The user closes the balloon", answer::isDone, TIMEOUT);
        assertFalse("As Not now", answer.get());
    }

    public void testAQuestionWhileTheSettingsAreActiveShowsInTheFrameBehindThem() {
        var frame = (IdeFrame) Proxy.newProxyInstance(IdeFrame.class.getClassLoader(), new Class<?>[]{IdeFrame.class},
                (proxy, method, arguments) -> "getProject".equals(method.getName()) ? getProject() : null);

        // No frame is active, as while another window is
        assertSame(getProject(), InstallQuestion.getProjectBehind(null, frame));
        assertNull("As on the welcome screen", InstallQuestion.getProjectBehind(null, null));
    }

    private @NotNull InstallQuestion.ServerSettingsPage settingsPage() {
        return new InstallQuestion.ServerSettingsPage(ServerInstallerDescriptor.ServerKind.LANGUAGE_SERVER,
                definition.getId());
    }

    /**
     * Returns a balloon without UI, which adds what closes it, as its listeners hear it, to the given list.
     */
    private static @NotNull Balloon balloon(@NotNull List<Runnable> closings) {
        return (Balloon) Proxy.newProxyInstance(Balloon.class.getClassLoader(), new Class<?>[]{Balloon.class},
                (proxy, method, arguments) -> {
                    if ("addListener".equals(method.getName())) {
                        var listener = (JBPopupListener) arguments[0];
                        closings.add(() -> listener.onClosed(new LightweightWindowEvent((Balloon) proxy)));
                    }
                    return switch (method.getName()) {
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == arguments[0];
                        case "toString" -> "balloon";
                        default -> method.getReturnType() == boolean.class ? Boolean.FALSE : null;
                    };
                });
    }

    /**
     * Dispatches the events until one which is added now, which those added before run before.
     */
    private static void dispatchTheNextEvents() {
        var ran = new CompletableFuture<Void>();
        ApplicationManager.getApplication().invokeLater(() -> ran.complete(null));
        PlatformTestUtil.waitWithEventsDispatching("The events must run", ran::isDone, TIMEOUT);
    }

    public void testEditServerOpensTheSettingsOfTheLanguageServerAndLeavesTheQuestionOpen() throws Exception {
        var opened = recordSettings();
        var installation = askWithTheNotification();
        var question = questionNotification();
        assertEquals(List.of("Install", "Not now", "Edit Settings..."),
                question.getActions().stream().map(AnAction::getTemplateText).toList());

        fire(question, 2);

        assertEquals(List.of(LanguageServerListConfigurable.class), opened);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertFalse("The question stays", question.isExpired());
        assertFalse(installation.isDone());

        Notification.fire(question, question.getActions().get(0), null);
        assertEquals(ServerInstallationStatus.INSTALLED, end(installation).get());
    }

    public void testTheNotificationAfterNotNowHasEditServer() {
        var opened = recordSettings();
        LanguageServiceAccessor.getInstance(getProject()).forceCreateServer(definition);
        givenAnswers.add(false);
        end(installerOf(definition).checkInstallation());
        PlatformTestUtil.waitWithEventsDispatching("The language server must say that it isn't installed",
                () -> !notInstalledNotifications().isEmpty(), TIMEOUT);

        var notification = notInstalledNotifications().get(0);
        // Before the documentation, which goes into More first when the actions don't fit
        int edit = notification.getActions().size() - 2;
        assertEquals("Edit Settings...", notification.getActions().get(edit).getTemplateText());
        fire(notification, edit);

        assertEquals(List.of(LanguageServerListConfigurable.class), opened);
        assertFalse(notification.isExpired());
    }

    private static @NotNull ServerInstallerBase installerOf(@NotNull UserDefinedLanguageServerDefinition definition) {
        var installer = (ServerInstallerBase) definition.getServerInstaller();
        assertNotNull(installer);
        return installer;
    }

    /**
     * Records the pages of the settings which open, rather than opening them.
     */
    private @NotNull List<Class<?>> recordSettings() {
        return recordSettings(() -> {
        });
    }

    private @NotNull List<Class<?>> recordSettings(@NotNull Runnable whenOpened) {
        var opened = new CopyOnWriteArrayList<Class<?>>();
        ServiceContainerUtil.replaceService(ApplicationManager.getApplication(), ShowSettingsUtil.class,
                new ShowSettingsUtilImpl() {
                    @Override
                    public <T extends Configurable> void showSettingsDialog(@Nullable Project project,
                                                                            @NotNull Class<T> page,
                                                                            @Nullable Consumer<? super T> prepare) {
                        assertSame(getProject(), project);
                        opened.add(page);
                        whenOpened.run();
                    }
                }, getTestRootDisposable());
        return opened;
    }

    /**
     * Clicks the given action of the given notification, in the frame of the project.
     */
    private void fire(@NotNull Notification notification, int action) {
        Notification.fire(notification, notification.getActions().get(action),
                SimpleDataContext.builder()
                        .add(CommonDataKeys.PROJECT, getProject())
                        .add(Notification.KEY, notification)
                        .build());
    }

    /**
     * Tells that the user changed the command or the installer of the language server in its settings.
     */
    private void change(boolean command, boolean installer) {
        LanguageServersRegistry.getInstance().handleChangeEvent(changeEvent(UpdatedBy.USER, command, installer));
    }

    private @NotNull LanguageServerChangedEvent changeEvent(@NotNull UpdatedBy updatedBy,
                                                            boolean command,
                                                            boolean installer) {
        return new LanguageServerChangedEvent(updatedBy, getProject(), definition, false, command, false, false, false,
                false, false, installer, false);
    }

    public void testTheQuestionNamesTheProgramOfTheServerWhichTheInstallerRuns() {
        // As the installer of debugpy, with the Python of the settings
        definition.setInstallerConfigurationContent("""
                {
                  "name": "Test server",
                  "scope": "global",
                  "run": {"exec": {"name": "Run", "command": "\\"${server.command.program}\\" -m pip install it"}}
                }""");
        for (var expected : Map.of("/venv/bin/python -m server", "/venv/bin/python -m pip install it",
                "\"/my venv/python\" -m server", "\"/my venv/python\" -m pip install it").entrySet()) {
            definition.setCommandLine(expected.getKey());
            var question = InstallQuestion.of(definition.getServerInstallerDescriptor(), "", getProject(), definition,
                    null);
            assertNotNull(question);
            assertEquals(List.of(expected.getValue()), question.commands());
        }
    }

    public void testTheInstallActionOfTheSettingsPageStartsTheLanguageServerAfterNotNow() {
        var languageServer = LanguageServiceAccessor.getInstance(getProject()).forceCreateServer(definition);
        var installer = (ServerInstallerBase) definition.getServerInstaller();
        assertNotNull(installer);
        givenAnswers.add(false);
        end(installer.checkInstallation());
        assertEquals(ServerStatus.not_installed, languageServer.getServerStatus());
        List<ServerStatus> statuses = new CopyOnWriteArrayList<>();
        var lifecycleManager = LanguageServerLifecycleManager.getInstance(getProject());
        var listener = new LanguageServerLifecycleListener() {
            @Override
            public void handleStatusChanged(@NotNull LanguageServerWrapper wrapper) {
                if (wrapper == languageServer) {
                    statuses.add(wrapper.getServerStatus());
                }
            }

            @Override
            public void handleLSPMessage(@NotNull Message message, @NotNull MessageConsumer consumer,
                                         @NotNull LanguageServerWrapper wrapper) {
            }

            @Override
            public void handleError(@NotNull LanguageServerWrapper wrapper, @NotNull Throwable exception) {
            }

            @Override
            public void dispose() {
            }
        };
        lifecycleManager.addLanguageServerLifecycleListener(listener);
        try {
            // As the "isn't installed" error says
            installFromTheSettings(false);

            PlatformTestUtil.waitWithEventsDispatching("The language server must start once installed",
                    () -> statuses.contains(ServerStatus.starting), TIMEOUT);
            assertEquals(List.of("check", "check", "run"), runs);
        } finally {
            lifecycleManager.removeLanguageServerLifecycleListener(listener);
        }
    }

    public void testACancelledInstallationKeepsTheLanguageServerOffWithoutAnError() {
        // As a reset which withdraws a question that waits does, while a file of the language server asks for it
        var features = new LSPClientFeatures();
        features.setServerInstaller(new CancelledInstaller());

        assertFalse(features.isEnabled(new LightVirtualFile("main.globalinstall")));
        assertFalse(features.isWaitingForServerInstallation());
    }

    public void testTheQuestionNamesTheCommandsOfTheRunOfTheInstaller() {
        String gems = CommandUtils.resolveCommandLine("$USER_HOME$/gems", getProject());
        assertFalse(gems, gems.contains("$USER_HOME$"));
        var descriptor = ServerInstallerManager.getInstance().loadInstaller("""
                {
                  "name": "Ruby LSP",
                  "scope": "global",
                  "run": {
                    "exec": {
                      "name": "Install Ruby LSP",
                      "command": {"windows": "cmd /C gem install ruby-lsp", "default": "gem install ruby-lsp"},
                      "onFail": {
                        "exec": {
                          "name": "Install Ruby LSP into the home",
                          "command": ["gem", "install", "--install-dir", "$USER_HOME$/gems", "ruby-lsp"]
                        }
                      }
                    }
                  }
                }""");

        var question = InstallQuestion.of(descriptor, "", getProject(), null, null);

        assertNotNull(question);
        assertEquals("Ruby LSP", question.serverName());
        String gemInstall = SystemInfo.isWindows ? "cmd /C gem install ruby-lsp" : "gem install ruby-lsp";
        assertEquals(List.of(gemInstall, "gem install --install-dir " + gems + " ruby-lsp"), question.commands());
        // The question, which a collapsed balloon doesn't cut off, as it cut off "Install it?" at the end of the
        // content (#2866)
        assertEquals("Install Ruby LSP?", question.getTitle());
        assertFalse(question.getContent(), question.getContent().contains("Install it?"));
        assertTrue(question.getContent(), question.getContent().startsWith("Its installer runs <b><code>" + gemInstall
                + "</code></b>, <b><code>gem install --install-dir "));

        // Without "scope": "global", the installer doesn't ask
        var lsp4ijDescriptor = ServerInstallerManager.getInstance().loadInstaller("""
                {
                  "name": "Ruby LSP",
                  "scope": "lsp4ij",
                  "run": {"exec": {"name": "Install Ruby LSP", "command": "gem install ruby-lsp"}}
                }""");
        assertNull(InstallQuestion.of(lsp4ijDescriptor, "Ruby LSP", getProject(), null, null));
    }

    /**
     * Starts an installation of the global installer of the language server, which asks with the notification which
     * the user sees, rather than with the asker of the tests, and waits until the notification shows.
     */
    private @NotNull CompletableFuture<ServerInstallationStatus> askWithTheNotification() {
        InstallQuestion.setAsker(InstallQuestion::notify, getTestRootDisposable());
        var installation = new UserDefinedLanguageServerInstaller(definition).checkInstallation();
        PlatformTestUtil.waitWithEventsDispatching("The installer must ask with a notification",
                () -> findQuestionNotification() != null, TIMEOUT);
        return installation;
    }

    private @NotNull Notification questionNotification() {
        var notification = findQuestionNotification();
        assertNotNull("The notification which asks whether to install the server", notification);
        return notification;
    }

    private @Nullable Notification findQuestionNotification() {
        String install = LanguageServerBundle.message("server.installer.global.question.install");
        return notifications.stream()
                .filter(notification -> notification.getActions().stream()
                        .anyMatch(action -> install.equals(action.getTemplateText())))
                .findFirst()
                .orElse(null);
    }

    private static void assertNotInstalled(@NotNull CompletableFuture<ServerInstallationStatus> installation) {
        try {
            installation.join();
            fail("The installation must end as not installed");
        } catch (CompletionException e) {
            assertInstanceOf(e.getCause(), ServerNotInstalledException.class);
        }
    }

    /**
     * Installs the language server as the Install if Needed action of the settings page does, or as its Reinstall
     * action does, with the given flag.
     */
    private void installFromTheSettings(boolean reinstall) {
        LanguageServerManager.getInstance(getProject()).install(definition, new ServerInstallationContext()
                .setForceInstall(reinstall)
                .setStartServerAfterInstallation(false));
    }

    private @NotNull List<Notification> notInstalledNotifications() {
        String message = LanguageServerBundle.message("server.installer.lsp.not.installed", SERVER_NAME);
        return notifications.stream()
                .filter(notification -> message.equals(notification.getContent()))
                .toList();
    }

    /**
     * Starts the installation of the given installer from a pooled thread, as Install if Needed does: started from the
     * EDT, the task of the installation would run there, until it ends, in a test.
     */
    private static @NotNull CompletableFuture<ServerInstallationStatus> installFromAPooledThread(@NotNull ServerInstaller installer) {
        return CompletableFuture.supplyAsync(() -> installer.checkInstallation(new ServerInstallationContext()),
                        AppExecutorUtil.getAppExecutorService())
                .thenCompose(Function.identity());
    }

    private static @NotNull CompletableFuture<ServerInstallationStatus> end(@NotNull CompletableFuture<ServerInstallationStatus> installation) {
        PlatformTestUtil.waitWithEventsDispatching("The installation must end", installation::isDone, TIMEOUT);
        return installation;
    }

    private @NotNull UserDefinedLanguageServerDefinition addDefinition(boolean global) {
        return addDefinition(global, "run");
    }

    /**
     * Adds a language server whose installer has the given scope, and runs a task of the given name.
     */
    private @NotNull UserDefinedLanguageServerDefinition addDefinition(boolean global, @NotNull String runTask) {
        var serverDefinition = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(),
                null,
                SERVER_NAME,
                null,
                null,
                "test-server",
                null,
                Map.of(),
                false,
                null,
                false,
                null,
                null,
                null,
                null,
                installer(global, runTask),
                null);
        // As a language server created from a template, whose settings say that its installation wasn't done
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), serverDefinition,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.globalinstall"), null)));
        return serverDefinition;
    }

    private static @NotNull String installer(boolean global, @NotNull String runTask) {
        return """
                {
                  "name": "Test server",
                  %s
                  "executeOnStartServer": false,
                  "check": {"%s": {"name": "check"}},
                  "run": {"%s": {"name": "%s"}}
                }""".formatted(global ? "\"scope\": \"global\"," : "", TASK, TASK, runTask);
    }

    /**
     * An installer whose installation was cancelled, as by a reset which withdrew the question that it waited for.
     */
    private static final class CancelledInstaller implements ServerInstaller {

        @Override
        public @NotNull CompletableFuture<ServerInstallationStatus> checkInstallation() {
            var installation = new CompletableFuture<ServerInstallationStatus>();
            installation.cancel(true);
            return installation;
        }

        @Override
        public @NotNull CompletableFuture<ServerInstallationStatus> checkInstallation(@NotNull ServerInstallationContext context) {
            return checkInstallation();
        }

        @Override
        public @NotNull ServerInstallationStatus getStatus() {
            return ServerInstallationStatus.NOT_INSTALLED;
        }

        @Override
        public void reset() {
        }

        @Override
        public void registerConsoleProvider(@NotNull ConsoleProvider consoleProvider) {
        }

        @Override
        public void unregisterConsoleProvider(@NotNull ConsoleProvider consoleProvider) {
        }
    }

    private @NotNull UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings settings() {
        var settings = UserDefinedLanguageServerSettings.getInstance().getUserDefinedLanguageServerSettings(definition.getId());
        assertNotNull(settings);
        return settings;
    }
}
