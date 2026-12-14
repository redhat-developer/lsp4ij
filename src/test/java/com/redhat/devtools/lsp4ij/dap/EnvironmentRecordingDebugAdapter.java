/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * A debug adapter for the tests which writes the value of the environment variable {@link #VARIABLE} that its process
 * got to the file of its first argument, then reads its requests and never answers them, as {@link SilentDebugAdapter}.
 */
public final class EnvironmentRecordingDebugAdapter {

    public static final String VARIABLE = "LSP4IJ_TEST_VARIABLE";

    private EnvironmentRecordingDebugAdapter() {
    }

    public static void main(String[] args) throws IOException {
        // Written whole, then moved, so that the test never reads a part of it
        Path file = Path.of(args[0]);
        Path written = Files.writeString(file.resolveSibling(file.getFileName() + ".tmp"),
                String.valueOf(System.getenv(VARIABLE)));
        Files.move(written, file, StandardCopyOption.ATOMIC_MOVE);
        while (System.in.read() != -1) {
            // the requests are read, and not answered
        }
    }
}
