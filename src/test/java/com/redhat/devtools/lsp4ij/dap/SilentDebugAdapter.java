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
 * A debug adapter, run in a process of its own by {@link DAPAdapterExitsAtStartTest}, which never writes the line which
 * the debug session waits for before it connects, so that the session never connects to it. It runs until it is ended,
 * reading its standard input, which only its end closes.
 */
public final class SilentDebugAdapter {

    private SilentDebugAdapter() {
    }

    public static void main(String[] args) throws IOException {
        while (System.in.read() != -1) {
            // the requests are read, and not answered
        }
    }
}
