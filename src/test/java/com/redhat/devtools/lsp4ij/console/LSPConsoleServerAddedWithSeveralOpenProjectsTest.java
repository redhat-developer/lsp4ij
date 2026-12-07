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
package com.redhat.devtools.lsp4ij.console;

import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.extensions.PluginId;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerTreeNode;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.extension.ExtensionServerInstancesTest;
import com.redhat.devtools.lsp4ij.server.definition.extension.ServerExtensionPointBean;
import org.jetbrains.annotations.NotNull;

import javax.swing.tree.DefaultMutableTreeNode;
import java.util.Collections;
import java.util.Objects;

/**
 * A language server which a plugin installed without a restart brings, while several projects are open, shows once in
 * the LSP Consoles of a project, although the registry tells of it once for each open project (#2530).
 */
public class LSPConsoleServerAddedWithSeveralOpenProjectsTest extends LSPCodeInsightFixtureTestCase {

    private Disposable otherProjectLifetime;

    public LSPConsoleServerAddedWithSeveralOpenProjectsTest() {
        // The language server of the fixture serves none of the files of the test
        super("*.unused");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // Closed before the fixture's tear down, which checks that nothing of the test is left open
        otherProjectLifetime = Disposer.newDisposable();
        PlatformTestUtil.loadAndOpenProject(FileUtil.createTempDirectory("otherProject", null, true).toPath(),
                otherProjectLifetime);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            Disposer.dispose(otherProjectLifetime);
        } finally {
            super.tearDown();
        }
    }

    public void testALanguageServerOfAPluginShowsOnceWhileSeveralProjectsAreOpen() {
        assertTrue("the test needs several open projects", ProjectManager.getInstance().getOpenProjects().length >= 2);
        var panel = new LSPConsoleToolWindowPanel(myFixture.getProject());
        var unload = Disposer.newDisposable();
        try {
            // The LSP Consoles have loaded the language servers which they show
            NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

            // As a plugin installed without a restart brings its language server
            var extension = new ServerExtensionPointBean();
            extension.id = "brought-by-a-plugin";
            extension.name = "Brought by a plugin";
            extension.factoryClass = ExtensionServerInstancesTest.FactoryWithoutRoot.class.getName();
            extension.setPluginDescriptor(Objects.requireNonNull(PluginManagerCore.getPlugin(PluginId.getId("com.redhat.devtools.lsp4ij"))));
            ServerExtensionPointBean.EP_NAME.getPoint().registerExtension(extension, unload);
            var definition = LanguageServersRegistry.getInstance().getServerDefinition(extension.id);
            assertNotNull(definition);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

            assertEquals("the language server shows once", 1, countNodes(panel, definition));

            // As the plugin is unloaded
            Disposer.dispose(unload);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertEquals("the language server shows no more", 0, countNodes(panel, definition));
        } finally {
            Disposer.dispose(unload);
            Disposer.dispose(panel);
        }
    }

    private static int countNodes(@NotNull LSPConsoleToolWindowPanel panel, @NotNull LanguageServerDefinition definition) {
        var root = (DefaultMutableTreeNode) panel.getExplorer().getTreeModel().getRoot();
        return (int) Collections.list(root.children()).stream()
                .filter(node -> node instanceof LanguageServerTreeNode serverNode && serverNode.getServerDefinition() == definition)
                .count();
    }
}
