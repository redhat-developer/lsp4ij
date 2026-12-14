/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features;

import com.intellij.codeInsight.hints.InlayHintsSink;
import com.intellij.codeInsight.hints.NoSettings;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationDisplayType;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.Notifications;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.ScrollingModel;
import com.intellij.openapi.editor.event.EditorFactoryEvent;
import com.intellij.openapi.editor.event.VisibleAreaEvent;
import com.intellij.openapi.editor.event.VisibleAreaListener;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.UsefulTestCase;
import com.intellij.testFramework.fixtures.IdeaProjectTestFixture;
import com.intellij.testFramework.fixtures.IdeaTestFixtureFactory;
import com.intellij.testFramework.fixtures.TestFixtureBuilder;
import com.intellij.util.ThrowableRunnable;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.LSPNotificationConstants;
import com.redhat.devtools.lsp4ij.features.codeLens.CodeLensDataResult;
import com.redhat.devtools.lsp4ij.features.codeLens.LSPCodeLensEditorFactoryListener;
import com.redhat.devtools.lsp4ij.features.codeLens.LSPCodeLensSupport;
import com.redhat.devtools.lsp4ij.features.color.LSPColorProvider;
import com.redhat.devtools.lsp4ij.features.foldingRange.LSPFoldingRangeBuilder;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightTestFixture;
import com.redhat.devtools.lsp4ij.fixtures.LSPTestFixtureFactory;
import com.redhat.devtools.lsp4ij.internal.CancellationSupport;
import com.redhat.devtools.lsp4ij.mock.MockConnectionProvider;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.installation.ServerNotInstalledException;
import com.redhat.devtools.lsp4ij.server.CannotStartProcessException;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.ErrorReportingKind;
import com.redhat.devtools.lsp4ij.settings.ProjectLanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.actions.DisableLanguageServerErrorAction;
import com.redhat.devtools.lsp4ij.settings.actions.ReportErrorInLogAction;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.eclipse.lsp4j.CodeLensParams;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.awt.Rectangle;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * A feature which waits for a language server which cannot start, as when its command is wrong, gets nothing. It
 * doesn't throw the start failure, which IntelliJ would report as an IDE error, as LSP4IJ already reports it with a
 * "Cannot start server" notification. The other language servers of the file still serve it.
 */
public class ServerStartFailureTest extends UsefulTestCase {

    private LSPCodeInsightTestFixture myFixture;
    private CannotStartServerDefinition serverDefinition;
    // The language servers that a test adds for the files of the language server which cannot start
    private final List<MockLanguageServerDefinition> otherServers = new ArrayList<>();

    public void testNoColorIsCollected() {
        PsiFile file = myFixture.configureByText("main.foo", "color: #ff0000");
        List<String> calls = new ArrayList<>();
        var sink = (InlayHintsSink) Proxy.newProxyInstance(
                InlayHintsSink.class.getClassLoader(),
                new Class<?>[]{InlayHintsSink.class},
                (proxy, method, args) -> {
                    calls.add(method.getName());
                    return null;
                });
        var collector = new LSPColorProvider().getCollectorFor(file, myFixture.getEditor(), new NoSettings(), sink);
        assertNotNull(collector);

        collector.collect(file, myFixture.getEditor(), sink);

        assertEmpty(calls);
        assertServerCannotStart(file.getProject());
    }

    public void testNoFoldingRangeIsCollected() {
        PsiFile file = myFixture.configureByText("main.foo", "{\n}");

        assertEmpty(LSPFoldingRangeBuilder.getFoldingRanges(file));
        assertServerCannotStart(file.getProject());
    }

    public void testTheOtherLanguageServersOfAFileServeItWhenOneCannotStart() throws Exception {
        PsiFile file = myFixture.addFileToProject("main.foo", "a\n");
        // Without another language server, the request fails with the start failure, so that a feature keeps no result
        try {
            waitFor(getAccessor().getLanguageServers(file, null, null));
            fail("the request must fail with the start failure");
        } catch (ExecutionException e) {
            assertInstanceOf(e.getCause(), CannotStartProcessException.class);
        }
        var other = addServer("other-server");

        var servers = waitFor(getAccessor().getLanguageServers(file, null, null));

        assertEquals(List.of(other), definitionsOf(servers));
        assertServerCannotStart(file.getProject());
    }

    public void testTheOtherLanguageServersServeAWorkspaceRequestWhenOneCannotStart() throws Exception {
        var other = addServer("other-server");

        var servers = waitFor(getAccessor().getLanguageServers(features -> features.getServerDefinition() == other
                || features.getServerDefinition() == serverDefinition, null));

        assertEquals(List.of(other), definitionsOf(servers));
        assertServerCannotStart(myFixture.getProject());
    }

    public void testALanguageServerLeftOutAsItCannotStartIsReportedAsBefore() throws Exception {
        var notifications = new CopyOnWriteArrayList<Notification>();
        var connection = myFixture.getProject().getMessageBus().connect(getTestRootDisposable());
        connection.subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                notifications.add(notification);
            }
        });
        var other = addServer("other-server");
        PsiFile file = myFixture.addFileToProject("main.foo", "a\n");

        var logged = logRecordsOf(() -> assertEquals(List.of(other),
                definitionsOf(waitFor(getAccessor().getLanguageServers(file, null, null)))));

        Predicate<Notification> isStartFailure = notification ->
                "Cannot start server".equals(notification.getSubtitle())
                        && "Cannot run program \"missing\"".equals(notification.getContent());
        PlatformTestUtil.waitWithEventsDispatching("the start failure must be reported with a notification",
                () -> notifications.stream().anyMatch(isStartFailure), 60);
        Notification startFailure = notifications.stream()
                .filter(isStartFailure)
                .findFirst()
                .orElseThrow();
        assertEquals(LSPNotificationConstants.LANGUAGE_SERVER_START_ERRORS_ID, startFailure.getGroupId());
        var notificationGroup = NotificationGroupManager.getInstance()
                .getNotificationGroup(LSPNotificationConstants.LANGUAGE_SERVER_START_ERRORS_ID);
        assertNotNull(notificationGroup);
        assertEquals(NotificationDisplayType.STICKY_BALLOON,
                notificationGroup.getDisplayType());
        assertServerCannotStart(file.getProject());
        assertEquals("the start failure, which is reported, must not be logged again", List.of(), warnings(logged));
        assertTrue("a start error offers to change its error reporting", startFailure.getActions().stream()
                .anyMatch(action -> action instanceof DisableLanguageServerErrorAction));
        assertTrue(startFailure.getActions().stream().anyMatch(action -> action instanceof ReportErrorInLogAction));
    }

    public void testAStartFailureOfALanguageServerWhoseErrorReportingIsDisabledShowsNoNotification() throws Exception {
        setErrorReportingKind(ErrorReportingKind.none);
        var notifications = startErrorNotifications();
        var other = addServer("other-server");
        PsiFile file = myFixture.addFileToProject("main.foo", "a\n");

        var logged = logRecordsOf(CancellationSupport.class, () -> assertEquals(List.of(other),
                definitionsOf(waitFor(getAccessor().getLanguageServers(file, null, null)))));

        assertServerCannotStart(file.getProject());
        dispatchTheEventsQueuedSoFar();
        assertEquals("Disable error reporting must hide the start errors too (#2616)", List.of(), notifications);
        assertEquals(List.of(), warnings(logged));
    }

    public void testAStartFailureOfALanguageServerWhichReportsErrorsInTheLogIsLoggedWithoutANotification()
            throws Exception {
        setErrorReportingKind(ErrorReportingKind.in_log);
        var notifications = startErrorNotifications();
        var other = addServer("other-server");
        PsiFile file = myFixture.addFileToProject("main.foo", "a\n");

        var logged = logRecordsOf(CancellationSupport.class, () -> assertEquals(List.of(other),
                definitionsOf(waitFor(getAccessor().getLanguageServers(file, null, null)))));

        assertServerCannotStart(file.getProject());
        dispatchTheEventsQueuedSoFar();
        assertEquals("Report error in log must log the start errors instead of showing them (#2616)", List.of(),
                notifications);
        var warnings = warnings(logged);
        assertFalse("the start failure must be logged", warnings.isEmpty());
        assertTrue(warnings.get(0).getMessage(), warnings.get(0).getMessage().startsWith("Cannot start language server"));
        assertEquals("Cannot run program \"missing\"", warnings.get(0).getThrown().getMessage());
    }

    public void testALanguageServerWhichIsNotInstalledIsShownAlsoWhenItsErrorReportingIsDisabled() throws Exception {
        setErrorReportingKind(ErrorReportingKind.none);
        addServer("other-server");
        PsiFile file = myFixture.addFileToProject("main.foo", "a\n");
        waitFor(getAccessor().getLanguageServers(file, null, null));
        var server = startedServer(file.getProject());
        var notifications = startErrorNotifications();

        server.reportNotInstalled(new ServerNotInstalledException("Install the test server with npm."));

        dispatchTheEventsQueuedSoFar();
        assertEquals("the notification which says how to install the language server must stay", 1,
                notifications.size());
        var notInstalled = notifications.get(0);
        assertEquals("Install the test server with npm.", notInstalled.getContent());
        assertFalse("the error reporting doesn't apply to it, so it doesn't offer to change it",
                notInstalled.getActions().stream().anyMatch(action -> action instanceof DisableLanguageServerErrorAction
                        || action instanceof ReportErrorInLogAction));
    }

    public void testAnUnexpectedFailureOfALanguageServerIsLoggedAndLeavesItOut() throws Exception {
        var other = addServer("other-server");
        var failing = addServer("failing-server");
        PsiFile file = myFixture.addFileToProject("main.foo", "a\n");
        var unexpected = new IllegalStateException("The filter fails");

        var logged = logRecordsOf(() -> assertEquals(List.of(other),
                definitionsOf(waitFor(getAccessor().getLanguageServers(file, null, features -> {
                    if (features.getServerDefinition() == failing) {
                        throw unexpected;
                    }
                    return true;
                })))));

        var warnings = warnings(logged);
        assertEquals("only the unexpected failure must be logged", 1, warnings.size());
        assertSame(unexpected, warnings.get(0).getThrown());
        assertTrue(warnings.get(0).getMessage(), warnings.get(0).getMessage().contains(file.getVirtualFile().getUrl()));
    }

    public void testALanguageServerStoppedWhileARequestWaitsForItIsLeftOutWithoutAFailure() throws Exception {
        var other = addServer("other-server");
        var stopped = new MockLanguageServerDefinition("stopped-server", false);
        var initialize = stopped.getServer().holdInitialize();
        addServer(stopped);
        PsiFile file = myFixture.addFileToProject("main.foo", "a\n");
        try {
            var logged = logRecordsOf(() -> {
                var request = getAccessor().getLanguageServers(file, null, null);
                PlatformTestUtil.waitWithEventsDispatching("the request must wait for the initialize of the server",
                        () -> stopped.getServer().getInitializeParams() != null, 60);
                Objects.requireNonNull(findStartedServer(myFixture.getProject(), stopped)).stop();

                assertEquals(List.of(other), definitionsOf(waitFor(request)));
            });

            assertEquals("the stop, which cancels the start, must not be logged", List.of(), warnings(logged));
        } finally {
            initialize.complete(null);
        }
    }

    public void testAFeatureAsksAgainAfterAFailedResultForAnUnchangedFileButKeepsAnEmptyOne() {
        // A request for the language server fails with the error of the last start, rather than giving no language
        // server, in the pause after a failed restart too: the feature then asks again once the pause is over
        PsiFile file = myFixture.configureByText("main.foo", "a\n");
        var failing = new AtomicBoolean(true);
        var loads = new AtomicInteger();
        var support = new LSPCodeLensSupport(file) {
            @Override
            protected CompletableFuture<CodeLensDataResult> doLoad(@NotNull CodeLensParams params,
                                                                   @NotNull CancellationSupport cancellationSupport) {
                loads.incrementAndGet();
                return failing.get()
                        ? CompletableFuture.failedFuture(new CannotStartProcessException("Simulated start failure"))
                        // As a request without a language server: no code lenses
                        : CompletableFuture.completedFuture(null);
            }
        };
        var params = new CodeLensParams(new TextDocumentIdentifier());

        assertTrue(support.getCodeLenses(params).isCompletedExceptionally());
        failing.set(false);
        var codeLenses = support.getCodeLenses(params);

        assertEquals("the failed result must not be kept", 2, loads.get());
        assertFalse(codeLenses.isCompletedExceptionally());
        assertSame("the empty result is kept until the file changes", codeLenses, support.getCodeLenses(params));
        assertEquals(2, loads.get());
    }

    public void testAScrollOfAnEditorWhoseCodeLensesFailedDoesNotThrow() {
        PsiFile file = myFixture.configureByText("main.foo", "a\nb\nc\n");
        var scrolled = listenToScrolls((EditorEx) myFixture.getEditor());
        failCodeLenses(file, scrolled.editor());

        // A scroll of the editor, on the UI thread
        scrolled.listener().visibleAreaChanged(new VisibleAreaEvent(scrolled.editor(),
                new Rectangle(0, 0, 800, 600), new Rectangle(0, 10, 800, 600)));
    }

    public void testAScrollOfAnEditorWhoseCodeLensesFailedUpdatesItsViewport() {
        // The code lenses of a later result, as once the server is fixed and restarted, are resolved in the viewport
        PsiFile file = myFixture.configureByText("main.foo", "line\n".repeat(100));
        var scrolled = listenToScrolls((EditorEx) myFixture.getEditor());
        failCodeLenses(file, scrolled.editor());
        int lineHeight = scrolled.editor().getLineHeight();
        var top = new Rectangle(0, 0, 800, 10 * lineHeight);
        var below = new Rectangle(0, 50 * lineHeight, 800, 10 * lineHeight);
        scrolled.listener().visibleAreaChanged(new VisibleAreaEvent(scrolled.editor(), new Rectangle(), top));

        scrolled.listener().visibleAreaChanged(new VisibleAreaEvent(scrolled.editor(), top, below));

        assertEquals(50, LSPCodeLensEditorFactoryListener.getCodeLensResolveContext(scrolled.editor()).getFirstViewportLine());
    }

    /**
     * An editor and the listener that LSPCodeLensEditorFactoryListener attaches to its scrolling model.
     */
    private record ScrolledEditor(EditorEx editor, VisibleAreaListener listener) {
    }

    /**
     * Returns the editor with the listener that LSPCodeLensEditorFactoryListener attaches to its scrolling model. The
     * visible area of an editor never changes in a headless test, so the listener is called directly.
     */
    private static ScrolledEditor listenToScrolls(EditorEx editor) {
        var scrollingModel = editor.getScrollingModel();
        List<VisibleAreaListener> listeners = new ArrayList<>();
        var listenedScrollingModel = (ScrollingModel) Proxy.newProxyInstance(ScrollingModel.class.getClassLoader(),
                new Class<?>[]{ScrollingModel.class}, (proxy, method, args) -> {
                    if (method.getName().equals("addVisibleAreaListener")) {
                        listeners.add((VisibleAreaListener) args[0]);
                        return null;
                    }
                    return invoke(method, scrollingModel, args);
                });
        var listenedEditor = (EditorEx) Proxy.newProxyInstance(EditorEx.class.getClassLoader(),
                new Class<?>[]{EditorEx.class}, (proxy, method, args) -> method.getName().equals("getScrollingModel")
                        ? listenedScrollingModel : invoke(method, editor, args));
        new LSPCodeLensEditorFactoryListener().editorCreated(new EditorFactoryEvent(EditorFactory.getInstance(), listenedEditor));
        assertSize(1, listeners);
        return new ScrolledEditor(listenedEditor, listeners.get(0));
    }

    /**
     * Asks for the code lenses of the file for the editor, as LSPCodeLensProvider does for each editor of the file when
     * code vision asks for them, with a request that fails as when the language server cannot start. The request of a
     * language server that cannot start doesn't always fail: as another feature's start replaces it, the request finds
     * no language server and has no code lenses, which these tests are not about. So this request fails every time.
     */
    private static void failCodeLenses(PsiFile file, EditorEx editor) {
        var support = new LSPCodeLensSupport(file) {
            @Override
            protected CompletableFuture<CodeLensDataResult> doLoad(@NotNull CodeLensParams params,
                                                                   @NotNull CancellationSupport cancellationSupport) {
                return CompletableFuture.failedFuture(new CannotStartProcessException("Cannot run program \"missing\""));
            }
        };
        LSPCodeLensEditorFactoryListener.setCodelensSupport(editor, support);
        var codeLenses = support.getCodeLenses(new CodeLensParams(new TextDocumentIdentifier()));
        assertTrue(codeLenses.isCompletedExceptionally());
        assertSame(codeLenses, support.getFuture());
    }

    private static Object invoke(Method method, Object target, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    /**
     * Sets the error reporting of the language server which cannot start, as its Disable error reporting and Report
     * error in log actions do.
     */
    private void setErrorReportingKind(@NotNull ErrorReportingKind kind) {
        var settings = new ProjectLanguageServerSettings.LanguageServerDefinitionSettings();
        settings.setErrorReportingKind(kind);
        ProjectLanguageServerSettings.getInstance(myFixture.getProject()).updateSettings(serverDefinition.getId(),
                settings);
    }

    /**
     * Returns the notifications of the group of start errors which the project gets from now on.
     */
    private @NotNull List<Notification> startErrorNotifications() {
        var notifications = new CopyOnWriteArrayList<Notification>();
        var connection = myFixture.getProject().getMessageBus().connect(getTestRootDisposable());
        connection.subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                if (LSPNotificationConstants.LANGUAGE_SERVER_START_ERRORS_ID.equals(notification.getGroupId())) {
                    notifications.add(notification);
                }
            }
        });
        return notifications;
    }

    /**
     * Waits until the events which the EDT queue has now have run, as a notification which a failed start posted
     * before its future failed: a marker queued after them, rather than one dispatch, which a write action could hold.
     */
    private static void dispatchTheEventsQueuedSoFar() {
        var marker = new AtomicBoolean();
        ApplicationManager.getApplication().invokeLater(() -> marker.set(true));
        PlatformTestUtil.waitWithEventsDispatching("the events queued so far must run", marker::get, 30);
    }

    private void assertServerCannotStart(@NotNull Project project) {
        assertInstanceOf(startedServer(project).getServerError(), CannotStartProcessException.class);
    }

    private @NotNull LanguageServerWrapper startedServer(@NotNull Project project) {
        // A feature of the open file starts the language server in the background
        PlatformTestUtil.waitWithEventsDispatching("a feature of the open file starts the language server",
                () -> findStartedServer(project, serverDefinition) != null, 60);
        return Objects.requireNonNull(findStartedServer(project, serverDefinition));
    }

    private static @Nullable LanguageServerWrapper findStartedServer(@NotNull Project project,
                                                                     @NotNull LanguageServerDefinition definition) {
        return LanguageServiceAccessor.getInstance(project).getStartedServers()
                .stream()
                .filter(server -> server.getServerDefinition() == definition)
                .findFirst()
                .orElse(null);
    }

    private @NotNull LanguageServiceAccessor getAccessor() {
        return LanguageServiceAccessor.getInstance(myFixture.getProject());
    }

    /**
     * Adds a language server which starts, for the files of the language server which cannot start.
     */
    private @NotNull MockLanguageServerDefinition addServer(@NotNull String id) {
        return addServer(new MockLanguageServerDefinition(id, false));
    }

    private @NotNull MockLanguageServerDefinition addServer(@NotNull MockLanguageServerDefinition definition) {
        otherServers.add(definition);
        LanguageServersRegistry.getInstance().addServerDefinition(myFixture.getProject(), definition,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.foo"), null)));
        return definition;
    }

    private static @NotNull List<LanguageServerDefinition> definitionsOf(@NotNull List<LanguageServerItem> servers) {
        return servers.stream().map(LanguageServerItem::getServerDefinition).toList();
    }

    private static <T> T waitFor(@NotNull CompletableFuture<T> future) throws Exception {
        // The bound only ends a hang
        PlatformTestUtil.waitWithEventsDispatching("the language servers must answer", future::isDone, 60);
        return future.get();
    }

    /**
     * Runs the given code, and returns what LanguageServiceAccessor logs meanwhile, on any thread. LSP4IJ logs with
     * SLF4J, which IntelliJ binds to java.util.logging.
     */
    private static @NotNull List<LogRecord> logRecordsOf(@NotNull ThrowableRunnable<Exception> code) throws Exception {
        return logRecordsOf(LanguageServiceAccessor.class, code);
    }

    private static @NotNull List<LogRecord> logRecordsOf(@NotNull Class<?> loggerClass,
                                                         @NotNull ThrowableRunnable<Exception> code) throws Exception {
        List<LogRecord> records = new CopyOnWriteArrayList<>();
        var handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                records.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        var logger = Logger.getLogger(loggerClass.getName());
        logger.addHandler(handler);
        try {
            code.run();
        } finally {
            logger.removeHandler(handler);
        }
        return records;
    }

    private static @NotNull List<LogRecord> warnings(@NotNull List<LogRecord> records) {
        return records.stream().filter(record -> record.getLevel().intValue() >= Level.WARNING.intValue()).toList();
    }

    /**
     * Server definition whose connection cannot start, as when its command is wrong.
     */
    private static class CannotStartServerDefinition extends MockLanguageServerDefinition {

        CannotStartServerDefinition() {
            super("test-server-cannot-start", false);
        }

        @Override
        public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
            return new MockConnectionProvider(getServer()) {
                @Override
                public void start() throws CannotStartProcessException {
                    throw new CannotStartProcessException("Cannot run program \"missing\"");
                }
            };
        }
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        TestFixtureBuilder<IdeaProjectTestFixture> projectBuilder = IdeaTestFixtureFactory.getFixtureFactory()
                .createFixtureBuilder(getName());
        myFixture = LSPTestFixtureFactory.getFixtureFactory().createCodeInsightFixture(projectBuilder.getFixture());
        myFixture.setUp();
        serverDefinition = new CannotStartServerDefinition();
        List<ServerMappingSettings> mappings = List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(
                List.of("*.foo"),
                null));
        LanguageServersRegistry.getInstance().addServerDefinition(myFixture.getProject(), serverDefinition, mappings);
    }

    @Override
    protected void tearDown() throws Exception {
        for (var otherServer : otherServers) {
            otherServer.getServer().waitBeforeTearDown();
            LanguageServersRegistry.getInstance().removeServerDefinition(myFixture.getProject(), otherServer);
        }
        serverDefinition.getServer().waitBeforeTearDown();
        LanguageServersRegistry.getInstance().removeServerDefinition(myFixture.getProject(), serverDefinition);
        try {
            myFixture.tearDown();
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            myFixture = null;
            super.tearDown();
        }
    }
}
