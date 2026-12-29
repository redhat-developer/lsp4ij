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
package com.redhat.devtools.lsp4ij.server.definition.launching;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.ThrowableRunnable;
import com.redhat.devtools.lsp4ij.DocumentConnectionScope;
import com.redhat.devtools.lsp4ij.LanguageServerManager;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.client.LanguageClientImpl;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockConnectionProvider;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockWorkspaceService;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.eclipse.lsp4j.ExecuteCommandOptions;
import org.eclipse.lsp4j.ExecuteCommandParams;
import org.eclipse.lsp4j.jsonrpc.Endpoint;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * A {@code tsserver/request} of a user-defined language server, as that of Vue sends it from its version 3 on, reaches
 * the TypeScript language server of the file, through real JSON-RPC, and is always answered (#2925).
 */
public class TypeScriptServerRequestsTest extends LSPCodeInsightFixtureTestCase {

    private static final String COMMAND = "typescript.tsserverRequest";

    private final List<UserDefinedLanguageServerDefinition> definitions = new ArrayList<>();
    private MockLanguageServer vue;
    private Duration startTimeout = Duration.ofSeconds(SERVER_START_TIMEOUT_SECONDS);

    public TypeScriptServerRequestsTest() {
        super("*.other");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        vue = new MockLanguageServer(MockLanguageServer::defaultServerCapabilities);
        addServer("Vue", vue, "*.vue");
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            for (var definition : definitions) {
                LanguageServersRegistry.getInstance().removeServerDefinition(myFixture.getProject(), definition);
            }
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheTypeScriptServerGetsTheRequestAndItsBodyIsTheAnswer() throws Exception {
        var typeScript = new TypeScriptServer(command -> Map.of("seq", 5, "success", true,
                "body", Map.of("configFileName", "/project/tsconfig.json", "count", 12)));
        addServer("TypeScript", typeScript.server, "*.vue");
        var file = open("main.vue");

        request("[1, \"_vue:projectInfo\", {\"file\": \"" + file.getPath() + "\", \"needFileNameList\": false}]");

        var answer = nextAnswer();
        assertEquals(1, answer.get(0).getAsInt());
        var body = answer.get(1).getAsJsonObject();
        assertEquals("/project/tsconfig.json", body.get("configFileName").getAsString());
        assertEquals(12, body.get("count").getAsInt());
        var command = typeScript.next();
        assertEquals(COMMAND, command.getCommand());
        assertEquals(JsonParser.parseString("[\"_vue:projectInfo\", {\"file\": \"" + file.getPath()
                + "\", \"needFileNameList\": false}, {\"isAsync\": true, \"lowPriority\": true}]"), arguments(command));
    }

    public void testTheAnswersHaveTheIdsOfTheirRequests() throws Exception {
        var first = new CompletableFuture<Object>();
        var typeScript = new TypeScriptServer(command -> null) {
            @Override
            CompletableFuture<Object> execute(@NotNull ExecuteCommandParams command) {
                return "first".equals(arguments(command).get(0).getAsString()) ? first
                        : CompletableFuture.completedFuture(Map.of("body", "b"));
            }
        };
        addServer("TypeScript", typeScript.server, "*.vue");
        var file = open("main.vue");

        request("[1, \"first\", [\"" + file.getPath() + "\"]]");
        request("[2, \"second\", [\"" + file.getPath() + "\"]]");

        assertEquals(JsonParser.parseString("[2, \"b\"]"), nextAnswer());
        first.complete(Map.of("body", "a"));
        assertEquals(JsonParser.parseString("[1, \"a\"]"), nextAnswer());
    }

    public void testWithoutATypeScriptServerTheAnswerIsNull() throws Exception {
        var file = open("main.vue");

        request("[1, \"_vue:projectInfo\", {\"file\": \"" + file.getPath() + "\"}]");

        assertEquals(JsonParser.parseString("[1, null]"), nextAnswer());
    }

    public void testARequestStartsNoOtherLanguageServerOfVue() throws Exception {
        var file = open("main.vue");

        request("[1, \"_vue:projectInfo\", {\"file\": \"" + file.getPath() + "\"}]");
        nextAnswer();

        assertEquals(1, vue.getRemoteProxies().size());
        var accessor = LanguageServiceAccessor.getInstance(myFixture.getProject());
        assertEquals(1, accessor.getStartedServers().stream()
                .filter(server -> server.getServerDefinition() == definitions.get(0)).count());
    }

    public void testATypeScriptServerWhichStopsDuringTheCommandIsAnsweredWithNull() throws Exception {
        var never = new CompletableFuture<Object>();
        var typeScript = new TypeScriptServer(command -> null) {
            @Override
            CompletableFuture<Object> execute(@NotNull ExecuteCommandParams command) {
                return never;
            }
        };
        addServer("TypeScript", typeScript.server, "*.vue");
        var file = open("main.vue");
        request("[1, \"_vue:projectInfo\", {\"file\": \"" + file.getPath() + "\"}]");
        typeScript.next();

        LanguageServersRegistry.getInstance().removeServerDefinition(myFixture.getProject(), definitions.remove(1));

        assertEquals(JsonParser.parseString("[1, null]"), nextAnswer());
    }

    public void testAFileWhichIsOpenForTheTimeOfAnotherRequestDoesNotStayOpen() throws Exception {
        var typeScript = new TypeScriptServer(command -> Map.of("body", "started"));
        addServer("TypeScript", typeScript.server, "*.vue");
        // Which keeps both language servers running
        open("kept.vue");
        var ofTypeScript = typeScript.server.getTextDocumentService().getOpenCloseNotifications();
        waitUntil("The TypeScript server must have the file open", () -> ofTypeScript.size() == 1);
        var file = myFixture.addFileToProject("closed.vue", "<template></template>");
        var accessor = LanguageServiceAccessor.getInstance(myFixture.getProject());

        // As when the language server of Vue formats a file which no editor shows
        try (var connection = new DocumentConnectionScope()) {
            waitFor(accessor.getLanguageServersForScope(file, definitions.get(0), connection));
            request("[1, \"_vue:projectInfo\", {\"file\": \"" + file.getVirtualFile().getPath() + "\"}]");
            assertEquals(JsonParser.parseString("[1, \"started\"]"), nextAnswer());
        }

        waitUntil("The TypeScript server must have had the file open, and closed it", () -> ofTypeScript.size() == 3);
        assertTrue(ofTypeScript.get(1).open());
        assertFalse(ofTypeScript.get(2).open());
        waitUntil("The file must be disconnected", () -> !accessor.isConnected(file.getVirtualFile()));
    }

    public void testARequestDoesNotWaitForAnotherLanguageServerOfTheFileWhichStarts() throws Exception {
        var typeScript = new TypeScriptServer(command -> Map.of("body", "started"));
        addServer("TypeScript", typeScript.server, "*.vue");
        var slow = new MockLanguageServer(MockLanguageServer::defaultServerCapabilities);
        var gate = slow.holdInitialize();
        try {
            addServer("Slow", slow, "*.vue");
            var file = open("main.vue");
            var ofTypeScript = typeScript.server.getTextDocumentService().getOpenCloseNotifications();
            waitUntil("The TypeScript server must have the file open", () -> ofTypeScript.size() == 1);

            request("[1, \"_vue:projectInfo\", {\"file\": \"" + file.getPath() + "\"}]");

            assertEquals(JsonParser.parseString("[1, \"started\"]"), nextAnswer());
            assertFalse("The slow one must still start", gate.isDone());
        } finally {
            gate.complete(null);
        }
    }

    public void testARequestWaitsForTheTypeScriptServerOnlyWhileAnotherOneOfTheFileStartsToo() throws Exception {
        var typeScript = new TypeScriptServer(command -> Map.of("body", "started"));
        var gate = typeScript.server.holdInitialize();
        var slow = new MockLanguageServer(MockLanguageServer::defaultServerCapabilities);
        var slowGate = slow.holdInitialize();
        try {
            addServer("Slow", slow, "*.vue");
            addServer("TypeScript", typeScript.server, "*.vue");
            var file = open("main.vue");
            request("[1, \"_vue:projectInfo\", {\"file\": \"" + file.getPath() + "\"}]");
            assertNull("It must wait", answers().poll(200, TimeUnit.MILLISECONDS));

            gate.complete(null);

            assertEquals(JsonParser.parseString("[1, \"started\"]"), nextAnswer());
            assertFalse("The slow one must still start", slowGate.isDone());
        } finally {
            gate.complete(null);
            slowGate.complete(null);
        }
    }

    public void testARequestIsPassedOnDuringAWriteAction() throws Exception {
        var typeScript = new TypeScriptServer(command -> Map.of("body", "started"));
        String id = addServer("TypeScript", typeScript.server, "*.ts");
        start(id);
        open("main.vue");

        // As the save of a file waits for willSaveWaitUntil. The first request names a file, which is found after it
        String file = myFixture.getFile().getVirtualFile().getPath();
        WriteAction.runAndWait((ThrowableRunnable<InterruptedException>) () -> {
            request("[1, \"_vue:projectInfo\", {\"file\": \"" + file + "\"}]");
            request("[2, \"_vue:withoutArguments\"]");
            var answer = answers().poll(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            assertNotNull("The second request must be answered during the write action", answer);
            assertEquals(JsonParser.parseString("[2, \"started\"]"), answer);
        });
        assertEquals(JsonParser.parseString("[1, \"started\"]"), nextAnswer());
    }

    public void testAFailedCommandIsAnsweredWithNull() throws Exception {
        var typeScript = new TypeScriptServer(command -> {
            throw new IllegalStateException("No Project.");
        });
        addServer("TypeScript", typeScript.server, "*.vue");
        var file = open("main.vue");

        request("[1, \"_vue:projectInfo\", {\"file\": \"" + file.getPath() + "\"}]");

        assertEquals(JsonParser.parseString("[1, null]"), nextAnswer());
    }

    public void testAnAnswerWithoutABodyIsNull() throws Exception {
        var typeScript = new TypeScriptServer(command -> Map.of("type", "cancelled"));
        addServer("TypeScript", typeScript.server, "*.vue");
        var file = open("main.vue");

        request("[1, \"_vue:projectInfo\", {\"file\": \"" + file.getPath() + "\"}]");

        assertEquals(JsonParser.parseString("[1, null]"), nextAnswer());
    }

    public void testTheTypeScriptServerOfTheFileGetsTheRequest() throws Exception {
        var other = new TypeScriptServer(command -> Map.of("body", "other"));
        String otherId = addServer("Another TypeScript", other.server, "*.ts");
        var typeScript = new TypeScriptServer(command -> Map.of("body", "of the file"));
        addServer("TypeScript", typeScript.server, "*.vue");
        start(otherId);
        var file = open("main.vue");

        request("[1, \"_vue:getComponentNames\", [\"" + file.getPath() + "\", 3]]");

        assertEquals(JsonParser.parseString("[1, \"of the file\"]"), nextAnswer());
        assertTrue("The other one must not get it", other.commands.isEmpty());
    }

    public void testARequestWhichNamesNoFileGoesToAStartedTypeScriptServer() throws Exception {
        var typeScript = new TypeScriptServer(command -> Map.of("body", "started"));
        String id = addServer("TypeScript", typeScript.server, "*.ts");
        start(id);
        open("main.vue");

        request("[1, \"_vue:resolveAutoImportCompletionEntry\", [{\"name\": \"x\"}]]");
        assertEquals(JsonParser.parseString("[1, \"started\"]"), nextAnswer());
        request("[2, \"_vue:withoutArguments\"]");
        assertEquals(JsonParser.parseString("[2, \"started\"]"), nextAnswer());
    }

    public void testARequestWaitsForATypeScriptServerWhichStarts() throws Exception {
        var typeScript = new TypeScriptServer(command -> Map.of("body", "started"));
        var gate = typeScript.server.holdInitialize();
        try {
            addServer("TypeScript", typeScript.server, "*.vue");
            var file = open("main.vue");

            request("[1, \"_vue:projectInfo\", {\"file\": \"" + file.getPath() + "\"}]");
            assertNull("It must wait", answers().poll(200, TimeUnit.MILLISECONDS));
            assertTrue(typeScript.commands.isEmpty());
        } finally {
            gate.complete(null);
        }

        assertEquals(JsonParser.parseString("[1, \"started\"]"), nextAnswer());
        assertTrue("It must have the file open before the request", typeScript.openedAtFirstCommand);
    }

    public void testARequestDoesNotWaitForeverForATypeScriptServerWhichStarts() throws Exception {
        startTimeout = Duration.ofMillis(50);
        var typeScript = new TypeScriptServer(command -> Map.of("body", "started"));
        var gate = typeScript.server.holdInitialize();
        try {
            addServer("TypeScript", typeScript.server, "*.vue");
            var file = open("main.vue");

            request("[1, \"_vue:projectInfo\", {\"file\": \"" + file.getPath() + "\"}]");

            assertEquals(JsonParser.parseString("[1, null]"), nextAnswer());
        } finally {
            gate.complete(null);
        }
    }

    public void testARequestAboutAClosedFileDoesNotOpenItAgain() throws Exception {
        var typeScript = new TypeScriptServer(command -> Map.of("body", "started"));
        String id = addServer("TypeScript", typeScript.server, "*.vue");
        var file = open("main.vue");
        var ofTypeScript = typeScript.server.getTextDocumentService().getOpenCloseNotifications();
        waitUntil("The TypeScript server must have the file open", () -> ofTypeScript.size() == 1);
        // Which would otherwise stop with its last file
        start(id);
        var keptOpen = open("kept.vue");
        waitUntil("The TypeScript server must have both files open", () -> ofTypeScript.size() == 2);

        FileEditorManager.getInstance(myFixture.getProject()).closeFile(file);
        waitUntil("The TypeScript server must have the file closed", () -> ofTypeScript.size() == 3);
        var accessor = LanguageServiceAccessor.getInstance(myFixture.getProject());
        waitUntil("The file must be disconnected", () -> !accessor.isConnected(file));
        assertTrue(accessor.isConnected(keptOpen));

        request("[1, \"_vue:projectInfo\", {\"file\": \"" + file.getPath() + "\"}]");

        assertEquals(JsonParser.parseString("[1, \"started\"]"), nextAnswer());
        assertEquals(3, ofTypeScript.size());
    }

    /**
     * Sends the given parameter as the language server of Vue does, in an array of the parameters.
     */
    private void request(@NotNull String request) {
        var client = (Endpoint) vue.getRemoteProxies().get(0);
        client.notify("tsserver/request", List.of(JsonParser.parseString(request)));
    }

    private @NotNull LinkedBlockingQueue<JsonArray> answers() {
        return vue.getTsserverResponses();
    }

    /**
     * Waits for the next answer. The EDT dispatches its events meanwhile, which a read action that gave way to a write
     * action needs to go on.
     */
    private @NotNull JsonArray nextAnswer() {
        waitUntil("The language server of Vue must get an answer", () -> !answers().isEmpty());
        return answers().remove();
    }

    private static void waitFor(@NotNull CompletableFuture<?> future) {
        PlatformTestUtil.waitWithEventsDispatching("The language servers must have the file open", future::isDone,
                SERVER_START_TIMEOUT_SECONDS);
        future.join();
    }

    /**
     * Opens a file in an editor, and waits until the language server of Vue has it open.
     */
    private @NotNull VirtualFile open(@NotNull String name) {
        var file = myFixture.configureByText(name, "<template></template>").getVirtualFile();
        assertTrue(file.getPath() + " must be on the disk", file.isInLocalFileSystem());
        var ofVue = vue.getTextDocumentService().getOpenCloseNotifications();
        waitUntil("The language server of Vue must have the file open", () -> ofVue.stream()
                .anyMatch(notification -> notification.open() && notification.uri().getPath().endsWith("/" + name)));
        return file;
    }

    private void start(@NotNull String serverId) throws Exception {
        assertNotNull(LanguageServerManager.getInstance(myFixture.getProject()).getLanguageServer(serverId)
                .get(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS));
    }

    private static void waitUntil(@NotNull String message, @NotNull BooleanSupplier condition) {
        PlatformTestUtil.waitWithEventsDispatching(message, condition, SERVER_START_TIMEOUT_SECONDS);
    }

    private @NotNull String addServer(@NotNull String name, @NotNull MockLanguageServer server,
                                      @NotNull String pattern) {
        String id = "tsserver-requests-" + name.replace(' ', '-');
        var definition = new UserDefinedLanguageServerDefinition(id, null, name, null, null, "test-server", null,
                Map.of(), false, null, true, null, null, null, null, null, null) {
            @Override
            public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
                return new MockConnectionProvider(server);
            }

            @Override
            public @NotNull LanguageClientImpl createLanguageClient(@NotNull Project project) {
                return new UserDefinedLanguageClient(this, project) {
                    @Override
                    @NotNull Duration getTypeScriptServerStartTimeout() {
                        return startTimeout;
                    }
                };
            }
        };
        definitions.add(definition);
        LanguageServersRegistry.getInstance().addServerDefinition(myFixture.getProject(), definition,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of(pattern), null)));
        return id;
    }

    private static @NotNull JsonArray arguments(@NotNull ExecuteCommandParams command) {
        var arguments = new JsonArray();
        command.getArguments().forEach(argument -> arguments.add((JsonElement) argument));
        return arguments;
    }

    /**
     * A language server with the command of the TypeScript language server.
     */
    private static class TypeScriptServer {

        final MockLanguageServer server = new MockLanguageServer(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            capabilities.setExecuteCommandProvider(new ExecuteCommandOptions(List.of(COMMAND)));
            return capabilities;
        });
        final LinkedBlockingQueue<ExecuteCommandParams> commands = new LinkedBlockingQueue<>();
        volatile boolean openedAtFirstCommand;
        private final Function<ExecuteCommandParams, @Nullable Object> answer;

        TypeScriptServer(@NotNull Function<ExecuteCommandParams, @Nullable Object> answer) {
            this.answer = answer;
            server.setWorkspaceService(new MockWorkspaceService(server::buildMaybeDelayedFuture) {
                @Override
                public CompletableFuture<Object> executeCommand(ExecuteCommandParams params) {
                    if (commands.isEmpty()) {
                        openedAtFirstCommand = !server.getTextDocumentService().getOpenCloseNotifications().isEmpty();
                    }
                    commands.add(params);
                    return execute(params);
                }
            });
        }

        CompletableFuture<Object> execute(@NotNull ExecuteCommandParams command) {
            return CompletableFuture.supplyAsync(() -> answer.apply(command));
        }

        @NotNull ExecuteCommandParams next() {
            waitUntil("The TypeScript language server must get the command", () -> !commands.isEmpty());
            return commands.remove();
        }
    }
}
