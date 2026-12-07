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

import org.eclipse.lsp4j.WorkDoneProgressOptions;
import org.eclipse.lsp4j.WorkDoneProgressParams;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import java.util.function.Supplier;

/**
 * Client-initiated work done progress (#2244): LSP4IJ puts a token of its own in a request, on which the language
 * server reports the progress of the request with {@code $/progress}, and {@link LSPProgressManager} shows it as a
 * background task, as a progress that the server created, which the user can cancel.
 */
@ApiStatus.Internal
public final class LSPWorkDoneProgress {

    private LSPWorkDoneProgress() {
    }

    /**
     * Returns a new token for the work done progress of a request.
     *
     * @return a new token.
     */
    public static @NotNull Either<String, Integer> newToken() {
        return Either.forLeft("lsp4ij-" + UUID.randomUUID());
    }

    /**
     * Returns true if the given server option of a request says that the language server reports the work done
     * progress of the request ({@code workDoneProgress: true}), and false otherwise.
     *
     * @param provider the server option of the request, as {@code referencesProvider}.
     * @return true if the language server reports the work done progress of the request.
     */
    public static boolean isReported(@Nullable Either<Boolean, ? extends WorkDoneProgressOptions> provider) {
        return provider != null && provider.isRight() && provider.getRight() != null
                && Boolean.TRUE.equals(provider.getRight().getWorkDoneProgress());
    }

    /**
     * Returns true if the given server options of a request say that the language server reports the work done
     * progress of the request ({@code workDoneProgress: true}), and false otherwise.
     *
     * @param options the server options of the request, as {@code executeCommandProvider}.
     * @return true if the language server reports the work done progress of the request.
     */
    public static boolean isReported(@Nullable WorkDoneProgressOptions options) {
        return options != null && Boolean.TRUE.equals(options.getWorkDoneProgress());
    }

    /**
     * Returns the parameters of a request to send: a copy of the given ones with a new work done token when the
     * language server reports the work done progress of the request, as the copy doesn't change the parameters that
     * the LSP support of a file keeps, and the given ones otherwise.
     *
     * @param reported whether the language server reports the work done progress of the request.
     * @param params   the parameters of the request.
     * @param copy     returns a copy of the parameters.
     * @param <P>      the type of the parameters.
     * @return the parameters of the request to send.
     */
    public static <P extends WorkDoneProgressParams> @NotNull P withToken(boolean reported,
                                                                          @NotNull P params,
                                                                          @NotNull Supplier<? extends P> copy) {
        if (!reported) {
            return params;
        }
        P request = copy.get();
        request.setWorkDoneToken(newToken());
        return request;
    }
}
