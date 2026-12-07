/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.semanticTokens.viewProvider;

import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.fixtures.LSPSemanticTokensFileViewProviderFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.eclipse.lsp4j.Hover;
import org.eclipse.lsp4j.MarkupContent;
import org.eclipse.lsp4j.MarkupKind;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.stream.Stream;

/**
 * Tests the text which {@link LSPSemanticTokenDocumentationProvider} gives to the Ctrl+hover hint. The hint passes it
 * to {@link UIUtil#getHtmlBody(String)}, so the tests check the result of that method as well.
 */
public class LSPSemanticTokenDocumentationProviderTest extends LSPSemanticTokensFileViewProviderFixtureTestCase {

    private static final String TEST_FILE_NAME = "test.ts";

    // language=typescript
    private static final String TEST_FILE_BODY = """
            function foo() {}
            """;

    // language=json
    private static final String MOCK_SEMANTIC_TOKENS_PROVIDER_JSON = """
            {
              "legend": {
                "tokenTypes": ["function"],
                "tokenModifiers": ["declaration"]
              },
              "full": true
            }
            """;

    // language=json
    private static final String MOCK_SEMANTIC_TOKENS_JSON = """
            {
              "data": [0, 9, 3, 0, 1]
            }
            """;

    // language=markdown
    private static final String MARKDOWN_WITH_TABLE = """
            ### Arguments

            | Name | Default |
            | :--- | :--- |
            | `user` | |
            | `password` | `secret` |

            Opens the shop and logs in as the given user.
            """;

    private MockLanguageServerDefinition secondServer;

    public LSPSemanticTokenDocumentationProviderTest() {
        super("*.ts", "typescript");
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            if (secondServer != null) {
                secondServer.getServer().waitBeforeTearDown();
                LanguageServersRegistry.getInstance().removeServerDefinition(myFixture.getProject(), secondServer);
            }
        } finally {
            super.tearDown();
        }
    }

    public void testMarkdownIsPutIntoAnHtmlElement() {
        PsiFile file = openFile();

        String hintText = getHintText(file, new Hover(new MarkupContent(MarkupKind.MARKDOWN, MARKDOWN_WITH_TABLE)));

        assertTrue(hintText, hintText.startsWith("<html>"));
        assertTrue(hintText, hintText.endsWith("</html>"));
        String body = UIUtil.getHtmlBody(hintText);
        assertFalse(body, body.contains("<br>"));
        assertTrue(body, body.contains("<table>"));
        assertTrue(body, body.contains("Opens the shop"));
    }

    public void testSeveralMarkdownContentsAreInOneHtmlElement() {
        PsiFile file = openFile();

        String hintText = getHintText(file, new Hover(List.of(Either.forLeft("First."), Either.forLeft("Second."))));

        assertEquals(hintText, 1, StringUtil.getOccurrenceCount(hintText, "<html>"));
        String body = UIUtil.getHtmlBody(hintText);
        assertFalse(body, body.contains("<br>"));
        assertTrue(body, body.contains("First."));
        assertTrue(body, body.contains("Second."));
    }

    public void testPlainTextKeepsItsLineBreaks() {
        PsiFile file = openFile();

        String hintText = getHintText(file, new Hover(new MarkupContent(MarkupKind.PLAINTEXT, "First line\nSecond line")));

        assertEquals("First line<br>Second line", UIUtil.getHtmlBody(hintText));
    }

    public void testMarkdownAndPlainTextOfTwoLanguageServers() {
        PsiFile file = openFile();
        addSecondServer(file, new Hover(new MarkupContent(MarkupKind.PLAINTEXT, "First line\nSecond line")));

        String hintText = getHintText(file, new Hover(new MarkupContent(MarkupKind.MARKDOWN, MARKDOWN_WITH_TABLE)));

        String body = UIUtil.getHtmlBody(hintText);
        assertTrue(body, body.contains("First line<br>Second line"));
        assertEquals(body, 1, StringUtil.getOccurrenceCount(body, "<br>"));
        assertTrue(body, body.contains("<table>"));
        assertEquals(body, 1, StringUtil.getOccurrenceCount(body, "<hr />"));
    }

    public void testPlainTextOfTwoLanguageServers() {
        PsiFile file = openFile();
        addSecondServer(file, new Hover(new MarkupContent(MarkupKind.PLAINTEXT, "Third line\nFourth line")));

        String hintText = getHintText(file, new Hover(new MarkupContent(MarkupKind.PLAINTEXT, "First line\nSecond line")));

        String body = UIUtil.getHtmlBody(hintText);
        assertTrue(body, body.contains("First line<br>Second line"));
        assertTrue(body, body.contains("Third line<br>Fourth line"));
        assertEquals(body, 1, StringUtil.getOccurrenceCount(body, "<hr />"));
    }

    public void testTheHoverAtTheSameOffsetAfterALanguageServerIsAddedHasItsHoverToo() {
        PsiFile file = openFile();
        var hover = new Hover(new MarkupContent(MarkupKind.PLAINTEXT, "First line\nSecond line"));
        String before = UIUtil.getHtmlBody(getHintText(file, hover));
        assertFalse(before, before.contains("Third line"));

        // The hover of the file at the same offset, unchanged, isn't given again once a language server is added (#2207)
        addSecondServer(file, new Hover(new MarkupContent(MarkupKind.PLAINTEXT, "Third line\nFourth line")));

        String body = UIUtil.getHtmlBody(getHintText(file, hover));
        assertTrue(body, body.contains("First line<br>Second line"));
        assertTrue(body, body.contains("Third line<br>Fourth line"));
    }

    public void testTheHoverOfALanguageServerWhenTheOtherOneCannotStart() {
        PsiFile file = openFile();
        addSecondServerWhichCannotStart();

        String hintText = getHintText(file, new Hover(new MarkupContent(MarkupKind.PLAINTEXT, "First line\nSecond line")));

        assertEquals("First line<br>Second line", UIUtil.getHtmlBody(hintText));
    }

    /**
     * Adds a second language server for the open file, which answers with the given hover, and waits until it has
     * started and has the file. Its start runs in the background: a hover asked before gets only the hover of the first
     * language server.
     */
    private void addSecondServer(@NotNull PsiFile file, @NotNull Hover hover) {
        secondServer = new MockLanguageServerDefinition("second-server", false);
        secondServer.getServer().setHover(hover);
        registerSecondServer();
        // As a feature of the file asks for its language servers, which starts the second one for it
        LanguageServiceAccessor.getInstance(file.getProject()).getLanguageServers(file, null, null);
        PlatformTestUtil.waitWithEventsDispatching(() -> "the second language server must start and have the file open: "
                        + describeTheSecondServer(file), () -> theSecondServerHas(file), SERVER_START_TIMEOUT_SECONDS);
    }

    private boolean theSecondServerHas(@NotNull PsiFile file) {
        return secondServerInstances().anyMatch(server -> server.getServerStatus() == ServerStatus.started
                && server.isConnectedTo(server.toUri(file.getVirtualFile())));
    }

    private @NotNull String describeTheSecondServer(@NotNull PsiFile file) {
        var states = secondServerInstances()
                .map(server -> server.getServerStatus() + (server.isConnectedTo(server.toUri(file.getVirtualFile()))
                        ? ", with the file" : ", without the file"))
                .toList();
        return states.isEmpty() ? "it has no instance" : String.join("; ", states);
    }

    private @NotNull Stream<LanguageServerWrapper> secondServerInstances() {
        return LanguageServiceAccessor.getInstance(myFixture.getProject()).getStartedServers().stream()
                .filter(server -> server.getServerDefinition() == secondServer);
    }

    /**
     * Adds a second language server, which fails its initialize, and so cannot start.
     */
    private void addSecondServerWhichCannotStart() {
        secondServer = new MockLanguageServerDefinition("second-server", false);
        // Before it is registered, which starts it for the open file
        secondServer.getServer().holdInitialize().completeExceptionally(new ResponseErrorException(
                new ResponseError(ResponseErrorCode.InternalError, "The language server cannot start", null)));
        registerSecondServer();
    }

    private void registerSecondServer() {
        LanguageServersRegistry.getInstance().addServerDefinition(myFixture.getProject(), secondServer,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.ts"), "typescript")));
    }

    private @NotNull PsiFile openFile() {
        return initialize(TEST_FILE_NAME, TEST_FILE_BODY, MOCK_SEMANTIC_TOKENS_PROVIDER_JSON, MOCK_SEMANTIC_TOKENS_JSON, true);
    }

    private static @NotNull String getHintText(@NotNull PsiFile file, @NotNull Hover hover) {
        // No hover is asked for while the IDE indexes, as after the registration of a language server
        waitUntilIndexingEnds(file.getProject());
        MockLanguageServer.INSTANCE.setHover(hover);
        PsiElement element = file.findElementAt(TEST_FILE_BODY.indexOf("foo"));
        assertInstanceOf(element, LSPSemanticTokenPsiElement.class);
        String hintText = new LSPSemanticTokenDocumentationProvider().getQuickNavigateInfo(element, element);
        assertNotNull(hintText);
        return hintText;
    }
}
