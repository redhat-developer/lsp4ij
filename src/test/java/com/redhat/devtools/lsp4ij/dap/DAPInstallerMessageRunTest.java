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
import com.intellij.execution.ExecutionListener;
import com.intellij.execution.ExecutionManager;
import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.filters.Filter;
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
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.ServiceContainerUtil;
import com.intellij.xdebugger.XDebuggerManager;
import com.redhat.devtools.lsp4ij.LSPNotificationConstants;
import com.redhat.devtools.lsp4ij.ServerMessageHandler;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.installation.InstallerMessageShownException;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTask;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTaskFactoryBase;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerManager;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

/**
 * A debug run whose installer stops at a {@code showMessage} without actions, which says what is missing, as the
 * installer of vscode-js-debug does when {@code node} doesn't run, ends without a debug session (#2481): the console of
 * the run shows the message and says that the debug session doesn't start, and the message of the installer is the only
 * balloon. IntelliJ shows no balloon of its own for the run, which it shows, and which the tests report as an error of
 * the log, for a run which fails.
 */
public class DAPInstallerMessageRunTest extends HeavyPlatformTestCase {

    private static final int BOUND_SECONDS = 60;

    // A task of the installer of the tests, which fails
    private static final String TASK = "dapInstallerMessageRunTestTask";
    private static final String NAME = "Test debug adapter with a message";
    private static final String MESSAGE_TITLE = "Tool doesn't run";

    private static final String INSTALLER = """
            {
              "name": "%s",
              "check": {"%s": {"name": "check"}},
              "run": {
                "%s": {
                  "name": "run",
                  "onFail": {"showMessage": {"name": "%s", "content": "Install the tool."}}
                }
              }
            }""".formatted(NAME, TASK, TASK, MESSAGE_TITLE);

    private final List<Notification> notifications = new CopyOnWriteArrayList<>();
    private final List<ConsoleView> consoles = new CopyOnWriteArrayList<>();
    private final List<Throwable> notStartedCauses = new CopyOnWriteArrayList<>();
    private UserDefinedDebugAdapterServerDefinition debugAdapter;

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
                        // The debug adapter isn't installed, and can't be: the tool that it needs is missing
                        return false;
                    }
                };
            }
        });
        var factory = TextConsoleBuilderFactory.getInstance();
        ServiceContainerUtil.replaceService(ApplicationManager.getApplication(), TextConsoleBuilderFactory.class,
                new TextConsoleBuilderFactory() {
                    @Override
                    public @NotNull TextConsoleBuilder createBuilder(@NotNull Project project) {
                        return recording(factory.createBuilder(project));
                    }

                    @Override
                    public @NotNull TextConsoleBuilder createBuilder(@NotNull Project project, @NotNull GlobalSearchScope scope) {
                        return recording(factory.createBuilder(project, scope));
                    }
                }, getTestRootDisposable());
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(ExecutionManager.EXECUTION_TOPIC,
                new ExecutionListener() {
                    @Override
                    public void processNotStarted(@NotNull String executorId, @NotNull ExecutionEnvironment environment,
                                                  @Nullable Throwable cause) {
                        notStartedCauses.add(cause != null ? cause : new AssertionError("no cause"));
                    }
                });
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                notifications.add(notification);
            }
        });
        debugAdapter = new UserDefinedDebugAdapterServerDefinition(UUID.randomUUID().toString(), NAME,
                "never-started-debug-adapter", List.of(), List.of());
        debugAdapter.setInstallerConfiguration(INSTALLER);
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(debugAdapter);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(debugAdapter);
            ServerInstallerManager.getInstance().unregisterFactory(TASK);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testADebugRunWhoseInstallerSaysWhatIsMissingEndsWithoutADebugSessionNorASecondBalloon() throws Exception {
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var settings = RunManager.getInstance(getProject()).createConfiguration("installer-message", type.getConfigurationFactories()[0]);
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setServerId(debugAdapter.getId());
        configuration.setDebugMode(DebugMode.LAUNCH);
        configuration.setLaunchConfiguration("{\"request\": \"launch\"}");

        // the installer runs in the background, as it does outside tests
        PlatformTestUtil.withSystemProperty("intellij.progress.task.ignoreHeadless", "true", () ->
                ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(), configuration)
                        .buildAndExecute());

        String notStarted = "❌ " + DAPBundle.message("dap.installer.message.shown", NAME);
        PlatformTestUtil.waitWithEventsDispatching(() -> "the console of the run says that the debug session doesn't start, not:\n"
                + getRunConsoleText(), () -> getRunConsoleText().contains(notStarted), BOUND_SECONDS);
        String console = getRunConsoleText();
        assertTrue("the console of the run shows the message of the installer, above: " + console,
                console.indexOf(MESSAGE_TITLE + ": Install the tool.") < console.indexOf(notStarted)
                        && console.contains(MESSAGE_TITLE + ": Install the tool."));
        assertEquals("no debug session starts", 0, XDebuggerManager.getInstance(getProject()).getDebugSessions().length);
        PlatformTestUtil.waitWithEventsDispatching("the run ends, not started", () -> !notStartedCauses.isEmpty(), BOUND_SECONDS);
        // An error which IntelliJ handles without a balloon of its own, whose cause says why
        assertInstanceOf(notStartedCauses.get(0), CantRunException.CustomProcessedCantRunException.class);
        assertInstanceOf(notStartedCauses.get(0).getCause(), InstallerMessageShownException.class);

        // The balloons of LSP4IJ: the message of the installer, and no other, as one which says that the installation
        // failed, or that the debug adapter didn't start
        var groups = Set.of(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID,
                LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID);
        PlatformTestUtil.waitWithEventsDispatching("the installer shows its message", () -> notifications.stream()
                .anyMatch(notification -> MESSAGE_TITLE.equals(notification.getTitle())), BOUND_SECONDS);
        assertEquals(List.of(MESSAGE_TITLE), notifications.stream()
                .filter(notification -> groups.contains(notification.getGroupId()))
                .map(Notification::getTitle)
                .toList());
    }

    /**
     * Returns the text of the consoles which the run created, as the console {@code DAP Debugger (initializing)}, which
     * shows the installation while the debug session would start. The Run and Debug tool windows, where it shows,
     * don't keep it in the tests.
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
        // The console shows what it got once its requests ran, in their order. Not flushDeferredText(): the installation
        // clears the console from its background thread, which only queues the clear, and flushing the text printed
        // after it ahead of the clear would let the clear remove that text later
        console.waitAllRequests();
        var editor = console.getEditor();
        return editor != null ? editor.getDocument().getText() : "";
    }
}
