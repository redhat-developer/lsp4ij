/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.client;

import org.jetbrains.annotations.NotNull;

import java.util.concurrent.Executor;

/**
 * Gives the tests of other packages the test hooks of {@link DAPClient}.
 */
public final class DAPClientTestAccess {

    private DAPClientTestAccess() {
    }

    /**
     * Sets the executor which the given client sends its requests on, as {@link DAPClient#setRequestExecutor} does.
     */
    public static void setRequestExecutor(@NotNull DAPClient client, @NotNull Executor executor) {
        client.setRequestExecutor(executor);
    }
}
