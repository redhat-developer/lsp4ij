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
package com.redhat.devtools.lsp4ij.features.inlineCompletion

import com.intellij.codeInsight.inline.completion.InlineCompletionEvent
import com.intellij.openapi.editor.EditorFactory
import com.intellij.psi.PsiManager
import com.redhat.devtools.lsp4ij.LSPIJUtils
import com.redhat.devtools.lsp4ij.LanguageServersRegistry
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition
import com.redhat.devtools.lsp4ij.server.definition.ServerFileNamePatternMapping
import java.util.concurrent.TimeUnit

/**
 * The inline completion provider is enabled for an event only where a started language server of its file offers
 * inline completions. The IDE asks only the first provider which is enabled, so one enabled everywhere would keep the
 * others, such as Full Line Code Completion, from suggesting anything (#2819).
 */
class LSPInlineCompletionProviderEnabledTest : LSPCodeInsightFixtureTestCase("*.inline-test") {

    private val provider = LSPInlineCompletionProvider()

    override fun tearDown() {
        try {
            super.tearDown()
        } finally {
            // The capabilities of the tests after this one
            MockLanguageServer.reset()
        }
    }

    fun testAFileWhoseLanguageServerOffersInlineCompletionsEnablesTheProvider() {
        startTheLanguageServer(inlineCompletion = true)

        assertTrue(provider.isEnabled(directCall()))
    }

    fun testAFileWhichNoLanguageServerServesLeavesTheEventToTheOtherProviders() {
        startTheLanguageServer(inlineCompletion = true)

        // A file which the started language server doesn't serve, as a C# file in Rider
        myFixture.configureByText("test.txt", "con<caret>")

        assertFalse(provider.isEnabled(directCall()))
    }

    fun testALanguageServerWithoutInlineCompletionsLeavesTheEventToTheOtherProviders() {
        startTheLanguageServer(inlineCompletion = false)

        assertFalse(provider.isEnabled(directCall()))
    }

    fun testAFileWhichTheDocumentMatcherOfAStartedLanguageServerRejectsLeavesTheEventToTheOtherProviders() {
        MockLanguageServer.reset()
        // A language server of its own, whose document matcher rejects the files whose name starts with "rejected"
        val definition = MockLanguageServerDefinition("rejects-some-files", false)
        val registry = LanguageServersRegistry.getInstance()
        registry.addServerDefinition(myFixture.project, definition, listOf())
        registry.registerAssociation(definition,
            ServerFileNamePatternMapping(listOf("*.matched"), definition.id, null) { file, _ ->
                !file.name.startsWith("rejected")
            })
        try {
            // Started for a file which it accepts, which stays open
            val accepted = myFixture.tempDirFixture.createFile("accepted.matched", "con")
            val editor = EditorFactory.getInstance()
                .createEditor(LSPIJUtils.getDocument(accepted)!!, myFixture.project)
            try {
                val acceptedFile = PsiManager.getInstance(myFixture.project).findFile(accepted)!!
                LanguageServiceAccessor.getInstance(myFixture.project).getLanguageServers(acceptedFile, null, null)
                    .get(SERVER_START_TIMEOUT_SECONDS.toLong(), TimeUnit.SECONDS)

                myFixture.configureByText("rejected.matched", "con<caret>")

                // The language server is started, and its mapping is for the name of the file
                assertTrue(LanguageServiceAccessor.getInstance(myFixture.project)
                    .hasAny(myFixture.file) { it.serverDefinition === definition })
                assertFalse(provider.isEnabled(directCall()))
            } finally {
                EditorFactory.getInstance().releaseEditor(editor)
            }
        } finally {
            registry.removeServerDefinition(myFixture.project, definition)
        }
    }

    /**
     * Opens a file of the mock language server and waits for it to start, with or without the capability of inline
     * completions.
     */
    private fun startTheLanguageServer(inlineCompletion: Boolean) {
        MockLanguageServer.reset {
            MockLanguageServer.defaultServerCapabilities().apply {
                if (!inlineCompletion) {
                    inlineCompletionProvider = null
                }
            }
        }
        myFixture.configureByText("test.inline-test", "con<caret>")
        LanguageServiceAccessor.getInstance(myFixture.project).getLanguageServers(myFixture.file, null, null)
            .get(SERVER_START_TIMEOUT_SECONDS.toLong(), TimeUnit.SECONDS)
    }

    /**
     * The event of an explicit call of inline completion. Its constructor is deprecated, and marked for removal with no
     * version in 2025.3 to 2026.2, as IntelliJ makes it internal (#2655), but no other public API makes the event.
     */
    private fun directCall() =
        InlineCompletionEvent.DirectCall(myFixture.editor, myFixture.editor.caretModel.currentCaret)
}
