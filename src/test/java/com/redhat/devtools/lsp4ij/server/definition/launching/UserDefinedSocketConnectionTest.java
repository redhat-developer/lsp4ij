/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.server.definition.launching;

import com.google.gson.JsonElement;
import com.intellij.openapi.application.PathManager;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.server.ServerProcessStart;
import com.redhat.devtools.lsp4ij.server.SocketStreamConnectionProvider;
import com.redhat.devtools.lsp4ij.server.SocketTestConnectingServer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Tests the connection to a user-defined language server in each transport: the provider its definition makes, the
 * port its command line takes, and the user's initialization options.
 */
public class UserDefinedSocketConnectionTest extends BasePlatformTestCase {

    public void testTheStandardInputAndOutputIsTheProcessStreams() {
        var definition = definition("server --stdio", null);

        assertInstanceOf(definition.createConnectionProvider(getProject()), UserDefinedStreamConnectionProvider.class);
    }

    public void testALanguageServerThatRunsAlreadyIsReachedOnTheLoopbackAddressWithoutAHost() {
        var definition = definition("", null);
        definition.setTransport(new UserDefinedTransport(UserDefinedTransport.Mode.ATTACH, null, 6005));

        var provider = assertInstanceOf(definition.createConnectionProvider(getProject()),
                UserDefinedSocketStreamConnectionProvider.class);

        assertSame(SocketStreamConnectionProvider.Direction.CONNECT, provider.getDirection());
        assertEquals(6005, provider.getPort());
        // on the JVM's loopback address, and then on the other one, as for a language server which listens on
        // localhost and gets the other address
        assertTrue(provider.toString(), provider.toString().contains("connect to " + bothLoopbackAddresses(6005)));
    }

    public void testABlankHostIsTheLoopbackAddress() {
        var definition = definition("", null);
        definition.setTransport(new UserDefinedTransport(UserDefinedTransport.Mode.ATTACH, "  ", 6005));

        var provider = definition.createConnectionProvider(getProject());

        assertTrue(provider.toString(), provider.toString().contains("connect to " + bothLoopbackAddresses(6005)));
    }

    public void testALanguageServerWithoutSettingsHasNoInitializationOptions() {
        var definition = definition("", "{\"provideFormatter\": true}");
        definition.setTransport(new UserDefinedTransport(UserDefinedTransport.Mode.ATTACH, null, 6005));
        var provider = assertInstanceOf(definition.createConnectionProvider(getProject()),
                UserDefinedSocketStreamConnectionProvider.class);

        // the definition isn't registered, so it has no settings
        assertNull(provider.getInitializationOptions(null));
        assertNull(provider.getExperimentalFeaturesPOJO());
    }

    public void testALanguageServerWhichListensIsReachedOnTheLoopbackAddress() {
        var definition = definition("server --port ${port}", null);
        definition.setTransport(new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_CONNECT, "example.com", 4389));

        var provider = assertInstanceOf(definition.createConnectionProvider(getProject()),
                UserDefinedSocketStreamConnectionProvider.class);

        assertSame(SocketStreamConnectionProvider.Direction.CONNECT, provider.getDirection());
        assertTrue(provider.toString(), provider.toString().contains("connect to " + bothLoopbackAddresses(4389)));
    }

    public void testAStartedLanguageServerGetsTheEnvironmentWhichItsStartCheckChecked() {
        var definition = definition("server --port ${port}", null);
        definition.setTransport(new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_ACCEPT, null, 0));
        definition.setUserEnvironmentVariables(Map.of("LSP4IJ_TEST_VARIABLE", "checked"));
        var provider = assertInstanceOf(definition.createConnectionProvider(getProject()),
                UserDefinedSocketStreamConnectionProvider.class);
        // The start check of the installer reads the environment of the start (#2502)
        assertEquals("checked", provider.getStartEnvironment().get("LSP4IJ_TEST_VARIABLE"));

        // Applied in the settings while the check runs
        definition.setUserEnvironmentVariables(Map.of("LSP4IJ_TEST_VARIABLE", "changed"));
        definition.setIncludeSystemEnvironmentVariables(false);

        // The start, with the same command line function, gets the environment which was checked (#2627)
        var environment = provider.getStartEnvironment();
        assertEquals("checked", environment.get("LSP4IJ_TEST_VARIABLE"));
        assertTrue("the system environment is still included, as when the check ran",
                environment.size() > 1);
    }

    public void testAStartedLanguageServerGetsThePathWhichItsStartCheckSets() {
        // Over stdio and over a socket, over the PATH of its own environment variables (#3017)
        for (var mode : List.of(UserDefinedTransport.Mode.STDIO, UserDefinedTransport.Mode.START_AND_ACCEPT)) {
            var definition = definition("server --port ${port}", null);
            definition.setTransport(new UserDefinedTransport(mode, null, 0));
            definition.setUserEnvironmentVariables(Map.of("PATH", "own"));
            var start = assertInstanceOf(definition.createConnectionProvider(getProject()), ServerProcessStart.class);
            assertEquals("own", start.getStartEnvironment().get("PATH"));

            start.setStartPath("runtime");

            assertEquals(mode.name(), "runtime", start.getStartEnvironment().get("PATH"));
        }
    }

    public void testAStartedLanguageServerConnectsToTheFreePortItsCommandLineTakes() throws Exception {
        var definition = definition(java(SocketTestConnectingServer.class) + " ${port}", null);
        definition.setTransport(new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_ACCEPT, null, 0));
        var provider = assertInstanceOf(definition.createConnectionProvider(getProject()),
                UserDefinedSocketStreamConnectionProvider.class);
        try {
            provider.start();
            int port = provider.getPort();
            assertTrue(port > 0);
            assertEquals(String.valueOf(port), provider.getCommands().get(provider.getCommands().size() - 1));

            provider.getOutputStream().write("ping\n".getBytes(StandardCharsets.UTF_8));
            provider.getOutputStream().flush();
            assertEquals("ping", readLine(provider.getInputStream()));
        } finally {
            provider.stop();
            var pid = provider.getPid();
            if (pid != null) {
                var process = ProcessHandle.of(pid);
                if (process.isPresent()) {
                    process.get().destroyForcibly();
                    // the bound only ends a hang
                    process.get().onExit().get(1, TimeUnit.HOURS);
                }
            }
        }
    }

    public void testTheInitializationOptionsAreTheUsersJson() {
        var definition = definition("", "{\"provideFormatter\": true}");
        definition.setTransport(new UserDefinedTransport(UserDefinedTransport.Mode.ATTACH, null, 6005));
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), definition, List.of());
        try {
            var provider = assertInstanceOf(definition.createConnectionProvider(getProject()),
                    UserDefinedSocketStreamConnectionProvider.class);

            JsonElement options = provider.getInitializationOptions(null);

            assertNotNull(options);
            assertTrue(options.getAsJsonObject().get("provideFormatter").getAsBoolean());
            assertNull("no experimental settings", provider.getExperimentalFeaturesPOJO());
        } finally {
            LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), definition);
        }
    }

    public void testEveryTransportSendsTheSameInitializationOptions() {
        var definition = definition("server --stdio", "{\"provideFormatter\": true}");
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), definition, List.of());
        try {
            Object overStdio = definition.createConnectionProvider(getProject()).getInitializationOptions(null);
            definition.setTransport(new UserDefinedTransport(UserDefinedTransport.Mode.ATTACH, null, 6005));
            Object overSocket = definition.createConnectionProvider(getProject()).getInitializationOptions(null);

            assertNotNull(overSocket);
            assertEquals(overStdio, overSocket);
        } finally {
            LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), definition);
        }
    }

    /**
     * Both loopback addresses with the port, as a provider names them without a host: the JVM's first, which is ::1 on
     * a JVM that prefers IPv6 addresses, and then the other one.
     */
    private static String bothLoopbackAddresses(int port) {
        String ipv4 = "127.0.0.1:" + port;
        String ipv6 = "[::1]:" + port;
        return InetAddress.getLoopbackAddress() instanceof Inet6Address ? ipv6 + " or " + ipv4 : ipv4 + " or " + ipv6;
    }

    private static UserDefinedLanguageServerDefinition definition(String commandLine, String initializationOptions) {
        return new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), null, "Server", null, null,
                commandLine, null, Map.of(), false, null, false, null, initializationOptions, null, null, null, null);
    }

    /**
     * Returns the command line which runs the given program of the tests in a Java process.
     */
    private static String java(Class<?> program) {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        return "\"" + java + "\" -cp \"" + PathManager.getJarPathForClass(program) + "\" " + program.getName();
    }

    private static String readLine(InputStream in) throws IOException {
        var line = new ByteArrayOutputStream();
        for (int b = in.read(); b != '\n'; b = in.read()) {
            if (b == -1) {
                throw new IOException("The connection ended before the line did: " + line);
            }
            line.write(b);
        }
        return line.toString(StandardCharsets.UTF_8);
    }
}
