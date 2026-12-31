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

import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DAPErrors;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.jetbrains.annotations.NotNull;

/**
 * The text that the user sees for an error of an 'evaluate' request which the debug adapter refuses: the one of
 * {@link DAPErrors}, with an explanation of the raw {@code notStopped}. The text never depends on how a given debug
 * adapter words a running program.
 */
final class DAPEvaluationErrors {

    /**
     * The raw message of an error response which means that the request needs a stopped program, as DAP defines it.
     */
    static final String NOT_STOPPED = "notStopped";

    private DAPEvaluationErrors() {
    }

    /**
     * Returns the text which the user sees for the given error of an 'evaluate' request.
     *
     * @param error the error with which the request failed, possibly wrapped.
     * @return the explanation of {@code notStopped}, or the text of {@link DAPErrors#getMessage(Throwable)}.
     */
    static @NotNull String getMessage(@NotNull Throwable error) {
        if (DAPErrors.getCause(error) instanceof ResponseErrorException refusal && refusal.getResponseError() != null
                && NOT_STOPPED.equals(refusal.getResponseError().getMessage())) {
            String formatted = DAPErrors.getFormattedError(refusal.getResponseError().getData());
            return StringUtils.isNotBlank(formatted) ?
                    DAPBundle.message("dap.evaluation.error.notStopped.details", formatted.stripTrailing()) :
                    DAPBundle.message("dap.evaluation.error.notStopped");
        }
        return DAPErrors.getMessage(error);
    }
}
