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

import com.intellij.xdebugger.frame.XFullValueEvaluator.XFullValueEvaluationCallback;
import org.eclipse.lsp4j.debug.EvaluateResponse;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Test;

import java.awt.Font;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

/**
 * What {@link DAPClipboardValueEvaluator} gives "Copy Value" and "Compare Value with Clipboard" (#2838).
 */
public class DAPClipboardValueEvaluatorTest {

    @Test
    public void theEvaluatorShowsNoLink() {
        assertFalse(new DAPClipboardValueEvaluator("shown", () -> CompletableFuture.completedFuture(null)).isEnabled());
    }

    @Test
    public void theValueForTheClipboardIsCopied() {
        var callback = new RecordingCallback(false);
        new DAPClipboardValueEvaluator("shown", () -> CompletableFuture.completedFuture(response("whole")))
                .startEvaluation(callback);
        assertEquals(List.of("whole"), callback.values);
    }

    @Test
    public void theValueShownIsCopiedWhenTheDebugAdapterGivesNone() {
        var failed = new RecordingCallback(false);
        new DAPClipboardValueEvaluator("shown", () -> CompletableFuture.failedFuture(new IllegalStateException("no")))
                .startEvaluation(failed);
        assertEquals(List.of("shown"), failed.values);

        var empty = new RecordingCallback(false);
        new DAPClipboardValueEvaluator("shown", () -> CompletableFuture.completedFuture(response(null)))
                .startEvaluation(empty);
        assertEquals(List.of("shown"), empty.values);
    }

    @Test
    public void aCopyCancelledWhileTheDebugAdapterAnswersGetsNoValue() {
        var answer = new CompletableFuture<EvaluateResponse>();
        var callback = new RecordingCallback(false);
        new DAPClipboardValueEvaluator("shown", () -> answer).startEvaluation(callback);
        // As a cancel of the "Loading value" progress, before the debug adapter answers
        callback.obsolete = true;
        answer.complete(response("whole"));
        assertEquals(List.of(), callback.values);
    }

    @Test
    public void aCancelledCopyGetsNoValue() {
        // As after a cancel of the "Loading value" progress: neither the late value, nor the value shown
        var answered = new RecordingCallback(true);
        new DAPClipboardValueEvaluator("shown", () -> CompletableFuture.completedFuture(response("whole")))
                .startEvaluation(answered);
        assertEquals(List.of(), answered.values);

        var failed = new RecordingCallback(true);
        new DAPClipboardValueEvaluator("shown", () -> CompletableFuture.failedFuture(new IllegalStateException("no")))
                .startEvaluation(failed);
        assertEquals(List.of(), failed.values);
    }

    private static @NotNull EvaluateResponse response(@Nullable String result) {
        var response = new EvaluateResponse();
        if (result != null) {
            // Else none, as a reply without 'result' gives: Gson doesn't call the setter, which refuses null
            response.setResult(result);
        }
        return response;
    }

    private static final class RecordingCallback implements XFullValueEvaluationCallback {

        private volatile boolean obsolete;
        private final List<String> values = new CopyOnWriteArrayList<>();

        private RecordingCallback(boolean obsolete) {
            this.obsolete = obsolete;
        }

        @Override
        public void evaluated(@NotNull String fullValue) {
            values.add(fullValue);
        }

        @Override
        public void evaluated(@NotNull String fullValue, @Nullable Font font) {
            values.add(fullValue);
        }

        @Override
        public void errorOccurred(@NotNull String errorMessage) {
            values.add("error: " + errorMessage);
        }

        @Override
        public boolean isObsolete() {
            return obsolete;
        }
    }
}
