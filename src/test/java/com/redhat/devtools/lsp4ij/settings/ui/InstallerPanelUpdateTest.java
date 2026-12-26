/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.settings.ui;

import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.LightPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.ui.HyperlinkLabel;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerTreeNode;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerTreeRenderer;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext.DownloadedRelease;
import com.redhat.devtools.lsp4ij.installation.updates.InstalledReleases;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.ui.FormPanelBuilder;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JTree;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The Installer tab and the node of the LSP Consoles view say when a newer release of what the installer of the
 * server downloaded is available, and the Installer tab has a link which installs it (#2835).
 */
public class InstallerPanelUpdateTest extends LightPlatformTestCase {

    private static final int TIMEOUT_SECONDS = 30;
    static final String GITHUB = "github:owner/repo";

    public void testTheInstallerTabShowsANewerReleaseWithALinkWhichReinstalls() {
        String id = "test-" + UUID.randomUUID();
        String serverKey = InstalledReleases.languageServerKey(id);
        var releases = InstalledReleases.getInstance();
        releases.installed(serverKey, List.of(new DownloadedRelease(GITHUB, "v1.0")),
                System.currentTimeMillis() - InstalledReleases.CHECK_INTERVAL_MILLIS);

        FormPanelBuilder builder = new FormPanelBuilder();
        var installerPanel = new InstallerPanel(builder, true, null, getProject());
        try {
            installerPanel.setInstalledServerKey(serverKey);
            assertNull("the release installed is the latest", installerPanel.getUpdateText());
            assertFalse(reinstallLink(builder).isVisible());

            // As the check, in the background
            findNewer(serverKey, "v2.0");
            waitFor(installerPanel, "Update available: v2.0 (installed: v1.0)");
            assertTrue(reinstallLink(builder).isVisible());

            // As the reinstallation
            releases.installed(serverKey, List.of(new DownloadedRelease(GITHUB, "v2.0")), System.currentTimeMillis());
            waitFor(installerPanel, null);
            assertFalse(reinstallLink(builder).isVisible());
        } finally {
            Disposer.dispose(installerPanel);
        }
    }

    public void testTheNodeOfTheLanguageServerShowsANewerReleaseAndItsTooltipTheInstalledOne() {
        String id = "test-" + UUID.randomUUID();
        String serverKey = InstalledReleases.languageServerKey(id);
        var node = new LanguageServerTreeNode(new MockLanguageServerDefinition(id, false));
        var renderer = new LanguageServerTreeRenderer(getProject());
        assertNull(node.getUpdateText());

        InstalledReleases.getInstance().installed(serverKey, List.of(new DownloadedRelease(GITHUB, "v1.0")),
                System.currentTimeMillis() - InstalledReleases.CHECK_INTERVAL_MILLIS);
        findNewer(serverKey, "v2.0");

        assertEquals("Update available: v2.0", node.getUpdateText());
        renderer.customizeCellRenderer(new JTree(), node, false, false, true, 0, false);
        assertTrue(renderer.getCharSequence(false).toString(),
                renderer.getCharSequence(false).toString().endsWith(" Update available: v2.0"));
        String tooltip = Objects.requireNonNull(renderer.getToolTipText());
        assertTrue(tooltip, tooltip.contains("<br/>Update available: v2.0 (installed: v1.0)</html>"));
    }

    /**
     * Finds the given release as the latest of the download of the given server, as the check does once its
     * installation is a day old.
     */
    static void findNewer(@NotNull String serverKey, @NotNull String latest) {
        var releases = InstalledReleases.getInstance();
        long now = System.currentTimeMillis();
        assertEquals(List.of(GITHUB), releases.claimCheck(serverKey, now));
        releases.checked(serverKey, now, Map.of(GITHUB, latest), Set.of(GITHUB));
    }

    private static void waitFor(@NotNull InstallerPanel installerPanel, @Nullable String updateText) {
        PlatformTestUtil.waitWithEventsDispatching(
                () -> "The Installer tab must show " + updateText + " within " + TIMEOUT_SECONDS + " s, not "
                        + installerPanel.getUpdateText(),
                () -> Objects.equals(updateText, installerPanel.getUpdateText()),
                TIMEOUT_SECONDS);
    }

    private static @NotNull HyperlinkLabel reinstallLink(@NotNull FormPanelBuilder builder) {
        return UIUtil.findComponentsOfType(builder.getPanel(), HyperlinkLabel.class).stream()
                .filter(link -> "Reinstall".equals(link.getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("The Installer tab has no Reinstall link"));
    }
}
