/*******************************************************************************
 * Copyright (c) 2024 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.UsefulTestCase;
import com.intellij.testFramework.fixtures.IdeaProjectTestFixture;
import com.intellij.testFramework.fixtures.IdeaTestFixtureFactory;
import com.intellij.testFramework.fixtures.TestFixtureBuilder;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightTestFixture;
import com.redhat.devtools.lsp4ij.fixtures.LSPTestFixtureFactory;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import org.eclipse.lsp4j.DidOpenTextDocumentParams;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Test for {@link LanguageServerManager}.
 */
public class LanguageServerManagerTest extends UsefulTestCase {

    private LSPCodeInsightTestFixture myFixture;
    private MockLanguageServerDefinition serverDefinition;

    public void testStartServer() {

        var manager = LanguageServerManager.getInstance(myFixture.getProject());
        asserServerStatus(ServerStatus.none, manager, serverDefinition);

        // Try to start server (without forcing)
        var startOptions = new LanguageServerManager.StartOptions();
        manager.start(serverDefinition.getId(), startOptions);
        asserServerStatus(ServerStatus.none, manager, serverDefinition);

        // Try to start server (with forcing)
        var forceStartOptions = new LanguageServerManager.StartOptions();
        forceStartOptions.setForceStart(true);
        manager.start(serverDefinition.getId(), forceStartOptions);
        asserServerStatus(ServerStatus.started, manager, serverDefinition);
    }

    public void testStopServer() {

        var manager = LanguageServerManager.getInstance(myFixture.getProject());
        asserServerStatus(ServerStatus.none, manager, serverDefinition);

        // Try to start server (with forcing)
        var forceStartOptions = new LanguageServerManager.StartOptions();
        forceStartOptions.setForceStart(true);
        manager.start(serverDefinition.getId(), forceStartOptions);
        asserServerStatus(ServerStatus.started, manager, serverDefinition);

        // Try to stop server
        var stopOptions = new LanguageServerManager.StopOptions();
        manager.stop(serverDefinition.getId(), stopOptions);
        asserServerStatus(ServerStatus.stopped, manager, serverDefinition);
        assertFalse(serverDefinition.isEnabled(myFixture.getProject()));

        // Try to restart server (with forcing)
        forceStartOptions = new LanguageServerManager.StartOptions();
        forceStartOptions.setForceStart(true);
        manager.start(serverDefinition.getId(), forceStartOptions);
        asserServerStatus(ServerStatus.started, manager, serverDefinition);
        assertTrue(serverDefinition.isEnabled(myFixture.getProject()));
    }

    public void testTheStartedLanguageServersStartNone() {
        var manager = LanguageServerManager.getInstance(myFixture.getProject());

        assertEmpty(manager.getStartedLanguageServers(serverDefinition.getId()));

        // Neither created nor started, so it has no process
        assertEmpty(languageServersOf(serverDefinition));
        assertEquals(ServerStatus.none, manager.getServerStatus(serverDefinition.getId()));
    }

    public void testTheStartedLanguageServerIsTheOneThatRuns() {
        var manager = LanguageServerManager.getInstance(myFixture.getProject());
        manager.start(serverDefinition.getId(), new LanguageServerManager.StartOptions().setForceStart(true));
        asserServerStatus(ServerStatus.started, manager, serverDefinition);

        var servers = manager.getStartedLanguageServers(serverDefinition.getId());

        assertSize(1, servers);
        assertEquals(languageServersOf(serverDefinition), List.of(servers.get(0).getServerWrapper()));
        assertNotNull(servers.get(0).getServer());
        assertSame(servers.get(0).getServerWrapper().getLanguageServer(), servers.get(0).getServer());
    }

    public void testAStoppedLanguageServerIsNotStarted() {
        var manager = LanguageServerManager.getInstance(myFixture.getProject());
        manager.start(serverDefinition.getId(), new LanguageServerManager.StartOptions().setForceStart(true));
        asserServerStatus(ServerStatus.started, manager, serverDefinition);
        assertSize(1, manager.getStartedLanguageServers(serverDefinition.getId()));
        manager.stop(serverDefinition.getId(), new LanguageServerManager.StopOptions().setWillDisable(false));
        asserServerStatus(ServerStatus.stopped, manager, serverDefinition);

        assertEmpty(manager.getStartedLanguageServers(serverDefinition.getId()));

        // Not started again
        assertEquals(ServerStatus.stopped, manager.getServerStatus(serverDefinition.getId()));
    }

    public void testAnUnknownIdHasNoStartedLanguageServer() {
        var manager = LanguageServerManager.getInstance(myFixture.getProject());
        // Another language server runs
        manager.start(serverDefinition.getId(), new LanguageServerManager.StartOptions().setForceStart(true));
        asserServerStatus(ServerStatus.started, manager, serverDefinition);

        assertEmpty(manager.getStartedLanguageServers("unknown-language-server"));
    }

    public void testTheLanguageServersOfAFileHaveItConnectedWithItsUnsavedText() throws Exception {
        var project = myFixture.getProject();
        // No editor shows the file
        var file = myFixture.addFileToProject("unsaved.foo", "saved");
        var document = FileDocumentManager.getInstance().getDocument(file.getVirtualFile());
        WriteCommandAction.runWriteCommandAction(project, () -> document.setText("unsaved"));
        var opened = new CompletableFuture<DidOpenTextDocumentParams>();
        MockLanguageServer.INSTANCE.getTextDocumentService().setDidOpenCallback(opened,
                params -> params.getTextDocument().getUri().endsWith("/unsaved.foo"));

        var servers = ReadAction.compute(() -> LanguageServerManager.getInstance(project)
                .getLanguageServers(file, null, null)).get(10, TimeUnit.SECONDS);

        assertSize(1, servers);
        assertEquals(languageServersOf(serverDefinition), List.of(servers.get(0).getServerWrapper()));
        assertNotNull("the file must be connected", servers.get(0).getOpenedDocument(file.getVirtualFile()));
        assertEquals("unsaved", opened.get(10, TimeUnit.SECONDS).getTextDocument().getText());
    }

    public void testALanguageServerThatTheFilterBeforeItsStartRejectsIsNotStarted() throws Exception {
        var project = myFixture.getProject();
        var file = myFixture.addFileToProject("rejected.foo", "");

        var servers = ReadAction.compute(() -> LanguageServerManager.getInstance(project)
                .getLanguageServers(file, clientFeatures -> false, null)).get(10, TimeUnit.SECONDS);

        assertEmpty(servers);
        assertEmpty(languageServersOf(serverDefinition));
    }

    public void testALanguageServerThatTheFilterAfterItsStartRejectsIsStartedButNotGiven() throws Exception {
        var project = myFixture.getProject();
        var file = myFixture.addFileToProject("rejected.foo", "");

        var servers = ReadAction.compute(() -> LanguageServerManager.getInstance(project)
                .getLanguageServers(file, null, clientFeatures -> false)).get(10, TimeUnit.SECONDS);

        assertEmpty(servers);
        asserServerStatus(ServerStatus.started, LanguageServerManager.getInstance(project), serverDefinition);
    }

    private List<LanguageServerWrapper> languageServersOf(MockLanguageServerDefinition serverDefinition) {
        return LanguageServiceAccessor.getInstance(myFixture.getProject()).getStartedServers()
                .stream()
                .filter(server -> server.getServerDefinition() == serverDefinition)
                .toList();
    }

    /**
     * Waits until the server has the given status, as a start and a stop change it asynchronously. A start without
     * forcing, while no file of the server is open, neither creates nor starts the server, at once: its status is none
     * right after it, and stays so.
     */
    private static void asserServerStatus(ServerStatus expected, LanguageServerManager manager, MockLanguageServerDefinition serverDefinition) {
        PlatformTestUtil.waitWithEventsDispatching(
                () -> "the server must be " + expected + ", but it is " + manager.getServerStatus(serverDefinition.getId()),
                () -> manager.getServerStatus(serverDefinition.getId()) == expected, 10);
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        TestFixtureBuilder<IdeaProjectTestFixture> projectBuilder = IdeaTestFixtureFactory.getFixtureFactory().createFixtureBuilder(getName());
        myFixture = LSPTestFixtureFactory.getFixtureFactory().createCodeInsightFixture(projectBuilder.getFixture());
        myFixture.setUp();
        serverDefinition = new MockLanguageServerDefinition("test-server-status", true);
        List<ServerMappingSettings> mappings = List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.foo"), null));
        LanguageServersRegistry.getInstance().addServerDefinition(myFixture.getProject(), serverDefinition, mappings);
    }

    @Override
    protected void tearDown() throws Exception {
        MockLanguageServer.INSTANCE.waitBeforeTearDown();
        LanguageServersRegistry.getInstance().removeServerDefinition(myFixture.getProject(), serverDefinition);
        try {
            myFixture.tearDown();
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            myFixture = null;
            super.tearDown();
        }

    }

}
