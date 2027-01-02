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
package com.redhat.devtools.lsp4ij.console;

import com.intellij.execution.impl.ConsoleViewImpl;
import com.intellij.execution.ui.ConsoleViewContentType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.util.ui.StatusText;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerProcessTreeNode;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.ProjectLanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.eclipse.lsp4j.MessageParams;
import org.eclipse.lsp4j.MessageType;
import org.eclipse.lsp4j.services.LanguageClient;
import org.jetbrains.annotations.NotNull;

import java.awt.event.ActionEvent;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * While the trace of a language server is off, its empty tab "LSP Trace" says so, with a link which turns the trace on
 * (#2527).
 */
public class LSPConsoleTraceOffTest extends LSPCodeInsightFixtureTestCase {

    private Project project;
    private MockLanguageServerDefinition definition;
    private LanguageServerWrapper languageServer;
    private LSPConsoleToolWindowPanel panel;

    public LSPConsoleTraceOffTest() {
        super("*.ts");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        project = myFixture.getProject();
        definition = new MockLanguageServerDefinition("trace-off-server", false);
        LanguageServersRegistry.getInstance().addServerDefinition(project, definition,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.traceoff"), "plaintext")));
        var settings = ProjectLanguageServerSettings.getInstance(project);
        settings.updateSettings(definition.getId(), new LanguageServerSettings.LanguageServerDefinitionSettings().setServerTrace(ServerTrace.off));
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            if (panel != null) {
                Disposer.dispose(panel);
            }
            if (languageServer != null) {
                languageServer.stop();
            }
            ProjectLanguageServerSettings.getInstance(project).updateSettings(definition.getId(),
                    new LanguageServerSettings.LanguageServerDefinitionSettings().setServerTrace(ServerTrace.off));
            LanguageServersRegistry.getInstance().removeServerDefinition(project, definition);
        } finally {
            super.tearDown();
        }
    }

    public void testTheLinkOfTheTracesTabTurnsTheTraceOn() throws Exception {
        var processNode = openTheConsoleOfTheLanguageServer();
        PlatformTestUtil.waitWithEventsDispatching("the tab LSP Trace says that the trace is off",
                () -> isTraceOffShown(processNode), 10);

        // One sentence, in the middle of the tab, whose link turns the trace on (#2534)
        var text = panel.getEmptyTracesText(processNode);
        assertNotNull(text);
        assertEquals("The trace of this language server is off. Enable trace to show its messages here.",
                text.getComponent().getCharSequence(false).toString());
        var action = panel.getEnableTraceAction(processNode);
        assertNotNull(action);
        assertLink(text, "Enable trace");
        action.actionPerformed(new ActionEvent(text.getComponent(), ActionEvent.ACTION_PERFORMED, "Enable trace"));

        assertEquals(ServerTrace.verbose, languageServer.getServerTrace());
        assertEquals("only for this run", ServerTrace.off, languageServer.getSavedServerTrace());
        // At once, as the setting changes: not only once a trace prints, as the one of $/setTrace, which tells the
        // language server
        var withoutMessages = panel.getEmptyTracesText(processNode);
        assertNotNull(withoutMessages);
        assertEquals("No messages yet.", withoutMessages.getComponent().getCharSequence(false).toString());
        // The messages of the language server show from then on
        var remoteProxies = definition.getServer().getRemoteProxies();
        LanguageClient client = remoteProxies.get(remoteProxies.size() - 1);
        client.logMessage(new MessageParams(MessageType.Info, "after the trace is on"));
        waitForTraces(processNode, "Received notification 'window/logMessage'");
        // Folded, as with the level verbose of the settings
        var editor = ((ConsoleViewImpl) panel.getTracesConsoleView(processNode)).getEditor();
        PlatformTestUtil.waitWithEventsDispatching("the traces are folded",
                () -> editor.getFoldingModel().getAllFoldRegions().length > 0, 60);

        // The trace of the run has its shutdown too, folded although the trace is off again when it prints
        languageServer.stop().get(60, TimeUnit.SECONDS);
        assertEquals(ServerTrace.off, languageServer.getServerTrace());
        waitForTraces(processNode, "Received response 'shutdown");
        PlatformTestUtil.waitWithEventsDispatching("the traces of the shutdown are folded",
                () -> Stream.of(editor.getFoldingModel().getAllFoldRegions())
                        .anyMatch(region -> region.getPlaceholderText().contains("request 'shutdown")), 60);
    }

    public void testWhatPrintsInTheTracesTabShowsWhileTheTraceIsOff() throws Exception {
        var processNode = openTheConsoleOfTheLanguageServer();
        PlatformTestUtil.waitWithEventsDispatching("the tab LSP Trace says that the trace is off",
                () -> isTraceOffShown(processNode), 10);

        // As an installation of the language server prints in the tab LSP Trace
        var view = panel.getTracesConsoleView(processNode);
        assertNotNull(view);
        view.print("Installing the language server\n", ConsoleViewContentType.SYSTEM_OUTPUT);

        PlatformTestUtil.waitWithEventsDispatching("the tab LSP Trace shows its console, with what printed in it",
                () -> panel.getEmptyTracesText(processNode) == null, 10);
        assertEquals(ServerTrace.off, languageServer.getServerTrace());
        waitForTraces(processNode, "Installing the language server");
    }

    /**
     * Starts the language server, opens the LSP Consoles, and returns the node of the process of the language server.
     */
    private @NotNull LanguageServerProcessTreeNode openTheConsoleOfTheLanguageServer() throws Exception {
        languageServer = LanguageServiceAccessor.getInstance(project).forceCreateServer(definition);
        languageServer.start();
        languageServer.getInitializedServer().get(10, TimeUnit.SECONDS);
        panel = new LSPConsoleToolWindowPanel(project);
        var explorer = panel.getExplorer();
        LanguageServerProcessTreeNode[] processNode = {null};
        PlatformTestUtil.waitWithEventsDispatching("The view must show the language server", () -> {
            var node = explorer.findNodeForServer(definition);
            processNode[0] = node != null ? node.getActiveProcessTreeNode() : null;
            return processNode[0] != null;
        }, 10);
        return processNode[0];
    }

    /**
     * Waits until the tab "LSP Trace" of the given process node contains the given text.
     */
    private void waitForTraces(@NotNull LanguageServerProcessTreeNode processNode, @NotNull String text) {
        String[] traces = {""};
        PlatformTestUtil.waitWithEventsDispatching(() -> "The tab LSP Trace must show \"" + text
                + "\", but shows:\n" + traces[0], () -> {
            var view = panel.getTracesConsoleView(processNode);
            if (view == null) {
                return false;
            }
            ((ConsoleViewImpl) view).flushDeferredText();
            traces[0] = ((ConsoleViewImpl) view).getText();
            return traces[0].contains(text);
        }, 10);
    }

    private boolean isTraceOffShown(@NotNull LanguageServerProcessTreeNode processNode) {
        var text = panel.getEmptyTracesText(processNode);
        return text != null && text.getText().startsWith("The trace of this language server is off.");
    }

    /**
     * Checks that the given text has a fragment with the given words, shown as a link.
     */
    static void assertLink(@NotNull StatusText text, @NotNull String words) {
        for (var fragments = text.getComponent().iterator(); fragments.hasNext(); ) {
            fragments.next();
            if (words.equals(fragments.getFragment())) {
                assertEquals("\"" + words + "\" is a link", SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES, fragments.getTextAttributes());
                return;
            }
        }
        fail("No \"" + words + "\" in: " + text.getComponent().getCharSequence(false));
    }
}
