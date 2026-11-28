/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.semanticTokens;

import com.redhat.devtools.lsp4ij.LSPRequestConstants;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.features.semanticTokens.LSPSemanticTokensSupport.ServerRequest;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.internal.CancellationSupport;
import org.eclipse.lsp4j.SemanticTokens;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * A semantic tokens request that fails without an answer of the language server, as one that can't be written to a
 * language server that stopped, fails: the highlighting logs its failure, which {@link CancellationSupport} doesn't
 * report, and asks again. It doesn't count as a request that no language server answered, which isn't logged.
 */
public class SemanticTokensFailuresTest extends LSPCodeInsightFixtureTestCase {

    public SemanticTokensFailuresTest() {
        super("*.luax");
    }

    public void testARequestThatFailsWithoutAnAnswerFailsWithItsCause() throws Exception {
        var failure = new IllegalStateException("the connection is closed");

        assertFailsWith(failure, () -> CompletableFuture.failedFuture(failure));
    }

    public void testARequestThatCannotBeSentFailsWithItsCause() throws Exception {
        var failure = new IllegalStateException("the request can't be sent");

        assertFailsWith(failure, () -> {
            throw failure;
        });
    }

    public void testARetryThatFailsWithoutAnAnswerFailsWithItsCause() throws Exception {
        var failure = new IllegalStateException("the connection is closed");
        var sent = new AtomicInteger();

        assertFailsWith(failure, () -> sent.incrementAndGet() == 1
                ? CompletableFuture.failedFuture(new ResponseErrorException(
                new ResponseError(ResponseErrorCode.ServerCancelled, "cancelled", null)))
                : CompletableFuture.failedFuture(failure));
        assertEquals("The request was sent again", 2, sent.get());
    }

    private void assertFailsWith(Throwable failure, Supplier<CompletableFuture<SemanticTokens>> send) throws Exception {
        var request = new ServerRequest(send, LSPRequestConstants.TEXT_DOCUMENT_SEMANTIC_TOKENS_FULL);
        var answer = LSPSemanticTokensSupport.getSemanticTokensFor(request, languageServer(), new CancellationSupport(), 0);
        try {
            var result = answer.get(IN_MEMORY_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            fail("The request must fail with " + failure + ", but completed with " + result);
        } catch (ExecutionException e) {
            assertSame(failure, e.getCause());
        }
    }

    /**
     * Starts the mock language server for a file, and returns it.
     */
    private LanguageServerItem languageServer() throws Exception {
        var file = myFixture.configureByText("test.luax", "foo\n");
        return LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(file, null, null)
                .get(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .get(0);
    }
}
