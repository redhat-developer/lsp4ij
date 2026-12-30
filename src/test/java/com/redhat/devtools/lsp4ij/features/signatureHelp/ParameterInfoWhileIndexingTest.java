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
package com.redhat.devtools.lsp4ij.features.signatureHelp;

import com.intellij.psi.PsiFile;
import com.intellij.testFramework.DumbModeTestUtils;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.utils.parameterInfo.MockCreateParameterInfoContext;
import com.intellij.testFramework.utils.parameterInfo.MockUpdateParameterInfoContext;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.features.LSPSignatureHelpFeature;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.mock.MockTextDocumentService;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedSignatureHelpFeature;
import org.eclipse.lsp4j.SignatureHelp;
import org.eclipse.lsp4j.SignatureHelpParams;
import org.eclipse.lsp4j.SignatureInformation;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Parameter Info asks a language server which needs no index also while IntelliJ indexes (#867).
 */
public class ParameterInfoWhileIndexingTest extends LSPCodeInsightFixtureTestCase {

    private static final int BOUND_SECONDS = 30;

    private final AtomicInteger requests = new AtomicInteger();
    private volatile boolean enabledWhileIndexing;
    private volatile boolean enabled = true;

    public ParameterInfoWhileIndexingTest() {
        super("*.foo");
    }

    @Override
    protected @NotNull MockLanguageServerDefinition createServerDefinition(boolean clientConfigurable) {
        return new MockLanguageServerDefinition(clientConfigurable, true) {
            @Override
            public @NotNull LSPClientFeatures createClientFeatures() {
                return super.createClientFeatures().setSignatureHelpFeature(new LSPSignatureHelpFeature() {
                    @Override
                    public boolean isEnabledWhileIndexing(@NotNull PsiFile file) {
                        return enabledWhileIndexing;
                    }

                    @Override
                    public boolean isEnabled(@NotNull PsiFile file) {
                        return enabled;
                    }
                });
            }
        };
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        MockLanguageServer.reset();
        MockLanguageServer.INSTANCE.setTextDocumentService(
                new MockTextDocumentService(CompletableFuture::completedFuture) {
                    @Override
                    public CompletableFuture<SignatureHelp> signatureHelp(SignatureHelpParams params) {
                        requests.incrementAndGet();
                        return CompletableFuture.completedFuture(
                                new SignatureHelp(List.of(new SignatureInformation("greet(name)")), 0, 0));
                    }
                });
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
        var file = open();

        assertFalse(new LSPSignatureHelpFeature().isEnabledWhileIndexing(file));
        assertTrue(new UserDefinedSignatureHelpFeature().isEnabledWhileIndexing(file));
        assertInstanceOf(new MockLanguageServerDefinition(true, false).createClientFeatures().getSignatureHelpFeature(),
                UserDefinedSignatureHelpFeature.class);
    }

    public void testTheActionAsksALanguageServerWhichNeedsNoIndex() {
        enabledWhileIndexing = true;
        open();

        whileIndexing(() -> {
            myFixture.performEditorAction("ParameterInfo");
            PlatformTestUtil.waitWithEventsDispatching("the language server is asked", () -> requests.get() > 0,
                    BOUND_SECONDS);
        });
    }

    public void testTheSignaturesShowWhileTheIdeIndexes() {
        enabledWhileIndexing = true;
        var file = open();

        whileIndexing(() -> {
            var context = new MockCreateParameterInfoContext(myFixture.getEditor(), file);
            var handler = new LSPParameterInfoHandler();
            var element = handler.findElementForParameterInfo(context);
            assertNotNull(element);
            handler.showParameterInfo(element, context);
            PlatformTestUtil.waitWithEventsDispatching("the signatures show", () -> context.getItemsToShow() != null,
                    BOUND_SECONDS);
            assertEquals("greet(name)", ((SignatureInformation) context.getItemsToShow()[0]).getLabel());
        });
    }

    public void testAnotherLanguageServerIsAskedOnceTheIdeHasIndexed() {
        assertNotAskedWhileIndexing();
    }

    public void testASignatureHelpWhichIsTurnedOffStaysOff() {
        enabledWhileIndexing = true;
        enabled = false;
        assertNotAskedWhileIndexing();
    }

    private void assertNotAskedWhileIndexing() {
        var file = open();

        whileIndexing(() -> {
            assertNull(findElement(file));
            // A popup which was open when the indexing started closes
            assertNull(new LSPParameterInfoHandler().findElementForUpdatingParameterInfo(
                    new MockUpdateParameterInfoContext(myFixture.getEditor(), file)));
        });
        assertEquals(0, requests.get());
        assertNotNull(findElement(file));
    }

    private LSPSignatureHelperPsiElement findElement(@NotNull PsiFile file) {
        return new LSPParameterInfoHandler().findElementForParameterInfo(
                new MockCreateParameterInfoContext(myFixture.getEditor(), file));
    }

    private @NotNull PsiFile open() {
        var file = myFixture.configureByText("test.foo", "greet(<caret>)");
        assertSize(1, awaitLanguageServers(file));
        return file;
    }

    private void whileIndexing(@NotNull Runnable test) {
        DumbModeTestUtils.runInDumbModeSynchronously(myFixture.getProject(), test::run);
    }
}
