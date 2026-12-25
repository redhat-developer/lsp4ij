/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.settings.ui;

import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.LightPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.ui.HyperlinkLabel;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext.DownloadedRelease;
import com.redhat.devtools.lsp4ij.installation.updates.InstalledReleases;
import com.redhat.devtools.lsp4ij.ui.FormPanelBuilder;
import org.jetbrains.annotations.NotNull;

import javax.swing.JComponent;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The Installer tab of the settings page of a user-defined debug adapter says when a newer release of what its
 * installer downloaded is available, and the page of a debug adapter which a plugin brings, which has no Installer
 * tab, opens all the same (#2835).
 */
public class DebugAdapterServerPanelUpdateTest extends LightPlatformTestCase {

    private static final int TIMEOUT_SECONDS = 30;
    private static final String GITHUB = "github:owner/repo";

    public void testThePageOfADebugAdapterOfAPluginHasNoInstallerTabToShowAnUpdateIn() {
        var builder = new FormPanelBuilder();
        var panel = new DebugAdapterServerPanel(builder, null, DebugAdapterServerPanel.EditionMode.EDIT_EXTENSION,
                getProject());
        try {
            panel.setInstalledDebugAdapter("plugin-" + UUID.randomUUID());
            assertTrue(UIUtil.findComponentsOfType(builder.getPanel(), HyperlinkLabel.class).stream()
                    .noneMatch(link -> "Reinstall".equals(link.getText())));
        } finally {
            Disposer.dispose(panel);
        }
    }

    public void testTheInstallerTabOfAUserDefinedDebugAdapterShowsANewerRelease() {
        String id = "test-" + UUID.randomUUID();
        String serverKey = InstalledReleases.debugAdapterKey(id);
        var releases = InstalledReleases.getInstance();
        long now = System.currentTimeMillis();
        releases.installed(serverKey, List.of(new DownloadedRelease(GITHUB, "v1.0")),
                now - InstalledReleases.CHECK_INTERVAL_MILLIS);

        var builder = new FormPanelBuilder();
        var panel = new DebugAdapterServerPanel(builder, null, DebugAdapterServerPanel.EditionMode.EDIT_USER_DEFINED,
                getProject());
        try {
            panel.setInstalledDebugAdapter(id);
            assertEquals(List.of(GITHUB), releases.claimCheck(serverKey, now));
            releases.checked(serverKey, now, Map.of(GITHUB, "v2.0"), Set.of(GITHUB));

            PlatformTestUtil.waitWithEventsDispatching(
                    () -> "The Installer tab must show the newer release within " + TIMEOUT_SECONDS + " s",
                    () -> shows(builder.getPanel(), "Update available: v2.0 (installed: v1.0)"),
                    TIMEOUT_SECONDS);
            assertTrue(UIUtil.findComponentsOfType(builder.getPanel(), HyperlinkLabel.class).stream()
                    .anyMatch(link -> "Reinstall".equals(link.getText()) && link.isVisible()));
        } finally {
            Disposer.dispose(panel);
        }
    }

    private static boolean shows(@NotNull JComponent panel, @NotNull String text) {
        return UIUtil.findComponentsOfType(panel, JBLabel.class).stream()
                .anyMatch(label -> label.isVisible() && text.equals(label.getText()));
    }
}
