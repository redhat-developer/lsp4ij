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

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The text that the user sees for an error of a DAP request, such as an 'evaluate' that the debug adapter refuses.
 * <p>
 * An error response of DAP has a short raw {@code message}, which DAP says is not meant for the user (as
 * {@code cancelled} and {@code notStopped}), and, in its body, an optional structured {@code error} whose
 * {@code format} is the text for the user, with <code>{name}</code> placeholders for its {@code variables}. As VS Code
 * does, the formatted {@code error} is shown when there is one, and the raw {@code message} otherwise. The raw
 * {@code notStopped} gets an explanation, and an error without any text a fallback: the text never depends on how a
 * given debug adapter words a running program.
 */
final class DAPEvaluationErrors {

    /**
     * The raw message of an error response which means that the request needs a stopped program, as DAP defines it.
     */
    static final String NOT_STOPPED = "notStopped";

    /**
     * The message which LSP4J gives an error response without a {@code message}.
     */
    static final String LSP4J_UNSET_MESSAGE = "Unset error message.";

    /**
     * A <code>{name}</code> placeholder of a format. Its name holds no brace: a format with many <code>{</code> and no
     * <code>}</code> is then scanned in linear time, where <code>[^}]+</code> would scan the rest of the format again
     * from each <code>{</code>.
     */
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([^{}]+)}");

    private DAPEvaluationErrors() {
    }

    /**
     * Returns the text which the user sees for the given error of a DAP request.
     *
     * @param error the error with which the request failed, possibly wrapped in a {@link CompletionException}.
     * @return for an error response of the debug adapter, its formatted structured error, the explanation of
     * {@code notStopped}, its raw message, or a fallback when it says nothing. For another error, as one of LSP4IJ
     * itself, its message, or its class when it has none: it is no refusal of the debug adapter. A line break at its
     * end, as js-debug and debugpy end the stack trace of an exception with, is left out: the Evaluate dialog would
     * show it as an empty error line.
     */
    static @NotNull String getMessage(@NotNull Throwable error) {
        if (error instanceof CompletionException && error.getCause() != null) {
            error = error.getCause();
        }
        if (error instanceof ResponseErrorException responseErrorException
                && responseErrorException.getResponseError() != null) {
            return getMessage(responseErrorException.getResponseError()).stripTrailing();
        }
        String message = error.getMessage();
        return StringUtils.isNotBlank(message) ? message.stripTrailing() : error.getClass().getName();
    }

    /**
     * Returns the text which the user sees for the given DAP error response, as LSP4J gives it: its {@code message} is
     * the raw message of the response, and its {@code data} the body of the response.
     */
    static @NotNull String getMessage(@NotNull ResponseError responseError) {
        String raw = responseError.getMessage();
        if (LSP4J_UNSET_MESSAGE.equals(raw)) {
            raw = null;
        }
        String formatted = getFormattedError(responseError.getData());
        if (NOT_STOPPED.equals(raw)) {
            return StringUtils.isNotBlank(formatted) ?
                    DAPBundle.message("dap.evaluation.error.notStopped.details", formatted) :
                    DAPBundle.message("dap.evaluation.error.notStopped");
        }
        if (StringUtils.isNotBlank(formatted)) {
            return formatted;
        }
        if (StringUtils.isNotBlank(raw)) {
            return raw;
        }
        return DAPBundle.message("dap.evaluation.error.noDetails");
    }

    /**
     * Returns the {@code format} of the structured {@code error} of the given body of a DAP error response, with its
     * <code>{name}</code> placeholders replaced by its {@code variables}, or null if there is none. A placeholder without
     * a variable is kept, as VS Code keeps it.
     *
     * @param body the body of the error response, as LSP4J parses it: a map, or a JSON element.
     */
    static @Nullable String getFormattedError(@Nullable Object body) {
        Object error = get(body, "error");
        String format = asString(get(error, "format"));
        if (StringUtils.isBlank(format)) {
            return null;
        }
        Object variables = get(error, "variables");
        Matcher matcher = PLACEHOLDER.matcher(format);
        StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            String value = asString(get(variables, matcher.group(1)));
            matcher.appendReplacement(result, Matcher.quoteReplacement(value != null ? value : matcher.group()));
        }
        matcher.appendTail(result);
        return result.toString();
    }

    private static @Nullable Object get(@Nullable Object object, @NotNull String name) {
        if (object instanceof Map<?, ?> map) {
            return map.get(name);
        }
        if (object instanceof JsonObject jsonObject) {
            return jsonObject.get(name);
        }
        return null;
    }

    private static @Nullable String asString(@Nullable Object value) {
        if (value instanceof JsonPrimitive primitive) {
            return primitive.getAsString();
        }
        if (value instanceof JsonElement element) {
            return element.isJsonNull() ? null : element.toString();
        }
        if (value instanceof Double number && number == Math.rint(number) && !Double.isInfinite(number)) {
            // Gson parses every number of an untyped body as a double
            return String.valueOf(number.longValue());
        }
        return value != null ? value.toString() : null;
    }
}
