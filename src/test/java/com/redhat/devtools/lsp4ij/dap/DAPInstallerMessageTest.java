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
import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerInstaller;
import com.redhat.devtools.lsp4ij.installation.InstallerMessageShownException;
import com.redhat.devtools.lsp4ij.installation.ServerInstallationStatus;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTask;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTaskFactoryBase;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerManager;
import com.redhat.devtools.lsp4ij.installation.download.LogRecorder;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;

/**
 * A debug run whose installer fails at a {@code showMessage} task, which shows what is missing, as the installer of
 * vscode-js-debug does when {@code node} doesn't run, doesn't start the debug session: the debug adapter isn't
 * installed, and the debug session would only fail in turn, with a second balloon for the same cause. The next debug
 * run, once the user installed what is missing, checks and installs the debug adapter again (#2481). A run which fails
 * without a message still starts the debug session, as before.
 */
public class DAPInstallerMessageTest extends BasePlatformTestCase {

    private static final int TIMEOUT = 30;

    // A task of the installer of the tests, which records that it ran, and fails as the test says
    private static final String TASK = "dapInstallerMessageTestTask";

    private static final String MESSAGE_TITLE = "Tool not found";

    private static final String INSTALLER_WITH_MESSAGE = """
            {
              "name": "Test debug adapter",
              "check": {"%s": {"name": "check"}},
              "run": {
                "%s": {
                  "name": "run",
                  "onFail": {"showMessage": {"name": "%s", "content": ["Install <a href=\\"https://example.com/tool\\">the tool</a>.", "Then debug again."]}}
                }
              }
            }""".formatted(TASK, TASK, MESSAGE_TITLE);

    private static final String INSTALLER_WITHOUT_MESSAGE = """
            {
              "name": "Test debug adapter",
              "check": {"%s": {"name": "check"}},
              "run": {"%s": {"name": "run"}}
            }""".formatted(TASK, TASK);

    // The tasks that ran, by name, in order
    private final List<String> runs = new CopyOnWriteArrayList<>();
    private final List<Notification> notifications = new CopyOnWriteArrayList<>();
    private volatile boolean runFails;
    private UserDefinedDebugAdapterServerDefinition debugAdapter;
    private UserDefinedDebugAdapterServerInstaller installer;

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
                        runs.add(name);
                        // The check fails: the debug adapter isn't installed
                        return !"check".equals(name) && !runFails;
                    }
                };
            }
        });
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                notifications.add(notification);
            }
        });
        debugAdapter = new UserDefinedDebugAdapterServerDefinition(UUID.randomUUID().toString(),
                "Test debug adapter",
                "test-debug-adapter",
                List.of(),
                List.of());
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            ServerInstallerManager.getInstance().unregisterFactory(TASK);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testARunWhichShowsWhatIsMissingDoesNotInstallTheDebugAdapter() throws Exception {
        useInstaller(INSTALLER_WITH_MESSAGE);
        runFails = true;

        CompletableFuture<ServerInstallationStatus> installation;
        try (var log = new LogRecorder()) {
            installation = debugRun();
            // The message is in the console of the installation, and in the IDE's log, as plain text, and not only in a
            // balloon of a group which can be turned off
            assertTrue(log.output(), log.output().contains(
                    "WARNING Installer 'Test debug adapter': " + MESSAGE_TITLE
                            + ": Install the tool (https://example.com/tool).\nThen debug again."));
        }

        try {
            installation.get();
            fail("The installation must end with the error which says that the debug adapter isn't installed");
        } catch (ExecutionException e) {
            assertInstanceOf(e.getCause(), InstallerMessageShownException.class);
            assertEquals(DAPBundle.message("dap.installer.message.shown", "Test debug adapter"), e.getCause().getMessage());
            // The debug run ends without a balloon of IntelliJ, which shows the error of a run which fails: the
            // installer's message said what is missing
            assertInstanceOf(DAPDebugRunner.withoutBalloon(e.getCause()), ProcessCanceledException.class);
        }
        assertEquals(List.of("check", "run"), runs);
        assertEquals(ServerInstallationStatus.NOT_INSTALLED, installer.getStatus());
        PlatformTestUtil.waitWithEventsDispatching("the installer shows what is missing",
                () -> notifications.stream().anyMatch(notification -> MESSAGE_TITLE.equals(notification.getTitle())),
                TIMEOUT);
        assertEquals("the installer's message is the only balloon",
                List.of(MESSAGE_TITLE), notifications.stream().map(Notification::getTitle).toList());
    }

    public void testTheNextDebugRunChecksAndInstallsTheDebugAdapterAgain() throws Exception {
        useInstaller(INSTALLER_WITH_MESSAGE);
        runFails = true;
        var failed = debugRun();
        assertTrue(failed.isCompletedExceptionally());

        // The user installed what is missing, and debugs again
        runFails = false;
        var next = debugRun();

        assertEquals(ServerInstallationStatus.INSTALLED, next.get());
        assertEquals(List.of("check", "run", "check", "run"), runs);
    }

    public void testARunWhichFailsWithoutAMessageStillStartsTheDebugSession() throws Exception {
        // As before: a run can report a failure for a debug adapter that it installed, as when a command prints a
        // warning on its standard error
        useInstaller(INSTALLER_WITHOUT_MESSAGE);
        runFails = true;

        var installation = debugRun();

        assertEquals(ServerInstallationStatus.INSTALLED, installation.get());
        assertEquals(List.of("check", "run"), runs);
    }

    private void useInstaller(@NotNull String installerConfiguration) {
        debugAdapter.setInstallerConfiguration(installerConfiguration);
        installer = new UserDefinedDebugAdapterServerInstaller(debugAdapter);
    }

    /**
     * Checks the installation as a debug run does, and waits until it has ended.
     */
    private @NotNull CompletableFuture<ServerInstallationStatus> debugRun() {
        var installation = DAPDebugRunner.checkInstallation(installer, getProject());
        PlatformTestUtil.waitWithEventsDispatching("The installation must end", installation::isDone, TIMEOUT);
        return installation;
    }
}
