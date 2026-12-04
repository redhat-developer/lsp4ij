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
 * A debug adapter, run in a process of its own by {@link DAPAdapterExitsAtStartTest}, which reads the requests of the
 * client on its standard input and answers none of them, until it is ended: a debug session with it never starts.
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
