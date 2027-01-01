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

import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.LightPlatformTestCase;
import com.redhat.devtools.lsp4ij.console.explorer.actions.PauseServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.RestartServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.StopServerAction;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.CannotStartProcessException;
import org.eclipse.lsp4j.WorkspaceFolder;

import javax.swing.JTree;
import java.util.List;
import javax.swing.tree.DefaultTreeModel;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

public class LanguageServerProcessTreeNodeTest extends LightPlatformTestCase {

    public void testRefreshPreservesStartTimeAndRecalculatesDisplay() {
        var definition = new MockLanguageServerDefinition("test-server", false);
        var wrapper = new LanguageServerWrapper(getProject(), definition);
        var parent = new LanguageServerTreeNode(definition, getProject());
        var treeModel = new DefaultTreeModel(parent);
        var node = new LanguageServerProcessTreeNode(wrapper, treeModel);
        parent.add(node);

        node.setServerStatus(ServerStatus.starting);
        long initialStartTime = node.getStartTime();
        assertTrue("startTime must be greater than 0 when starting", initialStartTime > 0);

        // An error occurs during starting and refresh() is called directly without reflection
        wrapper.setServerError(new CannotStartProcessException("Starting failed"));
        node.refresh();

        // startTime must NOT be reset or modified
        assertEquals(initialStartTime, node.getStartTime());
        // lifecycle status must NOT be changed
        assertEquals(ServerStatus.starting, node.getServerStatus());
        // display name must be recalculated to include restart attempt info
        assertTrue("Display name must contain restart attempt info", node.getDisplayName().contains("[0/"));
    }

    public void testOnlyTheDevelopmentModeHasPause() {
        var definition = new MockLanguageServerDefinition("test-server", false);
        var parent = new LanguageServerTreeNode(definition, getProject());
        var node = new LanguageServerProcessTreeNode(new LanguageServerWrapper(getProject(), definition),
                new DefaultTreeModel(parent));
        parent.add(node);
        node.setServerStatus(ServerStatus.started);

        assertEquals(List.of(RestartServerAction.ACTION_ID, StopServerAction.ACTION_ID), node.getActionIds(false));
        assertEquals(List.of(RestartServerAction.ACTION_ID, StopServerAction.ACTION_ID, PauseServerAction.ACTION_ID),
                node.getActionIds(true));
    }

    public void testAStatusTakenWhileSwitchedOffShowsNoTimeOnceSwitchedOn() {
        var definition = new MockLanguageServerDefinition("test-server", false);
        var wrapper = new LanguageServerWrapper(getProject(), definition);
        var parent = new LanguageServerTreeNode(definition, getProject());
        var node = new LanguageServerProcessTreeNode(wrapper, new DefaultTreeModel(parent));
        parent.add(node);
        try {
            // As the stop of an installation from the Installer tab, which switches the language server off first
            definition.setEnabled(false, getProject());
            node.setServerStatus(ServerStatus.stopping);
            assertNull(node.getElapsedTime());

            // The end of the installation switches it on again (#1335)
            definition.setEnabled(true, getProject());

            assertNull("A status without a start time must show no time, not the time since 1970",
                    node.getElapsedTime());
        } finally {
            definition.setEnabled(true, getProject());
        }
    }

    public void testTheTooltipOfAStartedLanguageServerShowsWhenItStarted() {
        var definition = new MockLanguageServerDefinition("test-server", false);
        var wrapper = new LanguageServerWrapper(getProject(), definition);
        Disposer.register(getTestRootDisposable(), wrapper);
        ZoneId zone = ZoneId.of("Europe/Stockholm");
        wrapper.setClock(Clock.fixed(LocalDate.of(2026, 12, 2).atTime(LocalTime.of(9, 5, 7)).atZone(zone).toInstant(), zone));
        var node = new LanguageServerProcessTreeNode(wrapper, new DefaultTreeModel(null));
        assertFalse(node.getToolTipText().contains("Started:"));

        wrapper.updateStatus(ServerStatus.started);
        node.setServerStatus(ServerStatus.started);

        assertTrue(node.getToolTipText(), node.getToolTipText().contains("<b>Started:</b> 09:05:07"));

        wrapper.updateStatus(ServerStatus.stopped);
        node.setServerStatus(ServerStatus.stopped);

        assertNull(wrapper.getStartedAt());
        assertFalse(node.getToolTipText().contains("Started:"));
    }

    public void testSecondaryTextAndTooltipConnectionDescription() {
        var definition = new MockLanguageServerDefinition("test-server", false);

        // 1. Null connection description: no secondary text and no connection in tooltip
        var wrapperNull = new LanguageServerWrapper(getProject(), definition);
        var treeModel = new DefaultTreeModel(null);
        var nodeNull = new LanguageServerProcessTreeNode(wrapperNull, treeModel);
        assertNull(nodeNull.getSecondaryText());
        String tooltipNull = nodeNull.getToolTipText();
        assertNotNull(tooltipNull);
        assertFalse(tooltipNull.contains("Connection:"));
        assertFalse(tooltipNull.contains("custom"));

        // 2. Stdio connection description
        var wrapperStdio = new LanguageServerWrapper(getProject(), definition) {
            @Override
            public String getConnectionDescription() {
                return "stdio";
            }
        };
        var nodeStdio = new LanguageServerProcessTreeNode(wrapperStdio, treeModel);
        assertEquals("stdio", nodeStdio.getSecondaryText());
        String tooltipStdio = nodeStdio.getToolTipText();
        assertNotNull(tooltipStdio);
        assertTrue(tooltipStdio.contains("<b>Connection:</b> stdio"));

        // 3. Socket connection description
        var wrapperSocket = new LanguageServerWrapper(getProject(), definition) {
            @Override
            public String getConnectionDescription() {
                return "connect to 127.0.0.1:8080";
            }
        };
        var nodeSocket = new LanguageServerProcessTreeNode(wrapperSocket, treeModel);
        assertEquals("connect to 127.0.0.1:8080", nodeSocket.getSecondaryText());
        String tooltipSocket = nodeSocket.getToolTipText();
        assertNotNull(tooltipSocket);
        assertTrue(tooltipSocket.contains("<b>Connection:</b> connect to 127.0.0.1:8080"));
    }

    public void testPendingStopDisplayAndTooltipForSingleInstance() throws Exception {
        var definition = new MockLanguageServerDefinition("liberty", false) {
            @Override
            public String getDisplayName() {
                return "Liberty";
            }

            @Override
            public int getLastDocumentDisconnectedTimeout() {
                return 36_000;
            }
        };
        var wrapper = new LanguageServerWrapper(getProject(), definition);
        Disposer.register(getTestRootDisposable(), wrapper);
        wrapper.setClock(Clock.fixed(Instant.parse("2026-11-29T10:15:00Z"), ZoneOffset.UTC));

        var parent = new LanguageServerTreeNode(definition, getProject());
        var treeModel = new DefaultTreeModel(parent);
        var processNode = new LanguageServerProcessTreeNode(wrapper, treeModel);
        parent.add(processNode);

        processNode.setServerStatus(ServerStatus.started);
        assertNull(parent.getPendingStopText(getProject()));
        assertNull(processNode.getPendingStopText());

        invokeStopTimerMethod(wrapper, "startStopTimer");
        try {
            assertEquals("idle, stops after 10 h at 20:15", parent.getPendingStopText(getProject()));
            assertEquals("idle, stops after 10 h at 20:15", processNode.getPendingStopText());

            var renderer = new LanguageServerTreeRenderer(getProject());
            renderer.getTreeCellRendererComponent(new JTree(), parent, false, false, false, 0, false);
            assertEquals("Liberty [started] idle, stops after 10 h at 20:15", renderer.getCharSequence(false).toString());

            String parentTooltip = parent.getToolTipText(getProject());
            assertNotNull(parentTooltip);
            assertTrue(parentTooltip, parentTooltip.contains("<b>Pending Stop:</b> Stops at 20:15, 10 h after the last document disconnected (<code>lastDocumentDisconnectedTimeout</code>)"));

            String processTooltip = processNode.getToolTipText();
            assertNotNull(processTooltip);
            assertTrue(processTooltip, processTooltip.contains("<b>Pending Stop:</b> Stops at 20:15, 10 h after the last document disconnected (<code>lastDocumentDisconnectedTimeout</code>)"));

            // Stopping clears pending stop display even before alarm clears
            processNode.setServerStatus(ServerStatus.stopping);
            assertNull(parent.getPendingStopText(getProject()));
            assertNull(processNode.getPendingStopText());

            // Back to started, then cancel timer clears pending stop
            processNode.setServerStatus(ServerStatus.started);
            invokeStopTimerMethod(wrapper, "removeStopTimer");
            assertNull(parent.getPendingStopText(getProject()));
            assertNull(processNode.getPendingStopText());
        } finally {
            invokeStopTimerMethod(wrapper, "removeStopTimer");
        }
    }

    public void testMultipleInstancesDoNotDisplayMisleadingPendingStopInformation() throws Exception {
        var definition = new MockLanguageServerDefinition("multi", false) {
            @Override
            public int getLastDocumentDisconnectedTimeout() {
                return 36_000;
            }
        };
        var wrapperA = LanguageServerWrapper.forInstanceRoot(getProject(), definition, new WorkspaceFolder("file:///a", "a"));
        var wrapperB = LanguageServerWrapper.forInstanceRoot(getProject(), definition, new WorkspaceFolder("file:///b", "b"));
        Disposer.register(getTestRootDisposable(), wrapperA);
        Disposer.register(getTestRootDisposable(), wrapperB);

        Instant tenFifteen = Instant.parse("2026-11-29T10:15:00Z");
        Instant tenTen = Instant.parse("2026-11-29T10:10:00Z");
        wrapperA.setClock(Clock.fixed(tenFifteen, ZoneOffset.UTC));
        wrapperB.setClock(Clock.fixed(tenFifteen, ZoneOffset.UTC));

        var parent = new LanguageServerTreeNode(definition, getProject());
        var treeModel = new DefaultTreeModel(parent);
        var nodeA = new LanguageServerProcessTreeNode(wrapperA, treeModel);
        var nodeB = new LanguageServerProcessTreeNode(wrapperB, treeModel);
        parent.add(nodeA);
        parent.add(nodeB);

        try {
            // 1. One active (no pending stop) and one idle -> parent must NOT show pending stop
            nodeA.setServerStatus(ServerStatus.started);
            nodeB.setServerStatus(ServerStatus.started);
            invokeStopTimerMethod(wrapperB, "startStopTimer");

            assertNull(parent.getPendingStopText(getProject()));
            assertNull(nodeA.getPendingStopText());
            assertEquals("idle, stops after 10 h at 20:15", nodeB.getPendingStopText());
            String mixedTooltip = parent.getToolTipText(getProject());
            assertNotNull(mixedTooltip);
            assertTrue(mixedTooltip, mixedTooltip.contains("<b>Pending Stop (b):</b>"));
            assertFalse(mixedTooltip, mixedTooltip.contains("<b>Pending Stop (a):</b>"));

            // 2. Both idle with DIFFERENT stop times -> parent must NOT show a single misleading stop time
            wrapperA.setClock(Clock.fixed(tenTen, ZoneOffset.UTC));
            invokeStopTimerMethod(wrapperA, "startStopTimer");

            assertNull(parent.getPendingStopText(getProject()));
            assertEquals("idle, stops after 10 h at 20:10", nodeA.getPendingStopText());
            assertEquals("idle, stops after 10 h at 20:15", nodeB.getPendingStopText());
            String diffTimesTooltip = parent.getToolTipText(getProject());
            assertNotNull(diffTimesTooltip);
            assertTrue(diffTimesTooltip, diffTimesTooltip.contains("<b>Pending Stop (a):</b> Stops at 20:10"));
            assertTrue(diffTimesTooltip, diffTimesTooltip.contains("<b>Pending Stop (b):</b> Stops at 20:15"));

            // 3. Both idle with the SAME stop time -> parent shows unambiguous pending stop
            wrapperA.setClock(Clock.fixed(tenFifteen, ZoneOffset.UTC));
            invokeStopTimerMethod(wrapperA, "startStopTimer");
            assertEquals("idle, stops after 10 h at 20:15", parent.getPendingStopText(getProject()));

            // 4. One starting and one idle -> parent must NOT claim idle
            nodeA.setServerStatus(ServerStatus.starting);
            assertNull(parent.getPendingStopText(getProject()));
        } finally {
            invokeStopTimerMethod(wrapperA, "removeStopTimer");
            invokeStopTimerMethod(wrapperB, "removeStopTimer");
        }
    }

    public void testMultipleInstancesWithSameFormattedTimeButDifferentStopInstantsDoNotAggregate() throws Exception {
        var definition = new MockLanguageServerDefinition("multi-date", false) {
            @Override
            public int getLastDocumentDisconnectedTimeout() {
                return 36_000;
            }
        };
        var wrapperA = LanguageServerWrapper.forInstanceRoot(getProject(), definition, new WorkspaceFolder("file:///a", "a"));
        var wrapperB = LanguageServerWrapper.forInstanceRoot(getProject(), definition, new WorkspaceFolder("file:///b", "b"));
        Disposer.register(getTestRootDisposable(), wrapperA);
        Disposer.register(getTestRootDisposable(), wrapperB);

        // Same configured timeout (10 h) and same formatted HH:mm ("20:15"), but one day apart
        wrapperA.setClock(Clock.fixed(Instant.parse("2026-11-29T10:15:00Z"), ZoneOffset.UTC));
        wrapperB.setClock(Clock.fixed(Instant.parse("2026-11-30T10:15:00Z"), ZoneOffset.UTC));

        var parent = new LanguageServerTreeNode(definition, getProject());
        var treeModel = new DefaultTreeModel(parent);
        var nodeA = new LanguageServerProcessTreeNode(wrapperA, treeModel);
        var nodeB = new LanguageServerProcessTreeNode(wrapperB, treeModel);
        parent.add(nodeA);
        parent.add(nodeB);

        try {
            nodeA.setServerStatus(ServerStatus.started);
            nodeB.setServerStatus(ServerStatus.started);
            invokeStopTimerMethod(wrapperA, "startStopTimer");
            invokeStopTimerMethod(wrapperB, "startStopTimer");

            assertNull("Different stopAt instants must suppress shared parent pending-stop text",
                    parent.getPendingStopText(getProject()));
            assertEquals("idle, stops after 10 h at 20:15", nodeA.getPendingStopText());
            assertEquals("idle, stops after 10 h at 20:15", nodeB.getPendingStopText());

            String parentTooltip = parent.getToolTipText(getProject());
            assertNotNull(parentTooltip);
            assertTrue(parentTooltip, parentTooltip.contains(
                    "<b>Pending Stop (a):</b> Stops at 20:15, 10 h after the last document disconnected (<code>lastDocumentDisconnectedTimeout</code>)"));
            assertTrue(parentTooltip, parentTooltip.contains(
                    "<b>Pending Stop (b):</b> Stops at 20:15, 10 h after the last document disconnected (<code>lastDocumentDisconnectedTimeout</code>)"));
        } finally {
            invokeStopTimerMethod(wrapperA, "removeStopTimer");
            invokeStopTimerMethod(wrapperB, "removeStopTimer");
        }
    }

    private static void invokeStopTimerMethod(LanguageServerWrapper wrapper, String methodName) throws ReflectiveOperationException {
        var method = LanguageServerWrapper.class.getDeclaredMethod(methodName);
        method.setAccessible(true);
        method.invoke(wrapper);
    }

    /**
     * The command of the tooltip of a process is text, as its other lines: IntelliJ styles a {@code <code>} element with
     * the colors of the editor, which can't be read on a tooltip of another background (#2532).
     */
    public void testTheCommandOfTheTooltipIsText() {
        var definition = new MockLanguageServerDefinition("test-server", false);
        var wrapper = new LanguageServerWrapper(getProject(), definition) {
            @Override
            public List<String> getCurrentProcessCommandLine() {
                return List.of("java", "-cp", "a.jar;b.jar", "org.example.Launcher", "-Dvalue=<a&b>");
            }
        };
        var parent = new LanguageServerTreeNode(definition, getProject());
        var node = new LanguageServerProcessTreeNode(wrapper, new DefaultTreeModel(parent));
        parent.add(node);

        String tooltip = node.getToolTipText();

        assertNotNull(tooltip);
        assertTrue(tooltip, tooltip.contains("<b>Command:</b> java -cp a.jar;b.jar org.example.Launcher -Dvalue=&lt;a&amp;b&gt;"));
        assertFalse(tooltip, tooltip.contains("<code>"));
    }
}
