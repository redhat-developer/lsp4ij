/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.server;

import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockConnectionProvider;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * A language server whose process can't tell its pid, as a process that the IDE's WSL agent starts, whose
 * {@link Process#pid()} throws {@link UnsupportedOperationException}, starts: the pid is only shown in the Language
 * Servers view (#2343).
 */
public class LanguageServerWithoutPidTest extends LSPCodeInsightFixtureTestCase {

    public LanguageServerWithoutPidTest() {
        super("*.ts");
    }

    @Override
    protected @NotNull MockLanguageServerDefinition createServerDefinition(boolean clientConfigurable) {
        return new MockLanguageServerDefinition(clientConfigurable, true) {
            @Override
            public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
                return new ConnectionProviderWithoutPid();
            }
        };
    }

    public void testALanguageServerWhoseProcessHasNoPidStarts() {
        var file = myFixture.configureByText("test.ts", "const x = 1;");

        var languageServers = awaitLanguageServers(file);

        assertEquals(1, languageServers.size());
        var wrapper = languageServers.get(0).getServerWrapper();
        assertNull("The Language Servers view shows no pid", wrapper.getCurrentProcessId());
        assertEquals(List.of("server-of-the-wsl-agent"), wrapper.getCurrentProcessCommandLine());
    }

    /**
     * A connection provider whose process can't tell its pid.
     */
    private static final class ConnectionProviderWithoutPid extends MockConnectionProvider implements ProcessDataProvider {

        private ConnectionProviderWithoutPid() {
            super(null);
        }

        @Override
        public @Nullable Long getPid() {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<String> getCommands() {
            return List.of("server-of-the-wsl-agent");
        }
    }
}
