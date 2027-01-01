/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.ui.widget;

import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.platform.lang.lsWidget.LanguageServicePopupSection;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.ExceptionUtil;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServerManager;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.client.features.FileUriSupport;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.features.LSPWorkspaceFolderFeature;
import com.redhat.devtools.lsp4ij.features.workspaceFolder.WorkspaceFolderStrategy;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockConnectionProvider;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.CannotStartProcessException;
import com.redhat.devtools.lsp4ij.server.LanguageServerException;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.LanguageServerEnablement;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import kotlin.Unit;
import org.eclipse.lsp4j.ServerInfo;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * The language servers of LSP4IJ in the status bar widget "Language Services" of the IDE (#212).
 */
public class LanguageServersWidgetItemsProviderTest extends LSPCodeInsightFixtureTestCase {

    private final LanguageServersWidgetItemsProvider provider = new LanguageServersWidgetItemsProvider();

    public LanguageServersWidgetItemsProviderTest() {
        super("*.widget-test");
    }

    public void testNoLanguageServerWhichHasNotStarted() {
        assertEmpty(items(myFixture.addFileToProject("a.txt", "")));
        assertEmpty(items(null));
    }

    public void testALanguageServerIsInTheSectionOfTheCurrentFile() {
        var file = startWith("a.widget-test");

        var item = assertOneElement(items(file));
        assertEquals(LanguageServerWidgetItem.State.RUNNING, item.getState());
        assertEquals(LanguageServicePopupSection.ForCurrentFile, item.getWidgetActionLocation());
        assertFalse(item.isError());
        assertEquals(item.getName(), item.getStatusBarTooltip());

        var other = myFixture.addFileToProject("b.txt", "");
        assertEquals(LanguageServicePopupSection.Other, assertOneElement(items(other)).getWidgetActionLocation());
        assertEquals(LanguageServicePopupSection.Other, assertOneElement(items(null)).getWidgetActionLocation());
    }

    public void testALanguageServerWhichIsStoppedIsNotShown() {
        var file = startWith("a.widget-test");
        stop(assertOneElement(LanguageServiceAccessor.getInstance(file.getProject()).getStartedServers())
                .getServerDefinition());

        assertEmpty(items(file));
    }

    public void testALanguageServerWhichCannotStartHasAMark() throws Exception {
        var project = myFixture.getProject();
        var definition = new CannotStartServerDefinition();
        LanguageServersRegistry.getInstance().addServerDefinition(project, definition, List.of(
                ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.cannot-start"), "plaintext")));
        try {
            var file = myFixture.addFileToProject("a.cannot-start", "");
            try {
                LanguageServiceAccessor.getInstance(project).getLanguageServers(file, null, null)
                        .get(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                fail("The language server must not start");
            } catch (ExecutionException e) {
                assertInstanceOf(e.getCause(), CannotStartProcessException.class);
            }

            // The request fails before the status says so
            PlatformTestUtil.waitWithEventsDispatching("The language server must show as failed",
                    () -> assertOneElement(items(file)).getState() == LanguageServerWidgetItem.State.FAILED,
                    IN_MEMORY_TIMEOUT_SECONDS);
            var item = assertOneElement(items(file));
            assertTrue(item.isError());
            // The status bar shows the icons of this section only, with the mark
            assertEquals(LanguageServicePopupSection.ForCurrentFile, item.getWidgetActionLocation());
            assertEquals(item.getName() + " | Failed", item.getStatusBarTooltip());
            assertEquals(item.getName() + " | Failed", textOf(item.createWidgetMainAction()));
        } finally {
            LanguageServersRegistry.getInstance().removeServerDefinition(project, definition);
        }
    }

    public void testTheStatesOfALanguageServerWhichDoesNotRun() {
        var definition = new MockLanguageServerDefinition("state-server", false);
        var status = new AtomicReference<>(ServerStatus.starting);
        var error = new AtomicReference<LanguageServerException>();
        var switchedOffByFailedStarts = new AtomicBoolean();
        var languageServer = new LanguageServerWrapper(myFixture.getProject(), definition) {
            @Override
            public ServerStatus getServerStatus() {
                return status.get();
            }

            @Override
            public LanguageServerException getServerError() {
                return error.get();
            }

            @Override
            public boolean isDisabledByFailedStarts() {
                return switchedOffByFailedStarts.get();
            }
        };
        try {
            assertEquals(LanguageServerWidgetItem.State.STARTING, LanguageServerWidgetItem.State.of(languageServer));
            for (var installing : List.of(ServerStatus.checking_installed, ServerStatus.installing)) {
                status.set(installing);
                assertEquals(installing.name(), LanguageServerWidgetItem.State.INSTALLING,
                        LanguageServerWidgetItem.State.of(languageServer));
            }
            for (var notStarted : List.of(ServerStatus.none, ServerStatus.installed)) {
                status.set(notStarted);
                assertNull(notStarted.name(), LanguageServerWidgetItem.State.of(languageServer));
            }
            // As while the user is asked whether to install it, which is no failure
            status.set(ServerStatus.not_installed);
            assertEquals(LanguageServerWidgetItem.State.NOT_INSTALLED,
                    LanguageServerWidgetItem.State.of(languageServer));
            var item = LanguageServerWidgetItem.create(languageServer, LanguageServicePopupSection.Other);
            assertFalse(item.isError());
            assertEquals(List.of("Edit Settings..."), textsOf(item.createWidgetInlineActions()));

            for (var stopped : List.of(ServerStatus.stopping, ServerStatus.stopped)) {
                status.set(stopped);
                error.set(null);
                assertNull(stopped.name(), LanguageServerWidgetItem.State.of(languageServer));
                error.set(new LanguageServerException("The start failed"));
                assertEquals(stopped.name(), LanguageServerWidgetItem.State.FAILED,
                        LanguageServerWidgetItem.State.of(languageServer));
            }

            switchedOffByFailedStarts.set(true);
            assertEquals(LanguageServerWidgetItem.State.FAILED, LanguageServerWidgetItem.State.of(languageServer));
            LanguageServerEnablement.setEnabled(definition, LanguageServerEnablement.Scope.PROJECT, false,
                    myFixture.getProject());
            assertNull("The user switched it off", LanguageServerWidgetItem.State.of(languageServer));
        } finally {
            LanguageServerEnablement.setEnabled(definition, LanguageServerEnablement.Scope.PROJECT, true,
                    myFixture.getProject());
            Disposer.dispose(languageServer);
        }
    }

    public void testTheNameHasTheVersionAndTheRoot() {
        var info = new AtomicReference<ServerInfo>();
        var definition = new MockLanguageServerDefinition("named-server", false);
        var languageServer = new LanguageServerWrapper(myFixture.getProject(), definition) {
            @Override
            public ServerStatus getServerStatus() {
                return ServerStatus.started;
            }

            @Override
            public ServerInfo getServerInfo() {
                return info.get();
            }

            @Override
            public @Nullable String getInstanceLabel() {
                return "packages/app";
            }
        };
        try {
            assertEquals("name (packages/app)", nameOf(languageServer));
            info.set(new ServerInfo("the-server"));
            assertEquals("name (packages/app)", nameOf(languageServer));
            info.set(new ServerInfo("the-server", " 1.2.3 "));
            assertEquals("name 1.2.3 (packages/app)", nameOf(languageServer));
            info.set(new ServerInfo("the-server", "1.2.3-beta.1"));
            assertEquals("name 1.2.3-beta.1 (packages/app)", nameOf(languageServer));
            // As clangd of Xcode and of LLVM, and rust-analyzer: only the number of a longer text
            info.set(new ServerInfo("the-server",
                    "Apple clangd version 21.0.0 (clang-2100.5.3.3) mac+xpc arm64-apple-darwin25.6.0"));
            assertEquals("name 21.0.0 (packages/app)", nameOf(languageServer));
            info.set(new ServerInfo("the-server",
                    "clangd version 18.1.3 (https://github.com/llvm/llvm-project c13b748)"));
            assertEquals("name 18.1.3 (packages/app)", nameOf(languageServer));
            info.set(new ServerInfo("the-server", "1.59.0-nightly (90b35a6 2024-11-26)"));
            assertEquals("name 1.59.0-nightly (packages/app)", nameOf(languageServer));
            info.set(new ServerInfo("the-server", "nightly build"));
            assertEquals("name (packages/app)", nameOf(languageServer));
            // As gopls: the first versions are the ones of Go and of what it uses
            for (String version : List.of("(devel)", "v0.18.1")) {
                info.set(new ServerInfo("the-server", "{\"GoVersion\":\"go1.24.1\","
                        + "\"Path\":\"golang.org/x/tools/gopls\",\"Main\":{\"Version\":\"" + version + "\"},\"Deps\":[{\"Version\":\"v1.4.1\"}],"
                        + "\"Settings\":[{\"Key\":\"-ldflags\",\"Value\":\"-s -w\"}],\"Version\":\"v0.18.1\"}"));
                assertEquals("name (packages/app)", nameOf(languageServer));
            }
        } finally {
            Disposer.dispose(languageServer);
        }
    }

    private static @NotNull String nameOf(@NotNull LanguageServerWrapper languageServer) {
        return LanguageServerWidgetItem.create(languageServer, LanguageServicePopupSection.Other).getName();
    }

    public void testAPluginWhichFailsDoesNotStopTheWidget() {
        var project = myFixture.getProject();
        var failure = new AtomicReference<Supplier<? extends Throwable>>();
        var definition = new MockLanguageServerDefinition("failing-plugin-server", false) {
            @Override
            public Icon getIcon() {
                // As of an icon which the plugin declares, but doesn't have
                return null;
            }

            @Override
            public @NotNull LSPClientFeatures createClientFeatures() {
                return new LSPClientFeatures() {
                    @Override
                    public boolean canStopServerByUser() {
                        var thrown = failure.get();
                        if (thrown != null) {
                            ExceptionUtil.rethrow(thrown.get());
                        }
                        return true;
                    }
                };
            }
        };
        LanguageServersRegistry.getInstance().addServerDefinition(project, definition, List.of(
                ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.widget-test"), "plaintext")));
        try {
            var file = myFixture.configureByText("a.widget-test", "");
            assertSize(2, awaitLanguageServers(file));
            var both = items(file);
            assertSize(2, both);
            both.forEach(item -> assertNotNull(item.getStatusBarIcon()));

            for (Supplier<? extends Throwable> thrown : List.<Supplier<? extends Throwable>>of(
                    // A plugin built against another version of the IDE, and a future of the plugin which was cancelled
                    () -> new NoSuchMethodError("The plugin fails"),
                    () -> new CancellationException("The plugin fails"),
                    () -> new IllegalStateException("The plugin fails"))) {
                failure.set(thrown);
                assertOneElement(items(file));
            }

            failure.set(() -> new ProcessCanceledException());
            assertThrows(ProcessCanceledException.class, () -> items(file));
        } finally {
            failure.set(null);
            LanguageServersRegistry.getInstance().removeServerDefinition(project, definition);
        }
    }

    public void testOnlyTheInstanceOfTheCurrentFileIsInItsSection() {
        var project = myFixture.getProject();
        var definition = new MockLanguageServerDefinition("instances-server", true) {
            @Override
            public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
                return new MockConnectionProvider(new MockLanguageServer(MockLanguageServer::defaultServerCapabilities));
            }

            @Override
            public @NotNull LSPClientFeatures createClientFeatures() {
                return super.createClientFeatures().setWorkspaceFolderFeature(new LSPWorkspaceFolderFeature() {
                    @Override
                    protected @NotNull WorkspaceFolderStrategy createStrategy() {
                        return new InstancePerFolderStrategy();
                    }
                });
            }
        };
        LanguageServersRegistry.getInstance().addServerDefinition(project, definition, List.of(
                ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.rooted"), "plaintext")));
        try {
            var file = myFixture.addFileToProject("one/a.rooted", "");
            assertOneElement(awaitLanguageServers(file));
            assertOneElement(awaitLanguageServers(myFixture.addFileToProject("two/b.rooted", "")));

            var items = items(file);
            assertSize(2, items);
            var item = assertOneElement(items.stream()
                    .filter(i -> i.getWidgetActionLocation() == LanguageServicePopupSection.ForCurrentFile).toList());
            assertTrue(item.getName(), item.getName().contains("one"));
        } finally {
            LanguageServersRegistry.getInstance().removeServerDefinition(project, definition);
        }
    }

    public void testThePluginOfALanguageServerDecides() {
        var project = myFixture.getProject();
        var isEnabledFails = new AtomicBoolean();
        var definition = new MockLanguageServerDefinition("plugin-server", false) {
            @Override
            public @NotNull LSPClientFeatures createClientFeatures() {
                return new LSPClientFeatures() {
                    @Override
                    public boolean canStopServerByUser() {
                        return false;
                    }

                    @Override
                    public boolean isEnabled(@NotNull VirtualFile file) {
                        if (isEnabledFails.get()) {
                            throw new IllegalStateException("The plugin fails");
                        }
                        return true;
                    }
                };
            }
        };
        LanguageServersRegistry.getInstance().addServerDefinition(project, definition, List.of(
                ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.plugin-test"), "plaintext")));
        try {
            var file = startWith("a.plugin-test");
            assertEquals(List.of("Edit Settings..."),
                    textsOf(assertOneElement(items(file)).createWidgetInlineActions()));

            isEnabledFails.set(true);
            assertEquals("An exception must not reach the widget, which it would stop",
                    LanguageServicePopupSection.Other, assertOneElement(items(file)).getWidgetActionLocation());
        } finally {
            isEnabledFails.set(false);
            LanguageServersRegistry.getInstance().removeServerDefinition(project, definition);
        }
    }

    public void testTheActionsOfALanguageServer() {
        var item = assertOneElement(items(startWith("a.widget-test")));

        assertEquals(item.getName(), textOf(item.createWidgetMainAction()));
        assertEquals(List.of("Restart", "Edit Settings..."), textsOf(item.createWidgetInlineActions()));
    }

    public void testTheWidgetIsUpdatedUntilItIsDisposed() {
        var updates = new AtomicInteger();
        var widget = Disposer.newDisposable(getTestRootDisposable());
        provider.registerWidgetUpdaters(myFixture.getProject(), widget, () -> {
            updates.incrementAndGet();
            return Unit.INSTANCE;
        });

        var file = startWith("a.widget-test");
        PlatformTestUtil.waitWithEventsDispatching("The start must update the widget", () -> updates.get() > 0,
                IN_MEMORY_TIMEOUT_SECONDS);

        Disposer.dispose(widget);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        int updatesOfWidget = updates.get();
        // An update comes a moment after the change: another widget, which is registered after it, tells when
        var updatesOfOther = new AtomicInteger();
        var other = Disposer.newDisposable(getTestRootDisposable());
        provider.registerWidgetUpdaters(myFixture.getProject(), other, () -> {
            updatesOfOther.incrementAndGet();
            return Unit.INSTANCE;
        });
        stop(assertOneElement(LanguageServiceAccessor.getInstance(file.getProject()).getStartedServers())
                .getServerDefinition());
        PlatformTestUtil.waitWithEventsDispatching("The stop must update the other widget",
                () -> updatesOfOther.get() > 0, IN_MEMORY_TIMEOUT_SECONDS);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        Disposer.dispose(other);
        assertEquals("A disposed widget must not be updated", updatesOfWidget, updates.get());
    }

    private @NotNull PsiFile startWith(@NotNull String fileName) {
        var file = myFixture.configureByText(fileName, "");
        assertOneElement(awaitLanguageServers(file));
        return file;
    }

    private void stop(@NotNull LanguageServerDefinition definition) {
        var project = myFixture.getProject();
        LanguageServerManager.getInstance(project).stop(definition.getId());
        PlatformTestUtil.waitWithEventsDispatching("The language server must stop",
                () -> LanguageServiceAccessor.getInstance(project).getStartedServers().stream()
                        .allMatch(server -> server.getServerStatus() == ServerStatus.stopped),
                IN_MEMORY_TIMEOUT_SECONDS);
    }

    private @NotNull List<LanguageServerWidgetItem> items(@Nullable PsiFile currentFile) {
        return ReadAction.compute(() -> provider.createWidgetItems(
                        myFixture.getProject(), currentFile != null ? currentFile.getVirtualFile() : null)).stream()
                .map(LanguageServerWidgetItem.class::cast)
                .toList();
    }

    private static @NotNull List<String> textsOf(@NotNull List<AnAction> actions) {
        return actions.stream().map(LanguageServersWidgetItemsProviderTest::textOf).toList();
    }

    private static @Nullable String textOf(@NotNull AnAction action) {
        return action.getTemplatePresentation().getText();
    }

    /**
     * Starts a language server for the folder of each file.
     */
    private static final class InstancePerFolderStrategy implements WorkspaceFolderStrategy {

        @Override
        public boolean hasServerInstances() {
            return true;
        }

        @Override
        public boolean sendAllFoldersOnInitialization() {
            return true;
        }

        @Override
        public @NotNull List<WorkspaceFolder> getWorkspaceFolders(@NotNull Project project,
                                                                  @NotNull FileUriSupport fileUriSupport) {
            return new ArrayList<>();
        }

        @Override
        public @Nullable WorkspaceFolder getWorkspaceFolderForFile(@NotNull VirtualFile file,
                                                                   @NotNull Project project,
                                                                   @NotNull FileUriSupport fileUriSupport) {
            var folder = file.isDirectory() ? file : file.getParent();
            return new WorkspaceFolder(LSPIJUtils.toUriAsString(folder), folder.getName());
        }
    }

    private static final class CannotStartServerDefinition extends MockLanguageServerDefinition {

        private CannotStartServerDefinition() {
            super("cannot-start-server", false);
        }

        @Override
        public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
            return new MockConnectionProvider(getServer()) {
                @Override
                public synchronized void start() throws CannotStartProcessException {
                    throw new CannotStartProcessException("No such command");
                }
            };
        }
    }
}
