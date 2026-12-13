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

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

/**
 * Tests with {@link NetworkAddressExtractor#extract(String)}
 */
public class NetworkAddressExtractorTest {

    @Test
    public void nullInput() {
        assertExtract("Debug server listening at",
                null,
                false,
                null,
                null);
    }

    @Test
    public void emptyInput() {
        assertExtract("Debug server listening at",
                "",
                false,
                null,
                null);
    }

    @Test
    public void vscode_debug_js() {
        assertExtract("Debug server listening at",
                "node /home/path/to/dap/js-debug-dap-v1.96.0/js-debug/src/dapDebugServer.js 56425 127.0.0.1",
                false,
                null,
                null);

        assertExtract("Debug server listening at",
                "Debug server listening at 127.0.0.1:56425",
                true,
                null,
                null);
    }

    @Test
    public void vscode_debug_js_pattern() {
        assertExtract("Debug server listening at ${address}:${port}",
                "node /home/path/to/dap/js-debug-dap-v1.96.0/js-debug/src/dapDebugServer.js 56425 127.0.0.1",
                false,
                null,
                null);

        assertExtract("Debug server listening at ${address}:${port}",
                "Debug server listening at 127.0.0.1:56425",
                true,
                "127.0.0.1",
                "56425");
    }

    @Test
    public void go_delve() {
        assertExtract("DAP server listening at: ${address}:${port}",
                "dlv dap",
                false,
                null,
                null);

        assertExtract("DAP server listening at: ${address}:${port}",
                "DAP server listening at: 127.0.0.1:61537",
                true,
                "127.0.0.1",
                "61537");
    }

    @Test
    public void ruby_rdbg() {
        // As rdbg prints it on its standard error, once it listens: in parentheses, which are no group of a regex here
        String pattern = "DEBUGGER: Debugger can attach via TCP/IP (${address}:${port})";
        assertExtract(pattern,
                "DEBUGGER: Debugger can attach via TCP/IP (127.0.0.1:53513)",
                true,
                "127.0.0.1",
                "53513");

        // As the output of its process gives it, with its line separator
        assertExtract(pattern,
                "DEBUGGER: Debugger can attach via TCP/IP (127.0.0.1:53513)\n",
                true,
                "127.0.0.1",
                "53513");

        // With RUBY_DEBUG_HOST=::1, rdbg writes the IPv6 address in brackets: the client connects to it without them
        assertExtract(pattern,
                "DEBUGGER: Debugger can attach via TCP/IP ([::1]:12345)",
                true,
                "::1",
                "12345");

        // The line which rdbg prints next
        assertExtract(pattern,
                "DEBUGGER: wait for debugger connection...",
                false,
                null,
                null);

        // The pattern of the ruby-rdbg template before #2628, which rdbg never prints
        assertExtract("Debug server listening at ",
                "DEBUGGER: Debugger can attach via TCP/IP (127.0.0.1:53513)",
                false,
                null,
                null);
    }

    @Test
    public void ipv6AddressInBrackets() {
        String pattern = "DAP server listening at: ${address}:${port}";
        assertExtract(pattern, "DAP server listening at: [::1]:61537", true, "::1", "61537");
        assertExtract(pattern, "DAP server listening at: [0:0:0:0:0:0:0:1]:61537", true, "0:0:0:0:0:0:0:1", "61537");
        // With a zone which names an interface of macOS, which Linux and Windows haven't
        assertExtract(pattern, "DAP server listening at: [fe80::1%en0]:61537", true, "fe80::1%en0", "61537");
        assertExtract(pattern, "DAP server listening at: [::ffff:127.0.0.1]:61537", true, "::ffff:127.0.0.1", "61537");

        // Without brackets, the colons of an IPv6 address can't be told apart from the one before the port
        assertExtract(pattern, "DAP server listening at: ::1:61537", false, null, null);
    }

    @Test
    public void wildcardAddresses() {
        // A DAP server which listens on all the addresses of the machine: the client connects to the loopback
        // addresses, as without an address, since a connection to the wildcard address fails on Windows
        String pattern = "DAP server listening at: ${address}:${port}";
        assertExtract(pattern, "DAP server listening at: 0.0.0.0:61537", true, null, "61537");
        assertExtract(pattern, "DAP server listening at: [::]:61537", true, null, "61537");
        assertExtract(pattern, "DAP server listening at: [0:0:0:0:0:0:0:0]:61537", true, null, "61537");
        // Other addresses, which look alike, stay
        assertExtract(pattern, "DAP server listening at: 0.0.0.1:61537", true, "0.0.0.1", "61537");
        assertExtract(pattern, "DAP server listening at: [::1]:61537", true, "::1", "61537");
    }

    @Test
    public void ipv4AddressesAndHostNames() {
        String pattern = "DAP server listening at: ${address}:${port}";
        assertExtract(pattern, "DAP server listening at: 192.168.1.10:61537", true, "192.168.1.10", "61537");
        assertExtract(pattern, "DAP server listening at: localhost:61537", true, "localhost", "61537");
        assertExtract(pattern, "DAP server listening at: my-host.example.com:61537", true, "my-host.example.com",
                "61537");
    }

    @Test
    public void addressAndPortMatchWhereThePatternPutsThem() {
        assertExtract("Listening on port ${port}", "Listening on port 52714", true, null, "52714");
        // The text after the end of the pattern doesn't matter
        assertExtract("Listening on port ${port}", "Listening on port 52714 (pid 42)", true, null, "52714");

        // ${port} doesn't take a number further on in the line
        assertExtract("Listening on port ${port}", "Listening on port number 52714", false, null, null);
        assertExtract("DAP server listening at: ${address}:${port}",
                "DAP server listening at: soon, on 127.0.0.1:61537",
                false,
                null,
                null);
    }

    @Test
    public void pattern() {
        String pattern = "DAP server listening at: ${address}:${port}";
        assertEquals(pattern, new NetworkAddressExtractor(pattern).getPattern());
    }

    private static void assertExtract(@NotNull String pattern,
                              @Nullable String input,
                              boolean expectedMatches,
                              @Nullable String expectedAddress,
                              @Nullable String expectedPort) {
        NetworkAddressExtractor extractor = new NetworkAddressExtractor(pattern);
        ExtractorResult result = extractor.extract(input);
        assertEquals(expectedMatches, result.matches());
        assertEquals(expectedAddress, result.address());
        assertEquals(expectedPort, result.port());
    }
}
