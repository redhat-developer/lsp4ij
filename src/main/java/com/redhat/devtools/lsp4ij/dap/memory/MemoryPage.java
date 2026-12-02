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
package com.redhat.devtools.lsp4ij.dap.memory;

import org.eclipse.lsp4j.debug.ReadMemoryResponse;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.Base64;

/**
 * A page of memory, which one 'readMemory' request reads (#2112): the {@link #SIZE} bytes from the offset
 * {@code index * SIZE} of a memory reference. The bytes after its readable data are unreadable: those which the
 * debug adapter counts as {@code unreadableBytes}, and those past the end of the readable memory, which a short
 * answer without unreadable bytes reaches, as the DAP specification says.
 *
 * @param index   the index of the page.
 * @param data    the readable bytes, from the first one of the page.
 * @param address the address of the first byte of the page, or null when the debug adapter gives none.
 * @param error   the error of the read, when it failed, or null.
 */
record MemoryPage(int index, byte @NotNull [] data, @Nullable BigInteger address, @Nullable String error) {

    /**
     * The number of bytes of a page.
     */
    static final int SIZE = 4096;

    /**
     * A byte which the debug adapter cannot read.
     */
    static final int UNREADABLE = -2;

    /**
     * Returns the page of the given index which the given answer of 'readMemory' gives. An answer without data gives
     * no readable byte, as in VS Code.
     */
    static @NotNull MemoryPage of(int index, @Nullable ReadMemoryResponse response) {
        if (response == null) {
            return new MemoryPage(index, new byte[0], null, null);
        }
        var address = MemoryAddress.parse(response.getAddress());
        if (response.getData() == null) {
            return new MemoryPage(index, new byte[0], address, null);
        }
        byte[] data;
        try {
            data = Base64.getDecoder().decode(response.getData());
        } catch (IllegalArgumentException e) {
            return new MemoryPage(index, new byte[0], address, "Invalid base64 data from the debug adapter");
        }
        return new MemoryPage(index, data.length > SIZE ? Arrays.copyOf(data, SIZE) : data, address, null);
    }

    /**
     * Returns the page of the given index whose read failed with the given error: it has no readable byte.
     */
    static @NotNull MemoryPage failed(int index, @NotNull String error) {
        return new MemoryPage(index, new byte[0], null, error);
    }

    /**
     * Returns the byte at the given offset in the page, from 0 to 255, or {@link #UNREADABLE}.
     */
    int byteAt(int offsetInPage) {
        return offsetInPage >= 0 && offsetInPage < data.length ? data[offsetInPage] & 0xFF : UNREADABLE;
    }
}
