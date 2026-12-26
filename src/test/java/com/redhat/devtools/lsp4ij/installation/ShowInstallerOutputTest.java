/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.installation;

import com.intellij.execution.impl.ConsoleViewImpl;
import com.intellij.execution.ui.ConsoleViewContentType;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.impl.LaterInvocator;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.LeakHunter;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.UiInterceptors;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerOutput.PrintedText;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTask;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerManager;
import com.redhat.devtools.lsp4ij.internal.NotificationLinks;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerInstaller;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The notification which says how the installation of a language server ended has Show Installer Output, whether it
 * failed or not, which shows what the installation printed in a window, as over the Settings dialog, whether or not
 * the LSP Consoles ever showed the language server (#2772).
 */
public class ShowInstallerOutputTest extends BasePlatformTestCase {

    private static final int TIMEOUT = 30;
    // A task of the installer of the tests, which prints as an installation does, and passes or fails as the test says
    private static final String TASK = "testInstallerOutputTask";
    private static final String INSTALLER = """
            {
              "name": "Test server",
              "executeOnStartServer": false,
              "check": {"testInstallerOutputTask": {"name": "check"}},
              "run": {"testInstallerOutputTask": {"name": "run"}}
            }""";

    private final Map<String, Boolean> results = new ConcurrentHashMap<>();
    private final List<Notification> notifications = new CopyOnWriteArrayList<>();
    // The contexts of the installations, weakly, so that the test doesn't keep them
    private final List<WeakReference<InstallerContext>> contexts = new CopyOnWriteArrayList<>();
    private UserDefinedLanguageServerDefinition definition;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        ServerInstallerManager.getInstance().registerFactory(TASK, (json, descriptor) -> {
            String name = json.get("name").getAsString();
            return new InstallerTask(null, name, null, null, descriptor) {
                @Override
                public boolean run(@NotNull InstallerContext context) {
                    contexts.add(new WeakReference<>(context));
                    if (name.equals("run")) {
                        context.print("added 1 package: test-server@1.2.3");
                        context.printProgress("50%");
                        context.printError("npm warn deprecated test-dependency@0.1.0");
                    }
                    return results.getOrDefault(name, false);
                }
            };
        });
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(Notifications.TOPIC, new Notifications() {
                    @Override
                    public void notify(@NotNull Notification notification) {
                        notifications.add(notification);
                    }
                });
        definition = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), null, "Test server",
                null, null, "test-server", null, Map.of(), false, null, false, null, null, null, null,
                INSTALLER, null);
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), definition,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.installeroutput"),
                        null)));
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), definition);
            ServerInstallerManager.getInstance().unregisterFactory(TASK);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testASuccessfulInstallationOffersItsOutputToo() {
        results.put("run", true);

        Notification notification = install();

        assertEquals(NotificationType.INFORMATION, notification.getType());
        assertNotNull("so that its steps can be checked, as which version it installed", showOutput(notification));
    }

    public void testAFailedInstallationOffersItsOutputFirst() {
        results.put("run", false);

        Notification notification = install();

        assertEquals(NotificationType.ERROR, notification.getType());
        List<AnAction> actions = notification.getActions();
        assertSame("before the IDE's log: " + actions, showOutput(notification), actions.get(0));
    }

    public void testTheNotificationKeepsOnlyWhatTheInstallationPrinted() {
        results.put("run", false);

        Notification notification = install();

        // The context holds what the installation was started from, as the Settings page, which a notification that
        // IntelliJ keeps in its history would otherwise keep once it is closed (#2657). LeakHunter also follows the
        // static fields of the classes it meets, which reach the whole IDE, so only the context of this installation
        // is looked for, not any other which something else may hold
        assertFalse("the tasks of the installation ran", contexts.isEmpty());
        Set<InstallerContext> ofThisInstallation = Collections.newSetFromMap(new IdentityHashMap<>());
        contexts.stream().map(WeakReference::get).filter(Objects::nonNull).forEach(ofThisInstallation::add);
        LeakHunter.checkLeak(showOutput(notification), InstallerContext.class, ofThisInstallation::contains);
    }

    public void testTheWindowShowsWhatTheInstallationPrinted() {
        results.put("run", true);
        AnAction action = showOutput(install());
        assertNotNull(action);
        List<InstallerOutputDialog> shown = new CopyOnWriteArrayList<>();
        UiInterceptors.register(new UiInterceptors.UiInterceptor<>(InstallerOutputDialog.class) {
            @Override
            protected void doIntercept(@NotNull InstallerOutputDialog dialog) {
                shown.add(dialog);
            }
        });

        // From the link of a notification which shows no more, as one of the IDE once clicked
        action.actionPerformed(TestActionEvent.createTestEvent(action,
                SimpleDataContext.getSimpleContext(CommonDataKeys.PROJECT, getProject())));

        assertSize(1, shown);
        InstallerOutputDialog dialog = shown.get(0);
        try {
            assertEquals(LanguageServerBundle.message("server.installer.output.dialog.title", "Test server"),
                    dialog.getTitle());
            String text = shownText(dialog);
            assertTrue(text, text.contains("added 1 package: test-server@1.2.3\n"));
            assertTrue(text, text.contains("npm warn deprecated test-dependency@0.1.0\n"));
            assertFalse("the progress of a task, which a console shows in its last line, isn't kept: " + text,
                    text.contains("50%"));
        } finally {
            Disposer.dispose(dialog.getDisposable());
        }
    }

    /**
     * The window opens over the Settings dialog, which is modal, and shows the text at once, not only once the Settings
     * dialog is closed (#2896).
     */
    public void testTheWindowShowsWhatTheInstallationPrintedWhileAModalDialogShows() {
        Object settingsDialog = new Object();
        LaterInvocator.enterModal(settingsDialog);
        try {
            var dialog = InstallerOutputDialogs.create(getProject(), "Test server",
                    List.of(new PrintedText("added 1 package\n", ConsoleViewContentType.NORMAL_OUTPUT)));
            try {
                PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
                assertEquals("added 1 package\n", shownText((InstallerOutputDialog) dialog));
            } finally {
                Disposer.dispose(dialog.getDisposable());
            }
        } finally {
            LaterInvocator.leaveModal(settingsDialog);
        }
    }

    /**
     * Returns the text which the window shows, without the text which its console still has to write.
     */
    private static @NotNull String shownText(@NotNull InstallerOutputDialog dialog) {
        var editor = assertInstanceOf(dialog.getConsole(), ConsoleViewImpl.class).getEditor();
        assertNotNull(editor);
        return editor.getDocument().getText();
    }

    private @NotNull Notification install() {
        var installation = new UserDefinedLanguageServerInstaller(definition).checkInstallation();
        PlatformTestUtil.waitWithEventsDispatching("The installation must end", installation::isDone, TIMEOUT);
        PlatformTestUtil.waitWithEventsDispatching("The installation must be notified", () -> !notifications.isEmpty(),
                TIMEOUT);
        assertSize(1, notifications);
        return notifications.get(0);
    }

    private static AnAction showOutput(@NotNull Notification notification) {
        List<AnAction> actions = notification.getActions().stream()
                .filter(ShowInstallerOutputAction.class::isInstance)
                .toList();
        assertSize(1, actions);
        assertEquals(LanguageServerBundle.message("server.installer.notification.show.output"),
                actions.get(0).getTemplatePresentation().getText());
        assertTrue("it answers nothing, so that the balloon of the Settings fades after a success",
                actions.get(0) instanceof NotificationLinks.ShowingAction);
        return actions.get(0);
    }
}
