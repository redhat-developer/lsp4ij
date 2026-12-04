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
package com.redhat.devtools.lsp4ij.dap;

import java.io.IOException;

/**
 * A debug adapter, run in a process of its own by {@link DAPAdapterExitsAtStartTest}, which talks over its standard
 * streams. Once the client has sent the 'initialize' request, it writes on its standard error and exits with 1, without
 * answering.
 */
public final class StdioExitAdapter {

    static final String ERROR = "the stdio debug adapter exits before it answers";

    private StdioExitAdapter() {
    }

    public static void main(String[] args) throws IOException {
        SocketExitAdapter.readUntilInitialize(System.in);
        System.err.println(ERROR);
        System.exit(1);
    }
}
