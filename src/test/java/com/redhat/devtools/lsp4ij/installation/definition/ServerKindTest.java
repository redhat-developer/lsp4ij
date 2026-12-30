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

import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.installation.InstallQuestion;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor.ServerKind;

import java.util.List;

/**
 * The title of a notification says whether it is about a language server or a debug adapter (#2974).
 */
public class ServerKindTest extends BasePlatformTestCase {

    public void testTheKindFollowsTheName() {
        assertEquals("Ruby LSP (language server)", ServerKind.LANGUAGE_SERVER.describe("Ruby LSP", null));
        assertEquals("Ruby Debug (debug adapter)", ServerKind.DEBUG_ADAPTER.describe("Ruby Debug", null));
        assertEquals("Ruby LSP (language server, api)", ServerKind.LANGUAGE_SERVER.describe("Ruby LSP", "api"));
    }

    public void testANameWhichSaysTheKindStaysAsItIs() {
        assertEquals("PHP Language Server (php-lsp)",
                ServerKind.LANGUAGE_SERVER.describe("PHP Language Server (php-lsp)", null));
        assertEquals("Astro language server (api)",
                ServerKind.LANGUAGE_SERVER.describe("Astro language server", "api"));
        assertEquals("My Debug Adapter", ServerKind.DEBUG_ADAPTER.describe("My Debug Adapter", null));
        // The other kind isn't the one of the server
        assertEquals("Debug Adapter Tools (language server)",
                ServerKind.LANGUAGE_SERVER.describe("Debug Adapter Tools", null));
    }

    public void testTheQuestionSaysTheKind() {
        assertEquals("Install Ruby Debug (debug adapter)?", new InstallQuestion("Ruby Debug", List.of(),
                new InstallQuestion.ServerSettingsPage(ServerKind.DEBUG_ADAPTER, "ruby-debug")).getTitle());
        assertEquals("Without its settings, the kind is unknown", "Install Ruby Debug?",
                new InstallQuestion("Ruby Debug", List.of(), null).getTitle());
    }

    public void testAnInstallerNamesItsServerWithTheKindWhichItWasLoadedFor() {
        String json = "{\"name\": \"Ruby Debug\"}";
        var registry = ServerInstallerManager.getInstance();
        assertEquals("Ruby Debug (debug adapter)",
                registry.loadInstaller(json, ServerKind.DEBUG_ADAPTER).getNameWithKind());
        assertEquals("Ruby Debug", registry.loadInstaller(json).getNameWithKind());
    }
}
