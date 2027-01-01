/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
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

import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.client.LanguageClientImpl;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.VSCodeSettings;
import com.redhat.devtools.lsp4ij.settings.VSCodeSettings.Use;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The detail of a language server in the LSP console keeps the edits which aren't applied yet when its settings of
 * {@code .vscode/settings.json} change, or are turned off (#2920): its stored settings stay the same.
 */
public class LSPConsoleVSCodeSettingsTest extends BasePlatformTestCase {

    private static final int TIMEOUT_SECONDS = 30;
    private static final String EDITED = "{\"server\": {\"edited\": true}}";

    private UserDefinedLanguageServerDefinition definition;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        definition = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), null, "Test server", null,
                null, "test-server", "", Map.of(), false, "{\"server\": {}}", true, null, null, null, "", "", null);
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), definition, List.of());
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            // The light project outlives the test
            VSCodeSettings.getInstance(getProject()).setUsed(true);
            WriteAction.runAndWait(() -> createFolder().delete(this));
            NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
            LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), definition);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testAChangeOfTheFileOrOfItsUseKeepsTheEditsOfTheDetail() throws IOException {
        var settings = VSCodeSettings.getInstance(getProject());
        write(1);
        var panel = new LSPConsoleToolWindowPanel(getProject());
        try {
            var explorer = panel.getExplorer();
            PlatformTestUtil.waitWithEventsDispatching("the LSP console must show the language server",
                    () -> explorer.findNodeForServer(definition) != null, TIMEOUT_SECONDS);
            var detail = panel.getDetailView(Objects.requireNonNull(explorer.findNodeForServer(definition)));
            assertNotNull(detail);
            PlatformTestUtil.waitWithEventsDispatching("the file must be read",
                    () -> settings.getUse(definition) == Use.USED, TIMEOUT_SECONDS);
            detail.setConfigurationContent(EDITED);
            var client = new SettingsClient(getProject());
            Disposer.register(getTestRootDisposable(), client);
            var wrapper = new LanguageServerWrapper(getProject(), definition);
            Disposer.register(getTestRootDisposable(), wrapper);
            client.setServerWrapper(wrapper);
            // What the language server gets as it starts, which the changes below replace
            settings.beforeConfigurationSent(client);

            settings.setUsed(false);
            assertEquals("turned off", 1, client.changes.get());
            assertEquals("turned off", EDITED, detail.getConfigurationContent());

            settings.setUsed(true);
            assertEquals("turned on", 2, client.changes.get());
            assertEquals("turned on", EDITED, detail.getConfigurationContent());
            write(2);
            PlatformTestUtil.waitWithEventsDispatching("the language server must be told that the file changed",
                    () -> client.changes.get() == 3, TIMEOUT_SECONDS);
            assertEquals("the file changed", EDITED, detail.getConfigurationContent());
            assertTrue(detail.isModified());
        } finally {
            Disposer.dispose(panel);
        }
    }

    private void write(int level) throws IOException {
        WriteAction.runAndWait(() -> VfsUtil.saveText(createFolder().findOrCreateChildData(this, "settings.json"),
                "{\"server.level\": " + level + "}"));
    }

    private @NotNull VirtualFile createFolder() throws IOException {
        return VfsUtil.createDirectoryIfMissing(getProject().getBasePath() + "/.vscode");
    }

    /**
     * The client of a language server which runs, which counts the changes of the settings that it is told.
     */
    private static final class SettingsClient extends LanguageClientImpl {

        private final AtomicInteger changes = new AtomicInteger();

        private SettingsClient(@NotNull Project project) {
            super(project);
        }

        @Override
        public void triggerChangeConfiguration() {
            changes.incrementAndGet();
            // As the configuration is sent
            VSCodeSettings.getInstance(getProject()).beforeConfigurationSent(this);
        }
    }
}
