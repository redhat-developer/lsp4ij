/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.settings.ui;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.BaseProjectDirectories;
import com.intellij.openapi.project.BaseProjectDirectoriesListener;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.treeStructure.Tree;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.client.features.FileUriSupport;
import com.redhat.devtools.lsp4ij.features.workspaceFolder.ConfigurableWorkspaceFolderStrategy;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.tree.TreePath;
import java.awt.Cursor;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Tests the preview of the workspace folders tab with one language server instance per folder.
 */
public class WorkspaceFoldersPanelTest extends BasePlatformTestCase {

    // Only ends a hang: a wait whose condition is met returns at once
    private static final int TIMEOUT = 60;

    private WorkspaceFoldersPanel panel;
    /**
     * The content roots that the test added, which the end of the test removes if the test hasn't, as when it failed
     * before it could.
     */
    private final List<VirtualFile> contentRoots = new ArrayList<>();
    /**
     * The content roots that the test added which became base directories of the light project, whose removal IntelliJ
     * tells the listeners of.
     */
    private final Set<VirtualFile> baseDirectoryRoots = ConcurrentHashMap.newKeySet();
    /**
     * The base directories whose removal IntelliJ told the listeners of.
     */
    private final Set<VirtualFile> removedBaseDirectories = ConcurrentHashMap.newKeySet();

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(BaseProjectDirectories.Companion.getTOPIC(),
                (BaseProjectDirectoriesListener) (project, diff) -> removedBaseDirectories.addAll(diff.getRemoved()));
        panel = new WorkspaceFoldersPanel(getProject(), new ConfigurableWorkspaceFolderStrategy());
        waitForThePreview();
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            Disposer.dispose(panel);
            removeTheRoots();
        } finally {
            super.tearDown();
        }
    }

    /**
     * Removes the content roots that the test added and are still there, and waits until IntelliJ has told the listeners
     * of the base directories of the project that each of those roots which became a base directory is no longer one.
     * The light project is kept for the next test, and IntelliJ computes its base directories from its content roots in
     * the background: a change that it tells once the end of the test has disposed the light project temporarily fails,
     * and IntelliJ then stops computing them for the rest of the JVM. A later test whose preview takes the base
     * directories, as the root type PROJECT_BASE does, then has no folder for its root. A root that never became a base
     * directory is removed without a wait, as IntelliJ tells nothing of it.
     */
    private void removeTheRoots() {
        var remaining = Arrays.asList(ModuleRootManager.getInstance(getModule()).getContentRoots());
        contentRoots.stream()
                .filter(remaining::contains)
                .forEach(root -> PsiTestUtil.removeContentEntry(getModule(), root));
        PlatformTestUtil.waitWithEventsDispatching(() -> "IntelliJ must tell that the base directories of the project "
                        + "no longer have " + baseDirectoryRoots + ", but it told so only of " + removedBaseDirectories,
                () -> removedBaseDirectories.containsAll(baseDirectoryRoots), TIMEOUT);
    }

    public void testEachRootIsAnInstance() throws IOException {
        var root = localSourceRoot();
        try {
            configure("{\"serverInstances\": {\"rootType\": \"SOURCE_ROOTS\"}}");

            assertTrue(rows().toString(), rows().stream().anyMatch(row ->
                    row.contains(root.getPath()) && row.contains("(own language server instance)")));
        } finally {
            PsiTestUtil.removeContentEntry(getModule(), root);
        }
    }

    public void testAFolderGoesWithTheInitializeRequestWithoutInstances() throws IOException {
        var root = localSourceRoot();
        try {
            configure("{\"rootType\": \"SOURCE_ROOTS\"}");

            assertTrue(rows().toString(), rows().stream().anyMatch(row ->
                    row.contains(root.getPath()) && row.contains("(initialize request)")));
        } finally {
            PsiTestUtil.removeContentEntry(getModule(), root);
        }
    }

    public void testTheInitializeModeDoesNotApplyWithInstances() throws IOException {
        var root = localSourceRoot();
        try {
            configure("{\"serverInstances\": {\"rootType\": \"SOURCE_ROOTS\"}, \"lazy\": true}");
            var checkBox = UIUtil.findComponentOfType(panel, JBCheckBox.class);
            assertNotNull(checkBox);
            assertFalse(checkBox.isEnabled());

            checkBox.setSelected(true);
            configure("{\"serverInstances\": {\"rootType\": \"SOURCE_ROOTS\"}, \"lazy\": true}");

            assertTrue(rows().toString(), rows().stream().anyMatch(row ->
                    row.contains(root.getPath()) && row.contains("(own language server instance)")));
        } finally {
            PsiTestUtil.removeContentEntry(getModule(), root);
        }
    }

    public void testTheRootOfATestedFileIsAnInstance() throws IOException {
        var directory = localContentRoot().toNioPath();
        Files.writeString(directory.resolve("lsp4ij-test-marker"), "");
        var folder = localFile(directory);
        var json = "{\"serverInstances\": {\"markers\": [\"lsp4ij-test-marker\"]}}";
        usePanelWith(json);

        test(localFile(Files.writeString(directory.resolve("one.txt"), "")));

        assertTrue(rows().toString(), rows().stream().anyMatch(row ->
                row.contains(folder.getPath()) && row.contains("(own language server instance)")));

        // A changed configuration tests the file again
        configure(json);

        assertTrue(rows().toString(), rows().stream().anyMatch(row ->
                row.contains(folder.getPath()) && row.contains("(own language server instance)")));
    }

    public void testTheRowOfAnInstanceIsNoLink() throws IOException {
        var root = localSourceRoot();
        try {
            configure("{\"serverInstances\": {\"rootType\": \"SOURCE_ROOTS\"}}");

            assertEquals(Cursor.DEFAULT_CURSOR, cursorOverTheRowOf(root));
        } finally {
            PsiTestUtil.removeContentEntry(getModule(), root);
        }
    }

    public void testTheRowOfAFolderIsALink() throws IOException {
        var root = localSourceRoot();
        try {
            configure("{\"rootType\": \"SOURCE_ROOTS\"}");

            assertEquals(Cursor.HAND_CURSOR, cursorOverTheRowOf(root));
        } finally {
            PsiTestUtil.removeContentEntry(getModule(), root);
        }
    }

    public void testAFolderInsideAnInstanceIsARowBelowIt() throws IOException {
        var directory = localContentRoot().toNioPath();
        Files.writeString(directory.resolve("instance-marker"), "");
        Files.createDirectories(directory.resolve("src"));
        Files.writeString(directory.resolve("src/folder-marker"), "");
        var file = localFile(Files.writeString(directory.resolve("src/one.txt"), ""));
        usePanelWith("{\"serverInstances\": {\"markers\": [\"instance-marker\"]}, \"markers\": [\"folder-marker\"]}");

        test(file);

        var rows = rows();
        assertEquals(rows.toString(), 3, rows.size());
        assertTrue(rows.toString(), rows.get(0).contains(localFile(directory).getPath()) && rows.get(0).contains("(own language server instance)"));
        assertTrue(rows.toString(), rows.get(1).contains(file.getParent().getPath()) && rows.get(1).contains("(workspace/didChangeWorkspaceFolders notification)"));
        assertTrue(rows.toString(), rows.get(2).contains("one.txt"));
    }

    public void testAFolderOutsideAnInstanceGivesItsRoot() throws IOException {
        var directory = localContentRoot().toNioPath();
        Files.writeString(directory.resolve("folder-marker"), "");
        Files.createDirectories(directory.resolve("instance"));
        Files.writeString(directory.resolve("instance/instance-marker"), "");
        var file = localFile(Files.writeString(directory.resolve("instance/one.txt"), ""));
        usePanelWith("{\"serverInstances\": {\"markers\": [\"instance-marker\"]}, \"markers\": [\"folder-marker\"]}");

        test(file);

        var rows = rows();
        assertEquals(rows.toString(), 2, rows.size());
        assertTrue(rows.toString(), rows.get(0).contains(file.getParent().getPath()) && rows.get(0).contains("(own language server instance)"));
        assertTrue(rows.toString(), rows.get(1).contains("one.txt"));
    }

    public void testRemovingTheLastFileOfAFolderRemovesItsInstanceToo() throws IOException {
        var directory = localContentRoot().toNioPath();
        Files.writeString(directory.resolve("instance-marker"), "");
        Files.createDirectories(directory.resolve("src"));
        Files.writeString(directory.resolve("src/folder-marker"), "");
        var file = localFile(Files.writeString(directory.resolve("src/one.txt"), ""));
        usePanelWith("{\"serverInstances\": {\"markers\": [\"instance-marker\"]}, \"markers\": [\"folder-marker\"]}");
        test(file);
        assertEquals(rows().toString(), 3, rows().size());

        panel.getWorkspaceFoldersTree().setSelectionRow(2);
        panel.removeSelectedFile();

        assertEmpty(rows());
    }

    public void testAPreviewWithoutFilesSaysThatTheInstancesComeWithThem() {
        configure("{\"serverInstances\": {\"markers\": [\"lsp4ij-test-marker\"]}}");

        assertTrue(((Tree) panel.getWorkspaceFoldersTree()).getEmptyText().toString(),
                ((Tree) panel.getWorkspaceFoldersTree()).getEmptyText().toString().contains("Open a file"));
    }

    public void testAPreviewWithRootTypeNoneSaysThatThereAreNoFolders() {
        configure("{\"rootType\": \"NONE\"}");

        assertTrue(((Tree) panel.getWorkspaceFoldersTree()).getEmptyText().toString(),
                ((Tree) panel.getWorkspaceFoldersTree()).getEmptyText().toString().contains("No workspace folders"));
    }

    public void testATestedFileWithoutInstancesKeepsItsRow() throws IOException {
        var directory = localDirectory();
        Files.writeString(directory.resolve("folder-marker"), "");
        var file = localFile(Files.writeString(directory.resolve("one.txt"), ""));
        usePanelWith("{\"markers\": [\"folder-marker\"]}");

        test(file);

        // With markers, the folder comes with the first file of it, as a refresh says too
        assertEquals(rows().toString(), 2, rows().size());
        assertTrue(rows().toString(), rows().get(0).contains("(workspace/didChangeWorkspaceFolders notification)"));
        configure("{\"markers\": [\"folder-marker\"]}");
        assertTrue(rows().toString(), rows().get(0).contains("(workspace/didChangeWorkspaceFolders notification)"));
    }

    public void testAFileWithoutARootGetsNoInstance() throws IOException {
        configure("{\"serverInstances\": {}}");

        test(localFileOutsideOfTheProject());

        assertTrue(rows().toString(), rows().stream().anyMatch(row -> row.contains("(No root: no language server instance)")));
    }

    public void testAFileWithoutAFolderHasNoRootWithoutInstances() throws IOException {
        configure("{}");

        test(localFileOutsideOfTheProject());

        assertTrue(rows().toString(), rows().stream().anyMatch(row -> row.contains("(No root)")));
    }

    public void testTheRefreshAsksTheStrategyOffTheUiThread() throws IOException {
        var directory = localDirectory();
        Files.writeString(directory.resolve("instance-marker"), "");
        var file = localFile(Files.writeString(directory.resolve("one.txt"), ""));
        List<Boolean> onTheUiThread = new CopyOnWriteArrayList<>();
        var json = "{\"serverInstances\": {\"markers\": [\"instance-marker\"]}}";
        var strategy = new ConfigurableWorkspaceFolderStrategy() {
            @Override
            public @Nullable WorkspaceFolder getServerInstanceRoot(@NotNull VirtualFile file,
                                                                   @NotNull Project project,
                                                                   @NotNull FileUriSupport fileUriSupport) {
                onTheUiThread.add(ApplicationManager.getApplication().isDispatchThread());
                return super.getServerInstanceRoot(file, project, fileUriSupport);
            }
        };
        strategy.configure(json);
        Disposer.dispose(panel);
        panel = new WorkspaceFoldersPanel(getProject(), strategy);
        waitForThePreview();
        test(file);
        onTheUiThread.clear();

        // A changed configuration tests the file again
        configure(json);

        assertNotEmpty(onTheUiThread);
        assertFalse(onTheUiThread.toString(), onTheUiThread.contains(true));
    }

    public void testAFileLocatedBeforeAChangedConfigurationIsLocatedAgain() throws IOException, InterruptedException {
        var directory = localContentRoot().toNioPath();
        Files.writeString(directory.resolve("outer-marker"), "");
        Files.createDirectories(directory.resolve("inner"));
        Files.writeString(directory.resolve("inner/inner-marker"), "");
        var tested = localFile(Files.writeString(directory.resolve("inner/one.txt"), ""));
        var located = new CountDownLatch(1);
        var changed = new CountDownLatch(1);
        var strategy = new ConfigurableWorkspaceFolderStrategy() {
            @Override
            public @Nullable WorkspaceFolder getServerInstanceRoot(@NotNull VirtualFile file,
                                                                   @NotNull Project project,
                                                                   @NotNull FileUriSupport fileUriSupport) {
                var root = super.getServerInstanceRoot(file, project, fileUriSupport);
                if (file.equals(tested) && located.getCount() > 0) {
                    // The root is chosen with the configuration that the strategy has now, which changes meanwhile
                    located.countDown();
                    try {
                        assertTrue(changed.await(TIMEOUT, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                }
                return root;
            }
        };
        strategy.configure("{\"serverInstances\": {\"markers\": [\"outer-marker\"]}}");
        Disposer.dispose(panel);
        panel = new WorkspaceFoldersPanel(getProject(), strategy);
        waitForThePreview();

        var shown = panel.testFile(tested);
        assertTrue(located.await(TIMEOUT, TimeUnit.SECONDS));
        configure("{\"serverInstances\": {\"markers\": [\"inner-marker\"]}}");
        changed.countDown();
        PlatformTestUtil.waitWithEventsDispatching("The preview must show the file", shown::isDone, TIMEOUT);
        waitForThePreview();

        assertTrue(rows().toString(), rows().stream().anyMatch(row ->
                row.contains(tested.getParent().getPath()) && row.contains("(own language server instance)")));
    }

    public void testAFolderWithoutTheRootOfAnInstanceGetsNone() throws IOException {
        var root = localContentRoot();
        // The project's directories are the workspace folders, and the source roots the roots of the instances
        configure("{\"serverInstances\": {\"rootType\": \"SOURCE_ROOTS\"}, \"rootType\": \"PROJECT_BASE\"}");

        var rows = rows();
        int noInstance = ContainerUtil.indexOf(rows, row -> row.contains("(No root: no language server instance)"));
        int folder = ContainerUtil.indexOf(rows, row -> row.contains(root.getPath()));
        assertTrue(rows.toString(), noInstance >= 0 && folder > noInstance);
    }

    public void testTheInitializeModeSaysWhyItDoesNotApplyWithInstances() {
        var checkBox = UIUtil.findComponentOfType(panel, JBCheckBox.class);
        assertNotNull(checkBox);

        configure("{\"serverInstances\": {\"rootType\": \"SOURCE_ROOTS\"}}");

        assertFalse(checkBox.isEnabled());
        assertEquals(LanguageServerBundle.message("language.server.workspaceFolders.sendAtInit.instances.tooltip"),
                checkBox.getToolTipText());

        configure("{\"rootType\": \"SOURCE_ROOTS\"}");

        assertTrue(checkBox.isEnabled());
        String tooltip = checkBox.getToolTipText();
        assertTrue(tooltip, tooltip.startsWith("<html>"));
        assertEquals(LanguageServerBundle.message("language.server.workspaceFolders.sendAtInit.tooltip"), tooltip);
        assertTrue(tooltip, tooltip.contains("<b>checked</b>"));
        assertTrue(tooltip, tooltip.contains("<b>unchecked</b>"));
        assertTrue(tooltip, tooltip.contains("<a href=\"https://microsoft.github.io/language-server-protocol/"));
        assertTrue(tooltip, tooltip.contains("<br/>"));
        assertFalse(tooltip, tooltip.contains("<code>"));
        assertTrue(tooltip, tooltip.contains("#initialize"));
        assertTrue(tooltip, tooltip.contains("#workspace_didChangeWorkspaceFolders"));
        assertFalse(tooltip, tooltip.contains("`"));
    }

    /**
     * Configured before the panel exists, so that no update of the panel is pending when a file gets its node.
     */
    private void usePanelWith(@NotNull String json) {
        var strategy = new ConfigurableWorkspaceFolderStrategy();
        strategy.configure(json);
        Disposer.dispose(panel);
        panel = new WorkspaceFoldersPanel(getProject(), strategy);
        waitForThePreview();
    }

    private void configure(@NotNull String json) {
        panel.setJsonConfiguration(json);
        waitForThePreview();
    }

    private void test(@NotNull VirtualFile file) {
        var shown = panel.testFile(file);
        PlatformTestUtil.waitWithEventsDispatching("The preview must show the file", shown::isDone, TIMEOUT);
        waitForThePreview();
    }

    /**
     * Waits until the preview shows the last update of the panel, which computes where its folders and files go off the
     * UI thread. An update that replaces the computation of another, as the debounced update after a change of the
     * JSON does, is waited for too.
     */
    private void waitForThePreview() {
        PlatformTestUtil.waitWithEventsDispatching("The preview must show the last update of the panel",
                () -> !panel.isUpdatingThePreview(), TIMEOUT);
    }

    private int cursorOverTheRowOf(@NotNull VirtualFile folder) {
        var rows = rows();
        var row = ContainerUtil.indexOf(rows, text -> text.contains(folder.getPath()));
        assertTrue(rows.toString(), row >= 0);
        var tree = panel.getWorkspaceFoldersTree();
        var bounds = tree.getRowBounds(row);
        var moved = new MouseEvent(tree, MouseEvent.MOUSE_MOVED, 0, 0, bounds.x + 1, bounds.y + 1, 0, false);
        for (var listener : tree.getMouseMotionListeners()) {
            listener.mouseMoved(moved);
        }
        return tree.getCursor().getType();
    }

    private @NotNull List<String> rows() {
        var tree = panel.getWorkspaceFoldersTree();
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        var rows = new ArrayList<String>();
        for (int row = 0; row < tree.getRowCount(); row++) {
            TreePath path = tree.getPathForRow(row);
            var component = tree.getCellRenderer().getTreeCellRendererComponent(tree, path.getLastPathComponent(), false, false, false, row, false);
            rows.add(component.toString());
        }
        return rows;
    }

    /**
     * Returns a new directory, which is a source root of the project, and which the test removes itself. The end of the
     * test removes it if the test couldn't, as when this fails.
     */
    private @NotNull VirtualFile localSourceRoot() throws IOException {
        var root = localFile(localDirectory());
        PsiTestUtil.addContentRoot(getModule(), root);
        contentRoots.add(root);
        PsiTestUtil.addSourceRoot(getModule(), root);
        waitUntilBaseDirectory(root);
        return root;
    }

    /**
     * Returns a new directory, which is a content root of the project until the end of the test: the light project is
     * kept for the next test and test class, which would get the root too.
     */
    private @NotNull VirtualFile localContentRoot() throws IOException {
        var root = localFile(localDirectory());
        PsiTestUtil.addContentRoot(getModule(), root);
        contentRoots.add(root);
        waitUntilBaseDirectory(root);
        return root;
    }

    /**
     * Waits until the given content root is one of the base directories of the project, which the workspace folders of
     * the root type PROJECT_BASE, the default, are: IntelliJ computes them from the content roots in the background, so a
     * preview computed at once may not have the root yet. Once it is one, its removal is a change that IntelliJ tells
     * ({@link #removeTheRoots()}).
     */
    private void waitUntilBaseDirectory(@NotNull VirtualFile root) {
        PlatformTestUtil.waitWithEventsDispatching(() -> "the base directories of the project must have " + root.getPath()
                        + ", not only " + BaseProjectDirectories.Companion.getBaseDirectories(getProject()),
                () -> BaseProjectDirectories.Companion.getBaseDirectories(getProject()).contains(root), TIMEOUT);
        baseDirectoryRoots.add(root);
    }

    private @NotNull VirtualFile localFileOutsideOfTheProject() throws IOException {
        return localFile(Files.writeString(localDirectory().resolve("one.txt"), ""));
    }

    private @NotNull Path localDirectory() throws IOException {
        Path directory = Files.createTempDirectory("workspace-folders-panel").toRealPath();
        Disposer.register(getTestRootDisposable(), () -> FileUtil.delete(directory.toFile()));
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), directory.toString());
        return directory;
    }

    private static @NotNull VirtualFile localFile(@NotNull Path path) {
        var virtualFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path);
        assertNotNull(virtualFile);
        return virtualFile;
    }
}
