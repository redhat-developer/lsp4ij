/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.installation.definition;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * An installer which doesn't declare {@code serverDist} installs its server into the folder of its {@code id}:
 * {@code ~/.lsp4ij/lsp/<id>} for a language server, {@code ~/.lsp4ij/dap/<id>} for a debug adapter (#2699).
 */
public class ServerDistDefaultTest {

    @Test
    void aLanguageServerInstallerWithoutServerDistInstallsIntoTheFolderOfItsId() {
        assertEquals("$USER_HOME$/.lsp4ij/lsp/my-server",
                serverDist(installer("my-server", null), ServerInstallerDescriptor.ServerKind.LANGUAGE_SERVER));
    }

    @Test
    void aDebugAdapterInstallerWithoutServerDistInstallsIntoTheFolderOfItsId() {
        assertEquals("$USER_HOME$/.lsp4ij/dap/my_adapter.2",
                serverDist(installer("my_adapter.2", null), ServerInstallerDescriptor.ServerKind.DEBUG_ADAPTER));
    }

    @Test
    void theServerDistThatAnInstallerDeclaresIsKept() {
        for (var kind : ServerInstallerDescriptor.ServerKind.values()) {
            assertEquals("/opt/my-server", serverDist(installer("my-server", "/opt/my-server"), kind), kind.name());
        }
        // Also another folder of ~/.lsp4ij, as the one that the CSS and ESLint language servers share
        assertEquals("$USER_HOME$/.lsp4ij/lsp/shared",
                serverDist(installer("my-server", "$USER_HOME$/.lsp4ij/lsp/shared"),
                        ServerInstallerDescriptor.ServerKind.LANGUAGE_SERVER));
    }

    @Test
    void anInstallerLoadedWithoutTheKindOfItsServerHasNoDefaultServerDist() {
        var descriptor = new InstallerTaskRegistry().loadInstaller(installer("my-server", null));
        assertFalse(descriptor.getProperties().containsKey(ServerInstallerDescriptor.SERVER_DIST_PROPERTY));
    }

    @Test
    void anInstallerWithoutAnIdWhichIsOneFolderNameHasNoDefaultServerDist() {
        assertNull(serverDist("""
                {"name": "No id"}""", ServerInstallerDescriptor.ServerKind.LANGUAGE_SERVER));
        assertNull(serverDist("""
                {"id": 42, "name": "A number"}""", ServerInstallerDescriptor.ServerKind.LANGUAGE_SERVER));
        for (String id : List.of("", " ", ".", "..", "../server", "a/b", "a\\\\b", ".hidden", "-option", "${id}",
                "$USER_HOME$", "my server", "C:server")) {
            assertNull(serverDist(installer(id, null), ServerInstallerDescriptor.ServerKind.DEBUG_ADAPTER), id);
        }
    }

    @Test
    void anInstallerWhoseIdWindowsDoesntTakeAsAFolderNameHasNoDefaultServerDist() {
        // Windows drops a period at the end, so that my-server. is the folder of my-server, and reserves the names of
        // its devices, also with an extension. The check is the same on every system (#2871).
        for (String id : List.of("my-server.", "my.server..", "_.", "con", "CON", "Aux", "prn", "NUL", "nul.server",
                "con.tar.gz", "com1", "COM9", "lpt1", "LPT9")) {
            for (var kind : ServerInstallerDescriptor.ServerKind.values()) {
                assertNull(serverDist(installer(id, null), kind), id + " " + kind.name());
            }
        }
    }

    @Test
    void anIdWhichOnlyStartsOrEndsLikeAReservedNameStillHasADefaultServerDist() {
        for (String id : List.of("console", "com10", "com0", "lpt", "nul-server", "my-con", "my.server", "_server",
                "a", "_", "my-server-", "my_server_", "v1.2")) {
            assertEquals("$USER_HOME$/.lsp4ij/lsp/" + id,
                    serverDist(installer(id, null), ServerInstallerDescriptor.ServerKind.LANGUAGE_SERVER), id);
        }
    }

    private static @Nullable String serverDist(@NotNull String installer,
                                               @NotNull ServerInstallerDescriptor.ServerKind kind) {
        return (String) new InstallerTaskRegistry().loadInstaller(installer, kind).getProperties()
                .get(ServerInstallerDescriptor.SERVER_DIST_PROPERTY);
    }

    private static @NotNull String installer(@NotNull String id, @Nullable String serverDist) {
        return """
                {
                  "id": "%s",
                  "name": "My server"%s
                }""".formatted(id, serverDist != null
                ? ",\n  \"properties\": {\"serverDist\": \"" + serverDist + "\"}"
                : "");
    }
}
