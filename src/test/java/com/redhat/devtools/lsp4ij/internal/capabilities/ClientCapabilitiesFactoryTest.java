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
package com.redhat.devtools.lsp4ij.internal.capabilities;

import com.redhat.devtools.lsp4ij.JSONUtils;
import org.eclipse.lsp4j.ClientCapabilities;
import org.eclipse.lsp4j.CodeActionKind;
import org.eclipse.lsp4j.CodeActionTag;
import org.eclipse.lsp4j.CompletionItemKind;
import org.eclipse.lsp4j.CompletionItemTag;
import org.eclipse.lsp4j.PrepareSupportDefaultBehavior;
import org.eclipse.lsp4j.jsonrpc.json.MessageJsonHandler;
import org.eclipse.lsp4j.jsonrpc.services.ServiceEndpoints;
import org.eclipse.lsp4j.services.LanguageServer;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The client capabilities that LSP4IJ announces in {@code initialize} for the features that it handles (#2242): a
 * language server that checks a capability falls back to something simpler without it, or registers nothing.
 */
class ClientCapabilitiesFactoryTest {

    private static final ClientCapabilities CAPABILITIES = ClientCapabilitiesFactory.create(null);

    @Test
    void noActiveParameterSupportIsSentToTheLanguageServer() {
        // Fails once LSP4J has the field too (eclipse-lsp4j/lsp4j#977): remove LSPSignatureInformationCapabilities then
        var json = new MessageJsonHandler(ServiceEndpoints.getSupportedMethods(LanguageServer.class),
                JSONUtils::configureCompatibilityAdapters).getGson().toJsonTree(CAPABILITIES).getAsJsonObject();
        var signatureInformation = json.getAsJsonObject("textDocument").getAsJsonObject("signatureHelp")
                .getAsJsonObject("signatureInformation");
        assertTrue(signatureInformation.get("noActiveParameterSupport").getAsBoolean());
        assertTrue(signatureInformation.get("activeParameterSupport").getAsBoolean());
    }

    @Test
    void selectionRangeIsAnnouncedWithItsDynamicRegistration() {
        var selectionRange = CAPABILITIES.getTextDocument().getSelectionRange();
        assertNotNull(selectionRange);
        assertTrue(selectionRange.getDynamicRegistration());
    }

    @Test
    void onTypeFormattingIsAnnounced() {
        assertNotNull(CAPABILITIES.getTextDocument().getOnTypeFormatting());
    }

    @Test
    void willCreateFilesAndWillDeleteFilesAreAnnounced() {
        var fileOperations = CAPABILITIES.getWorkspace().getFileOperations();
        assertTrue(fileOperations.getWillCreate());
        assertTrue(fileOperations.getWillDelete());
    }

    @Test
    void theVersionOfPublishedDiagnosticsIsAnnounced() {
        assertTrue(CAPABILITIES.getTextDocument().getPublishDiagnostics().getVersionSupport());
    }

    @Test
    void theCompletionFeaturesThatLSP4IJHandlesAreAnnounced() {
        var completion = CAPABILITIES.getTextDocument().getCompletion();
        assertEquals(List.of(CompletionItemTag.Deprecated), completion.getCompletionItem().getTagSupport().getValueSet());
        assertEquals(Arrays.asList(CompletionItemKind.values()), completion.getCompletionItemKind().getValueSet());
        assertEquals(25, completion.getCompletionItemKind().getValueSet().size());
        assertTrue(completion.getContextSupport());
        assertEquals(List.of("editRange", "insertTextFormat", "insertTextMode", "data", "commitCharacters"),
                completion.getCompletionList().getItemDefaults());
        assertTrue(completion.getCompletionItem().getCommitCharactersSupport());
    }

    @Test
    void theApplyKindOfACompletionListIsAnnounced() {
        assertTrue(CAPABILITIES.getTextDocument().getCompletion().getCompletionList().getApplyKindSupport());
    }

    @Test
    void theContextOfSignatureHelpIsAnnounced() {
        assertTrue(CAPABILITIES.getTextDocument().getSignatureHelp().getContextSupport());
    }

    @Test
    void theDefaultBehaviorOfPrepareRenameIsAnnounced() {
        assertEquals(PrepareSupportDefaultBehavior.Identifier,
                CAPABILITIES.getTextDocument().getRename().getPrepareSupportDefaultBehavior());
    }

    @Test
    void theCollapsedTextOfAFoldingRangeIsAnnounced() {
        assertTrue(CAPABILITIES.getTextDocument().getFoldingRange().getFoldingRange().getCollapsedText());
    }

    @Test
    void relativePatternsOfFileWatchersAreAnnounced() {
        assertTrue(CAPABILITIES.getWorkspace().getDidChangeWatchedFiles().getRelativePatternSupport());
    }

    @Test
    void relativePatternsOfDocumentFiltersAreAnnounced() {
        assertTrue(CAPABILITIES.getTextDocument().getFilters().getRelativePatternSupport());
    }

    @Test
    void theResolveOfTheCommandOfACodeLensIsAnnounced() {
        assertEquals(List.of("command"),
                CAPABILITIES.getTextDocument().getCodeLens().getResolveSupport().getProperties());
    }

    @Test
    void theRefactorMoveCodeActionKindIsAnnounced() {
        var kinds = CAPABILITIES.getTextDocument()
                .getCodeAction()
                .getCodeActionLiteralSupport()
                .getCodeActionKind()
                .getValueSet();
        assertTrue(kinds.contains(CodeActionKind.RefactorMove));
    }

    @Test
    void theDocumentationOfCodeActionKindsIsAnnounced() {
        assertTrue(CAPABILITIES.getTextDocument().getCodeAction().getDocumentationSupport());
    }

    @Test
    void theLLMGeneratedTagOfCodeActionsIsAnnounced() {
        assertEquals(List.of(CodeActionTag.LLMGenerated),
                CAPABILITIES.getTextDocument().getCodeAction().getTagSupport().getValueSet());
    }

    @Test
    void markupMessagesInDiagnosticsAreAnnounced() {
        assertTrue(CAPABILITIES.getTextDocument().getDiagnostic().getMarkupMessageSupport());
    }
}
