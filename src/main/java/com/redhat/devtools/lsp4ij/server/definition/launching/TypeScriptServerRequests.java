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
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.DocumentConnectionScope;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.ServerStatus;
import org.eclipse.lsp4j.ExecuteCommandParams;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Passes the requests which a language server has for the TypeScript server, as the language server of Vue has from its
 * version 3 on, on to the TypeScript language server of the project, as VS Code does with its TypeScript extension
 * (#2925).
 */
final class TypeScriptServerRequests {

    private static final Logger LOGGER = LoggerFactory.getLogger(TypeScriptServerRequests.class);

    /** The command of the TypeScript language server which sends a request to its tsserver. */
    private static final String COMMAND = "typescript.tsserverRequest";

    /** As VS Code sends the requests of the language server of Vue. */
    private static final Map<String, Boolean> EXECUTE_INFO = Map.of("isAsync", true, "lowPriority", true);

    private TypeScriptServerRequests() {
    }

    /**
     * Sends the given request to the TypeScript language server.
     *
     * @param asking       the language server which has the request.
     * @param command      the command of the request, such as {@code _vue:projectInfo}.
     * @param arguments    the arguments of the command.
     * @param startTimeout how long to wait for a TypeScript language server which still starts.
     * @return the body of the answer, and null if there is no TypeScript language server, or if it has none. The future
     * never completes exceptionally.
     */
    static @NotNull CompletableFuture<@Nullable Object> send(@NotNull LanguageServerWrapper asking,
                                                             @NotNull JsonElement command,
                                                             @NotNull JsonElement arguments,
                                                             @NotNull Duration startTimeout) {
        // Off this thread, which reads the messages of the language server
        var executor = AppExecutorUtil.getAppExecutorService();
        // The file is connected for the time of the request only: an editor which shows it keeps it connected
        var connection = new DocumentConnectionScope();
        CompletableFuture<@Nullable Object> body = CompletableFuture
                .supplyAsync(() -> findFile(arguments), executor)
                .thenCompose(file -> findServerOf(file, asking, connection)
                        .completeOnTimeout(null, startTimeout.toMillis(), TimeUnit.MILLISECONDS)
                        .exceptionally(error -> {
                            LOGGER.debug("No language server of the file of the request {}", command, error);
                            return null;
                        })
                        .thenComposeAsync(server -> execute(server != null ? server : findStartedServer(file, asking),
                                command, arguments), executor))
                .handle((response, error) -> {
                    if (error != null) {
                        LOGGER.debug("The TypeScript language server failed the request {}", command, error);
                    }
                    return getBody(response);
                });
        body.whenCompleteAsync((result, error) -> connection.close(), executor);
        return body;
    }

    private static @NotNull CompletableFuture<@Nullable Object> execute(@Nullable LanguageServerItem typeScriptServer,
                                                                        @NotNull JsonElement command,
                                                                        @NotNull JsonElement arguments) {
        if (typeScriptServer == null) {
            return CompletableFuture.completedFuture(null);
        }
        var request = typeScriptServer.getWorkspaceService().executeCommand(
                new ExecuteCommandParams(COMMAND, List.of(command, arguments, EXECUTE_INFO)));
        // A TypeScript language server which stops leaves it without an answer
        typeScriptServer.getServerWrapper().cancelOnStop(typeScriptServer.getServer(), request);
        return request;
    }

    /**
     * Returns the file which a request is about, and null if it names none: the member {@code file} of the arguments of
     * a command of the TypeScript server, or the first argument of one of the plugin of Vue.
     */
    private static @Nullable VirtualFile findFile(@NotNull JsonElement arguments) {
        JsonElement file = null;
        if (arguments instanceof JsonObject object) {
            file = object.get("file");
        } else if (arguments instanceof JsonArray array && !array.isEmpty()) {
            file = array.get(0);
        }
        return file instanceof JsonPrimitive path && path.isString()
                ? LocalFileSystem.getInstance().findFileByPath(FileUtil.toSystemIndependentName(path.getAsString()))
                : null;
    }

    /**
     * Returns the TypeScript language server which serves the given file, once it has started and has the current text
     * of the file, and null if there is none.
     */
    private static @NotNull CompletableFuture<@Nullable LanguageServerItem> findServerOf(
            @Nullable VirtualFile file, @NotNull LanguageServerWrapper asking,
            @NotNull DocumentConnectionScope connection) {
        if (file == null) {
            return CompletableFuture.completedFuture(null);
        }
        var project = asking.getProject();
        var found = new CompletableFuture<@Nullable LanguageServerItem>();
        ReadAction.nonBlocking(() -> {
                    var accessor = LanguageServiceAccessor.getInstance(project);
                    // A file which was closed since the request isn't opened again for it
                    var psiFile = accessor.isConnected(file) ? LSPIJUtils.getPsiFile(file, project) : null;
                    if (psiFile == null) {
                        return List.<CompletableFuture<List<LanguageServerItem>>>of();
                    }
                    // Each on its own, as another language server of the file can start for a while
                    return accessor.getMatchedLanguageServerDefinitions(psiFile).stream()
                            .filter(definition -> definition != asking.getServerDefinition())
                            .map(definition -> accessor.getLanguageServersForScope(psiFile, definition, connection))
                            .toList();
                })
                // Not expireWith(project), which can wait for a write action on this thread
                .expireWhen(project::isDisposed)
                .submit(AppExecutorUtil.getAppExecutorService())
                .onSuccess(matched -> {
                    for (var servers : matched) {
                        servers.thenAccept(items -> items.stream()
                                .filter(item -> isTypeScriptServer(item.getServerWrapper(), asking))
                                .findFirst()
                                .ifPresent(found::complete));
                    }
                    // Without one, or if one failed to start
                    CompletableFuture.allOf(matched.toArray(CompletableFuture[]::new))
                            .whenComplete((ignored, error) -> found.complete(null));
                })
                .onError(found::completeExceptionally);
        return found;
    }

    /**
     * Returns a TypeScript language server of the project which has started, one which has the given file open first,
     * and null if there is none.
     */
    private static @Nullable LanguageServerItem findStartedServer(@Nullable VirtualFile file,
                                                                  @NotNull LanguageServerWrapper asking) {
        var project = asking.getProject();
        if (project.isDisposed()) {
            return null;
        }
        LanguageServerItem started = null;
        for (var wrapper : LanguageServiceAccessor.getInstance(project).getStartedServers()) {
            var server = wrapper.getLanguageServer();
            if (server == null || wrapper.getServerStatus() != ServerStatus.started
                    || !isTypeScriptServer(wrapper, asking)) {
                continue;
            }
            if (file != null && isConnected(wrapper, file)) {
                return new LanguageServerItem(server, wrapper);
            }
            if (started == null) {
                started = new LanguageServerItem(server, wrapper);
            }
        }
        return started;
    }

    private static boolean isConnected(@NotNull LanguageServerWrapper server, @NotNull VirtualFile file) {
        var uri = server.toUri(file);
        return uri != null && server.isConnectedTo(uri);
    }

    private static boolean isTypeScriptServer(@NotNull LanguageServerWrapper server,
                                              @NotNull LanguageServerWrapper asking) {
        return server != asking && hasCommand(server);
    }

    private static boolean hasCommand(@NotNull LanguageServerWrapper server) {
        var capabilities = server.getServerCapabilitiesSync();
        var commands = capabilities != null ? capabilities.getExecuteCommandProvider() : null;
        return commands != null && commands.getCommands().contains(COMMAND);
    }

    private static @Nullable Object getBody(@Nullable Object response) {
        if (response instanceof JsonObject object) {
            return object.get("body") instanceof JsonNull ? null : object.get("body");
        }
        return response instanceof Map<?, ?> map ? map.get("body") : null;
    }
}
