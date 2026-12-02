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
package com.redhat.devtools.lsp4ij.installation.definition;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A program which prints its arguments, each on a line: on its standard error those which start with {@code err:},
 * without it, and on its standard output the others. An argument {@code cwd} prints the directory it runs in, as
 * {@code cwd=<directory>}, and an argument {@code path} the PATH it got, as {@code PATH=<path>}. An argument
 * {@code touch:<file>} creates the file, as an installer which installs it. It exits with the code {@code N} of an
 * argument {@code exit:N}, and with 0 without one.
 */
public final class PrintOutput {

    private PrintOutput() {
    }

    public static void main(String[] args) throws IOException {
        for (String arg : args) {
            if (arg.startsWith("exit:")) {
                System.exit(Integer.parseInt(arg.substring("exit:".length())));
            } else if (arg.equals("cwd")) {
                System.out.println("cwd=" + System.getProperty("user.dir"));
            } else if (arg.equals("path")) {
                System.out.println("PATH=" + System.getenv("PATH"));
            } else if (arg.startsWith("touch:")) {
                Path file = Path.of(arg.substring("touch:".length()));
                Files.createDirectories(file.getParent());
                Files.writeString(file, "installed");
            } else if (arg.startsWith("err:")) {
                System.err.println(arg.substring("err:".length()));
            } else {
                System.out.println(arg);
            }
        }
    }
}
