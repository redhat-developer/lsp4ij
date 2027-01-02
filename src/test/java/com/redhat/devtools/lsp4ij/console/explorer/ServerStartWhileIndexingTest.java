/*******************************************************************************
 * Copyright (c) 2027 Red Hat Inc. and others.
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

import com.intellij.codeInsight.codeVision.settings.CodeVisionSettings;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.IndexNotReadyException;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.ThrowableRunnable;
import com.redhat.devtools.lsp4ij.DocumentMatcher;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.indexing.ProjectIndexingManager;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.ServerFileNamePatternMapping;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedClientFeatures;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tests which language servers start for the selected file while IntelliJ indexes, and what the LSP console says of
 * those which wait (#3071).
 */
public class ServerStartWhileIndexingTest extends LSPCodeInsightFixtureTestCase {

    private static final int TIMEOUT_SECONDS = 30;

    private volatile boolean startsWhileIndexing;
    private boolean codeVisionEnabled;
    private CompletableFuture<Void> indexed = new CompletableFuture<>();
    private MockLanguageServerDefinition serverDefinition;

    public ServerStartWhileIndexingTest() {
        super("*.ts");
    }

    @Override
    protected @NotNull MockLanguageServerDefinition createServerDefinition(boolean clientConfigurable) {
        serverDefinition = new MockLanguageServerDefinition(clientConfigurable, true) {
            @Override
            public @NotNull LSPClientFeatures createClientFeatures() {
                return new LSPClientFeatures() {
                    @Override
                    public boolean canStartServerWhileIndexing() {
                        return startsWhileIndexing || super.canStartServerWhileIndexing();
                    }
                };
            }
        };
        return serverDefinition;
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The code vision of an editor would ask for the language servers of its file by itself
        codeVisionEnabled = CodeVisionSettings.getInstance().getCodeVisionEnabled();
        CodeVisionSettings.getInstance().setCodeVisionEnabled(false);
        waitUntilIndexingEnds(myFixture.getProject());
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            endIndexing();
            CodeVisionSettings.getInstance().setCodeVisionEnabled(codeVisionEnabled);
        } finally {
            super.tearDown();
        }
    }

    public void testAServerWhichNeedsNoIndexStartsWhileIndexing() throws Exception {
        startsWhileIndexing = true;
        selectWhileIndexing("early.ts");

        waitForDidOpen("early.ts");
        assertTrue("the indexing must not have ended", ProjectIndexingManager.isIndexingAll());
        assertFalse(manager().isWaitingServer(serverDefinition.getId()));

        endIndexing();
        // A second didOpen of the file would be sent before that of a later one
        var later = myFixture.addFileToProject("later.ts", "const later=1;");
        FileEditorManager.getInstance(myFixture.getProject()).openFile(later.getVirtualFile(), true);
        waitForDidOpen("later.ts");
        assertEquals("the end of the indexing must not open the file again", 1,
                Collections.frequency(MockLanguageServer.INSTANCE.getNotifications(), "didOpen:early.ts"));
    }

    public void testAServerWhichCanNeedTheIndexesWaitsAndTheConsoleSaysSo() throws Exception {
        Set<String> told = ConcurrentHashMap.newKeySet();
        myFixture.getProject().getMessageBus().connect(getTestRootDisposable())
                .subscribe(ProjectIndexingManager.WaitingServersListener.TOPIC, told::addAll);
        var node = new LanguageServerTreeNode(serverDefinition, myFixture.getProject());
        assertNull(node.getStatusBadge(myFixture.getProject()));

        selectWhileIndexing("waiting.ts");

        assertTrue("the language server must wait", manager().isWaitingServer(serverDefinition.getId()));
        assertEquals(Set.of(serverDefinition.getId()), new HashSet<>(told));
        assertEmpty(LanguageServiceAccessor.getInstance(myFixture.getProject()).getStartedServers());
        String waiting = LanguageServerBundle.message("lsp.console.waiting.for.indexing");
        assertEquals("[" + waiting + "]", node.getStatusBadge(myFixture.getProject()));
        assertEquals(waiting, LanguageServerInfo.of(node).state());

        told.clear();
        endIndexing();

        assertEquals(Set.of(serverDefinition.getId()), new HashSet<>(told));
        assertNull(node.getStatusBadge(myFixture.getProject()));
        assertNull(LanguageServerInfo.of(node).state());
        waitForDidOpen("waiting.ts");
    }

    public void testAServerWhichWaitsGetsTheFileWhichAnotherServerHasAlready() throws Exception {
        startsWhileIndexing = true;
        var waiting = new MockLanguageServerDefinition("waiting-server", false);
        withServer(waiting, null, () -> {
            selectWhileIndexing("both.ts");
            PlatformTestUtil.waitWithEventsDispatching("the first language server must get the file",
                    () -> isOpen(MockLanguageServer.INSTANCE), TIMEOUT_SECONDS);
            assertFalse(manager().isWaitingServer(serverDefinition.getId()));
            assertTrue(manager().isWaitingServer(waiting.getId()));
            assertFalse(isOpen(waiting.getServer()));

            endIndexing();

            PlatformTestUtil.waitWithEventsDispatching("the other one must get the file after the indexing",
                    () -> isOpen(waiting.getServer()), TIMEOUT_SECONDS);
        });
    }

    public void testAServerWhosePluginNeedsAnIndexToTellWaitsAndTheOtherOneStarts() throws Exception {
        startsWhileIndexing = true;
        var asks = new MockLanguageServerDefinition("asks-an-index", false) {
            @Override
            public @NotNull LSPClientFeatures createClientFeatures() {
                if (ProjectIndexingManager.isIndexingAll()) {
                    throw IndexNotReadyException.create();
                }
                return super.createClientFeatures();
            }
        };
        withServer(asks, null, () -> {
            selectWhileIndexing("both.ts");

            PlatformTestUtil.waitWithEventsDispatching("the other language server must get the file",
                    () -> isOpen(MockLanguageServer.INSTANCE), TIMEOUT_SECONDS);
            assertTrue(manager().isWaitingServer(asks.getId()));
        });
    }

    public void testAServerWhoseMatcherRefusesTheFileDoesNotWait() throws Exception {
        var refuses = new MockLanguageServerDefinition("refuses", false);
        withServer(refuses, (file, project) -> false, () -> {
            selectWhileIndexing("both.ts");

            assertTrue(manager().isWaitingServer(serverDefinition.getId()));
            assertFalse(manager().isWaitingServer(refuses.getId()));
        });
    }

    private void withServer(@NotNull MockLanguageServerDefinition definition, @Nullable DocumentMatcher matcher,
                            @NotNull ThrowableRunnable<Exception> steps) throws Exception {
        var registry = LanguageServersRegistry.getInstance();
        registry.addServerDefinition(myFixture.getProject(), definition, List.of());
        registry.registerAssociation(definition, new ServerFileNamePatternMapping(List.of("*.ts"), definition.getId(),
                null, matcher != null ? matcher : (file, project) -> true));
        try {
            steps.run();
        } finally {
            endIndexing();
            registry.removeServerDefinition(myFixture.getProject(), definition);
        }
    }

    public void testAServerAddedAsTheIndexingEndsDoesNotWait() {
        manager().addWaitingServers(Set.of(serverDefinition.getId()));

        assertFalse(manager().isWaitingServer(serverDefinition.getId()));
    }

    public void testAUserDefinedServerStartsWhileIndexingWithItsClientConfigurationOnly() {
        var definition = new MockLanguageServerDefinition(true, true);
        var wrapper = new LanguageServerWrapper(myFixture.getProject(), definition);
        Disposer.register(getTestRootDisposable(), wrapper);
        var clientFeatures = wrapper.getClientFeatures();
        assertInstanceOf(clientFeatures, UserDefinedClientFeatures.class);
        assertFalse("it waits by default", clientFeatures.canStartServerWhileIndexing());

        Objects.requireNonNull(definition.getLanguageServerClientConfiguration()).startWhileIndexing = true;

        assertTrue(clientFeatures.canStartServerWhileIndexing());
        assertFalse("the one of a plugin waits", new LSPClientFeatures().canStartServerWhileIndexing());
    }

    private @NotNull ProjectIndexingManager manager() {
        return ProjectIndexingManager.getInstance(myFixture.getProject());
    }

    /**
     * Selects the tab of a new file while the project indexes, and waits until LSP4IJ has asked for its language
     * servers.
     */
    private void selectWhileIndexing(@NotNull String fileName) throws ReflectiveOperationException {
        var file = myFixture.addFileToProject(fileName, "const value=1;");
        // IntelliJ can index the new file, and the end of that would end the indexing of the test
        waitUntilIndexingEnds(myFixture.getProject());
        // ProjectIndexingManager.waitForIndexingAll() gives the future of the current wait until it is done: the test
        // ends the wait of the selection itself, rather than a poll
        var current = ProjectIndexingManager.class.getDeclaredField("waitForIndexingAllFuture");
        current.setAccessible(true);
        indexed = new CompletableFuture<>();
        current.set(null, indexed);
        manager().setIndexing(true);
        FileEditorManager.getInstance(myFixture.getProject()).openFile(file.getVirtualFile(), true);
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
    }

    /**
     * Ends the indexing, and waits until LSP4IJ has asked for the language servers which waited for it.
     */
    private void endIndexing() {
        manager().setIndexing(false);
        indexed.complete(null);
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
    }

    private static boolean isOpen(@NotNull MockLanguageServer server) {
        return server.getTextDocumentService().getOpenCloseNotifications().stream()
                .anyMatch(notification -> notification.open()
                        && notification.uri().getPath().endsWith("/both.ts"));
    }

    private static void waitForDidOpen(@NotNull String fileName) {
        PlatformTestUtil.waitWithEventsDispatching(fileName + " must be opened",
                () -> MockLanguageServer.INSTANCE.getNotifications().contains("didOpen:" + fileName), TIMEOUT_SECONDS);
    }
}
