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
package com.redhat.devtools.lsp4ij.dap;

import com.google.gson.JsonParser;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.junit.jupiter.api.Test;

import java.net.ConnectException;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * The text of a DAP error response: the formatted structured error of its body when there is one, its raw
 * message, or a fallback when it says nothing.
 */
class DAPErrorsTest {

    private static final String NO_DETAILS = "The debug adapter refused the request without saying why.";

    private static String message(String raw, Object body) {
        var error = new ResponseError(ResponseErrorCode.UnknownErrorCode, raw, body);
        return DAPErrors.getMessage(new CompletionException(new ResponseErrorException(error)));
    }

    @Test
    void structuredError_isFormattedWithItsVariables() {
        // As Delve answers an 'evaluate' while the program runs
        var body = Map.of("error", Map.of("id", 2003.0,
                "format", "Unable to process `evaluate`: {reason}",
                "variables", Map.of("reason", "debuggee is running"),
                "showUser", true));
        assertEquals("Unable to process `evaluate`: debuggee is running",
                message("Unable to process `evaluate`", body));
    }

    @Test
    void lineBreakAtTheEnd_isLeftOut() {
        // As js-debug answers an expression which throws: the stack trace ends with a line break
        var body = Map.of("error", Map.of("id", 9238.0,
                "format", "Uncaught ReferenceError ReferenceError: nope is not defined\n"
                        + "    at <anonymous> (repl:1:1)\n"));
        assertEquals("Uncaught ReferenceError ReferenceError: nope is not defined\n    at <anonymous> (repl:1:1)",
                message(null, body));
        // As debugpy answers it: the traceback is the raw message
        assertEquals("Traceback (most recent call last):\nZeroDivisionError: division by zero",
                message("Traceback (most recent call last):\nZeroDivisionError: division by zero\n", null));
    }

    @Test
    void structuredError_asAJsonElement_isFormatted() {
        var body = JsonParser.parseString("{\"error\":{\"id\":7,\"format\":\"Error {_code} in {where}\","
                + "\"variables\":{\"_code\":\"42\",\"where\":\"repl\"}}}");
        assertEquals("Error 42 in repl", message("evaluate failed", body));
    }

    @Test
    void placeholderWithoutAVariable_isKept() {
        var body = Map.of("error", Map.of("id", 1.0, "format", "Cannot read {name} of {missing}",
                "variables", Map.of("name", "x")));
        assertEquals("Cannot read x of {missing}", message(null, body));
    }

    @Test
    void formatWithManyOpeningBracesAndNoClosingOne_isKeptQuickly() {
        // A placeholder scan which goes on from each '{' to the end of the format takes seconds here
        String format = "{".repeat(40_000) + "x";
        var body = Map.of("error", Map.of("id", 1.0, "format", format, "variables", Map.of("x", "y")));
        String shown = assertTimeoutPreemptively(Duration.ofSeconds(2), () -> message(null, body));
        assertEquals(format, shown);
    }

    @Test
    void numberVariable_isShownWithoutAFraction() {
        var body = Map.of("error", Map.of("id", 1.0, "format", "Exit {code}", "variables", Map.of("code", 3.0)));
        assertEquals("Exit 3", message(null, body));
    }

    @Test
    void rawMessage_isShownWithoutAStructuredError() {
        assertEquals("ReferenceError: nope is not defined", message("ReferenceError: nope is not defined", null));
    }

    @Test
    void anotherRawMessageThanNotStopped_isShownAsTheAdapterSaysIt() {
        // lldb-dap and others refuse a running program without 'notStopped': its text is not interpreted
        assertEquals("process is running", message("process is running", null));
    }

    @Test
    void errorWithoutAnyText_getsAFallback() {
        // LSP4J gives an error response without 'message' this text
        assertEquals(NO_DETAILS, message(DAPErrors.LSP4J_UNSET_MESSAGE, null));
        assertEquals(NO_DETAILS, message("", Map.of()));
        assertEquals(NO_DETAILS, message(null, Map.of("error", Map.of("id", 1.0, "format", " "))));
    }

    @Test
    void otherError_showsItsMessage_orItsClass_asItIsNoRefusalOfTheDebugAdapter() {
        assertEquals("connection lost", DAPErrors.getMessage(new IllegalStateException("connection lost")));
        assertEquals("java.lang.IllegalStateException", DAPErrors.getMessage(new IllegalStateException()));
        assertEquals("java.lang.NullPointerException",
                DAPErrors.getMessage(new CompletionException(new NullPointerException(" "))));
    }

    @Test
    void bodyWithoutAnError_hasNoFormattedError() {
        assertNull(DAPErrors.getFormattedError(Map.of("result", "x")));
        assertNull(DAPErrors.getFormattedError(null));
    }

    @Test
    void cancellation_saysSo_asItsMessageCanBeTheNameOfAMethodOfTheFuture() {
        assertEquals("The request was cancelled", DAPErrors.getMessage(new CancellationException()));
        // As CompletableFuture.get() of Java 25 throws it
        assertEquals("The request was cancelled", DAPErrors.getMessage(new CancellationException("get")));
    }

    @Test
    void unknownHost_saysSo_asItsMessageCanBeTheNameOnly() {
        assertEquals("Unknown host", DAPErrors.getMessage(new RuntimeException(new UnknownHostException("foo"))));
    }

    @Test
    void wrappedError_isUnwrapped_unlessItsWrapperHasAMessage() {
        var refused = new ConnectException("Connection refused");
        assertEquals("Connection refused",
                DAPErrors.getMessage(new ExecutionException(new CompletionException(new RuntimeException(refused)))));
        assertEquals("Cannot connect", DAPErrors.getMessage(new ExecutionException(
                new RuntimeException("Cannot connect", refused))));
    }
}
