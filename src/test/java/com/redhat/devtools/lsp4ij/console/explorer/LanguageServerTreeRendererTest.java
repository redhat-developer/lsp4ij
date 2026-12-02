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
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.console.explorer;

import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import org.eclipse.lsp4j.ServerInfo;
import org.junit.jupiter.api.Test;

import javax.swing.JTree;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class LanguageServerTreeRendererTest {

    @Test
    public void testFormatServerInfo() {
        assertEquals("zls 0.13.0", LanguageServerTreeRenderer.formatServerInfo(new ServerInfo("zls", "0.13.0")));
        assertEquals("zls", LanguageServerTreeRenderer.formatServerInfo(new ServerInfo("zls")));

        ServerInfo versionOnly = new ServerInfo();
        versionOnly.setVersion("0.13.0");
        assertEquals("0.13.0", LanguageServerTreeRenderer.formatServerInfo(versionOnly));

        assertNull(LanguageServerTreeRenderer.formatServerInfo(null));
        assertNull(LanguageServerTreeRenderer.formatServerInfo(new ServerInfo()));
        assertNull(LanguageServerTreeRenderer.formatServerInfo(new ServerInfo("   ", "   ")));
    }

    @Test
    public void testCustomizeCellRendererSetsTooltipAndResetsBetweenRows() {
        LanguageServerTreeRenderer renderer = new LanguageServerTreeRenderer();
        JTree tree = new JTree();

        ServerInfo serverInfo = new ServerInfo("zls", "0.13.0");
        LanguageServerDefinition zigDef = new MockLanguageServerDefinition("zig", false) {
            @Override
            public String getDisplayName() {
                return "Zig";
            }
        };
        LanguageServerDefinition rustDef = new MockLanguageServerDefinition("rust", false) {
            @Override
            public String getDisplayName() {
                return "Rust";
            }
        };

        LanguageServerTreeNode nodeWithInfo = new LanguageServerTreeNode(zigDef) {
            @Override
            public ServerInfo getServerInfo() {
                return serverInfo;
            }
        };

        LanguageServerTreeNode nodeWithoutInfo = new LanguageServerTreeNode(rustDef) {
            @Override
            public ServerInfo getServerInfo() {
                return null;
            }
        };

        // Render first node with ServerInfo: tooltip must include server info and language server details
        renderer.customizeCellRenderer(tree, nodeWithInfo, false, false, true, 0, false);
        String tooltipWithInfo = renderer.getToolTipText();
        assertNotNull(tooltipWithInfo);
        assertTrue(tooltipWithInfo.contains("zls 0.13.0"));
        assertTrue(tooltipWithInfo.contains("<b>Server:</b> zls 0.13.0"));
        assertTrue(tooltipWithInfo.contains("<b>Language Server:</b> Zig (zig)"));
        assertTrue(tooltipWithInfo.contains("<b>Status:</b>"));

        // Render second node without ServerInfo: tooltip must NOT contain server info
        renderer.customizeCellRenderer(tree, nodeWithoutInfo, false, false, true, 1, false);
        String tooltipWithoutInfo = renderer.getToolTipText();
        assertNotNull(tooltipWithoutInfo);
        assertFalse(tooltipWithoutInfo.contains("zls 0.13.0"));
        assertFalse(tooltipWithoutInfo.contains("<b>Server:</b>"));
        assertTrue(tooltipWithoutInfo.contains("<b>Language Server:</b> Rust (rust)"));
        assertTrue(tooltipWithoutInfo.contains("<b>Status:</b>"));

        // Render non-LSP node: tooltip must be reset to null (no leak)
        renderer.customizeCellRenderer(tree, "other", false, false, true, 2, false);
        assertNull(renderer.getToolTipText(), "Tooltip must not leak to subsequent rows");
    }

    @Test
    public void testFormatPendingStopTextAndTooltipInLocalTime() {
        ZoneId localZone = ZoneId.systemDefault();
        Instant stopAt = LocalDate.now(localZone).atTime(LocalTime.of(20, 15)).atZone(localZone).toInstant();

        assertEquals("20:15", LanguageServerTreeRenderer.formatPendingStopTime(stopAt, localZone));
        assertEquals("idle, stops after 10 h at 20:15",
                LanguageServerTreeRenderer.formatPendingStopText(stopAt, 36_000, localZone));
        assertEquals("idle, stops after 5 s at 20:15",
                LanguageServerTreeRenderer.formatPendingStopText(stopAt, 5, localZone));
        assertEquals("Stops at 20:15, 10 h after the last document disconnected (<code>lastDocumentDisconnectedTimeout</code>)",
                LanguageServerTreeRenderer.formatPendingStopTooltip(stopAt, 36_000, localZone));
    }

    @Test
    public void testFormatStartTimeAsATraceTimeWithTheDayOfAStartBeforeToday() {
        ZoneId zone = ZoneId.of("Europe/Stockholm");
        Instant now = LocalDate.of(2026, 12, 2).atTime(LocalTime.of(14, 0)).atZone(zone).toInstant();

        Instant today = LocalDate.of(2026, 12, 2).atTime(LocalTime.of(9, 5, 7)).atZone(zone).toInstant();
        assertEquals("09:05:07", LanguageServerTreeRenderer.formatStartTime(today, now, zone));
        Instant yesterday = LocalDate.of(2026, 12, 1).atTime(LocalTime.of(23, 59, 1)).atZone(zone).toInstant();
        assertEquals("2026-12-01 23:59:01", LanguageServerTreeRenderer.formatStartTime(yesterday, now, zone));
    }

    @Test
    public void testCustomizeCellRendererRendersCollapsedPendingStopAndResetsBetweenRows() {
        LanguageServerTreeRenderer renderer = new LanguageServerTreeRenderer();
        JTree tree = new JTree();

        LanguageServerDefinition libertyDef = new MockLanguageServerDefinition("liberty", false) {
            @Override
            public String getDisplayName() {
                return "Liberty";
            }
        };
        LanguageServerDefinition rustDef = new MockLanguageServerDefinition("rust", false) {
            @Override
            public String getDisplayName() {
                return "Rust";
            }
        };

        LanguageServerTreeNode pendingNode = new LanguageServerTreeNode(libertyDef) {
            @Override
            public String getStatusBadge(com.intellij.openapi.project.Project project) {
                return "[started]";
            }

            @Override
            public String getPendingStopText(com.intellij.openapi.project.Project project) {
                return "idle, stops after 10 h at 20:15";
            }

            @Override
            public String getToolTipText(com.intellij.openapi.project.Project project) {
                return "<html><b>Pending Stop:</b> Stops at 20:15, 10 h after the last document disconnected (<code>lastDocumentDisconnectedTimeout</code>)</html>";
            }
        };

        LanguageServerTreeNode activeNode = new LanguageServerTreeNode(rustDef) {
            @Override
            public String getStatusBadge(com.intellij.openapi.project.Project project) {
                return "[started]";
            }

            @Override
            public String getPendingStopText(com.intellij.openapi.project.Project project) {
                return null;
            }
        };

        renderer.clear();
        renderer.customizeCellRenderer(tree, pendingNode, false, false, false, 0, false);
        assertEquals("Liberty [started] idle, stops after 10 h at 20:15", renderer.getCharSequence(false).toString());
        assertTrue(renderer.getToolTipText().contains("lastDocumentDisconnectedTimeout"));

        renderer.clear();
        renderer.customizeCellRenderer(tree, activeNode, false, false, false, 1, false);
        assertEquals("Rust [started]", renderer.getCharSequence(false).toString());
        assertFalse(renderer.getToolTipText().contains("lastDocumentDisconnectedTimeout"));
    }
}
