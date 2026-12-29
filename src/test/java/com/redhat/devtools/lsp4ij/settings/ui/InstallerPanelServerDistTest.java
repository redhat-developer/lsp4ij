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
package com.redhat.devtools.lsp4ij.settings.ui;

import com.intellij.execution.impl.ConsoleViewImpl;
import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.LightPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.ServerMessageHandler;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.ui.FormPanelBuilder;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The "Installer" tab of a language server or a debug adapter gives an installer which doesn't declare
 * {@code serverDist} the folder of its id, {@code ${serverDist}}, of its kind of server (#2699).
 */
public class InstallerPanelServerDistTest extends LightPlatformTestCase {

    private static final int TIMEOUT_SECONDS = 30;

    private static final String INSTALLER = """
            {
              "id": "my-server",
              "name": "My server",
              "check": {
                "fileExists": {
                  "name": "Check if my server is installed",
                  "file": "${serverDist}/bin/my-server"
                }
              }
            }
            """;

    public void testTheInstallerTabOfALanguageServerChecksTheFolderOfItsIdInTheFolderOfLanguageServers() {
        String console = check(ServerInstallerDescriptor.ServerKind.LANGUAGE_SERVER);
        assertTrue(console, console.contains("File not found: ")
                && console.contains("/.lsp4ij/lsp/my-server/bin/my-server"));
    }

    public void testTheInstallerTabOfADebugAdapterChecksTheFolderOfItsIdInTheFolderOfDebugAdapters() {
        String console = check(ServerInstallerDescriptor.ServerKind.DEBUG_ADAPTER);
        assertTrue(console, console.contains("File not found: ")
                && console.contains("/.lsp4ij/dap/my-server/bin/my-server"));
    }

    /**
     * Checks the installation of {@link #INSTALLER} in the "Installer" tab of the given kind of server, as "Check
     * Installation" does, and returns what the console of the tab shows, with {@code /} as the separator of its paths.
     */
    private @NotNull String check(@NotNull ServerInstallerDescriptor.ServerKind kind) {
        List<Notification> notifications = new CopyOnWriteArrayList<>();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                notifications.add(notification);
            }
        });
        FormPanelBuilder builder = new FormPanelBuilder();
        var installerPanel = new InstallerPanel(builder, true, kind, getProject());
        try {
            installerPanel.getInstallerConfigurationWidget().setText(INSTALLER);
            var console = UIUtil.findComponentOfType(builder.getPanel(), ConsoleViewImpl.class);
            assertNotNull("The Installer tab has a console", console);
            // The console asks to be flushed as it is created. If that runs while the thread of the check clears the
            // console and prints its line, the line is flushed ahead of the clear, which then removes it for good
            console.waitAllRequests();
            installerPanel.processInstall(InstallerContext.InstallerAction.CHECK);
            // The end of the check, which a notification of the installer says, and what it printed, which the console
            // shows once it flushes it: another notification, as one of the IDE, or a console which hasn't got the
            // check's line yet, isn't the end
            PlatformTestUtil.waitWithEventsDispatching(
                    () -> "The check must be notified and shown within " + TIMEOUT_SECONDS + " s; notifications: "
                            + notifications.stream().map(n -> n.getGroupId() + ": " + n.getContent()).toList()
                            + ", console: " + console.getText(),
                    () -> notifications.stream()
                            .anyMatch(n -> ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID.equals(n.getGroupId()))
                            && shows(console, "File not found: "),
                    TIMEOUT_SECONDS);
            return console.getText().replace('\\', '/');
        } finally {
            // Releases the editor of its console before the test checks that every editor is released
            Disposer.dispose(installerPanel);
        }
    }

    /**
     * Whether the console shows the given text, once its requests ran, in their order. Not flushDeferredText(): the
     * check clears the console from its background thread, which only queues the clear, and flushing the text printed
     * after it ahead of the clear would let the clear remove that text for good.
     */
    private static boolean shows(@NotNull ConsoleViewImpl console, @NotNull String text) {
        console.waitAllRequests();
        return console.getText().contains(text);
    }
}
