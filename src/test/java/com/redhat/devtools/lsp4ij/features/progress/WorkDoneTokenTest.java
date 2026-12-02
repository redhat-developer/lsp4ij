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
package com.redhat.devtools.lsp4ij.features.progress;

import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.LSPFileSupport;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.commands.CommandExecutor;
import com.redhat.devtools.lsp4ij.commands.LSPCommandContext;
import com.redhat.devtools.lsp4ij.features.references.LSPReferenceParams;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockTextDocumentService;
import org.eclipse.lsp4j.Command;
import org.eclipse.lsp4j.ExecuteCommandOptions;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.ReferenceOptions;
import org.eclipse.lsp4j.ReferenceParams;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * LSP4IJ sends a work done token of its own in {@code initialize}, as VS Code does, and in a request whose server
 * option says that the language server reports its progress ({@code workDoneProgress: true}), on which the server
 * reports the progress of the request (#2244).
 */
public class WorkDoneTokenTest extends LSPCodeInsightFixtureTestCase {

    // The work done tokens of the textDocument/references requests that the language server received
    private final List<String> referencesTokens = new CopyOnWriteArrayList<>();
    private List<LanguageServerItem> languageServers;

    public WorkDoneTokenTest() {
        super("*.foo");
    }

    public void testInitializeHasAWorkDoneToken() throws Exception {
        open(false);

        var token = MockLanguageServer.INSTANCE.getInitializeParams().getWorkDoneToken();
        assertNotNull("initialize has a work done token", token);
        assertTrue(token.toString(), token.getLeft().startsWith("lsp4ij-"));
    }

    public void testAReferencesRequestHasAWorkDoneTokenWhenTheServerReportsItsProgress() throws Exception {
        var file = open(true);

        references(file);
        references(file);

        assertEquals(referencesTokens.toString(), 2, referencesTokens.size());
        assertTrue(referencesTokens.toString(), referencesTokens.stream().allMatch(token -> token.startsWith("lsp4ij-")));
        assertFalse("each request has a token of its own: " + referencesTokens,
                referencesTokens.get(0).equals(referencesTokens.get(1)));
    }

    public void testAReferencesRequestHasNoWorkDoneTokenOtherwise() throws Exception {
        var file = open(false);

        references(file);

        assertEquals(List.of("none"), referencesTokens);
    }

    public void testAnExecutedCommandHasAWorkDoneTokenWhenTheServerReportsItsProgress() throws Exception {
        var file = open(true);
        var languageServer = languageServers.get(0);

        CommandExecutor.executeCommand(new LSPCommandContext(new Command("Run", MockLanguageServer.SUPPORTED_COMMAND_ID),
                file, LSPCommandContext.ExecutedBy.OTHER, null, languageServer));

        var params = MockLanguageServer.INSTANCE.getWorkspaceService().getExecutedCommand()
                .get(IN_MEMORY_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertNotNull("workspace/executeCommand has a work done token", params.getWorkDoneToken());
        assertTrue(params.getWorkDoneToken().getLeft().startsWith("lsp4ij-"));
    }

    /**
     * Asks for the references at the start of the file, as a new request.
     */
    private void references(@NotNull PsiFile file) throws Exception {
        var support = LSPFileSupport.getSupport(file).getReferenceSupport();
        support.cancel();
        support.getReferences(new LSPReferenceParams(new TextDocumentIdentifier(), new Position(0, 0), 0))
                .get(IN_MEMORY_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    /**
     * Opens a file with a language server whose references provider says, or not, that it reports their progress.
     */
    private @NotNull PsiFile open(boolean workDoneProgress) throws Exception {
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            if (workDoneProgress) {
                var options = new ReferenceOptions();
                options.setWorkDoneProgress(true);
                capabilities.setReferencesProvider(Either.forRight(options));
                var commands = new ExecuteCommandOptions(List.of(MockLanguageServer.SUPPORTED_COMMAND_ID));
                commands.setWorkDoneProgress(true);
                capabilities.setExecuteCommandProvider(commands);
            }
            return capabilities;
        });
        MockLanguageServer.INSTANCE.setTextDocumentService(new MockTextDocumentService(CompletableFuture::completedFuture) {
            @Override
            public CompletableFuture<List<? extends Location>> references(ReferenceParams params) {
                var token = params.getWorkDoneToken();
                referencesTokens.add(token != null ? token.getLeft() : "none");
                return CompletableFuture.completedFuture(List.of());
            }
        });
        PsiFile file = myFixture.configureByText("main.foo", "foo");
        languageServers = LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(file, null, null)
                .get(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        return file;
    }
}
