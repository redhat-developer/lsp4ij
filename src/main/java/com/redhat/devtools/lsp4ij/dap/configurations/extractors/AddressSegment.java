/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.configurations.extractors;

import com.google.common.net.InetAddresses;

/**
 * The address segment ${address}: a host name, an IPv4 address, or an IPv6 address in brackets, as rdbg prints it in
 * {@code [::1]:12345}, where a colon also separates the port.
 */
public class AddressSegment extends DynamicSegment {

    public AddressSegment() {
        super("${address}", "\\[[0-9A-Fa-f:.]+(?:%[\\w.-]+)?\\]|[\\w.-]+", DynamicSegmentType.ADDRESS);
    }

    /**
     * Returns the address to connect to: the address without the brackets of an IPv6 address, as {@code InetAddress}
     * takes it, or null for an address which stands for all the addresses of the machine, as {@code 0.0.0.0} or
     * {@code [::]}, which a DAP server listens on, but which isn't one to connect to: a connection to it fails on
     * Windows. Without an address, the client connects to the loopback addresses, which the DAP server listens on too.
     */
    @Override
    protected String toValue(String matched) {
        String address = matched.startsWith("[") && matched.endsWith("]")
                ? matched.substring(1, matched.length() - 1)
                : matched;
        // Only an IP address can stand for all addresses: a host name is never looked up. Without the zone of a
        // link-local IPv6 address, as en0 in fe80::1%en0, which names an interface: Guava looks the interface up, and
        // fails on a machine which hasn't it
        int zone = address.indexOf('%');
        String ip = zone < 0 ? address : address.substring(0, zone);
        return InetAddresses.isInetAddress(ip) && InetAddresses.forString(ip).isAnyLocalAddress()
                ? null
                : address;
    }

}
