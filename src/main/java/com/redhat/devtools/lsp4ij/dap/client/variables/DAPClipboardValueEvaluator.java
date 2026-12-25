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
package com.redhat.devtools.lsp4ij.dap.client.variables;

import com.intellij.xdebugger.frame.XFullValueEvaluator;
import org.eclipse.lsp4j.debug.EvaluateResponse;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * What "Copy Value" and "Compare Value with Clipboard" copy from a DAP value whose debug adapter supports the
 * {@code clipboard} context of the 'evaluate' request ({@code supportsClipboardContext}): the value of its expression
 * evaluated for the clipboard, as VS Code's "Copy Value" asks for it, which may be the whole value where the tree shows
 * a short one, as the contents of an object rather than its type (#2838).
 * <p>
 * It is never a link: the tree shows no "View" for it. IntelliJ's "Copy Value" fetches the value of a node which has a
 * full value evaluator, enabled or not, and otherwise copies the value as the tree shows it, which this evaluator gives
 * when the debug adapter gives none.
 */
public class DAPClipboardValueEvaluator extends XFullValueEvaluator {

    private static final Logger LOGGER = LoggerFactory.getLogger(DAPClipboardValueEvaluator.class);

    private final @NotNull String shownValue;
    private final @NotNull Supplier<CompletableFuture<@Nullable EvaluateResponse>> evaluate;

    /**
     * @param shownValue the value as the tree shows it, which is copied when the debug adapter gives none.
     * @param evaluate   sends the 'evaluate' request of the value's expression, in its frame, with the context
     *                   {@code clipboard}.
     */
    public DAPClipboardValueEvaluator(@NotNull String shownValue,
                                      @NotNull Supplier<CompletableFuture<@Nullable EvaluateResponse>> evaluate) {
        this.shownValue = shownValue;
        this.evaluate = evaluate;
        // No link in the tree: only the actions which copy the value ask for it
        setIsEnabled(false);
    }

    @Override
    public void startEvaluation(@NotNull XFullValueEvaluationCallback callback) {
        evaluate.get().whenComplete((response, error) -> {
            if (callback.isObsolete()) {
                // The copy was cancelled, as from its "Loading value" progress: a late value must not reach the
                // clipboard, nor open a diff
                return;
            }
            if (error != null) {
                // The value as it is shown, as without the clipboard context, rather than no copy
                LOGGER.debug("The debug adapter gave no value for the clipboard, the value as shown is copied", error);
            }
            String value = error == null && response != null ? response.getResult() : null;
            callback.evaluated(value != null ? value : shownValue);
        });
    }
}
