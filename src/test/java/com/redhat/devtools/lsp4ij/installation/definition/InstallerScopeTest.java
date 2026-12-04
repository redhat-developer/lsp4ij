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
package com.redhat.devtools.lsp4ij.installation.definition;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The {@code scope} of an {@code installer.json} says where the installer installs its server: {@code "global"} into
 * the user's environment outside LSP4IJ, which LSP4IJ asks before, and {@code "lsp4ij"}, or no scope, for LSP4IJ alone
 * (#1958). A scope that LSP4IJ doesn't know asks, as the safe choice.
 */
public class InstallerScopeTest {

    @Test
    void anInstallerWithoutAScopeInstallsForLsp4ij() {
        assertEquals(ServerInstallerDescriptor.Scope.LSP4IJ, scopeOf(""));
    }

    @Test
    void theScopeLsp4ijInstallsForLsp4ij() {
        assertEquals(ServerInstallerDescriptor.Scope.LSP4IJ, scopeOf("\"scope\": \"lsp4ij\","));
    }

    @Test
    void theScopeGlobalInstallsIntoTheUsersEnvironment() {
        assertEquals(ServerInstallerDescriptor.Scope.GLOBAL, scopeOf("\"scope\": \"global\","));
    }

    @Test
    void aScopeThatLsp4ijDoesNotKnowCountsAsGlobal() {
        assertEquals(ServerInstallerDescriptor.Scope.GLOBAL, scopeOf("\"scope\": \"system\","));
    }

    @Test
    void theScopeIgnoresCaseAndSpaces() {
        assertEquals(ServerInstallerDescriptor.Scope.LSP4IJ, scopeOf("\"scope\": \" LSP4IJ \","));
        assertEquals(ServerInstallerDescriptor.Scope.GLOBAL, scopeOf("\"scope\": \"Global\","));
    }

    @Test
    void aScopeWhichIsNotAStringCountsAsGlobal() {
        assertEquals(ServerInstallerDescriptor.Scope.GLOBAL, scopeOf("\"scope\": [\"global\"],"));
        assertEquals(ServerInstallerDescriptor.Scope.GLOBAL, scopeOf("\"scope\": true,"));
        assertEquals(ServerInstallerDescriptor.Scope.GLOBAL, scopeOf("\"scope\": {},"));
    }

    @Test
    void aNullScopeIsNoScope() {
        assertEquals(ServerInstallerDescriptor.Scope.LSP4IJ, scopeOf("\"scope\": null,"));
    }

    private static @NotNull ServerInstallerDescriptor.Scope scopeOf(@NotNull String scope) {
        return new InstallerTaskRegistry().loadInstaller("""
                {
                  "name": "server",
                  %s
                  "check": {},
                  "run": {}
                }""".formatted(scope)).getScope();
    }
}
