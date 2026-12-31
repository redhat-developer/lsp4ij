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
package com.redhat.devtools.lsp4ij.features.codeLens;

import com.google.gson.JsonPrimitive;
import com.intellij.codeInsight.codeVision.CodeVisionEntry;
import com.intellij.codeInsight.codeVision.CodeVisionState;
import com.intellij.codeInsight.codeVision.ui.model.ClickableTextCodeVisionEntry;
import com.intellij.codeInsight.codeVision.ui.model.TextCodeVisionEntry;
import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.LSPFileSupport;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.features.LSPCodeLensFeature;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.mock.MockTextDocumentService;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import kotlin.Pair;
import org.eclipse.lsp4j.CodeLens;
import org.eclipse.lsp4j.CodeLensOptions;
import org.eclipse.lsp4j.CodeLensParams;
import org.eclipse.lsp4j.Command;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.ServerCapabilities;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.eclipse.lsp4j.services.TextDocumentService;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The code lenses which the language servers answer to textDocument/codeLens and codeLens/resolve, as Code Vision
 * shows them (#681).
 */
public class CodeLensTest extends LSPCodeInsightFixtureTestCase {

    private static final String TEXT = "line\n".repeat(200);

    private final AtomicInteger requests = new AtomicInteger();
    // The data of the code lenses which the language server was asked to resolve
    private final List<String> resolved = new CopyOnWriteArrayList<>();
    private volatile boolean enabled = true;
    // The text of a code lens which the client features of the language server leave out
    private volatile @Nullable String leftOut;

    public CodeLensTest() {
        super("*.foo");
    }

    @Override
    protected @NotNull MockLanguageServerDefinition createServerDefinition(boolean clientConfigurable) {
        return new MockLanguageServerDefinition(clientConfigurable, true) {
            @Override
            public @NotNull LSPClientFeatures createClientFeatures() {
                return super.createClientFeatures().setCodeLensFeature(new LSPCodeLensFeature() {
                    @Override
                    public boolean isEnabled(@NotNull PsiFile file) {
                        return enabled;
                    }

                    @Override
                    public @Nullable CodeVisionEntry createCodeVisionEntry(@NotNull CodeLens codeLens,
                                                                           @NotNull String providerId,
                                                                           @NotNull LSPCodeLensContext context) {
                        return codeLens.getCommand().getTitle().equals(leftOut)
                                ? null
                                : super.createCodeVisionEntry(codeLens, providerId, context);
                    }
                });
            }
        };
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            super.tearDown();
        } finally {
            MockLanguageServer.reset();
        }
    }

    public void testTheCodeLensesShowAtTheirRangesInTheOrderOfTheirLines() {
        open(lens(3, "third"), lens(0, "first"), lens(1, "second"));

        var shown = compute();

        assertEquals(List.of("first", "second", "third"), texts(shown));
        assertEquals(List.of(new TextRange(0, 4), new TextRange(5, 9), new TextRange(15, 19)),
                shown.stream().map(lens -> lens.getFirst()).toList());
    }

    public void testACodeLensWithNothingToShowIsLeftOut() {
        var noRange = new CodeLens();
        noRange.setCommand(new Command("no range", "mock.command"));
        open(null, noRange, lens(1, ""), lens(2, "shown"));

        assertEquals(List.of("shown"), texts(compute()));
    }

    public void testNoAnswerShowsNoCodeLens() {
        MockLanguageServer.INSTANCE.setTextDocumentService(answering(() -> null, CompletableFuture::completedFuture));
        openFile(1);

        assertEmpty(compute());
        assertEquals(1, requests.get());
    }

    public void testAnErrorShowsNoCodeLens() {
        MockLanguageServer.INSTANCE.setTextDocumentService(failing());
        openFile(1);

        assertEmpty(compute());
    }

    public void testACodeLensFeatureWhichIsDisabledIsNotAsked() {
        enabled = false;
        open(lens(0, "first"));

        assertEmpty(compute());
        assertEquals(0, requests.get());
    }

    public void testTheClientFeaturesCanLeaveACodeLensOut() {
        leftOut = "second";
        open(lens(0, "first"), lens(1, "second"));

        assertEquals(List.of("first"), texts(compute()));
    }

    public void testTheCodeLensesAreAskedAgainOnlyOnceTheFileHasChanged() {
        open(lens(0, "first"));
        compute();
        compute();
        assertEquals(1, requests.get());

        WriteCommandAction.runWriteCommandAction(myFixture.getProject(),
                () -> myFixture.getEditor().getDocument().insertString(0, "new\n"));
        // As IntelliJ does before it computes the code lenses again
        PsiDocumentManager.getInstance(myFixture.getProject()).commitAllDocuments();
        compute();

        assertEquals(2, requests.get());
    }

    public void testOnlyACodeLensWithACommandCanBeClicked() {
        open(lens(0, "runs"), new CodeLens(range(1), new Command("says", ""), null));

        var shown = compute();

        assertInstanceOf(shown.get(0).getSecond(), ClickableTextCodeVisionEntry.class);
        // A clickable entry is a TextCodeVisionEntry too
        assertFalse(shown.get(1).getSecond() instanceof ClickableTextCodeVisionEntry);
    }

    public void testAClickRunsTheCommandOnTheLanguageServer() {
        var command = new Command("runs", MockLanguageServer.SUPPORTED_COMMAND_ID, List.of("argument"));
        open(new CodeLens(range(0), command, null));
        var entry = assertInstanceOf(compute().get(0).getSecond(), ClickableTextCodeVisionEntry.class);

        entry.onClick(myFixture.getEditor());

        var executed = MockLanguageServer.INSTANCE.getWorkspaceService().getExecutedCommand();
        PlatformTestUtil.waitWithEventsDispatching("the command is executed", executed::isDone,
                SERVER_START_TIMEOUT_SECONDS);
        assertEquals(MockLanguageServer.SUPPORTED_COMMAND_ID, executed.getNow(null).getCommand());
        assertSize(1, executed.getNow(null).getArguments());
    }

    public void testOnlyTheCodeLensesOfTheVisibleLinesAreResolvedAndEachOnce() {
        open(unresolved(0, "top"), lens(5, "ready"), unresolved(150, "bottom"));
        showLines(0, 20);

        assertEquals(List.of("resolved top", "ready"), texts(compute()));
        compute();
        assertEquals(List.of("top"), resolved);

        showLines(140, 160);
        assertEquals(List.of("resolved top", "ready", "resolved bottom"), texts(compute()));
        assertEquals(List.of("top", "bottom"), resolved);
        assertEquals("the code lenses themselves are kept", 1, requests.get());
    }

    public void testACodeLensWhichTwoThreadsResolveAtOnceIsResolvedOnce() throws Exception {
        // Nothing to resolve for the Code Vision of the editor, which would ask the language server too
        open(lens(0, "ready"));
        var languageServer = LSPFileSupport.getSupport(myFixture.getFile()).getCodeLensSupport()
                .getCodeLenses(new CodeLensParams(new TextDocumentIdentifier()))
                .get(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .getCodeLensData().get(0).getLanguageServer();
        var asked = new AtomicInteger();
        var firstAsks = new CountDownLatch(1);
        var second = new AtomicReference<Thread>();
        // The first thread sends its request once the second one waits for it, or asks too
        var slow = new LanguageServerItem(languageServer.getServer(), languageServer.getServerWrapper()) {
            @Override
            public TextDocumentService getTextDocumentService() {
                if (asked.incrementAndGet() == 1) {
                    firstAsks.countDown();
                    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(SERVER_START_TIMEOUT_SECONDS);
                    while (asked.get() == 1 && !isBlocked(second.get()) && System.nanoTime() < end) {
                        Thread.onSpinWait();
                    }
                }
                return super.getTextDocumentService();
            }
        };
        var codeLens = new CodeLensData(unresolved(0, "top"), slow, true);
        var result = new CodeLensDataResult(List.of(codeLens));

        var first = CompletableFuture.supplyAsync(codeLens::resolveCodeLens, AppExecutorUtil.getAppExecutorService());
        assertTrue(firstAsks.await(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS));
        var other = new Thread(codeLens::resolveCodeLens, "second");
        second.set(other);
        other.start();
        other.join(TimeUnit.SECONDS.toMillis(SERVER_START_TIMEOUT_SECONDS));

        assertNotNull(first.get(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .get(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS));
        assertEquals(1, asked.get());
        assertEquals(List.of("top"), resolved);
        assertFalse("it counts once as resolved", result.hasToResolve());
    }

    private static boolean isBlocked(@Nullable Thread thread) {
        return thread != null && thread.getState() == Thread.State.BLOCKED;
    }

    public void testACodeLensWhichCannotBeResolvedLeavesTheOthers() {
        var notifications = new CopyOnWriteArrayList<Notification>();
        myFixture.getProject().getMessageBus().connect(getTestRootDisposable())
                .subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                notifications.add(notification);
            }
        });
        MockLanguageServer.INSTANCE.setTextDocumentService(answering(
                () -> List.of(unresolved(0, "failing"), unresolved(1, "null"), unresolved(2, "good")),
                codeLens -> switch (String.valueOf(codeLens.getCommand().getTitle())) {
                    case "resolved failing" -> CompletableFuture.failedFuture(error());
                    case "resolved null" -> CompletableFuture.completedFuture(null);
                    default -> CompletableFuture.completedFuture(codeLens);
                }));
        openFile(1);
        showLines(0, 20);

        assertEquals(List.of("resolved good"), texts(compute()));
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertEmpty("the user didn't ask for the code lens", notifications);
    }

    public void testALanguageServerWhichResolvesNoneIsNotAskedTo() {
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            capabilities.setCodeLensProvider(new CodeLensOptions(false));
            return capabilities;
        });
        open(unresolved(0, "top"), lens(1, "ready"));

        assertEquals(List.of("ready"), texts(compute()));
        assertEmpty(resolved);
    }

    public void testALanguageServerWithoutCodeLensesIsNotAsked() {
        MockLanguageServer.reset(() -> {
            ServerCapabilities capabilities = MockLanguageServer.defaultServerCapabilities();
            capabilities.setCodeLensProvider(null);
            return capabilities;
        });
        open(lens(0, "first"));

        assertEmpty(compute());
        assertEquals(0, requests.get());
    }

    public void testTheCodeLensesOfTwoLanguageServersShowInTheOrderOfTheirLines() {
        withASecondLanguageServer(answering(lens(1, "other")), () -> {
            MockLanguageServer.INSTANCE.setTextDocumentService(answering(lens(2, "last"), lens(0, "first")));
            openFile(2);

            assertEquals(List.of("first", "other", "last"), texts(compute()));
        });
    }

    public void testALanguageServerWhichFailsLeavesTheCodeLensesOfTheOther() {
        withASecondLanguageServer(answering(lens(1, "other")), () -> {
            MockLanguageServer.INSTANCE.setTextDocumentService(failing());
            openFile(2);

            assertEquals(List.of("other"), texts(compute()));
        });
    }

    private void open(CodeLens @NotNull ... codeLenses) {
        MockLanguageServer.INSTANCE.setTextDocumentService(answering(codeLenses));
        openFile(1);
    }

    private void openFile(int languageServers) {
        assertSize(languageServers, awaitLanguageServers(myFixture.configureByText("main.foo", TEXT)));
    }

    /**
     * Sets the lines which the editor shows, as its scrolling does. The editor of a headless test has no size.
     */
    private void showLines(int first, int last) {
        var editor = myFixture.getEditor();
        int y = editor.visualLineToY(first);
        LSPCodeLensEditorFactoryListener.getCodeLensResolveContext(editor)
                .updateViewportLines(new Rectangle(0, y, 100, editor.visualLineToY(last) - y));
    }

    private @NotNull List<Pair<TextRange, CodeVisionEntry>> compute() {
        var ready = new ArrayList<CodeVisionState.Ready>();
        PlatformTestUtil.waitWithEventsDispatching("the code lenses are computed", () -> {
            if (new LSPCodeLensProvider().computeCodeVision(myFixture.getEditor(), null)
                    instanceof CodeVisionState.Ready state) {
                ready.add(state);
            }
            return !ready.isEmpty();
        }, SERVER_START_TIMEOUT_SECONDS);
        return ready.get(0).getResult();
    }

    private static @NotNull List<String> texts(@NotNull List<Pair<TextRange, CodeVisionEntry>> codeLenses) {
        return codeLenses.stream()
                .map(lens -> assertInstanceOf(lens.getSecond(), TextCodeVisionEntry.class).getText())
                .toList();
    }

    private static @NotNull Range range(int line) {
        return new Range(new Position(line, 0), new Position(line, 4));
    }

    private static @NotNull CodeLens lens(int line, @NotNull String title) {
        return new CodeLens(range(line), new Command(title, "mock.command"), null);
    }

    private static @NotNull CodeLens unresolved(int line, @NotNull String data) {
        return new CodeLens(range(line), null, data);
    }

    private static @NotNull ResponseErrorException error() {
        return new ResponseErrorException(new ResponseError(ResponseErrorCode.InternalError, "No code lens", null));
    }

    private @NotNull MockTextDocumentService failing() {
        return new MockTextDocumentService(CompletableFuture::completedFuture) {
            @Override
            public CompletableFuture<List<? extends CodeLens>> codeLens(CodeLensParams params) {
                return CompletableFuture.failedFuture(error());
            }
        };
    }

    private @NotNull MockTextDocumentService answering(CodeLens @NotNull ... codeLenses) {
        return answering(() -> Arrays.asList(codeLenses), CompletableFuture::completedFuture);
    }

    /**
     * Answers the given code lenses, and the given answer for each one to resolve, which has its text already.
     */
    private @NotNull MockTextDocumentService answering(
            @NotNull Supplier<List<CodeLens>> codeLenses,
            @NotNull Function<CodeLens, CompletableFuture<CodeLens>> resolve) {
        return new MockTextDocumentService(CompletableFuture::completedFuture) {
            @Override
            public CompletableFuture<List<? extends CodeLens>> codeLens(CodeLensParams params) {
                requests.incrementAndGet();
                return CompletableFuture.completedFuture(codeLenses.get());
            }

            @Override
            public CompletableFuture<CodeLens> resolveCodeLens(CodeLens codeLens) {
                String data = dataOf(codeLens);
                resolved.add(data);
                return resolve.apply(new CodeLens(codeLens.getRange(),
                        new Command("resolved " + data, "mock.command"), codeLens.getData()));
            }
        };
    }

    /**
     * Returns the data of the given code lens, which comes as JSON.
     */
    private static @NotNull String dataOf(@NotNull CodeLens codeLens) {
        return codeLens.getData() instanceof JsonPrimitive json ? json.getAsString() : codeLens.getData().toString();
    }

    private void withASecondLanguageServer(@NotNull MockTextDocumentService service, @NotNull Runnable test) {
        Project project = myFixture.getProject();
        var definition = new MockLanguageServerDefinition("second", false);
        definition.getServer().setTextDocumentService(service);
        var registry = LanguageServersRegistry.getInstance();
        registry.addServerDefinition(project, definition,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.foo"), null)));
        try {
            test.run();
        } finally {
            registry.removeServerDefinition(project, definition);
        }
    }
}
