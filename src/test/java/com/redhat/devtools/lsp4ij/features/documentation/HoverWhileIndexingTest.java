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
package com.redhat.devtools.lsp4ij.features.documentation;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.IndexNotReadyException;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.DumbModeTestUtils;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.features.LSPHoverFeature;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.mock.MockTextDocumentService;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedHoverFeature;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.eclipse.lsp4j.Hover;
import org.eclipse.lsp4j.HoverParams;
import org.eclipse.lsp4j.MarkupContent;
import org.eclipse.lsp4j.MarkupKind;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/**
 * A language server which runs already, and needs nothing of the IDE to answer, gives its hover also while IntelliJ
 * indexes: a user-defined one, and one whose plugin says so (#867).
 */
public class HoverWhileIndexingTest extends LSPCodeInsightFixtureTestCase {

    private static final String FIRST = "The documentation of the first language server";
    private static final String SECOND = "The documentation of the second language server";

    // Which files the hover of the language server of the fixture is enabled for while the IDE indexes
    private Predicate<PsiFile> enabledWhileIndexing = file -> false;

    public HoverWhileIndexingTest() {
        super("*.foo", "*.first");
    }

    @Override
    protected @NotNull MockLanguageServerDefinition createServerDefinition(boolean clientConfigurable) {
        return new MockLanguageServerDefinition(clientConfigurable, true) {
            @Override
            public @NotNull LSPClientFeatures createClientFeatures() {
                return super.createClientFeatures().setHoverFeature(new LSPHoverFeature() {
                    @Override
                    public boolean isEnabledWhileIndexing(@NotNull PsiFile file) {
                        return enabledWhileIndexing.test(file);
                    }
                });
            }
        };
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        MockLanguageServer.reset();
        MockLanguageServer.INSTANCE.setTextDocumentService(answering(FIRST));
    }

    public void testByDefaultOnlyAUserDefinedLanguageServerIsAsked() {
        var file = open("test.foo");

        assertFalse(new LSPHoverFeature().isEnabledWhileIndexing(file));
        assertTrue(new UserDefinedHoverFeature().isEnabledWhileIndexing(file));
        assertInstanceOf(new MockLanguageServerDefinition(true, false).createClientFeatures().getHoverFeature(),
                UserDefinedHoverFeature.class);
    }

    public void testALanguageServerWhichNeedsNoIndexGivesItsHover() {
        enabledWhileIndexing = file -> true;
        var file = open("test.foo");

        whileIndexing(() -> assertHovers(file, FIRST));
    }

    public void testAnotherLanguageServerGivesItOnceTheIdeHasIndexed() {
        var file = open("test.foo");

        whileIndexing(() -> assertHovers(file));
        assertHovers(file, FIRST);
    }

    public void testAPluginWhichNeedsAnIndexToTellGivesNoHover() {
        var project = myFixture.getProject();
        enabledWhileIndexing = file -> {
            if (DumbService.isDumb(project)) {
                throw IndexNotReadyException.create();
            }
            return true;
        };
        var file = open("test.foo");

        whileIndexing(() -> assertHovers(file));
        assertHovers(file, FIRST);
    }

    public void testTheHoverOfSomeLanguageServersIsNotKeptOnceTheIdeHasIndexed() {
        enabledWhileIndexing = file -> true;
        withASecondLanguageServer(false, () -> {
            var file = myFixture.configureByText("test.foo", "a word");
            assertSize(2, awaitLanguageServers(file));

            whileIndexing(() -> assertHovers(file, FIRST));
            assertHovers(file, FIRST, SECOND);
            // Nor is the one of all of them while the IDE indexes
            whileIndexing(() -> assertHovers(file, FIRST));
        });
    }

    public void testALanguageServerWhichDoesNotRunIsNotStarted() {
        enabledWhileIndexing = file -> true;
        // No editor shows it, so nothing but its hover can start its language servers
        var file = myFixture.addFileToProject("test.foo", "a word");
        withASecondLanguageServer(true, () -> {
            whileIndexing(() -> assertHovers(file));
            assertEmpty(runningServers());

            open("other.first");
            whileIndexing(() -> assertHovers(file, FIRST));
            assertSize(1, runningServers());

            assertHovers(file, FIRST, SECOND);
        });
    }

    private @NotNull List<String> runningServers() {
        return LanguageServiceAccessor.getInstance(myFixture.getProject()).getStartedServers().stream()
                .filter(server -> server.getServerStatus() != ServerStatus.none)
                .map(server -> server.getServerDefinition().getId())
                .toList();
    }

    private @NotNull PsiFile open(@NotNull String fileName) {
        var file = myFixture.configureByText(fileName, "a word");
        assertOneElement(awaitLanguageServers(file));
        return file;
    }

    /**
     * Runs the given test with a second language server of the same files.
     */
    private void withASecondLanguageServer(boolean userDefined, @NotNull Runnable test) {
        var project = myFixture.getProject();
        var definition = new MockLanguageServerDefinition("second", false) {
            @Override
            public @NotNull LSPClientFeatures createClientFeatures() {
                return super.createClientFeatures()
                        .setHoverFeature(userDefined ? new UserDefinedHoverFeature() : new LSPHoverFeature());
            }
        };
        definition.getServer().setTextDocumentService(answering(SECOND));
        var registry = LanguageServersRegistry.getInstance();
        registry.addServerDefinition(project, definition,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.foo"), null)));
        try {
            test.run();
        } finally {
            registry.removeServerDefinition(project, definition);
        }
    }

    private void whileIndexing(@NotNull Runnable test) {
        DumbModeTestUtils.runInDumbModeSynchronously(myFixture.getProject(), test::run);
    }

    /**
     * Asserts that the hover of the last word has the given documentations, asked for on a pooled thread in a read
     * action, as IntelliJ does.
     */
    private static void assertHovers(@NotNull PsiFile file, String @NotNull ... documentations) {
        var request = ApplicationManager.getApplication().executeOnPooledThread(() -> ReadAction.compute(() ->
                new LSPDocumentationTargetProvider().getHoverTargets(file, file.getTextLength() - 1).stream()
                        .map(LSPDocumentationTarget::getHtml)
                        .toList()));
        List<String> hovers;
        try {
            hovers = request.get(IN_MEMORY_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new AssertionError("no hover", e);
        }
        assertEquals(hovers.toString(), documentations.length, hovers.size());
        for (var documentation : documentations) {
            assertTrue(hovers.toString(), hovers.stream().anyMatch(html -> html.contains(documentation)));
        }
    }

    private static @NotNull MockTextDocumentService answering(@NotNull String documentation) {
        return new MockTextDocumentService(CompletableFuture::completedFuture) {
            @Override
            public CompletableFuture<Hover> hover(HoverParams params) {
                // With code, whose colors must need no index either
                return CompletableFuture.completedFuture(new Hover(new MarkupContent(MarkupKind.MARKDOWN,
                        documentation + "\n\n```java\nclass Foo {}\n```")));
            }
        };
    }
}
