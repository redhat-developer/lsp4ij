/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.server;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The pid of a process, which a process that the IDE's WSL agent starts can't tell (#2343).
 */
public class ProcessDataProviderTest {

    @Test
    void aProcessThatCannotTellItsPidHasNone() {
        // The default Process.pid() throws UnsupportedOperationException, as the IDE's WSL agent's processes do
        assertNull(ProcessDataProvider.pidOf(new ProcessWithoutPid()));
    }

    @Test
    void aProcessThatTellsItsPidHasIt() {
        var process = new ProcessWithoutPid() {
            @Override
            public long pid() {
                return 42;
            }
        };

        assertEquals(42L, ProcessDataProvider.pidOf(process));
    }

    @Test
    void noProcessHasNoPid() {
        assertNull(ProcessDataProvider.pidOf((Process) null));
    }

    /**
     * A process which doesn't override {@link Process#pid()}.
     */
    private static class ProcessWithoutPid extends Process {

        @Override
        public OutputStream getOutputStream() {
            return new ByteArrayOutputStream();
        }

        @Override
        public InputStream getInputStream() {
            return new ByteArrayInputStream(new byte[0]);
        }

        @Override
        public InputStream getErrorStream() {
            return new ByteArrayInputStream(new byte[0]);
        }

        @Override
        public int waitFor() {
            return 0;
        }

        @Override
        public int exitValue() {
            return 0;
        }

        @Override
        public void destroy() {
        }
    }
}
