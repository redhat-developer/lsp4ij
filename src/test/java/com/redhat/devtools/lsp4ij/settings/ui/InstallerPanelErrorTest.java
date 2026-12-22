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
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.ui.FormPanelBuilder;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A check or a run of an installer whose JSON can't be read, as an empty one, says why in the console of the
 * "Installer" tab, where the user looks for what it did, and in a notification, rather than "Invalid Json object" in a
 * notification only (#2480).
 */
public class InstallerPanelErrorTest extends LightPlatformTestCase {

    private static final int TIMEOUT_SECONDS = 30;

    public void testACheckOfAnEmptyInstallerSaysSoInTheConsoleAndInANotification() {
        var result = check("");

        assertEquals("The installer configuration is empty.\n", result.console());
        assertEquals("The installer configuration is empty.", result.notification().getContent());
    }

    public void testACheckOfAnInstallerWhichIsNotAJsonObjectSaysSo() {
        var result = check("[]");

        assertEquals("The installer configuration isn't a JSON object.\n", result.console());
        assertEquals("The installer configuration isn't a JSON object.", result.notification().getContent());
    }

    public void testACheckOfAnInstallerWhichIsNotValidJsonSaysSo() {
        var result = check("{\"name\": ");

        assertTrue(result.console(), result.console().startsWith("The installer configuration isn't valid JSON: "));
        assertTrue(result.notification().getContent(),
                result.notification().getContent().startsWith("The installer configuration isn't valid JSON: "));
    }

    private record Result(@NotNull String console, @NotNull Notification notification) {
    }

    /**
     * Checks the installation with the given JSON, as "Check Installation" in the "Installer" tab does, and returns what
     * the console of the tab shows and the notification.
     */
    private @NotNull Result check(@NotNull String installerConfiguration) {
        List<Notification> notifications = new CopyOnWriteArrayList<>();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                notifications.add(notification);
            }
        });
        FormPanelBuilder builder = new FormPanelBuilder();
        var installerPanel = new InstallerPanel(builder, true, getProject());
        try {
            installerPanel.getInstallerConfigurationWidget().setText(installerConfiguration);

            installerPanel.processInstall(InstallerContext.InstallerAction.CHECK);

            PlatformTestUtil.waitWithEventsDispatching("The check must be notified within " + TIMEOUT_SECONDS + " s",
                    () -> !notifications.isEmpty(), TIMEOUT_SECONDS);
            assertSize(1, notifications);
            var console = UIUtil.findComponentOfType(builder.getPanel(), ConsoleViewImpl.class);
            assertNotNull("The Installer tab has a console", console);
            // The console shows what it got once it flushes it
            console.flushDeferredText();
            return new Result(console.getText(), notifications.get(0));
        } finally {
            // Releases the editor of its console before the test checks that every editor is released
            Disposer.dispose(installerPanel);
        }
    }
}
