/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.codeAction.intention;

import com.redhat.devtools.lsp4ij.features.codeAction.CodeActionData;
import org.eclipse.lsp4j.CodeAction;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An intention offers in an editor only a code action of the answer to the request made for that editor's selection,
 * and not one of a request which a check in another editor of the file sent meanwhile (#3036).
 */
public class LSPIntentionActionAnswerTest {

    private final CodeActionData first = codeAction("first");
    private final CodeActionData second = codeAction("second");

    @Test
    public void theCodeActionOfTheRequestIsOffered() {
        var requested = CompletableFuture.completedFuture(List.of(first, second));

        assertTrue(LSPIntentionAction.isAnswerOf(requested, true, 1, Either.forLeft(second)));
        assertTrue(LSPIntentionAction.isAnswerOf(requested, true, 2, Either.forRight(false)));
    }

    @Test
    public void theCodeActionOfTheRequestOfAnotherEditorIsNotOffered() {
        // The other request cancelled this one, or was answered after it, with an equal code action at another place
        var cancelled = new CompletableFuture<List<CodeActionData>>();
        cancelled.cancel(true);

        assertFalse(LSPIntentionAction.isAnswerOf(cancelled, false, 0, Either.forLeft(first)));
        assertFalse(LSPIntentionAction.isAnswerOf(cancelled, false, 0, Either.forRight(false)));
        assertFalse(LSPIntentionAction.isAnswerOf(CompletableFuture.completedFuture(List.of(first)), false, 0,
                Either.forLeft(codeAction("first"))));
        assertFalse(LSPIntentionAction.isAnswerOf(CompletableFuture.completedFuture(List.of()), false, 0,
                Either.forLeft(first)));
    }

    @Test
    public void theCodeActionOfBeforeTheUserAskedIsOfferedWhileTheRequestIsPending() {
        assertTrue(LSPIntentionAction.isAnswerOf(new CompletableFuture<>(), true, 0, Either.forLeft(first)));
    }

    @Test
    public void aRequestWhichAnotherOneReplacedOffersNothingWhileItIsPending() {
        assertFalse(LSPIntentionAction.isAnswerOf(new CompletableFuture<>(), false, 0, Either.forLeft(first)));
    }

    private static @NotNull CodeActionData codeAction(@NotNull String title) {
        return new CodeActionData(Either.forRight(new CodeAction(title)), null);
    }
}
