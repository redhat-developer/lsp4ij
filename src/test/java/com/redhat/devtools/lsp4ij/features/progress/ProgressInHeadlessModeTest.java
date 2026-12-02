/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.progress;

import com.intellij.openapi.application.ApplicationManager;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.HoverParams;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.ProgressParams;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.WorkDoneProgressBegin;
import org.eclipse.lsp4j.WorkDoneProgressCreateParams;
import org.eclipse.lsp4j.WorkDoneProgressEnd;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.services.LanguageClient;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * A language server that reports a progress still has its answers read in a headless application (#2342), where the
 * platform runs a background task in the thread that starts it.
 */
public class ProgressInHeadlessModeTest extends LSPCodeInsightFixtureTestCase {

    private static final Either<String, Integer> TOKEN = Either.forLeft("loading");

    public ProgressInHeadlessModeTest() {
        super("*.ts");
    }

    public void testTheAnswersOfALanguageServerAreReadWhileItReportsAProgress() throws Exception {
        assertTrue("A headless application runs a background task in the thread that starts it",
                ApplicationManager.getApplication().isHeadlessEnvironment());
        var file = myFixture.configureByText("test.ts", "const x = 1;");
        var languageServer = awaitLanguageServers(file).get(0);
        LanguageClient client = client();
        client.createProgress(new WorkDoneProgressCreateParams(TOKEN)).get(IN_MEMORY_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        var begin = new WorkDoneProgressBegin();
        begin.setTitle("Loading");
        // The language server reports the progress before it answers the request below, so its answer comes after
        client.notifyProgress(new ProgressParams(TOKEN, Either.forLeft(begin)));
        try {
            var uri = languageServer.getServerWrapper().toUri(file.getVirtualFile()).toString();
            var answer = languageServer.getTextDocumentService()
                    .hover(new HoverParams(new TextDocumentIdentifier(uri), new Position(0, 0)));

            try {
                answer.get(IN_MEMORY_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                fail("The answer of the language server must be read while it reports a progress");
            }
        } finally {
            client.notifyProgress(new ProgressParams(TOKEN, Either.forLeft(new WorkDoneProgressEnd())));
        }
    }

    /**
     * Returns the client of the mock language server, as the language server sees it.
     */
    private static LanguageClient client() {
        var clients = MockLanguageServer.INSTANCE.getRemoteProxies();
        return clients.get(clients.size() - 1);
    }
}
