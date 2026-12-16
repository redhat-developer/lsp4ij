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
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A user-defined language server and a user-defined debug adapter give their installer the default
 * {@code ${serverDist}} of their kind of server, the folder of its id, when it doesn't declare one (#2699).
 */
public class ServerDistOfUserDefinedServersTest extends BasePlatformTestCase {

    private static final String INSTALLER = """
            {
              "id": "my-server",
              "name": "My server"
            }""";

    public void testALanguageServerGivesItsInstallerTheFolderOfItsIdInTheLanguageServers() {
        var server = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), null, "My server", null,
                null, "my-server --stdio", null, Map.of(), false, null, false, null, null, null, null,
                INSTALLER, null);
        var installer = server.getServerInstallerDescriptor();
        assertNotNull(installer);
        assertEquals("$USER_HOME$/.lsp4ij/lsp/my-server",
                installer.getProperties().get(ServerInstallerDescriptor.SERVER_DIST_PROPERTY));
    }

    public void testADebugAdapterGivesItsInstallerTheFolderOfItsIdInTheDebugAdapters() {
        var server = new UserDefinedDebugAdapterServerDefinition(UUID.randomUUID().toString(), "My server",
                "my-server", List.of(), List.of());
        server.setInstallerConfiguration(INSTALLER);
        var installer = server.getServerInstallerDescriptor();
        assertNotNull(installer);
        assertEquals("$USER_HOME$/.lsp4ij/dap/my-server",
                installer.getProperties().get(ServerInstallerDescriptor.SERVER_DIST_PROPERTY));
    }
}
