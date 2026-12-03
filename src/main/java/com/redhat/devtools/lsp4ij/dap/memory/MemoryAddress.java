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

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.Locale;

/**
 * The addresses of the Memory view (#2112): those that 'readMemory' answers, in hexadecimal with a {@code 0x} prefix,
 * or in decimal, as the DAP specification says, and the offsets from a memory reference whose address is unknown.
 */
final class MemoryAddress {

    private MemoryAddress() {
    }

    /**
     * Returns the address of the given text, hexadecimal with a {@code 0x} prefix or decimal, or null when it is none.
     */
    static @Nullable BigInteger parse(@Nullable String address) {
        if (address == null || address.isBlank()) {
            return null;
        }
        String text = address.trim();
        try {
            var value = text.startsWith("0x") || text.startsWith("0X") ?
                    new BigInteger(text.substring(2), 16) :
                    new BigInteger(text);
            return value.signum() >= 0 ? value : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Returns the given address in hexadecimal, with 16 digits at least, as a 64-bit address.
     */
    static @NotNull String format(@NotNull BigInteger address) {
        String hex = address.toString(16).toUpperCase(Locale.ROOT);
        return hex.length() >= 16 ? hex : "0".repeat(16 - hex.length()) + hex;
    }

    /**
     * Returns the given offset from a memory reference whose address is unknown, as {@code +0x0010} or {@code -0x0010}.
     */
    static @NotNull String formatOffset(int offset) {
        return (offset < 0 ? "-" : "+") + "0x" + String.format(Locale.ROOT, "%04X", Math.abs((long) offset));
    }
}
