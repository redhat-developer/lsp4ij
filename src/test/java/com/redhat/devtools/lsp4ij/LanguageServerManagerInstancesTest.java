/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij;

import com.intellij.codeHighlighting.TextEditorHighlightingPassRegistrar;
import com.intellij.codeInsight.codeVision.settings.CodeVisionSettings;
import com.intellij.codeInsight.daemon.impl.DaemonCodeAnalyzerImpl;
import com.intellij.codeInsight.daemon.impl.HighlightInfo;
import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ex.ApplicationEx;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.client.features.FileUriSupport;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.features.LSPWorkspaceFolderFeature;
import com.redhat.devtools.lsp4ij.features.diagnostics.LSPDiagnosticHandler;
import com.redhat.devtools.lsp4ij.features.diagnostics.LSPDiagnosticsPassFactory;
import com.redhat.devtools.lsp4ij.features.workspaceFolder.WorkspaceFolderStrategy;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.installation.ConsoleProvider;
import com.redhat.devtools.lsp4ij.installation.LanguageServerInstallerBase;
import com.redhat.devtools.lsp4ij.installation.ServerInstallationContext;
import com.redhat.devtools.lsp4ij.installation.ServerInstallationStatus;
import com.redhat.devtools.lsp4ij.installation.ServerInstaller;
import com.redhat.devtools.lsp4ij.installation.ServerInstallerBase;
import com.redhat.devtools.lsp4ij.lifecycle.LanguageServerLifecycleListener;
import com.redhat.devtools.lsp4ij.lifecycle.LanguageServerLifecycleManager;
import com.redhat.devtools.lsp4ij.mock.MockConnectionProvider;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.LanguageServerException;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import com.redhat.devtools.lsp4ij.settings.actions.EnableAndStartLanguageServerAction;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.PublishDiagnosticsParams;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.eclipse.lsp4j.jsonrpc.MessageConsumer;
import org.eclipse.lsp4j.jsonrpc.messages.Message;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Tests the {@link LanguageServerManager} with a language server definition whose workspace folder strategy spreads
 * the files over several instances: a directory named "a" to "e" is the root of the instance of its files, and a file
 * in any other directory has none. Code vision is disabled: it asks for the language servers of a file whose editor
 * opens, which would start an instance that a test has stopped since.
 */
public class LanguageServerManagerInstancesTest extends LSPCodeInsightFixtureTestCase {

    // Only ends a hang: a wait whose condition is met returns at once
    private static final int TIMEOUT = 60;
    private static final String ID = "manager-instances";
    private static final List<String> ROOTS = List.of("a", "b", "c", "d", "e");

    private InstancesDefinition definition;
    private LanguageServerManager manager;
    private boolean codeVisionEnabled;

    public LanguageServerManagerInstancesTest() {
        super("*.ts");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        codeVisionEnabled = CodeVisionSettings.getInstance().getCodeVisionEnabled();
        CodeVisionSettings.getInstance().setCodeVisionEnabled(false);
        var project = myFixture.getProject();
        definition = new InstancesDefinition();
        LanguageServersRegistry.getInstance().addServerDefinition(project, definition,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.instances"), "plaintext")));
        manager = LanguageServerManager.getInstance(project);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            for (var server : definition.servers) {
                server.waitBeforeTearDown();
            }
            LanguageServersRegistry.getInstance().removeServerDefinition(myFixture.getProject(), definition);
        } finally {
            try {
                CodeVisionSettings.getInstance().setCodeVisionEnabled(codeVisionEnabled);
            } finally {
                super.tearDown();
            }
        }
    }

    public void testTheLanguageServerOfAFileIsTheInstanceOfItsRoot() throws Exception {
        var a = serverOf(file("a/one.instances"));
        var b = serverOf(file("b/one.instances"));

        assertEquals("a", a.getInstanceRoot().getName());
        assertEquals("b", b.getInstanceRoot().getName());
        assertEquals(ServerStatus.started, a.getServerStatus());
        assertEquals(ServerStatus.started, b.getServerStatus());
        assertSame(a, serverOf(file("a/two.instances")));
    }

    public void testAFileWithoutARootHasNoLanguageServer() throws Exception {
        assertNull(waitFor(manager.getLanguageServer(ID, file("other/one.instances").getVirtualFile())));
        assertEmpty(instances());
    }

    public void testTheLanguageServerOfAFileDoesNotConnectIt() throws Exception {
        var file = file("a/one.instances");

        var a = serverOf(file);

        assertFalse(a.isConnectedTo(a.toUri(file.getVirtualFile())));
    }

    public void testTheLanguageServerOfTheIdIsTheOldestInstance() throws Exception {
        var instances = allStoppedInstances();

        var server = waitFor(manager.getLanguageServer(ID));

        assertNotNull(server);
        assertSame(instances.get(0), server.getServerWrapper());
        assertEquals(ServerStatus.started, instances.get(0).getServerStatus());
        for (var other : instances.subList(1, instances.size())) {
            assertEquals(ServerStatus.stopped, other.getServerStatus());
        }
    }

    public void testTheStatusOfTheIdIsThatOfTheOldestInstance() throws Exception {
        List<LanguageServerWrapper> instances = new ArrayList<>();
        for (var root : ROOTS) {
            instances.add(serverOf(file(root + "/one.instances")));
        }

        stop(instances.get(0));

        assertEquals(ServerStatus.stopped, manager.getServerStatus(ID));
    }

    public void testTheLanguageServersOfTheIdAreAllInstancesTheOldestFirst() throws Exception {
        var instances = allStoppedInstances();

        var servers = waitFor(manager.getLanguageServers(ID));

        assertEquals(instances, servers.stream().map(LanguageServerItem::getServerWrapper).toList());
        for (var instance : instances) {
            assertEquals(ServerStatus.started, instance.getServerStatus());
        }
    }

    public void testTheLanguageServersOfTheIdLeaveOutTheInstancesThatGoMeanwhile() throws Exception {
        var a = serverOf(file("a/one.instances"));
        var b = serverOf(file("b/one.instances"));
        // c, the instance created last, starts and waits for the reply to its initialize, which the gate holds. The
        // dispose of c, with its definition, ends that wait
        definition.initializeGate = new CompletableFuture<>();
        manager.getLanguageServer(ID, file("c/one.instances").getVirtualFile());
        PlatformTestUtil.waitWithEventsDispatching("c must ask its language server to initialize",
                () -> definition.servers.size() == 3 && definition.servers.get(2).getInitializeParams() != null,
                TIMEOUT);
        var c = instanceOfRoot("c");
        assertNotNull(c);
        assertEquals(List.of(a, b, c), instances());

        var servers = manager.getLanguageServers(ID);
        // While they wait for c, the definition is removed, which disposes its instances and takes them out of the
        // started servers one by one, in the order in which they were created: the dispose of c ends its start once a
        // and b are gone, and the language servers of the id are then put in the order of those that remain
        LanguageServersRegistry.getInstance().removeServerDefinition(myFixture.getProject(), definition);

        var roots = waitFor(servers).stream()
                .map(server -> server.getServerWrapper().getInstanceRoot().getName())
                .toList();
        assertEmpty("The instances that went must be left out, rather than sorted first", roots);
    }

    public void testTheStartedLanguageServersOfTheIdAreTheInstancesThatRunTheOldestFirst() throws Exception {
        var a = serverOf(file("a/one.instances"));
        var b = serverOf(file("b/one.instances"));
        var c = serverOf(file("c/one.instances"));
        stop(b);

        var servers = manager.getStartedLanguageServers(ID);

        assertEquals(List.of(a, c), servers.stream().map(LanguageServerItem::getServerWrapper).toList());
        for (var server : servers) {
            assertNotNull(server.getServer());
        }
        // The stopped instance isn't started again, and no instance is created
        assertEquals(ServerStatus.stopped, b.getServerStatus());
        assertEquals(List.of(a, b, c), instances());
    }

    public void testStartWithARootStartsOnlyThatInstance() throws Exception {
        var a = serverOf(file("a/one.instances"));
        var b = serverOf(file("b/one.instances"));
        stop(a);
        stop(b);

        manager.start(ID, a.getInstanceRoot(), new LanguageServerManager.StartOptions());

        waitForStatus(a, ServerStatus.started);
        assertEquals(ServerStatus.stopped, b.getServerStatus());
    }

    public void testStartWithARootAndForceStartCreatesItsInstance() throws Exception {
        var root = rootOf("a");

        manager.start(ID, root, new LanguageServerManager.StartOptions().setForceStart(true));

        var instances = instances();
        assertEquals(1, instances.size());
        assertEquals(root.getUri(), instances.get(0).getInstanceRoot().getUri());
        waitForStatus(instances.get(0), ServerStatus.started);
    }

    public void testStartWithARootWithoutForceStartCreatesNoInstance() throws Exception {
        manager.start(ID, rootOf("a"), new LanguageServerManager.StartOptions());
        dispatchAll();

        assertEmpty(instances());
    }

    public void testForceStartWithoutARootStartsNoInstance() throws Exception {
        manager.start(ID, new LanguageServerManager.StartOptions().setForceStart(true));
        dispatchAll();

        assertEmpty(instances());
    }

    public void testAStartWithARootStartsNoOtherStoppedInstance() throws Exception {
        var aFile = file("a/one.instances").getVirtualFile();
        var a = openAndConnect(aFile);
        var b = openAndConnect(file("b/one.instances").getVirtualFile());
        stop(a);
        stop(b);

        manager.start(ID, a.getInstanceRoot(), new LanguageServerManager.StartOptions());

        // The restart of a connects its open files again, but not those of b, which would start b
        waitForStatus(a, ServerStatus.started);
        PlatformTestUtil.waitWithEventsDispatching("The open file of a must be connected again",
                () -> a.isConnectedTo(a.toUri(aFile)), TIMEOUT);
        dispatchAll();
        assertEquals(ServerStatus.stopped, b.getServerStatus());
    }

    public void testEnableAndStartOfAnInstanceWhichFailedStartsDisabledStartsNoOtherStoppedInstance() throws Exception {
        var aFile = file("a/one.instances").getVirtualFile();
        var a = openAndConnect(aFile);
        var b = openAndConnect(file("b/one.instances").getVirtualFile());
        stop(b);
        // As too many failed starts do: a is switched off on its own
        a.stopAndDisable();
        waitForStatus(a, ServerStatus.stopped);
        var notification = new Notification(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID, "a", "disabled",
                NotificationType.ERROR);

        new EnableAndStartLanguageServerAction(a).actionPerformed(TestActionEvent.createTestEvent(), notification);

        // a starts and connects its open files again, but not those of b, which would start b
        waitForStatus(a, ServerStatus.started);
        PlatformTestUtil.waitWithEventsDispatching("The open file of a must be connected again",
                () -> a.isConnectedTo(a.toUri(aFile)), TIMEOUT);
        dispatchAll();
        assertTrue(a.isEnabled());
        assertTrue(notification.isExpired());
        assertEquals(ServerStatus.stopped, b.getServerStatus());
    }

    /**
     * A feature that still holds an instance once it is switched off, as the quick fixes of the diagnostics that the
     * instance showed do, gets no language server from it, while it stops and once it is stopped: the instance stays
     * stopped and switched off, rather than start again.
     */
    public void testAFeatureThatStillHoldsAnInstanceSwitchedOffDoesNotStartIt() throws Exception {
        var a = openAndConnect(file("a/one.instances").getVirtualFile());

        a.stopAndDisable();
        // As the quick fixes of a diagnostic of a, which ask a for its code actions
        var whileItStops = a.getInitializedServer();
        waitForStatus(a, ServerStatus.stopped);
        var onceItIsStopped = a.getInitializedServer();

        assertNull(waitFor(whileItStops));
        assertNull(waitFor(onceItIsStopped));
        dispatchAll();
        assertEquals(ServerStatus.stopped, a.getServerStatus());
        assertFalse(a.isEnabled());
    }

    public void testStopWithARootStopsOnlyThatInstance() throws Exception {
        var a = serverOf(file("a/one.instances"));
        var b = serverOf(file("b/one.instances"));

        manager.stop(ID, a.getInstanceRoot(), LanguageServerManager.StopOptions.DEFAULT);

        waitForStatus(a, ServerStatus.stopped);
        assertEquals(ServerStatus.started, b.getServerStatus());
    }

    public void testTheStatusOfARootIsThatOfItsInstance() throws Exception {
        var a = serverOf(file("a/one.instances"));
        var b = serverOf(file("b/one.instances"));
        stop(b);

        assertEquals(ServerStatus.started, manager.getServerStatus(ID, a.getInstanceRoot()));
        assertEquals(ServerStatus.stopped, manager.getServerStatus(ID, b.getInstanceRoot()));
        assertEquals(ServerStatus.none, manager.getServerStatus(ID, rootOf("c")));
    }

    public void testInstallRunsTheInstallerOnceForAllInstances() throws Exception {
        var a = serverOf(file("a/one.instances"));
        var b = serverOf(file("b/one.instances"));

        manager.install(ID, new ServerInstallationContext());

        PlatformTestUtil.waitWithEventsDispatching("The installation must run, and the instances must start again",
                () -> definition.installations.get() > 0
                        && a.getServerStatus() == ServerStatus.started && b.getServerStatus() == ServerStatus.started, TIMEOUT);
        dispatchAll();
        assertEquals(1, definition.installations.get());
    }

    public void testInstallWithoutAnInstanceLeavesNoLanguageServer() throws Exception {
        List<LanguageServerWrapper> disposed = new CopyOnWriteArrayList<>();
        var lifecycleManager = LanguageServerLifecycleManager.getInstance(myFixture.getProject());
        var listener = new LanguageServerLifecycleListener() {
            @Override
            public void handleStatusChanged(@NotNull LanguageServerWrapper languageServer) {
            }

            @Override
            public void handleLSPMessage(@NotNull Message message,
                                         @NotNull MessageConsumer messageConsumer,
                                         @NotNull LanguageServerWrapper languageServer) {
            }

            @Override
            public void handleError(@NotNull LanguageServerWrapper languageServer, @Nullable Throwable exception) {
            }

            @Override
            public void handleDisposed(@NotNull LanguageServerWrapper languageServer) {
                if (languageServer.getServerDefinition() == definition) {
                    disposed.add(languageServer);
                }
            }

            @Override
            public void dispose() {
            }
        };
        lifecycleManager.addLanguageServerLifecycleListener(listener);
        try {
            manager.install(ID, new ServerInstallationContext());

            // It is never one of the started language servers, so it has to be its dispose that says it went
            PlatformTestUtil.waitWithEventsDispatching("The language server of the installation must be disposed",
                    () -> definition.installations.get() > 0 && !disposed.isEmpty(), TIMEOUT);
            assertEquals(1, definition.installations.get());
            assertEquals(1, disposed.size());
            assertNull(disposed.get(0).getInstanceRoot());
            assertEmpty(instances());
        } finally {
            lifecycleManager.removeLanguageServerLifecycleListener(listener);
        }
    }

    public void testTheInstancesStoppedForAFailedInstallationStartAgain() throws Exception {
        serverOf(file("a/one.instances"));
        var b = serverOf(file("b/one.instances"));
        definition.failingInstallation = true;

        manager.install(ID, new ServerInstallationContext());

        // b is stopped before the installation runs, so started again once it failed. The instance that installs
        // stays stopped, as a language server without instances does
        PlatformTestUtil.waitWithEventsDispatching("The other instance must start again after the failed installation",
                () -> definition.installations.get() > 0 && b.getServerStatus() == ServerStatus.started, TIMEOUT);
        assertEquals(1, definition.installations.get());
    }

    public void testAnInstanceSwitchedOffDuringAnInstallationStaysOff() throws Exception {
        var a = serverOf(file("a/one.instances"));
        var b = serverOf(file("b/one.instances"));
        var gate = new CompletableFuture<Void>();
        definition.installationGate = gate;
        manager.install(ID, new ServerInstallationContext());
        // b is stopped before the installation runs, which waits for the gate
        PlatformTestUtil.waitWithEventsDispatching("The installation must run",
                () -> definition.installations.get() > 0, TIMEOUT);
        manager.stop(ID, b.getInstanceRoot(), new LanguageServerManager.StopOptions().setWillDisable(true));
        waitForStatus(b, ServerStatus.stopped);

        gate.complete(null);

        // a installs, and starts again before the instances stopped for the installation do
        waitForStatus(a, ServerStatus.started);
        assertFalse(b.isEnabled());
        assertEquals(ServerStatus.stopped, b.getServerStatus());
    }

    public void testTheRootOfAnInstanceCanBeWrittenInAnotherWay() throws Exception {
        var a = serverOf(file("a/one.instances"));
        var root = a.getInstanceRoot();
        var uri = root.getUri();
        var otherWay = new WorkspaceFolder(uri.endsWith("/") ? uri.substring(0, uri.length() - 1) : uri + "/", root.getName());

        assertEquals(ServerStatus.started, manager.getServerStatus(ID, otherWay));
        manager.stop(ID, otherWay, new LanguageServerManager.StopOptions().setWillDisable(false));
        waitForStatus(a, ServerStatus.stopped);
        manager.start(ID, otherWay, new LanguageServerManager.StartOptions().setForceStart(true));
        waitForStatus(a, ServerStatus.started);
        assertEquals(List.of(a), instances());
    }

    public void testAStopWithARootSwitchesOffOnlyThatInstance() throws Exception {
        var a = serverOf(file("a/one.instances"));
        var b = serverOf(file("b/one.instances"));

        manager.stop(ID, a.getInstanceRoot(), new LanguageServerManager.StopOptions().setWillDisable(true));
        waitForStatus(a, ServerStatus.stopped);

        assertFalse(a.isEnabled());
        assertTrue(b.isEnabled());
        assertEquals(ServerStatus.started, b.getServerStatus());
        assertTrue(definition.isEnabled(myFixture.getProject()));
        assertNull(waitFor(manager.getLanguageServer(ID, file("a/two.instances").getVirtualFile())));
    }

    public void testAStartWithTheRootOfASwitchedOffInstanceNeedsWillEnable() throws Exception {
        var a = serverOf(file("a/one.instances"));
        manager.stop(ID, a.getInstanceRoot(), new LanguageServerManager.StopOptions().setWillDisable(true));
        waitForStatus(a, ServerStatus.stopped);

        assertThrows(LanguageServerException.class,
                () -> manager.start(ID, a.getInstanceRoot(), new LanguageServerManager.StartOptions().setWillEnable(false)));
        assertFalse(a.isEnabled());

        manager.start(ID, a.getInstanceRoot(), new LanguageServerManager.StartOptions().setWillEnable(true));
        waitForStatus(a, ServerStatus.started);
        assertTrue(a.isEnabled());
    }

    public void testAStartWithoutARootLeavesASwitchedOffInstanceOff() throws Exception {
        var a = serverOf(file("a/one.instances"));
        var b = serverOf(file("b/one.instances"));
        manager.stop(ID, a.getInstanceRoot(), new LanguageServerManager.StopOptions().setWillDisable(true));
        waitForStatus(a, ServerStatus.stopped);
        stop(b);

        manager.start(ID, new LanguageServerManager.StartOptions().setWillEnable(false));

        waitForStatus(b, ServerStatus.started);
        assertFalse(a.isEnabled());
        assertEquals(ServerStatus.stopped, a.getServerStatus());

        manager.start(ID, new LanguageServerManager.StartOptions().setWillEnable(true));
        waitForStatus(a, ServerStatus.started);
        assertTrue(a.isEnabled());
    }

    public void testAStopOfTheDefinitionKeepsTheInstancesOfOtherRootsOff() throws Exception {
        var a = serverOf(file("a/one.instances"));

        manager.stop(ID, new LanguageServerManager.StopOptions().setWillDisable(true));
        waitForStatus(a, ServerStatus.stopped);

        assertFalse(definition.isEnabled(myFixture.getProject()));
        assertNull(waitFor(manager.getLanguageServer(ID, file("c/one.instances").getVirtualFile())));
        assertTrue(instances().stream().noneMatch(instance -> instance.getServerStatus() == ServerStatus.started));
    }

    public void testAStartWithTheRootOfAnOpenFileWithoutInstanceSwitchesTheDefinitionOn() throws Exception {
        var a = serverOf(file("a/one.instances"));
        manager.stop(ID, new LanguageServerManager.StopOptions().setWillDisable(true));
        waitForStatus(a, ServerStatus.stopped);
        // The definition is switched off, so the file opened now gets no instance
        myFixture.openFileInEditor(file("b/one.instances").getVirtualFile());
        dispatchAll();
        assertNull(instanceOfRoot("b"));

        manager.start(ID, rootOf("b"), new LanguageServerManager.StartOptions().setWillEnable(true));

        assertTrue(definition.isEnabled(myFixture.getProject()));
        PlatformTestUtil.waitWithEventsDispatching("The instance of the open file must start", () -> {
            var b = instanceOfRoot("b");
            return b != null && b.getServerStatus() == ServerStatus.started;
        }, TIMEOUT);
        // The instance of a is switched on with the definition, and starts as a file of it is needed
        assertEquals(ServerStatus.stopped, a.getServerStatus());
    }

    public void testSwitchingTheDefinitionOnAfterItsStopSwitchesItsInstancesOn() throws Exception {
        var a = serverOf(file("a/one.instances"));
        var b = serverOf(file("b/one.instances"));
        manager.stop(ID, b.getInstanceRoot(), new LanguageServerManager.StopOptions().setWillDisable(true));
        waitForStatus(b, ServerStatus.stopped);

        // As the settings do around an installation
        manager.stop(ID);
        waitForStatus(a, ServerStatus.stopped);
        assertFalse(a.isEnabled());
        definition.setEnabled(true, myFixture.getProject());

        assertTrue(a.isEnabled());
        assertSame(a, serverOf(file("a/two.instances")));
        assertEquals(ServerStatus.started, a.getServerStatus());
        // An instance that a stop with its root switched off stays off
        assertFalse(b.isEnabled());
    }

    public void testAMovedFileGoesToTheInstanceOfItsNewRoot() throws Exception {
        var file = file("a/moved.instances").getVirtualFile();
        var a = openAndConnect(file);

        move(file, myFixture.getTempDirFixture().findOrCreateDir("b"));

        var instance = waitForTheInstanceConnectedTo(file, rootOf("b"));
        assertEquals("b", instance.getInstanceRoot().getName());
        assertFalse(a.isConnectedTo(a.toUri(file)));
    }

    public void testTheInstanceThatAMovedFileLeavesStopsOnceItHasNoDocumentLeft() throws Exception {
        var file = file("a/moved.instances").getVirtualFile();
        var a = openAndConnect(file);

        move(file, myFixture.getTempDirFixture().findOrCreateDir("b"));

        assertEquals("b", waitForTheInstanceConnectedTo(file, rootOf("b")).getInstanceRoot().getName());
        // As when the last editor of its last document closes
        waitForStatus(a, ServerStatus.stopped);
    }

    /**
     * The editor shows the quick fixes of the diagnostics of the instance that a moved file left until it shows the
     * diagnostics of the file again. Asked once that instance has stopped, as a log of the highlighters of the editor
     * asked them on CI, they don't start it again: it would run without a document, and nothing would stop it, which
     * failed testTheInstanceThatAMovedFileLeavesStopsOnceItHasNoDocumentLeft.
     */
    public void testTheQuickFixOfADiagnosticOfTheInstanceThatAMovedFileLeftDoesNotStartItAgain() throws Exception {
        // The pass factory shows the diagnostics, as in testAMovedFileShowsOnlyTheDiagnosticsOfItsNewInstance
        new LSPDiagnosticsPassFactory().registerHighlightingPassFactory(
                TextEditorHighlightingPassRegistrar.getInstance(myFixture.getProject()), myFixture.getProject());
        var file = file("a/moved.instances").getVirtualFile();
        var a = openAndConnect(file);
        PlatformTestUtil.waitWithEventsDispatching("The diagnostics of instance a must be shown",
                () -> List.of("from a").equals(shownDiagnostics(file)), TIMEOUT);
        var quickFix = quickFixOf(file, "from a");

        move(file, myFixture.getTempDirFixture().findOrCreateDir("b"));
        assertEquals("b", waitForTheInstanceConnectedTo(file, rootOf("b")).getInstanceRoot().getName());
        waitForStatus(a, ServerStatus.stopped);

        // As the highlighting asks the quick fixes that the editor still shows for the file, off the EDT, where they
        // wait for their code actions
        waitFor(CompletableFuture.supplyAsync(quickFix::getFamilyName, AppExecutorUtil.getAppExecutorService()));
        assertEquals("The quick fix must not start the instance that has no document left again", ServerStatus.stopped,
                a.getServerStatus());
    }

    public void testAFileMovedToARootWhoseClientFeaturesLeaveItOutLeavesNoInstanceThere() throws Exception {
        definition.disabledRoot = "b";
        var file = file("a/moved.instances").getVirtualFile();
        var a = openAndConnect(file);

        move(file, myFixture.getTempDirFixture().findOrCreateDir("b"));

        // As when the last editor of its last document closes: the file went to no instance
        waitForStatus(a, ServerStatus.stopped);
        dispatchAll();
        assertNull(instanceConnectedTo(file));
        assertEquals("No instance of b may stay without the file", List.of(a), instances());
        assertTrue("The client features of the instance of b must be disposed", definition.disposedRoots.contains("b"));
    }

    public void testTheInstanceThatAMovedFileLeavesStopsWhenTheClientFeaturesOfItsNewRootAreCancelled() throws Exception {
        definition.cancelledRoot = "b";
        var file = file("a/moved.instances").getVirtualFile();
        var a = openAndConnect(file);

        move(file, myFixture.getTempDirFixture().findOrCreateDir("b"));

        // As when they leave out the file
        waitForStatus(a, ServerStatus.stopped);
        dispatchAll();
        assertNull(instanceConnectedTo(file));
        assertEquals("No instance of b may stay without the file", List.of(a), instances());
        assertTrue("The client features of the instance of b must be disposed", definition.disposedRoots.contains("b"));
    }

    public void testARequestCreatesNoInstanceWhoseClientFeaturesLeaveOutTheFile() throws Exception {
        definition.disabledRoot = "b";
        var file = file("b/left-out.instances");

        // As a feature of an editor asks, with a filter of its own which takes every language server
        var servers = waitFor(LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(file, features -> true, null));

        assertEmpty(servers);
        assertEmpty("No instance of b may stay without the file", instances());
        assertTrue("The client features of the instance of b must be disposed", definition.disposedRoots.contains("b"));
    }

    public void testAnOpenFileIsConnectedOnceTheInstallerOfTheInstanceOfItsRootHasCheckedTheInstallation() throws Exception {
        definition.checkedRoots.add("b");
        var file = file("b/one.instances");
        myFixture.openFileInEditor(file.getVirtualFile());

        // As an editor asks: the installer of the new instance of b hasn't ended its check, so it can't take the file
        assertEmpty(waitFor(LanguageServiceAccessor.getInstance(myFixture.getProject()).getLanguageServers(file, null, null)));
        var b = instanceOfRoot("b");
        endCheck(checkOf("b"));

        assertSame("The instance which waited for its installer must take the file", b,
                waitForTheInstanceConnectedToWithoutAnotherCheck(file.getVirtualFile()));
    }

    public void testARequestWhoseFilterAsksTheClientFeaturesKeepsTheInstanceWhichWaitsForItsInstaller() throws Exception {
        definition.checkedRoots.add("b");
        var file = file("b/one.instances");
        var accessor = LanguageServiceAccessor.getInstance(myFixture.getProject());

        // A filter which asks the client features whether they take the file, which starts the check of their installer
        assertEmpty(waitFor(accessor.getLanguageServers(file, features -> features.isEnabled(file.getVirtualFile()), null)));

        assertNotNull("The instance of b must wait for its installer", instanceOfRoot("b"));
        assertEmpty(waitFor(accessor.getLanguageServers(file, null, null)));
        assertEquals("The installer must check the installation once", 1, definition.checks.size());
    }

    public void testAFileMovedToARootWithoutInstanceIsConnectedOnceTheInstallerOfItsNewInstanceHasCheckedTheInstallation() throws Exception {
        definition.checkedRoots.add("b");
        var file = file("a/moved.instances").getVirtualFile();
        var a = openAndConnect(file);

        move(file, myFixture.getTempDirFixture().findOrCreateDir("b"));

        var check = checkOf("b");
        var b = instanceOfRoot("b");
        endCheck(check);

        assertSame("The instance which waited for its installer must take the file", b,
                waitForTheInstanceConnectedToWithoutAnotherCheck(file));
        assertFalse(a.isConnectedTo(a.toUri(file)));
    }

    public void testTheEndOfTheCheckOfAnotherInstanceStartsNoInstanceWhoseInstallerStillChecks() throws Exception {
        definition.checkedRoots.addAll(List.of("b", "c"));
        var inB = file("b/one.instances");
        var inC = file("c/one.instances");
        var accessor = LanguageServiceAccessor.getInstance(myFixture.getProject());
        myFixture.openFileInEditor(inB.getVirtualFile());
        assertEmpty(waitFor(accessor.getLanguageServers(inB, null, null)));
        myFixture.openFileInEditor(inC.getVirtualFile());
        assertEmpty(waitFor(accessor.getLanguageServers(inC, null, null)));
        var checkOfC = checkOf("c");
        var c = instanceOfRoot("c");
        assertNotNull("The instance of c must wait for its installer", c);
        // The language server of the id is the oldest instance that doesn't wait for its installer: none yet
        assertNull(waitFor(manager.getLanguageServer(ID)));

        // The installer of b starts the definition once its check ends, as LanguageServerInstallerBase does
        endCheck(checkOf("b"));

        assertEquals("b", waitForTheInstanceConnectedTo(inB.getVirtualFile(), rootOf("b")).getInstanceRoot().getName());
        dispatchAll();
        assertFalse("The instance of c must not start before its installer has checked the installation",
                c.getServerStatus() == ServerStatus.starting || c.getServerStatus() == ServerStatus.started);
        assertNull(instanceConnectedTo(inC.getVirtualFile()));
        // Nor does a request without a file, as for workspace symbols, which goes to all instances
        assertEquals(List.of("b"), waitFor(accessor.getLanguageServers(Set.of(definition), null, null))
                .stream()
                .map(server -> server.getServerWrapper().getInstanceRoot().getName())
                .toList());
        assertFalse("A request without a file must not start the instance of c before its installer has checked the installation",
                c.getServerStatus() == ServerStatus.starting || c.getServerStatus() == ServerStatus.started);

        endCheck(checkOfC);

        assertSame(c, waitForTheInstanceConnectedTo(inC.getVirtualFile(), rootOf("c")));
        assertEquals("Each installer must check the installation once", 2, definition.checks.size());
    }

    public void testTheClientFeaturesOfTheInstanceOfItsNewRootDecideForAMovedFile() throws Exception {
        var file = file("a/moved.instances").getVirtualFile();
        var a = openAndConnect(file);
        // Those of the instance that the file leaves would leave it out
        definition.disabledRoot = "a";

        move(file, myFixture.getTempDirFixture().findOrCreateDir("b"));

        assertEquals("b", waitForTheInstanceConnectedTo(file, rootOf("b")).getInstanceRoot().getName());
        assertFalse(a.isConnectedTo(a.toUri(file)));
    }

    public void testAMovedFileWithoutARootIsConnectedToNoInstance() throws Exception {
        var file = file("a/moved.instances").getVirtualFile();
        var a = openAndConnect(file);

        var oldUri = a.toUri(file);

        move(file, myFixture.getTempDirFixture().findOrCreateDir("other"));

        // The move takes the file from its instance, and decides its new one in a read action that it submits
        PlatformTestUtil.waitWithEventsDispatching("The moved file must leave its instance",
                () -> !a.isConnectedTo(oldUri), TIMEOUT);
        dispatchAll();
        assertNull(instanceConnectedTo(file));
        assertFalse(a.isConnectedTo(a.toUri(file)));
        assertEquals(List.of(a), instances());
    }

    public void testAFileMovedToASwitchedOffInstanceLeavesItOff() throws Exception {
        var b = serverOf(file("b/one.instances"));
        manager.stop(ID, b.getInstanceRoot(), new LanguageServerManager.StopOptions().setWillDisable(true));
        waitForStatus(b, ServerStatus.stopped);
        var file = file("a/moved.instances").getVirtualFile();
        var a = openAndConnect(file);
        var oldUri = a.toUri(file);

        move(file, myFixture.getTempDirFixture().findOrCreateDir("b"));

        // The move takes the file from its instance, and decides its new one in a read action that it submits
        PlatformTestUtil.waitWithEventsDispatching("The moved file must leave its instance",
                () -> !a.isConnectedTo(oldUri), TIMEOUT);
        dispatchAll();
        assertFalse(b.isEnabled());
        assertEquals(ServerStatus.stopped, b.getServerStatus());
        assertNull(instanceConnectedTo(file));
    }

    public void testAFileMovedAgainBeforeItIsConnectedGoesToTheInstanceOfItsLastPlace() throws Exception {
        var file = file("a/moved.instances").getVirtualFile();
        var bDirectory = myFixture.getTempDirFixture().findOrCreateDir("b");
        var cDirectory = myFixture.getTempDirFixture().findOrCreateDir("c");
        // In an editor without the features of a file editor, which would ask for the instance of the file too, and
        // connect it to the one chosen then
        var editor = EditorFactory.getInstance().createEditor(FileDocumentManager.getInstance().getDocument(file),
                myFixture.getProject());
        try {
            var psiFile = myFixture.getPsiManager().findFile(file);
            assertNotNull(psiFile);
            assertEquals(1, waitFor(LanguageServiceAccessor.getInstance(myFixture.getProject())
                    .getLanguageServers(psiFile, null, null)).size());
            // The file moves again as the instance of b is chosen for it, in an event of the UI thread before the one
            // in which the choice connects the file: no instance has the file during that move, so none sees it
            definition.instanceRootAsked = asked -> {
                if (asked.equals(file) && bDirectory.equals(asked.getParent())) {
                    definition.instanceRootAsked = null;
                    ApplicationManager.getApplication().invokeLater(() -> {
                        try {
                            WriteCommandAction.writeCommandAction(myFixture.getProject()).run(() -> file.move(this, cDirectory));
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    }, ModalityState.nonModal());
                }
            };

            move(file, bDirectory);

            PlatformTestUtil.waitWithEventsDispatching("The file must move again", () -> cDirectory.equals(file.getParent()), TIMEOUT);
            var instance = waitForTheInstanceConnectedTo(file, rootOf("c"));
            assertEquals("c", instance.getInstanceRoot().getName());
            // A request without a file, as for the workspace symbols, would start an instance that stays for the
            // place that the file left before it was connected
            assertNull(instanceOfRoot("b"));
        } finally {
            EditorFactory.getInstance().releaseEditor(editor);
        }
    }

    public void testAFileClosedAsItsMoveChoosesItsInstanceCreatesNoInstance() throws Exception {
        var file = file("a/moved.instances").getVirtualFile();
        var bDirectory = myFixture.getTempDirFixture().findOrCreateDir("b");
        // In an editor without the features of a file editor, which would ask for the instance of the file too
        var editor = EditorFactory.getInstance().createEditor(FileDocumentManager.getInstance().getDocument(file),
                myFixture.getProject());
        var released = new AtomicBoolean();
        try {
            var psiFile = myFixture.getPsiManager().findFile(file);
            assertNotNull(psiFile);
            assertEquals(1, waitFor(LanguageServiceAccessor.getInstance(myFixture.getProject())
                    .getLanguageServers(psiFile, null, null)).size());
            // The editor closes as the instance of b is chosen for the file, in an event of the UI thread before the
            // one in which the choice connects the file
            definition.instanceRootAsked = asked -> {
                if (asked.equals(file) && bDirectory.equals(asked.getParent())) {
                    definition.instanceRootAsked = null;
                    ApplicationManager.getApplication().invokeLater(() -> {
                        if (released.compareAndSet(false, true)) {
                            EditorFactory.getInstance().releaseEditor(editor);
                        }
                    }, ModalityState.nonModal());
                }
            };

            move(file, bDirectory);

            PlatformTestUtil.waitWithEventsDispatching("The editor must close", released::get, TIMEOUT);
            dispatchAll();
            // A request without a file, as for the workspace symbols, would start it
            assertNull("The file must not leave an instance for its new place", instanceOfRoot("b"));
        } finally {
            if (released.compareAndSet(false, true)) {
                EditorFactory.getInstance().releaseEditor(editor);
            }
        }
    }

    public void testAFileOfAMovedDirectoryGoesToTheInstanceOfItsNewPlace() throws Exception {
        var file = file("x/a/moved.instances").getVirtualFile();
        var old = openAndConnect(file);
        var oldRoot = old.getInstanceRoot().getUri();

        move(file.getParent(), myFixture.getTempDirFixture().findOrCreateDir("y"));

        var instance = waitForTheInstanceConnectedTo(file, rootOf("y/a"));
        assertNotSame(old, instance);
        assertFalse(oldRoot.equals(instance.getInstanceRoot().getUri()));
        assertEquals(rootOf("y/a").getUri(), instance.getInstanceRoot().getUri());
    }

    public void testAMovedFileShowsOnlyTheDiagnosticsOfItsNewInstance() throws Exception {
        // The pass factory shows the diagnostics: registered here as the project's registrar does, so that this test
        // doesn't depend on another one having highlighted a file before
        new LSPDiagnosticsPassFactory().registerHighlightingPassFactory(
                TextEditorHighlightingPassRegistrar.getInstance(myFixture.getProject()), myFixture.getProject());
        var file = file("a/moved.instances").getVirtualFile();
        openAndConnect(file);
        PlatformTestUtil.waitWithEventsDispatching("The diagnostics of instance a must be shown",
                () -> List.of("from a").equals(shownDiagnostics(file)), TIMEOUT);

        move(file, myFixture.getTempDirFixture().findOrCreateDir("b"));

        PlatformTestUtil.waitWithEventsDispatching("The diagnostics of instance b must be shown",
                () -> shownDiagnostics(file).contains("from b"), TIMEOUT);
        dispatchAll();
        assertEquals(List.of("from b"), shownDiagnostics(file));
    }

    /**
     * The diagnostics that an instance published for the earlier place of a file which moves as they're kept go to no
     * document at its new place: the move comes after the file of their URI is found, before the URI that they're kept
     * under is taken, which would then be the one of its new place. A document there would show them on the moved
     * file, which the instance doesn't have, and would keep the instance running.
     */
    public void testDiagnosticsPublishedForTheEarlierPlaceOfAFileThatMovesMeanwhileStayOffItsNewPlace() throws Exception {
        new LSPDiagnosticsPassFactory().registerHighlightingPassFactory(
                TextEditorHighlightingPassRegistrar.getInstance(myFixture.getProject()), myFixture.getProject());
        var file = file("a/moved.instances").getVirtualFile();
        var a = openAndConnect(file);
        var server = definition.servers.get(definition.servers.size() - 1);
        var earlierUri = a.toUriString(a.toUri(file));
        PlatformTestUtil.waitWithEventsDispatching("The diagnostics of instance a must be shown",
                () -> List.of("from a").equals(shownDiagnostics(file)), TIMEOUT);
        var b = myFixture.getTempDirFixture().findOrCreateDir("b");
        var moved = new CompletableFuture<Void>();
        definition.diagnosticsFileFound = found -> {
            // Once, as the file of the URI of the diagnostics is found: the move comes then, unless something keeps it
            // waiting until the diagnostics have their URI
            definition.diagnosticsFileFound = null;
            ApplicationManager.getApplication().invokeLater(() -> {
                try {
                    move(found, b);
                    moved.complete(null);
                } catch (Throwable e) {
                    moved.completeExceptionally(e);
                }
            });
            awaitTheMoveOrItsWait(moved);
        };

        server.getTextDocumentService().publishDiagnostics(new PublishDiagnosticsParams(earlierUri, List.of(
                new Diagnostic(new Range(new Position(0, 0), new Position(0, 4)), "again from a"))));

        waitFor(moved);
        assertEquals("b", waitForTheInstanceConnectedTo(file, rootOf("b")).getInstanceRoot().getName());
        PlatformTestUtil.waitWithEventsDispatching("The diagnostics of instance b must be shown",
                () -> shownDiagnostics(file).contains("from b"), TIMEOUT);
        dispatchAll();
        assertEquals(List.of("from b"), shownDiagnostics(file));
        // The document that showed them, and kept a running: that a stops without it is the test of
        // testTheInstanceThatAMovedFileLeavesStopsOnceItHasNoDocumentLeft
        assertNull("a has no document of the file at its new place", a.getOpenedDocument(a.toUri(file)));
    }

    /**
     * The diagnostics that the handler keeps under the URI of a file which moved since it took it, as when the move
     * comes right after, go to no document: neither a closed document of the earlier place, which Project Errors would
     * list for the moved file, nor one of the new place.
     */
    public void testDiagnosticsKeptForAFileWhichMovedSinceTheirUriWasTakenGoToNoDocument() throws Exception {
        var a = openAndConnect(file("a/open.instances").getVirtualFile());
        var closed = file("a/closed.instances").getVirtualFile();
        var earlierUri = a.toUri(closed);
        move(closed, myFixture.getTempDirFixture().findOrCreateDir("b"));

        a.updateDiagnostics(closed, earlierUri, LSPDocumentBase.PUBLISH_DIAGNOSTIC_IDENTIFIER, List.of(
                new Diagnostic(new Range(new Position(0, 0), new Position(0, 4)), "from a")), null);

        assertNull("no closed document of the earlier place", a.getClosedDocument(earlierUri, false));
        assertNull("no closed document of the new place", a.getClosedDocument(a.toUri(closed), false));
        assertNull("no opened document of the new place", a.getOpenedDocument(a.toUri(closed)));
    }

    /**
     * Waits on the current thread, which isn't the EDT, until the given move is done, or waits for a write action
     * until the current thread lets it run, as a read action of the current thread does.
     */
    private static void awaitTheMoveOrItsWait(@NotNull CompletableFuture<Void> moved) {
        var application = (ApplicationEx) ApplicationManager.getApplication();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT);
        while (!moved.isDone() && !application.isWriteActionPending()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("The move must be done, or wait for a write action");
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
    }

    public void testAFileMovedWithinItsRootStaysWithItsInstance() throws Exception {
        var file = file("a/moved.instances").getVirtualFile();
        var a = openAndConnect(file);

        EdtTestUtil.runInEdtAndWait(() -> WriteCommandAction.writeCommandAction(myFixture.getProject())
                .run(() -> file.rename(this, "renamed.instances")));

        assertSame(a, waitForTheInstanceConnectedTo(file, rootOf("a")));
    }

    /**
     * Creates an instance for each root, the one of "a" first, and stops them.
     */
    private @NotNull List<LanguageServerWrapper> allStoppedInstances() throws Exception {
        List<LanguageServerWrapper> instances = new ArrayList<>();
        for (var root : ROOTS) {
            instances.add(serverOf(file(root + "/one.instances")));
        }
        for (var instance : instances) {
            stop(instance);
        }
        return instances;
    }

    private @NotNull List<String> shownDiagnostics(@NotNull VirtualFile file) {
        var document = FileDocumentManager.getInstance().getDocument(file);
        assertNotNull(document);
        return DaemonCodeAnalyzerImpl.getHighlights(document, null, myFixture.getProject())
                .stream()
                .map(HighlightInfo::getDescription)
                .filter(Objects::nonNull)
                .toList();
    }

    /**
     * Returns the quick fix of the diagnostic with the given message that the editor of the given file shows.
     */
    private @NotNull IntentionAction quickFixOf(@NotNull VirtualFile file, @NotNull String message) {
        var document = FileDocumentManager.getInstance().getDocument(file);
        assertNotNull(document);
        return DaemonCodeAnalyzerImpl.getHighlights(document, null, myFixture.getProject())
                .stream()
                .filter(info -> message.equals(info.getDescription()))
                .map(info -> info.findRegisteredQuickFix((descriptor, range) -> descriptor.getAction()))
                .filter(Objects::nonNull)
                .findFirst()
                .orElseThrow(() -> new AssertionError("The diagnostic '" + message + "' must have a quick fix"));
    }

    private @NotNull PsiFile file(@NotNull String path) {
        return myFixture.addFileToProject(path, "text");
    }

    /**
     * Returns the root that the strategy of the tests gives the files of the given directory.
     */
    private @NotNull WorkspaceFolder rootOf(@NotNull String path) throws IOException {
        var directory = myFixture.getTempDirFixture().findOrCreateDir(path);
        return new WorkspaceFolder(FileUriSupport.toString(directory, FileUriSupport.DEFAULT), directory.getName());
    }

    private @NotNull LanguageServerWrapper serverOf(@NotNull PsiFile file) throws Exception {
        var server = waitFor(manager.getLanguageServer(ID, file.getVirtualFile()));
        assertNotNull(server);
        return server.getServerWrapper();
    }

    /**
     * Opens the file in an editor and returns the instance that it is connected to. Selecting its tab connects the file
     * in the background, which can end after a request of the test: it would then start the instance again, if the test
     * stopped it since. So the tab connects the file first, and the request of the test then finds it connected.
     */
    private @NotNull LanguageServerWrapper openAndConnect(@NotNull VirtualFile file) throws Exception {
        myFixture.openFileInEditor(file);
        PlatformTestUtil.waitWithEventsDispatching("The tab of the file must connect it",
                () -> instanceConnectedTo(file) != null, TIMEOUT);
        var psiFile = myFixture.getPsiManager().findFile(file);
        assertNotNull(psiFile);
        var servers = waitFor(LanguageServiceAccessor.getInstance(myFixture.getProject()).getLanguageServers(psiFile, null, null));
        assertEquals(1, servers.size());
        var instance = servers.get(0).getServerWrapper();
        assertTrue(instance.isConnectedTo(instance.toUri(file)));
        return instance;
    }

    private void move(@NotNull VirtualFile file, @NotNull VirtualFile target) throws IOException {
        EdtTestUtil.runInEdtAndWait(() -> WriteCommandAction.writeCommandAction(myFixture.getProject())
                .run(() -> file.move(this, target)));
    }

    private @Nullable LanguageServerWrapper instanceConnectedTo(@NotNull VirtualFile file) {
        for (var instance : instances()) {
            if (instance.isConnectedTo(instance.toUri(file))) {
                return instance;
            }
        }
        return null;
    }

    /**
     * Waits until the given file is connected to the instance of the given root, and to no other instance, and returns
     * that instance. During a move, the instance that the file leaves keeps it, at its new URI, until the instance of its
     * new place has it (#2095): a wait for any instance connected to the file can find that one.
     */
    private @NotNull LanguageServerWrapper waitForTheInstanceConnectedTo(@NotNull VirtualFile file,
                                                                         @NotNull WorkspaceFolder root) {
        PlatformTestUtil.waitWithEventsDispatching(() -> "The moved file must be connected to the instance of "
                        + root.getUri() + " only, but the instances which have it are those of " + rootsConnectedTo(file),
                () -> rootsConnectedTo(file).equals(List.of(root.getUri())), TIMEOUT);
        var instance = instanceConnectedTo(file);
        assertNotNull(instance);
        return instance;
    }

    /**
     * Returns the URIs of the roots of the instances which the given file is connected to.
     */
    private @NotNull List<String> rootsConnectedTo(@NotNull VirtualFile file) {
        return instances().stream()
                .filter(instance -> instance.isConnectedTo(instance.toUri(file)))
                .map(instance -> instance.getInstanceRoot() != null ? instance.getInstanceRoot().getUri() : "no root")
                .toList();
    }

    /**
     * Waits for the installer of the instance of the given root to start its check, and returns it.
     */
    private @NotNull CheckingInstaller checkOf(@NotNull String root) {
        PlatformTestUtil.waitWithEventsDispatching("The installer of the instance of " + root + " must check the installation",
                () -> definition.checks.stream().anyMatch(check -> root.equals(check.rootName())), TIMEOUT);
        return definition.checks.stream()
                .filter(check -> root.equals(check.rootName()))
                .findFirst()
                .orElseThrow();
    }

    /**
     * Ends the given check off the UI thread, as the task of {@link ServerInstallerBase} does.
     */
    private static void endCheck(@NotNull CheckingInstaller check) throws Exception {
        waitFor(CompletableFuture.runAsync(check::end, AppExecutorUtil.getAppExecutorService()));
    }

    /**
     * Waits for the given file to be connected to an instance, or for an installer to start another check, which a new
     * instance of the root of the file would.
     */
    private @NotNull LanguageServerWrapper waitForTheInstanceConnectedToWithoutAnotherCheck(@NotNull VirtualFile file) {
        PlatformTestUtil.waitWithEventsDispatching("The file must be connected to an instance, or another check start",
                () -> instanceConnectedTo(file) != null || definition.checks.size() > 1, TIMEOUT);
        assertEquals("The installer must check the installation once", 1, definition.checks.size());
        var instance = instanceConnectedTo(file);
        assertNotNull(instance);
        return instance;
    }

    private static void stop(@NotNull LanguageServerWrapper instance) {
        instance.stop();
        waitForStatus(instance, ServerStatus.stopped);
    }

    private static void waitForStatus(@NotNull LanguageServerWrapper instance, @NotNull ServerStatus status) {
        PlatformTestUtil.waitWithEventsDispatching("The language server must be " + status,
                () -> instance.getServerStatus() == status, TIMEOUT);
    }

    private static void dispatchAll() {
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
    }

    private @Nullable LanguageServerWrapper instanceOfRoot(@NotNull String name) {
        for (var instance : instances()) {
            var root = instance.getInstanceRoot();
            if (root != null && name.equals(root.getName())) {
                return instance;
            }
        }
        return null;
    }

    private static <T> T waitFor(@NotNull CompletableFuture<T> future) throws Exception {
        PlatformTestUtil.waitWithEventsDispatching("The language servers must answer", future::isDone, TIMEOUT);
        return future.get();
    }

    private @NotNull List<LanguageServerWrapper> instances() {
        return LanguageServiceAccessor.getInstance(myFixture.getProject()).getStartedServers()
                .stream()
                .filter(server -> server.getServerDefinition() == definition)
                .toList();
    }

    /**
     * Gives a file the directory it is in as the root of its instance, if that directory is named "a" to "e".
     */
    private static final class InstancesStrategy implements WorkspaceFolderStrategy {

        private final @NotNull InstancesDefinition definition;

        InstancesStrategy(@NotNull InstancesDefinition definition) {
            this.definition = definition;
        }

        @Override
        public boolean hasServerInstances() {
            return true;
        }

        @Override
        public @Nullable WorkspaceFolder getServerInstanceRoot(@NotNull VirtualFile file,
                                                               @NotNull Project project,
                                                               @NotNull FileUriSupport fileUriSupport) {
            var asked = definition.instanceRootAsked;
            if (asked != null) {
                asked.accept(file);
            }
            return getWorkspaceFolderForFile(file, project, fileUriSupport);
        }

        @Override
        public boolean sendAllFoldersOnInitialization() {
            return true;
        }

        @Override
        public @NotNull List<WorkspaceFolder> getWorkspaceFolders(@NotNull Project project,
                                                                  @NotNull FileUriSupport fileUriSupport) {
            return List.of();
        }

        @Override
        public @Nullable WorkspaceFolder getWorkspaceFolderForFile(@NotNull VirtualFile file,
                                                                   @NotNull Project project,
                                                                   @NotNull FileUriSupport fileUriSupport) {
            var directory = file.isDirectory() ? file : file.getParent();
            if (directory == null || !ROOTS.contains(directory.getName())) {
                return null;
            }
            return new WorkspaceFolder(FileUriSupport.toString(directory, FileUriSupport.DEFAULT), directory.getName());
        }
    }

    private static final class CountingInstaller implements ServerInstaller {

        private final AtomicInteger installations;
        private final @NotNull BooleanSupplier failing;
        private final @NotNull Supplier<@Nullable CompletableFuture<Void>> gate;

        CountingInstaller(@NotNull AtomicInteger installations,
                          @NotNull BooleanSupplier failing,
                          @NotNull Supplier<@Nullable CompletableFuture<Void>> gate) {
            this.installations = installations;
            this.failing = failing;
            this.gate = gate;
        }

        @Override
        public CompletableFuture<ServerInstallationStatus> checkInstallation() {
            return CompletableFuture.completedFuture(ServerInstallationStatus.INSTALLED);
        }

        @Override
        public @NotNull CompletableFuture<ServerInstallationStatus> checkInstallation(@NotNull ServerInstallationContext context) {
            installations.incrementAndGet();
            if (failing.getAsBoolean()) {
                return CompletableFuture.failedFuture(new IllegalStateException("The installation fails"));
            }
            // An installation that the test ends when it completes the gate
            var installed = gate.get();
            return installed != null
                    ? installed.thenApply(unused -> ServerInstallationStatus.INSTALLED)
                    : CompletableFuture.completedFuture(ServerInstallationStatus.INSTALLED);
        }

        @Override
        public ServerInstallationStatus getStatus() {
            return ServerInstallationStatus.INSTALLED;
        }

        @Override
        public void reset() {
        }

        @Override
        public void registerConsoleProvider(@NotNull ConsoleProvider consoleProvider) {
        }

        @Override
        public void unregisterConsoleProvider(@NotNull ConsoleProvider consoleProvider) {
        }
    }

    /**
     * An installer set in the client features of each instance, as with
     * {@link LSPClientFeatures#setServerInstaller(ServerInstaller)}, whose check of the installation of the instance of
     * a root that the definition names runs until the test ends it, as the task of {@link ServerInstallerBase} would.
     * It finds the language server of the other instances installed at once.
     */
    private static final class CheckingInstaller extends LanguageServerInstallerBase {

        private final @NotNull InstancesDefinition definition;
        private final CompletableFuture<ServerInstallationStatus> check = new CompletableFuture<>();
        private @Nullable ServerInstallationContext context;

        CheckingInstaller(@NotNull InstancesDefinition definition) {
            this.definition = definition;
        }

        @Override
        public synchronized @NotNull CompletableFuture<ServerInstallationStatus> checkInstallation(@NotNull ServerInstallationContext context) {
            if (getStatus() == ServerInstallationStatus.INSTALLED || !definition.checkedRoots.contains(rootName())) {
                return INSTALLED_FUTURE;
            }
            if (this.context == null) {
                this.context = context;
                definition.checks.add(this);
            }
            return check;
        }

        /**
         * Ends the check as the task of {@link ServerInstallerBase} does when it finds the language server installed:
         * after the status, the code to run after it, which starts the definition.
         */
        void end() {
            ServerInstallationContext context;
            synchronized (this) {
                context = this.context;
            }
            assertNotNull("The check must have started", context);
            updateStatus(ServerInstallationStatus.INSTALLED);
            var afterCode = getAfterCode(context);
            if (afterCode != null) {
                afterCode.run();
            }
            check.complete(ServerInstallationStatus.INSTALLED);
        }

        @Nullable
        String rootName() {
            var clientFeatures = getClientFeatures();
            var languageServer = clientFeatures != null ? clientFeatures.getServerWrapper() : null;
            var root = languageServer != null ? languageServer.getInstanceRoot() : null;
            return root != null ? root.getName() : null;
        }

        @Override
        protected boolean checkServerInstalled(@NotNull ProgressIndicator indicator) {
            throw new UnsupportedOperationException("The test ends the check");
        }

        @Override
        protected void install(@NotNull ProgressIndicator indicator) {
            throw new UnsupportedOperationException("The test ends the check");
        }
    }

    /**
     * Returns whether the current thread keeps the diagnostics that a language server published.
     */
    private static boolean isHandlingPublishedDiagnostics() {
        return StackWalker.getInstance().walk(frames -> frames.anyMatch(
                frame -> frame.getClassName().equals(LSPDiagnosticHandler.class.getName())));
    }

    private static final class InstancesDefinition extends MockLanguageServerDefinition {

        final List<MockLanguageServer> servers = new CopyOnWriteArrayList<>();
        final AtomicInteger installations = new AtomicInteger();
        // The names of the roots whose instances wait for the check of their installer, which the test ends. With
        // none, each instance has an installer that finds the language server installed at once
        final Set<String> checkedRoots = ConcurrentHashMap.newKeySet();
        // The installers that started a check, in the order in which they started it
        final List<CheckingInstaller> checks = new CopyOnWriteArrayList<>();
        volatile boolean failingInstallation;
        volatile @Nullable CompletableFuture<Void> installationGate;
        // Is given each file whose instance root the strategy is asked for
        volatile @Nullable Consumer<VirtualFile> instanceRootAsked;
        // The name of the root whose client features leave out every file, which they tell by the root of their
        // instance
        volatile @Nullable String disabledRoot;
        // The name of the root whose client features are cancelled as they are asked whether they take a file
        volatile @Nullable String cancelledRoot;
        // Is given the file that the client features find for the URI of diagnostics that a language server published,
        // before the diagnostics are kept
        volatile @Nullable Consumer<VirtualFile> diagnosticsFileFound;
        // The names of the roots of the instances whose client features were disposed
        final List<String> disposedRoots = new CopyOnWriteArrayList<>();
        // Holds the initialize replies of the instances that start, until it completes
        volatile @Nullable CompletableFuture<Void> initializeGate;

        InstancesDefinition() {
            super(ID, false);
        }

        @Override
        public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
            var server = new MockLanguageServer(MockLanguageServer::defaultServerCapabilities);
            servers.add(server);
            return new MockConnectionProvider(server);
        }

        @Override
        public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project,
                                                                          @NotNull WorkspaceFolder instanceRoot) {
            var server = new MockLanguageServer(MockLanguageServer::defaultServerCapabilities);
            // Each instance publishes a diagnostic that names it, from its own server: instances which start at once
            // create their servers at once, on pooled threads, so the server created last can be another one's
            server.getTextDocumentService().setPublishDiagnostics(List.of(
                    new Diagnostic(new Range(new Position(0, 0), new Position(0, 4)), "from " + instanceRoot.getName())));
            var gate = initializeGate;
            if (gate != null) {
                var held = server.holdInitialize();
                gate.thenRun(() -> held.complete(null));
            }
            servers.add(server);
            return new MockConnectionProvider(server);
        }

        @Override
        public @NotNull LSPClientFeatures createClientFeatures() {
            var features = new LSPClientFeatures() {
                @Override
                public boolean isEnabled(@NotNull VirtualFile file) {
                    var root = rootName();
                    if (root != null && root.equals(cancelledRoot)) {
                        throw new ProcessCanceledException();
                    }
                    return !Objects.equals(root, disabledRoot) && super.isEnabled(file);
                }

                @Override
                public @Nullable VirtualFile findFileByUri(@NotNull String fileUri) {
                    var file = super.findFileByUri(fileUri);
                    var found = diagnosticsFileFound;
                    if (found != null && isHandlingPublishedDiagnostics()) {
                        var foundFile = file != null ? file : FileUriSupport.DEFAULT.findFileByUri(fileUri);
                        if (foundFile != null) {
                            found.accept(foundFile);
                        }
                    }
                    return file;
                }

                @Override
                public void dispose() {
                    var root = rootName();
                    super.dispose();
                    if (root != null) {
                        disposedRoots.add(root);
                    }
                }

                private @Nullable String rootName() {
                    var languageServer = getServerWrapper();
                    var root = languageServer != null ? languageServer.getInstanceRoot() : null;
                    return root != null ? root.getName() : null;
                }
            }.setWorkspaceFolderFeature(new LSPWorkspaceFolderFeature() {
                @Override
                protected @NotNull WorkspaceFolderStrategy createStrategy() {
                    return new InstancesStrategy(InstancesDefinition.this);
                }
            });
            features.setServerInstaller(checkedRoots.isEmpty()
                    ? new CountingInstaller(installations, () -> failingInstallation, () -> installationGate)
                    : new CheckingInstaller(this));
            return features;
        }
    }
}
