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
package com.redhat.devtools.lsp4ij.dap.runInTerminal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A program which writes its arguments in {@link ShellCommands#OUTPUT_FILE} of its working directory, each followed
 * by {@code |}: the arguments that a program gets from a command which a shell runs on Windows.
 */
public final class ArgsWriter {

    private ArgsWriter() {
    }

    public static void main(String[] args) throws IOException {
        Files.writeString(Path.of(ShellCommands.OUTPUT_FILE), String.join("|", args) + "|", StandardCharsets.UTF_8);
    }
}
