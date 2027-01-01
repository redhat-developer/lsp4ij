/*******************************************************************************
 * Copyright (c) 2024 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.console;

import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry.UpdateServerDefinitionRequest;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerInfo.Row;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServersTestCase;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The Info tab of a language server in the LSP Consoles shows its setup as the settings have it, and follows their
 * changes, also for a language server which the project shares in {@code .lsp4ij/lsp/} (#2588, #3066).
 */
public class LSPConsoleProjectServerInfoTest extends ProjectLanguageServersTestCase {

    public void testTheInfoTabShowsTheCommandWithItsMacrosAndFollowsTheSettings() {
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        var panel = new LSPConsoleToolWindowPanel(getProject());
        try {
            var explorer = panel.getExplorer();
            PlatformTestUtil.waitWithEventsDispatching("The LSP Consoles must show the project server",
                    () -> explorer.findNodeForServer(projectServer) != null, IN_MEMORY_TIMEOUT_SECONDS);
            var infoPanel = panel.getInfoPanel(explorer.findNodeForServer(projectServer));
            assertNotNull(infoPanel);
            assertEquals(List.of(
                    new Row("Command:", "project-server"),
                    new Row("Transport:", "Standard input and output (stdio)"),
                    new Row("Mappings:", PATTERN)), infoPanel.getInfo().rows());

            // As an Apply of the settings page
            LanguageServersRegistry.getInstance().updateServerDefinition(new UpdateServerDefinitionRequest(
                    getProject(), projectServer, projectServer.getDisplayName(), null,
                    "$PROJECT_DIR$/server --token ${input:token}", null, Map.of("TOKEN", "a secret"), true,
                    mappings("*.other"), null, null, null, UserDefinedTransport.STDIO, null), true);

            PlatformTestUtil.waitWithEventsDispatching("The Info tab must show the new settings",
                    () -> !infoPanel.getInfo().rows().get(0).value().equals("project-server"),
                    IN_MEMORY_TIMEOUT_SECONDS);
            assertEquals("the command has its macros, whose values can be secrets, and no environment variables",
                    List.of(new Row("Command:", "$PROJECT_DIR$/server --token ${input:token}"),
                            new Row("Transport:", "Standard input and output (stdio)"),
                            new Row("Mappings:", "*.other")), infoPanel.getInfo().rows());
        } finally {
            Disposer.dispose(panel);
        }
    }
}
