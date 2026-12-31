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
package com.redhat.devtools.lsp4ij.dap.evaluation;

import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The text of an error of 'evaluate': the explanation of 'notStopped', or the text of {@code DAPErrors}.
 */
class DAPEvaluationErrorsTest {

    private static final String NOT_STOPPED =
            "The debug adapter cannot evaluate while the program is running (notStopped). Pause the program, or stop at a breakpoint, and evaluate again.";

    private static String message(String raw, Object body) {
        var error = new ResponseError(ResponseErrorCode.UnknownErrorCode, raw, body);
        return DAPEvaluationErrors.getMessage(new CompletionException(new ResponseErrorException(error)));
    }

    @Test
    void notStopped_isExplained() {
        assertEquals(NOT_STOPPED, message("notStopped", null));
    }

    @Test
    void notStopped_withAStructuredError_showsItsText() {
        var body = Map.of("error", Map.of("id", 1.0, "format", "the process is running"));
        assertEquals("The debug adapter cannot evaluate while the program is running: the process is running",
                message("notStopped", body));
    }

    @Test
    void anotherError_hasTheTextOfAnyRequest() {
        var body = Map.of("error", Map.of("id", 1.0, "format", "no symbol {name}", "variables", Map.of("name", "x")));
        assertEquals("no symbol x", message("evaluate failed", body));
        // lldb-dap and others refuse a running program without 'notStopped': its text is not interpreted
        assertEquals("process is running", message("process is running", null));
    }
}
