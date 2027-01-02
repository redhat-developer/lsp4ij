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
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.indexing.ProjectIndexingManager;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedClientFeatures;
import org.jetbrains.annotations.NotNull;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tests which language servers start for the selected file while IntelliJ indexes, and what the LSP console says of
 * those which wait (#3071).
 */
public class ServerStartWhileIndexingTest extends LSPCodeInsightFixtureTestCase {

    private static final int TIMEOUT_SECONDS = 30;

    private volatile boolean startsWhileIndexing;
    private boolean codeVisionEnabled;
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
            manager().setIndexing(false);
            CodeVisionSettings.getInstance().setCodeVisionEnabled(codeVisionEnabled);
        } finally {
            super.tearDown();
        }
    }

    public void testAServerWhichNeedsNoIndexStartsWhileIndexing() {
        startsWhileIndexing = true;
        manager().setIndexing(true);

        open("early.ts");

        waitForDidOpen("early.ts");
        assertTrue("the indexing must not have ended", ProjectIndexingManager.isIndexingAll());
        assertFalse(manager().isWaitingServer(serverDefinition.getId()));

        manager().setIndexing(false);
        var indexed = ProjectIndexingManager.waitForIndexingAll();
        PlatformTestUtil.waitWithEventsDispatching("the wait must end", indexed::isDone, TIMEOUT_SECONDS);
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        // A second didOpen of the file would be sent before that of a later one
        open("later.ts");
        waitForDidOpen("later.ts");
        assertEquals("the end of the indexing must not open the file again", 1,
                Collections.frequency(MockLanguageServer.INSTANCE.getNotifications(), "didOpen:early.ts"));
    }

    public void testAServerWhichCanNeedTheIndexesWaitsAndTheConsoleSaysSo() {
        Set<String> told = ConcurrentHashMap.newKeySet();
        myFixture.getProject().getMessageBus().connect(getTestRootDisposable())
                .subscribe(ProjectIndexingManager.WaitingServersListener.TOPIC, told::addAll);
        var node = new LanguageServerTreeNode(serverDefinition, myFixture.getProject());
        assertNull(node.getStatusBadge(myFixture.getProject()));
        manager().setIndexing(true);

        open("waiting.ts");

        PlatformTestUtil.waitWithEventsDispatching("the language server must wait",
                () -> manager().isWaitingServer(serverDefinition.getId()), TIMEOUT_SECONDS);
        assertEquals(Set.of(serverDefinition.getId()), new HashSet<>(told));
        assertEmpty(LanguageServiceAccessor.getInstance(myFixture.getProject()).getStartedServers());
        String waiting = LanguageServerBundle.message("lsp.console.waiting.for.indexing");
        assertEquals("[" + waiting + "]", node.getStatusBadge(myFixture.getProject()));
        assertEquals(waiting, LanguageServerInfo.of(node).state());

        told.clear();
        manager().setIndexing(false);

        assertEquals(Set.of(serverDefinition.getId()), new HashSet<>(told));
        assertNull(node.getStatusBadge(myFixture.getProject()));
        assertNull(LanguageServerInfo.of(node).state());
        waitForDidOpen("waiting.ts");
    }

    public void testAServerAddedAsTheIndexingEndsDoesNotWait() {
        manager().addWaitingServers(Set.of(serverDefinition.getId()));

        assertFalse(manager().isWaitingServer(serverDefinition.getId()));
    }

    public void testAUserDefinedServerNeedsNoIndex() {
        assertTrue(new UserDefinedClientFeatures().canStartServerWhileIndexing());
        assertFalse(new LSPClientFeatures().canStartServerWhileIndexing());
    }

    private @NotNull ProjectIndexingManager manager() {
        return ProjectIndexingManager.getInstance(myFixture.getProject());
    }

    private void open(@NotNull String fileName) {
        var file = myFixture.addFileToProject(fileName, "const value=1;");
        FileEditorManager.getInstance(myFixture.getProject()).openFile(file.getVirtualFile(), true);
    }

    private static void waitForDidOpen(@NotNull String fileName) {
        PlatformTestUtil.waitWithEventsDispatching(fileName + " must be opened",
                () -> MockLanguageServer.INSTANCE.getNotifications().contains("didOpen:" + fileName), TIMEOUT_SECONDS);
    }
}
