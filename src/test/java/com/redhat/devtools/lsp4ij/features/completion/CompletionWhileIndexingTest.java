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
package com.redhat.devtools.lsp4ij.features.completion;

import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.DumbModeTestUtils;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.LSPFileSupport;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.features.LSPCompletionFeature;
import com.redhat.devtools.lsp4ij.client.indexing.ProjectIndexingStrategyBase;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.mock.MockTextDocumentService;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedCompletionFeature;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.CompletionList;
import org.eclipse.lsp4j.CompletionParams;
import org.eclipse.lsp4j.InsertTextFormat;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

/**
 * Completion asks a language server which needs no index also while IntelliJ indexes (#867).
 */
public class CompletionWhileIndexingTest extends LSPCodeInsightFixtureTestCase {

    private static final List<String> FIRST = List.of("greetFirst", "greetSnippet");
    private static final List<String> BOTH = List.of("greetFirst", "greetSecond", "greetSnippet");

    private volatile boolean enabledWhileIndexing;

    public CompletionWhileIndexingTest() {
        super("*.foo");
    }

    @Override
    protected @NotNull MockLanguageServerDefinition createServerDefinition(boolean clientConfigurable) {
        return new MockLanguageServerDefinition(clientConfigurable, true) {
            @Override
            public @NotNull LSPClientFeatures createClientFeatures() {
                return super.createClientFeatures().setCompletionFeature(new LSPCompletionFeature() {
                    @Override
                    public boolean isEnabledWhileIndexing(@NotNull PsiFile file) {
                        return enabledWhileIndexing;
                    }
                });
            }
        };
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        MockLanguageServer.reset();
        var snippet = new CompletionItem("greetSnippet");
        snippet.setInsertText("greet(${1:name})$0");
        snippet.setInsertTextFormat(InsertTextFormat.Snippet);
        MockLanguageServer.INSTANCE.setTextDocumentService(answering(new CompletionItem("greetFirst"), snippet));
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            super.tearDown();
        } finally {
            MockLanguageServer.reset();
        }
    }

    public void testByDefaultOnlyAUserDefinedLanguageServerIsAsked() {
        var file = open(1);

        assertFalse(new LSPCompletionFeature().isEnabledWhileIndexing(file));
        assertTrue(new UserDefinedCompletionFeature().isEnabledWhileIndexing(file));
        assertInstanceOf(new MockLanguageServerDefinition(true, false).createClientFeatures().getCompletionFeature(),
                UserDefinedCompletionFeature.class);
    }

    public void testAnItemIsInsertedWhileTheIdeIndexes() {
        enabledWhileIndexing = true;
        open(1);

        whileIndexing(() -> {
            assertEquals(FIRST, complete());
            myFixture.type("F\n");
        });
        myFixture.checkResult("greetFirst<caret>");
    }

    public void testASnippetIsInsertedWhileTheIdeIndexes() {
        enabledWhileIndexing = true;
        open(1);

        whileIndexing(() -> {
            assertEquals(FIRST, complete());
            myFixture.type("S\n");
        });
        assertEquals("greet(name)", myFixture.getEditor().getDocument().getText());
    }

    public void testAnotherLanguageServerIsAskedOnceTheIdeHasIndexed() {
        open(1);

        whileIndexing(() -> assertEquals(List.of(), complete()));
        waitUntilIndexingEnds(myFixture.getProject());
        assertEquals(FIRST, complete());
    }

    public void testTheItemsOfSomeLanguageServersAreNotKeptOnceTheIdeHasIndexed() {
        enabledWhileIndexing = true;
        withASecondLanguageServer(() -> {
            open(2);

            whileIndexing(() -> assertEquals(FIRST, complete()));
            waitUntilIndexingEnds(myFixture.getProject());
            assertEquals(BOTH, complete());
        });
    }

    /**
     * IntelliJ can scan the files of a project without the dumb mode, which doesn't change the modification count that
     * the items are kept for. Asks for them as the contributor does: the completion itself drops them as it ends.
     */
    public void testTheItemsOfSomeLanguageServersAreNotKeptOnceTheIdeHasScannedTheFiles() {
        enabledWhileIndexing = true;
        withASecondLanguageServer(() -> {
            var file = open(2);
            waitUntilIndexingEnds(myFixture.getProject());
            var scanning = new Scanning();

            scanning.start(myFixture.getProject());
            try {
                assertEquals(1, askedLanguageServers(file));
            } finally {
                scanning.finish(myFixture.getProject());
            }
            assertEquals(2, askedLanguageServers(file));
        });
    }

    private int askedLanguageServers(@NotNull PsiFile file) {
        int offset = file.getTextLength();
        var items = LSPFileSupport.getSupport(file).getCompletionSupport().getCompletions(new LSPCompletionParams(
                new TextDocumentIdentifier(), new Position(0, offset), offset, null, false));
        PlatformTestUtil.waitWithEventsDispatching("the language servers answer", items::isDone, 30);
        return items.getNow(List.of()).size();
    }

    private @NotNull List<String> complete() {
        LookupElement[] elements = myFixture.completeBasic();
        assertNotNull("more than one item, or none, keeps the text", elements);
        return Stream.of(elements).map(LookupElement::getLookupString)
                .filter(item -> item.startsWith("greet"))
                .sorted()
                .toList();
    }

    private @NotNull PsiFile open(int servers) {
        var file = myFixture.configureByText("test.foo", "greet<caret>");
        assertSize(servers, awaitLanguageServers(file));
        return file;
    }

    private void whileIndexing(@NotNull Runnable test) {
        DumbModeTestUtils.runInDumbModeSynchronously(myFixture.getProject(), test::run);
    }

    /**
     * Runs the given test with a second language server of the same files, of a plugin which says nothing of indexes.
     */
    private void withASecondLanguageServer(@NotNull Runnable test) {
        var project = myFixture.getProject();
        var definition = new MockLanguageServerDefinition("second", false);
        definition.getServer().setTextDocumentService(answering(new CompletionItem("greetSecond")));
        var registry = LanguageServersRegistry.getInstance();
        registry.addServerDefinition(project, definition,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.foo"), null)));
        try {
            test.run();
        } finally {
            registry.removeServerDefinition(project, definition);
        }
    }

    private static @NotNull MockTextDocumentService answering(CompletionItem @NotNull ... items) {
        return new MockTextDocumentService(CompletableFuture::completedFuture) {
            @Override
            public CompletableFuture<Either<List<CompletionItem>, CompletionList>> completion(CompletionParams params) {
                return CompletableFuture.completedFuture(Either.forLeft(List.of(items)));
            }
        };
    }

    /**
     * Tells LSP4IJ that IntelliJ scans the files of a project, as IntelliJ does.
     */
    private static final class Scanning extends ProjectIndexingStrategyBase {

        private void start(@NotNull Project project) {
            onStartedScanning(project);
        }

        private void finish(@NotNull Project project) {
            onFinishedScanning(project);
        }
    }
}
