/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.templates;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A failed export names the zip which the user chose and why it failed, rather than the temporary file which an error
 * of the file system may name alone, without a reason (#2858).
 */
class ServerExportZipTest {

    private static final File ZIP = new File("exports", "lsp4ij-dap-export-2026-12-25.zip");
    private static final String TEMP = new File("exports", ".lsp4ij-export-1.zip.tmp").getPath();

    @Test
    void anErrorOfTheFileSystemWithoutAReasonGetsOne() {
        assertEquals(ZIP.getAbsolutePath() + ": permission denied",
                ServerExportZip.describe(new AccessDeniedException(TEMP), ZIP));
    }

    @Test
    void anErrorOfTheFileSystemKeepsItsReason() {
        assertEquals(ZIP.getAbsolutePath() + ": The process cannot access the file",
                ServerExportZip.describe(new FileSystemException(TEMP, ZIP.getPath(),
                        "The process cannot access the file"), ZIP));
    }

    @Test
    void anotherErrorKeepsItsMessage() {
        assertEquals(ZIP.getAbsolutePath() + ": No space left on device",
                ServerExportZip.describe(new IOException("No space left on device"), ZIP));
    }
}
