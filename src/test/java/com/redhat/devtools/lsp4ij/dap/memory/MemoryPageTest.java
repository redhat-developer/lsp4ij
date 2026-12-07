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
import org.junit.Test;

import java.math.BigInteger;
import java.util.Base64;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * A page of the Memory view, as the answer of 'readMemory' gives it, and the addresses of its rows (#2112).
 */
public class MemoryPageTest {

    @Test
    public void testTheBytesAfterTheDataAreUnreadable() {
        var page = MemoryPage.of(0, response("0x1000", new byte[]{0x48, 0x65}, 4094));

        assertEquals(0x48, page.byteAt(0));
        assertEquals(0x65, page.byteAt(1));
        assertEquals(MemoryPage.UNREADABLE, page.byteAt(2));
        assertEquals(MemoryPage.UNREADABLE, page.byteAt(MemoryPage.SIZE - 1));
        assertEquals(BigInteger.valueOf(0x1000), page.address());
    }

    @Test
    public void testAShortDataWithoutUnreadableBytesIsTheEndOfTheReadableMemory() {
        var page = MemoryPage.of(0, response("4096", new byte[]{(byte) 0xFF}, null));

        assertEquals(0xFF, page.byteAt(0));
        assertEquals(MemoryPage.UNREADABLE, page.byteAt(1));
        // A decimal address, as the DAP specification allows
        assertEquals(BigInteger.valueOf(4096), page.address());
    }

    @Test
    public void testAnAnswerWithoutDataHasNoReadableByte() {
        var response = new ReadMemoryResponse();
        response.setAddress("0x1000");

        var page = MemoryPage.of(0, response);

        assertEquals(MemoryPage.UNREADABLE, page.byteAt(0));
        assertNull(page.error());
        assertEquals(MemoryPage.UNREADABLE, MemoryPage.of(0, null).byteAt(0));
    }

    @Test
    public void testInvalidBase64IsAnError() {
        var response = new ReadMemoryResponse();
        response.setData("not base64!");

        var page = MemoryPage.of(0, response);

        assertEquals(MemoryPage.UNREADABLE, page.byteAt(0));
        assertEquals("Invalid base64 data from the debug adapter", page.error());
    }

    @Test
    public void testTheAddresses() {
        assertEquals(BigInteger.valueOf(0x7FFEEFBFF5A0L), MemoryAddress.parse("0x7ffeefbff5a0"));
        assertEquals(BigInteger.valueOf(10), MemoryAddress.parse(" 10 "));
        // An opaque memory reference, or no address
        assertNull(MemoryAddress.parse("frame1/locals/buf"));
        assertNull(MemoryAddress.parse("-16"));
        assertNull(MemoryAddress.parse(null));
        assertEquals("00007FFEEFBFF5A0", MemoryAddress.format(BigInteger.valueOf(0x7FFEEFBFF5A0L)));
        assertEquals("FFFFFFFFFFFFFFF0", MemoryAddress.format(new BigInteger("FFFFFFFFFFFFFFF0", 16)));
        assertEquals("+0x0010", MemoryAddress.formatOffset(16));
        assertEquals("-0x0010", MemoryAddress.formatOffset(-16));
    }

    private static ReadMemoryResponse response(String address, byte[] data, Integer unreadableBytes) {
        var response = new ReadMemoryResponse();
        response.setAddress(address);
        response.setData(Base64.getEncoder().encodeToString(data));
        response.setUnreadableBytes(unreadableBytes);
        return response;
    }
}
