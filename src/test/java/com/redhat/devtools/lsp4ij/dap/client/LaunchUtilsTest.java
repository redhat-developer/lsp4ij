/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.client;

import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class LaunchUtilsTest {

    @Test
    void testGetDapParameters_withInteger() {
        String json = "{\"port\": 1234}";
        Map<String, Object> result = LaunchUtils.getDapParameters(json, null);

        assertTrue(result.containsKey("port"), "Result should contain key 'port'");
        assertInstanceOf(Integer.class, result.get("port"), "port should be an Integer");
        assertEquals(1234, result.get("port"));
    }

    @Test
    void testGetDapParameters_withDouble() {
        String json = "{\"timeout\": 1.5}";
        Map<String, Object> result = LaunchUtils.getDapParameters(json, null);

        assertInstanceOf(Double.class, result.get("timeout"), "timeout should be a Double");
        assertEquals(1.5, (Double) result.get("timeout"), 0.0001);
    }

    @Test
    void testGetDapParameters_withNestedObject() {
        String json = "{\"server\": {\"port\": 8080}}";
        Map<String, Object> result = LaunchUtils.getDapParameters(json, null);

        assertInstanceOf(Map.class, result.get("server"));
        Map<?, ?> server = (Map<?, ?>) result.get("server");

        assertInstanceOf(Integer.class, server.get("port"));
        assertEquals(8080, server.get("port"));
    }

    @Test
    void testGetDapParameters_withContextReplacement() {
        String json = "{\"program\": \"${file}\"}";
        Map<String, String> context = Map.of("${file}", "/path/to/app.js");

        Map<String, Object> result = LaunchUtils.getDapParameters(json, context);

        assertEquals("/path/to/app.js", result.get("program"));
    }

    @Test
    void testResolveAttachPort_withInteger() {
        String json = "{\"debug\": {\"port\": 3000}}";
        Map<String, Object> result = LaunchUtils.getDapParameters(json, null);

        int port = LaunchUtils.resolveAttachPort("$debug.port", result);
        assertEquals(3000, port);
    }

    @Test
    void testResolveAttachPort_withDouble() {
        String json = "{\"debug\": {\"port\": 1234.0}}";
        Map<String, Object> result = LaunchUtils.getDapParameters(json, null);

        int port = LaunchUtils.resolveAttachPort("$debug.port", result);
        assertEquals(1234, port);
    }

    @Test
    void testResolveAttachAddress_withNestedPath() {
        String json = "{\"connection\": {\"host\": \"127.0.0.1\"}}";
        Map<String, Object> result = LaunchUtils.getDapParameters(json, null);

        String address = LaunchUtils.resolveAttachAddress("$connection.host", result);
        assertEquals("127.0.0.1", address);
    }

    @Test
    void testResolveAttachPort_withBraces() {
        Map<String, Object> result = LaunchUtils.getDapParameters("{\"debug\": {\"port\": 3000}}", null);

        assertEquals(3000, LaunchUtils.resolveAttachPort("${debug.port}", result));
    }

    @Test
    void testResolveAttachAddress_withBraces() {
        Map<String, Object> result = LaunchUtils.getDapParameters("{\"connection\": {\"host\": \"127.0.0.1\"}}", null);

        assertEquals("127.0.0.1", LaunchUtils.resolveAttachAddress("${connection.host}", result));
    }

    @Test
    void testResolveAttachAddress_throughAValueWhichIsNoObject() {
        Map<String, Object> result = LaunchUtils.getDapParameters("{\"port\": 1234}", null);

        // "port" has no "host": unresolved, rather than the value of "port"
        assertEquals("?", LaunchUtils.resolveAttachAddress("$port.host", result));
        assertEquals(-1, LaunchUtils.resolveAttachPort("$port.number", result));
    }

    @Test
    void testGetParameterKey() {
        assertEquals("port", LaunchUtils.getParameterKey("$port"));
        assertEquals("port", LaunchUtils.getParameterKey("${port}"));
        assertEquals("connect.host", LaunchUtils.getParameterKey("${connect.host}"));
        assertEquals("connect.host", LaunchUtils.getParameterKey("$connect.host"));
        assertNull(LaunchUtils.getParameterKey("localhost"));
        assertNull(LaunchUtils.getParameterKey("5678"));
        assertNull(LaunchUtils.getParameterKey(""));
        assertNull(LaunchUtils.getParameterKey(null));
    }

    @Test
    void testResolveAttachPort_withFallback() {
        int port = LaunchUtils.resolveAttachPort("5678", Map.of());
        assertEquals(5678, port);
    }

    @Test
    void testResolveAttachPort_withInvalidFallback() {
        int port = LaunchUtils.resolveAttachPort("notANumber", Map.of());
        assertEquals(-1, port);
    }

    @Test
    void testGetDapParameters_withNestedContextReplacement() {
        String json = """
                {
                    "program": "${file}",
                    "settings": {
                        "cwd": "${workspaceFolder}"
                    }
                }
                """;

        Map<String, String> context = Map.of(
                "${file}", "/project/src/app.js",
                "${workspaceFolder}", "/project");

        Map<String, Object> result = LaunchUtils.getDapParameters(json, context);

        assertEquals("/project/src/app.js", result.get("program"));

        Map<?, ?> settings = (Map<?, ?>) result.get("settings");
        assertEquals("/project", settings.get("cwd"));
    }

    @Test
    void testGetDapParameters_withArrayContextReplacement() {
        String json = """
                {
                    "args": ["${file}", "--verbose"]
                }
                """;

        Map<String, String> context = Map.of("${file}", "/project/src/app.js");

        Map<String, Object> result = LaunchUtils.getDapParameters(json, context);

        assertEquals(
                java.util.List.of("/project/src/app.js", "--verbose"),
                result.get("args"));
}
    @Test
    void testGetDapParameters_withWindowsPathContext() {
        String json = """
                {
                    "program": "${file}"
                }
                """;

        Map<String, String> context =
                new LaunchUtils.LaunchContext("C:\\work\\app.py", null);

        Map<String, Object> result =
                LaunchUtils.getDapParameters(json, context);

        assertEquals("C:\\work\\app.py", result.get("program"));
    }

    /**
     * In the command which starts a debug adapter, as the one of the ruby-rdbg template, {@code ${file}} is the path as
     * it is, which the double quotes keep in one argument, also with a space (#2628).
     */
    @Test
    void testFillFileInCommand_withWindowsPathWithASpace() {
        String command = LaunchUtils.fillFileInCommand("rdbg --open --port ${port} --stop-at-load \"${file}\"",
                "C:\\Users\\Jane Doe\\hello.rb");

        assertEquals(List.of("rdbg", "--open", "--port", "${port}", "--stop-at-load", "C:\\Users\\Jane Doe\\hello.rb"),
                CommandUtils.createCommands(command));
    }

    @Test
    void testFillFileInCommand_withoutAFile() {
        String command = "rdbg --open --port ${port} --stop-at-load \"${file}\"";

        assertEquals(command, LaunchUtils.fillFileInCommand(command, null));
        assertEquals(command, LaunchUtils.fillFileInCommand(command, ""));
    }


}
