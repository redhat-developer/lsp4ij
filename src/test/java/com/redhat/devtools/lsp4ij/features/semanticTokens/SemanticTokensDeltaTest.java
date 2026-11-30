/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.semanticTokens;

import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.psi.PsiDocumentManager;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockTextDocumentService.SemanticTokensRequest;
import org.eclipse.lsp4j.SemanticTokens;
import org.eclipse.lsp4j.SemanticTokensDelta;
import org.eclipse.lsp4j.SemanticTokensEdit;
import org.eclipse.lsp4j.SemanticTokensLegend;
import org.eclipse.lsp4j.SemanticTokensServerFull;
import org.eclipse.lsp4j.SemanticTokensWithRegistrationOptions;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * <code>textDocument/semanticTokens/full/delta</code>: a language server which has it gets, once it has answered with
 * a result id, the request for the edits since that answer, which LSP4IJ applies to it.
 */
public class SemanticTokensDeltaTest extends LSPCodeInsightFixtureTestCase {

    private static final String FILE_NAME = "test.luax";

    // Two lines, and an empty third one
    private static final String TEXT = "foo bar\nbaz\n";

    // "foo" is a function, and "baz" a keyword
    private static final List<Integer> DATA = List.of(
            0, 0, 3, 0, 0,
            1, 0, 3, 1, 0);

    // "baz" becomes a function
    private static final SemanticTokensEdit BAZ_IS_A_FUNCTION = new SemanticTokensEdit(8, 1, List.of(0));

    // "bar" becomes a keyword
    private static final SemanticTokensEdit BAR_IS_A_KEYWORD = new SemanticTokensEdit(5, 0, List.of(0, 4, 3, 1, 0));

    public SemanticTokensDeltaTest() {
        super("*.luax");
    }

    public void testAServerWithDeltaGetsTheEditsSinceItsLastAnswer() {
        startServer(true, new SemanticTokens("1", DATA));
        MockLanguageServer.INSTANCE.getTextDocumentService().setSemanticTokensDeltaProcessor(request -> switch (request.number()) {
            case 2 -> delta("2", BAZ_IS_A_FUNCTION);
            default -> delta("3", BAR_IS_A_KEYWORD);
        });
        myFixture.configureByText(FILE_NAME, TEXT);
        assertEquals(List.of("0-3:LSP_FUNCTION", "8-11:LSP_KEYWORD"), semanticHighlights());

        insert(TEXT.length(), " ");
        assertEquals(List.of("0-3:LSP_FUNCTION", "8-11:LSP_FUNCTION"), semanticHighlights());

        // The next delta is from the answer to the previous one, and applies to the tokens it made
        insert(TEXT.length(), " ");
        assertEquals(List.of("0-3:LSP_FUNCTION", "4-7:LSP_KEYWORD", "8-11:LSP_FUNCTION"), semanticHighlights());
        assertEquals(List.of(
                new SemanticTokensRequest("full", 1, null),
                new SemanticTokensRequest("delta", 2, null, "1"),
                new SemanticTokensRequest("delta", 3, null, "2")), requests());
    }

    public void testAServerWithoutDeltaGetsFull() {
        startServer(false, new SemanticTokens("1", DATA));
        myFixture.configureByText(FILE_NAME, TEXT);
        assertEquals(List.of("0-3:LSP_FUNCTION", "8-11:LSP_KEYWORD"), semanticHighlights());

        insert(TEXT.length(), " ");
        assertEquals(List.of("0-3:LSP_FUNCTION", "8-11:LSP_KEYWORD"), semanticHighlights());
        assertEquals(List.of(
                new SemanticTokensRequest("full", 1, null),
                new SemanticTokensRequest("full", 2, null)), requests());
    }

    public void testAnAnswerWithoutAResultIdIsFollowedByFull() {
        startServer(true, new SemanticTokens(DATA));
        myFixture.configureByText(FILE_NAME, TEXT);
        assertEquals(List.of("0-3:LSP_FUNCTION", "8-11:LSP_KEYWORD"), semanticHighlights());

        insert(TEXT.length(), " ");
        assertEquals(List.of("0-3:LSP_FUNCTION", "8-11:LSP_KEYWORD"), semanticHighlights());
        assertEquals(List.of(
                new SemanticTokensRequest("full", 1, null),
                new SemanticTokensRequest("full", 2, null)), requests());
    }

    public void testAFullAnswerToADeltaRequestIsShownAndKept() {
        startServer(true, new SemanticTokens("1", DATA));
        MockLanguageServer.INSTANCE.getTextDocumentService().setSemanticTokensDeltaProcessor(request -> switch (request.number()) {
            // The language server no longer knows the result "1", and answers with its full tokens
            case 2 -> CompletableFuture.completedFuture(Either.forLeft(new SemanticTokens("2", List.of(1, 0, 3, 0, 0))));
            default -> delta("3", new SemanticTokensEdit(3, 1, List.of(1)));
        });
        myFixture.configureByText(FILE_NAME, TEXT);
        assertEquals(List.of("0-3:LSP_FUNCTION", "8-11:LSP_KEYWORD"), semanticHighlights());

        insert(TEXT.length(), " ");
        assertEquals(List.of("8-11:LSP_FUNCTION"), semanticHighlights());

        insert(TEXT.length(), " ");
        assertEquals(List.of("8-11:LSP_KEYWORD"), semanticHighlights());
        assertEquals(List.of(
                new SemanticTokensRequest("full", 1, null),
                new SemanticTokensRequest("delta", 2, null, "1"),
                new SemanticTokensRequest("delta", 3, null, "2")), requests());
    }

    public void testEditsThatDoNotFitAskForTheFullTokens() {
        startServer(true, new SemanticTokens("1", DATA));
        MockLanguageServer.INSTANCE.getTextDocumentService().setSemanticTokensDeltaProcessor(request ->
                // An edit past the end of the tokens of the result "1"
                delta("2", new SemanticTokensEdit(11, 0, List.of(1, 0, 3, 0, 0))));
        myFixture.configureByText(FILE_NAME, TEXT);
        assertEquals(List.of("0-3:LSP_FUNCTION", "8-11:LSP_KEYWORD"), semanticHighlights());

        MockLanguageServer.INSTANCE.getTextDocumentService()
                .setSemanticTokensProcessor(request -> CompletableFuture.completedFuture(new SemanticTokens("3", List.of(1, 0, 3, 0, 0))));
        insert(TEXT.length(), " ");
        assertEquals(List.of("8-11:LSP_FUNCTION"), semanticHighlights());
        assertEquals(List.of(
                new SemanticTokensRequest("full", 1, null),
                new SemanticTokensRequest("delta", 2, null, "1"),
                new SemanticTokensRequest("full", 3, null)), requests());
    }

    public void testAnErrorToADeltaRequestIsFollowedByFull() {
        startServer(true, new SemanticTokens("1", DATA));
        MockLanguageServer.INSTANCE.getTextDocumentService().setSemanticTokensDeltaProcessor(request ->
                CompletableFuture.failedFuture(new ResponseErrorException(new ResponseError(ResponseErrorCode.InternalError, "No result 1", null))));
        myFixture.configureByText(FILE_NAME, TEXT);
        assertEquals(List.of("0-3:LSP_FUNCTION", "8-11:LSP_KEYWORD"), semanticHighlights());

        // The error keeps the colors
        insert(TEXT.length(), " ");
        assertEquals(List.of("0-3:LSP_FUNCTION", "8-11:LSP_KEYWORD"), semanticHighlights());

        insert(TEXT.length(), " ");
        assertEquals(List.of("0-3:LSP_FUNCTION", "8-11:LSP_KEYWORD"), semanticHighlights());
        assertEquals(List.of(
                new SemanticTokensRequest("full", 1, null),
                new SemanticTokensRequest("delta", 2, null, "1"),
                new SemanticTokensRequest("full", 3, null)), requests());
    }

    private static CompletableFuture<Either<SemanticTokens, SemanticTokensDelta>> delta(String resultId, SemanticTokensEdit... edits) {
        return CompletableFuture.completedFuture(Either.forRight(new SemanticTokensDelta(List.of(edits), resultId)));
    }

    private static void startServer(boolean delta, SemanticTokens firstAnswer) {
        var options = new SemanticTokensWithRegistrationOptions(new SemanticTokensLegend(List.of("function", "keyword"), List.of()));
        options.setFull(Either.forRight(new SemanticTokensServerFull(delta)));
        var serverCapabilities = MockLanguageServer.defaultServerCapabilities();
        serverCapabilities.setSemanticTokensProvider(options);
        MockLanguageServer.reset(() -> serverCapabilities);
        MockLanguageServer.INSTANCE.getTextDocumentService()
                .setSemanticTokensProcessor(request -> CompletableFuture.completedFuture(firstAnswer));
    }

    private static List<SemanticTokensRequest> requests() {
        return MockLanguageServer.INSTANCE.getTextDocumentService().getSemanticTokensRequests();
    }

    private void insert(int offset, String text) {
        var document = myFixture.getEditor().getDocument();
        WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> document.insertString(offset, text));
        PsiDocumentManager.getInstance(myFixture.getProject()).commitAllDocuments();
    }

    /**
     * Highlights the file, and returns its semantic highlights, as "start-end:key", in the order of their offsets.
     */
    private List<String> semanticHighlights() {
        return myFixture.doHighlighting()
                .stream()
                .filter(info -> info.forcedTextAttributesKey != null
                        && info.forcedTextAttributesKey.getExternalName().startsWith("LSP_"))
                .map(info -> info.getStartOffset() + "-" + info.getEndOffset() + ":"
                        + info.forcedTextAttributesKey.getExternalName())
                .sorted()
                .toList();
    }
}
