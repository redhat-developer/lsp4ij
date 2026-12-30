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
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.psi.util.PsiModificationTracker;
import com.intellij.testFramework.DumbModeTestUtils;
import com.redhat.devtools.lsp4ij.DocumentMatcher;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.features.LSPHoverFeature;
import com.redhat.devtools.lsp4ij.client.indexing.ProjectIndexingStrategyBase;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.fixtures.LSPHoverFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.mock.MockTextDocumentService;
import com.redhat.devtools.lsp4ij.server.definition.ServerFileNamePatternMapping;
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
import java.util.function.Supplier;

/**
 * A language server which runs already, and needs nothing of the IDE to answer, gives its hover also while IntelliJ
 * indexes: a user-defined one, and one whose plugin says so (#867).
 */
public class HoverWhileIndexingTest extends LSPCodeInsightFixtureTestCase {

    private static final String FIRST = "The documentation of the first language server";
    private static final String SECOND = "The documentation of the second language server";

    // What the hover feature of the language server of the fixture says
    private final HoverSettings settings = new HoverSettings();

    public HoverWhileIndexingTest() {
        super("*.foo", "*.first");
    }

    @Override
    protected @NotNull MockLanguageServerDefinition createServerDefinition(boolean clientConfigurable) {
        return new MockLanguageServerDefinition(clientConfigurable, true) {
            @Override
            public @NotNull LSPClientFeatures createClientFeatures() {
                return super.createClientFeatures().setHoverFeature(new HoverFeature(settings));
            }
        };
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        MockLanguageServer.reset();
        MockLanguageServer.INSTANCE.setTextDocumentService(answering(FIRST));
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            super.tearDown();
        } finally {
            // The next test class of the JVM must not get the hover of this one
            MockLanguageServer.reset();
        }
    }

    public void testByDefaultOnlyAUserDefinedLanguageServerIsAsked() {
        var file = open("test.foo");

        assertFalse(new LSPHoverFeature().isEnabledWhileIndexing(file));
        assertTrue(new UserDefinedHoverFeature().isEnabledWhileIndexing(file));
        assertInstanceOf(new MockLanguageServerDefinition(true, false).createClientFeatures().getHoverFeature(),
                UserDefinedHoverFeature.class);
    }

    public void testALanguageServerWhichNeedsNoIndexGivesItsHover() {
        settings.enabledWhileIndexing = file -> true;
        var file = open("test.foo");

        whileIndexing(() -> assertHovers(file, FIRST));
    }

    public void testAnotherLanguageServerGivesItOnceTheIdeHasIndexed() {
        var file = open("test.foo");

        whileIndexing(() -> assertHovers(file));
        assertHoversOnceIndexed(file, FIRST);
    }

    public void testTheHoverOfSomeLanguageServersIsNotKeptOnceTheIdeHasIndexed() {
        settings.enabledWhileIndexing = file -> true;
        withASecondLanguageServer(LSPHoverFeature::new, () -> {
            var file = open("test.foo", 2);

            whileIndexing(() -> assertHovers(file, FIRST));
            assertHoversOnceIndexed(file, FIRST, SECOND);
            // Nor is the one of all of them while the IDE indexes
            whileIndexing(() -> assertHovers(file, FIRST));
        });
    }

    /**
     * IntelliJ can scan the files of a project without the dumb mode, which doesn't change the modification count of
     * the project, as the indexing of another project doesn't.
     */
    public void testTheHoverOfSomeLanguageServersIsNotKeptOnceTheIdeHasScannedTheFiles() {
        settings.enabledWhileIndexing = file -> true;
        withASecondLanguageServer(LSPHoverFeature::new, () -> {
            var project = myFixture.getProject();
            // No editor shows it, so the end of the scanning refreshes nothing of it
            var file = myFixture.addFileToProject("test.foo", "a word");
            open("shown.foo", 2);
            assertHoversOnceIndexed(file, FIRST, SECOND);
            long modificationCount = PsiModificationTracker.getInstance(project).getModificationCount();
            var scanning = new Scanning(project);

            scanning.start();
            try {
                assertFalse(DumbService.isDumb(project));
                assertHovers(file, FIRST);
            } finally {
                scanning.finish();
            }
            assertHovers(file, FIRST, SECOND);
            assertEquals("the modification count must not be what ends the hover of the scanning", modificationCount,
                    PsiModificationTracker.getInstance(project).getModificationCount());
        });
    }

    public void testALanguageServerWhichDoesNotRunIsNotStarted() {
        settings.enabledWhileIndexing = file -> true;
        // No editor shows it, so nothing but its hover can start its language servers
        var file = myFixture.addFileToProject("test.foo", "a word");
        withASecondLanguageServer(UserDefinedHoverFeature::new, () -> {
            whileIndexing(() -> assertHovers(file));
            assertEmpty(runningServers());

            open("other.first");
            whileIndexing(() -> assertHovers(file, FIRST));
            assertSize(1, runningServers());

            assertHoversOnceIndexed(file, FIRST, SECOND);
            // Both run now
            whileIndexing(() -> assertHovers(file, FIRST, SECOND));
        });
    }

    public void testAHoverWhichIsTurnedOffStaysOff() {
        settings.enabledWhileIndexing = file -> true;
        settings.enabled = file -> false;
        withASecondLanguageServer(UserDefinedHoverFeature::new, () -> {
            var file = open("test.foo", 2);

            whileIndexing(() -> assertHovers(file, SECOND));
            assertHoversOnceIndexed(file, SECOND);
        });
    }

    public void testAPluginWhichNeedsAnIndexToTellLeavesTheHoverToTheLanguageServerStartedAfterItsOwn() {
        settings.enabledWhileIndexing = this::needsAnIndex;
        assertThatOnlyTheOtherAnswersWhileIndexing(UserDefinedHoverFeature::new, SECOND);
    }

    public void testAPluginWhichNeedsAnIndexToTellLeavesTheHoverToTheLanguageServerStartedBeforeItsOwn() {
        settings.enabledWhileIndexing = file -> true;
        var second = new HoverSettings();
        second.enabledWhileIndexing = this::needsAnIndex;
        assertThatOnlyTheOtherAnswersWhileIndexing(() -> new HoverFeature(second), FIRST);
    }

    public void testAPluginWhoseHoverNeedsAnIndexToTellWhetherItIsEnabledLeavesItToTheOtherLanguageServer() {
        settings.enabledWhileIndexing = file -> true;
        settings.enabled = this::needsAnIndex;
        assertThatOnlyTheOtherAnswersWhileIndexing(UserDefinedHoverFeature::new, SECOND);
    }

    /**
     * Without a wait for the indexes: this test would end only once the IDE has indexed, which waits for the test.
     */
    public void testAHoverDoesNotWaitForAMatcherWhichWaitsForTheIndexes() {
        settings.enabledWhileIndexing = file -> true;
        var project = myFixture.getProject();
        var definition = new MockLanguageServerDefinition("matched-later", false);
        var registry = LanguageServersRegistry.getInstance();
        registry.addServerDefinition(project, definition, List.of());
        registry.registerAssociation(definition, new ServerFileNamePatternMapping(List.of("*.foo"), definition.getId(),
                null, new MatcherWhichNeedsTheIndexes()));
        try {
            var file = open("test.foo");

            whileIndexing(() -> assertHovers(file));
            assertHoversOnceIndexed(file, FIRST);
        } finally {
            registry.removeServerDefinition(project, definition);
        }
    }

    private void assertThatOnlyTheOtherAnswersWhileIndexing(@NotNull Supplier<LSPHoverFeature> second,
                                                            @NotNull String documentation) {
        // The language server of the fixture starts first
        assertHoversOnceIndexed(open("other.first"), FIRST);
        withASecondLanguageServer(second, () -> {
            var file = open("test.foo", 2);

            whileIndexing(() -> assertHovers(file, documentation));
            assertHoversOnceIndexed(file, FIRST, SECOND);
        });
    }

    private boolean needsAnIndex(@NotNull PsiFile file) {
        if (DumbService.isDumb(file.getProject())) {
            throw IndexNotReadyException.create();
        }
        return true;
    }

    private @NotNull List<String> runningServers() {
        return LanguageServiceAccessor.getInstance(myFixture.getProject()).getStartedServers().stream()
                .filter(server -> server.getServerStatus() != ServerStatus.none)
                .map(server -> server.getServerDefinition().getId())
                .toList();
    }

    private @NotNull PsiFile open(@NotNull String fileName) {
        return open(fileName, 1);
    }

    private @NotNull PsiFile open(@NotNull String fileName, int servers) {
        var file = myFixture.configureByText(fileName, "a word");
        assertSize(servers, awaitLanguageServers(file));
        return file;
    }

    /**
     * Runs the given test with a second language server of the same files, with a new hover feature for each of its
     * client features, as LSP4IJ creates some only to ask them.
     */
    private void withASecondLanguageServer(@NotNull Supplier<LSPHoverFeature> hoverFeature, @NotNull Runnable test) {
        var project = myFixture.getProject();
        var definition = new MockLanguageServerDefinition("second", false) {
            @Override
            public @NotNull LSPClientFeatures createClientFeatures() {
                return super.createClientFeatures().setHoverFeature(hoverFeature.get());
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
     * Asserts the hover as {@link #assertHovers} does, once the IDE indexes no project: a slow machine may still index
     * the files of the test.
     */
    private static void assertHoversOnceIndexed(@NotNull PsiFile file, String @NotNull ... documentations) {
        waitUntilIndexingEnds(file.getProject());
        assertHovers(file, documentations);
    }

    /**
     * Asserts that the hover of the last word has the given documentations, with their code, asked for on a pooled
     * thread in a read action, as IntelliJ does.
     */
    private static void assertHovers(@NotNull PsiFile file, String @NotNull ... documentations) {
        var request = ApplicationManager.getApplication().executeOnPooledThread(() -> ReadAction.compute(() ->
                LSPHoverFixtureTestCase.getLSPHoverHtml(new LSPDocumentationTargetProvider()
                        .documentationTargets(file, file.getTextLength() - 1))));
        String hovers;
        try {
            // It can start a language server. A reply which is awaited gives one documentation for all of them
            hovers = String.join("\n", request.get(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS));
        } catch (Exception e) {
            request.cancel(true);
            throw new AssertionError("no hover", e);
        }
        var expected = List.of(documentations);
        for (var documentation : List.of(FIRST, SECOND)) {
            assertEquals(hovers, expected.contains(documentation), hovers.contains(documentation));
        }
        assertEquals(hovers, documentations.length, StringUtil.getOccurrenceCount(hovers, "Foo"));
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

    /**
     * What a hover feature says, which each test sets up.
     */
    private static final class HoverSettings {

        private volatile Predicate<PsiFile> enabledWhileIndexing = file -> false;
        private volatile Predicate<PsiFile> enabled = file -> true;
    }

    private static final class HoverFeature extends LSPHoverFeature {

        private final @NotNull HoverSettings settings;

        private HoverFeature(@NotNull HoverSettings settings) {
            this.settings = settings;
        }

        @Override
        public boolean isEnabledWhileIndexing(@NotNull PsiFile file) {
            return settings.enabledWhileIndexing.test(file);
        }

        @Override
        public boolean isEnabled(@NotNull PsiFile file) {
            return settings.enabled.test(file);
        }
    }

    /**
     * Tells LSP4IJ that IntelliJ scans the files of the project, as IntelliJ does.
     */
    private static final class Scanning extends ProjectIndexingStrategyBase {

        private final @NotNull Project project;

        private Scanning(@NotNull Project project) {
            this.project = project;
        }

        private void start() {
            onStartedScanning(project);
        }

        private void finish() {
            onFinishedScanning(project);
        }
    }

    /**
     * Matches no file, and answers only once the IDE has indexed, as an {@code AbstractDocumentMatcher} does.
     */
    private static final class MatcherWhichNeedsTheIndexes implements DocumentMatcher {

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
            var answer = new CompletableFuture<Boolean>();
            DumbService.getInstance(project).runWhenSmart(() -> answer.complete(false));
            return answer;
        }
    }
}
