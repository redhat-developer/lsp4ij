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
package com.redhat.devtools.lsp4ij.features.formatting;

import com.intellij.codeInsight.actions.ReformatCodeProcessor;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.IndexNotReadyException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.psi.codeStyle.CodeStyleManager;
import com.intellij.testFramework.DumbModeTestUtils;
import com.redhat.devtools.lsp4ij.DocumentMatcher;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.features.LSPFormattingFeature;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.mock.MockTextDocumentService;
import com.redhat.devtools.lsp4ij.server.definition.ServerFileNamePatternMapping;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.eclipse.lsp4j.DocumentFormattingParams;
import org.eclipse.lsp4j.DocumentRangeFormattingParams;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.ServerCapabilities;
import org.eclipse.lsp4j.TextEdit;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * A file is formatted by its language server also while IntelliJ indexes, as by Actions on Save for a file which is
 * saved then: the language server has the document, and needs none of the indexes of the IDE (#2914).
 */
public class FormattingWhileIndexingTest extends LSPCodeInsightFixtureTestCase {

    private static final String TEXT = "const a=1;";
    private static final String FORMATTED = "const a = 1;";

    private final EqualsFormattingService service = new EqualsFormattingService();

    public FormattingWhileIndexingTest() {
        super("*.ts");
    }

    public void testAFileIsFormatted() throws Exception {
        assertEquals(FORMATTED, reformatWhileIndexing("test.ts", false, null));
        assertEquals(1, service.formattingRequests.get());
    }

    public void testAFileOfALanguageServerWithRangeFormattingIsFormatted() throws Exception {
        assertEquals(FORMATTED, reformatWhileIndexing("test.ts", true, null));
        assertEquals(1, service.formattingRequests.get());
    }

    public void testARangeIsFormatted() throws Exception {
        assertEquals(FORMATTED, reformatWhileIndexing("test.ts", true, new TextRange(0, 9)));
        assertEquals(1, service.rangeFormattingRequests.get());
    }

    public void testAFileWhichIsSavedIsFormatted() throws Exception {
        // As Actions on Save | Reformat code runs it
        assertEquals(FORMATTED, whileIndexing("test.ts", false,
                file -> new ReformatCodeProcessor(file, false).runWithoutProgress()));
        assertEquals(1, service.formattingRequests.get());
    }

    public void testAPluginWhichNeedsAnIndexToTellRefusesTheFormat() {
        var project = myFixture.getProject();
        var definition = new MockLanguageServerDefinition("needs-an-index", false) {
            @Override
            public @NotNull LSPClientFeatures createClientFeatures() {
                return super.createClientFeatures().setFormattingFeature(new LSPFormattingFeature() {
                    @Override
                    public boolean isFormattingSupported(@NotNull PsiFile file) {
                        if (DumbService.isDumb(project)) {
                            throw IndexNotReadyException.create();
                        }
                        return true;
                    }
                });
            }
        };
        LanguageServersRegistry.getInstance().addServerDefinition(project, definition, List.of(
                ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.indexed"), "plaintext")));
        try {
            var file = myFixture.configureByText("test.indexed", TEXT);
            assertOneElement(awaitLanguageServers(file));
            var service = new LSPFormattingOnlyService();
            assertTrue(service.canFormat(file));

            DumbModeTestUtils.runInDumbModeSynchronously(project, () -> assertFalse(service.canFormat(file)));
        } finally {
            LanguageServersRegistry.getInstance().removeServerDefinition(project, definition);
        }
    }

    public void testAFormatDoesNotWaitForAMatcherWhichWaitsForTheIndexes() {
        var project = myFixture.getProject();
        var matcher = new MatcherWhichNeedsTheIndexes();
        var definition = new MockLanguageServerDefinition("matched-later", false);
        var registry = LanguageServersRegistry.getInstance();
        registry.addServerDefinition(project, definition, List.of());
        registry.registerAssociation(definition,
                new ServerFileNamePatternMapping(List.of("*.ts"), definition.getId(), null, matcher));
        try {
            MockLanguageServer.reset(() -> capabilities(false));
            var file = myFixture.configureByText("test.ts", TEXT);
            assertOneElement(awaitLanguageServers(file));
            var service = new LSPFormattingOnlyService();
            assertTrue(service.canFormat(file));

            DumbModeTestUtils.runInDumbModeSynchronously(project, () -> {
                matcher.formats = Thread.currentThread();
                assertFalse(service.canFormat(file));
                matcher.formats = null;
            });
            assertEquals("The format must not ask the matcher while the IDE indexes", 0,
                    matcher.askedByTheFormat.get());
        } finally {
            registry.removeServerDefinition(project, definition);
        }
    }

    public void testAFileWithoutALanguageServerIsNot() {
        var file = myFixture.configureByText("test.txt", TEXT);

        DumbModeTestUtils.runInDumbModeSynchronously(myFixture.getProject(), () -> {
            assertFalse(new LSPFormattingOnlyService().canFormat(file));
            assertFalse(new LSPFormattingAndRangeBothService().canFormat(file));
        });
    }

    /**
     * Formats the given file, or the given range of it, while IntelliJ indexes, and returns its text.
     */
    private @NotNull String reformatWhileIndexing(@NotNull String fileName,
                                                  boolean supportsRanges,
                                                  @Nullable TextRange range) throws Exception {
        var project = myFixture.getProject();
        return whileIndexing(fileName, supportsRanges, file -> WriteCommandAction.runWriteCommandAction(project, () -> {
            var codeStyleManager = CodeStyleManager.getInstance(project);
            if (range != null) {
                codeStyleManager.reformatText(file, range.getStartOffset(), range.getEndOffset());
            } else {
                codeStyleManager.reformat(file);
            }
        }));
    }

    /**
     * Runs the given format of the given file while IntelliJ indexes, and returns the text of the file.
     */
    private @NotNull String whileIndexing(@NotNull String fileName,
                                          boolean supportsRanges,
                                          @NotNull Consumer<PsiFile> format) throws Exception {
        MockLanguageServer.reset(() -> capabilities(supportsRanges));
        MockLanguageServer.INSTANCE.setTextDocumentService(service);
        var project = myFixture.getProject();
        var file = myFixture.configureByText(fileName, TEXT);
        assertOneElement(awaitLanguageServers(file));

        DumbModeTestUtils.runInDumbModeSynchronously(project, () -> {
            assertTrue(DumbService.isDumb(project));
            format.accept(file);
        });
        return myFixture.getEditor().getDocument().getText();
    }

    private static @NotNull ServerCapabilities capabilities(boolean supportsRanges) {
        var capabilities = new ServerCapabilities();
        capabilities.setTextDocumentSync(MockLanguageServer.defaultServerCapabilities().getTextDocumentSync());
        capabilities.setDocumentFormattingProvider(true);
        capabilities.setDocumentRangeFormattingProvider(supportsRanges);
        return capabilities;
    }

    /**
     * Matches no file, and answers only once the IDE has indexed, as an {@code AbstractDocumentMatcher} does.
     */
    private static final class MatcherWhichNeedsTheIndexes implements DocumentMatcher {

        // The thread which formats, when it does: what else looks for the language servers of the file, as a feature of
        // its editor in the background, asks the matcher too, also while the IDE indexes
        private volatile @Nullable Thread formats;
        private final AtomicInteger askedByTheFormat = new AtomicInteger();

        @Override
        public boolean match(@NotNull VirtualFile file, @NotNull Project project) {
            return false;
        }

        @Override
        public boolean shouldBeMatchedAsynchronously(@NotNull Project project) {
            return DumbService.isDumb(project);
        }

        @Override
        public @NotNull CompletableFuture<Boolean> matchAsync(@NotNull VirtualFile file, @NotNull Project project) {
            if (Thread.currentThread() == formats) {
                askedByTheFormat.incrementAndGet();
            }
            var answer = new CompletableFuture<Boolean>();
            DumbService.getInstance(project).runWhenSmart(() -> answer.complete(false));
            return answer;
        }
    }

    /**
     * Puts spaces around the '=' of TEXT, and counts the requests which it gets.
     */
    private static final class EqualsFormattingService extends MockTextDocumentService {

        private final AtomicInteger formattingRequests = new AtomicInteger();
        private final AtomicInteger rangeFormattingRequests = new AtomicInteger();

        private EqualsFormattingService() {
            super(CompletableFuture::completedFuture);
        }

        @Override
        public CompletableFuture<List<? extends TextEdit>> formatting(DocumentFormattingParams params) {
            formattingRequests.incrementAndGet();
            return edits();
        }

        @Override
        public CompletableFuture<List<? extends TextEdit>> rangeFormatting(DocumentRangeFormattingParams params) {
            rangeFormattingRequests.incrementAndGet();
            return edits();
        }

        private static CompletableFuture<List<? extends TextEdit>> edits() {
            return CompletableFuture.completedFuture(
                    List.of(new TextEdit(new Range(new Position(0, 7), new Position(0, 8)), " = ")));
        }
    }
}
