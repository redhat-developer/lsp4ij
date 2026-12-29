/*******************************************************************************
 * Copyright (c) 2024 Red Hat, Inc.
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
import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.client.LanguageClientImpl;
import org.eclipse.lsp4j.jsonrpc.Endpoint;
import org.eclipse.lsp4j.jsonrpc.services.JsonNotification;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.VisibleForTesting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;

/**
 * User defined language client implementation used to track configuration changes
 * declared in a settings and call 'workspaceService/didChangeConfiguration" for the proper started language servers.
 */
public class UserDefinedLanguageClient extends LanguageClientImpl {

    private static final Logger LOGGER = LoggerFactory.getLogger(UserDefinedLanguageClient.class);

    private static final String TSSERVER_REQUEST = "tsserver/request";
    private static final String TSSERVER_RESPONSE = "tsserver/response";

    private final UserDefinedLanguageServerDefinition serverDefinition;

    public UserDefinedLanguageClient(@NotNull UserDefinedLanguageServerDefinition serverDefinition,
                                     @NotNull Project project) {
        super(project);
        this.serverDefinition = serverDefinition;
    }

    @Override
    public void handleServerStatusChanged(@NotNull ServerStatus serverStatus) {
        if (serverStatus== ServerStatus.started) {
            // Case 1: Language server is started:
            // Try to get the user defined configuration and
            // push it with 'workspaceService/didChangeConfiguration' to the language server.
            triggerChangeConfiguration();
        }
    }

    @Override
    public @NotNull UserDefinedLanguageServerDefinition getServerDefinition() {
        return serverDefinition;
    }

    /**
     * Passes a request of the language server on to the TypeScript language server of the project, and always answers
     * it, with null if there is no TypeScript language server or if it fails: the language server of Vue, from its
     * version 3 on, answers nothing about a file before it has the answer (#2925).
     * <p>
     * This is here, rather than in {@link LanguageClientImpl}, as LSP4J fails for a client with two methods for a
     * notification, so that a plugin whose client has one of its own for it keeps working.
     *
     * @param params the id of the request, its command and the arguments of the command.
     */
    @ApiStatus.Internal
    @JsonNotification(TSSERVER_REQUEST)
    public void tsserverRequest(JsonElement params) {
        if (!(params instanceof JsonArray request) || request.size() < 2) {
            LOGGER.warn("Ignored a {} of {} without an id and a command", TSSERVER_REQUEST, serverDefinition.getId());
            return;
        }
        JsonElement id = request.get(0);
        JsonElement arguments = request.size() > 2 ? request.get(2) : JsonNull.INSTANCE;
        TypeScriptServerRequests.send(getClientFeatures().getServerWrapper(), request.get(1), arguments,
                        getTypeScriptServerStartTimeout())
                .thenAccept(body -> {
                    if (!isDisposed() && getLanguageServer() instanceof Endpoint server) {
                        // In an array of the parameters, as the request came
                        server.notify(TSSERVER_RESPONSE, List.of(Arrays.asList(id, body)));
                    }
                });
    }

    /**
     * Returns how long a request waits for a TypeScript language server which still starts, as while it is installed.
     * The language server of Vue asks again after an answer of null.
     */
    @VisibleForTesting
    @NotNull Duration getTypeScriptServerStartTimeout() {
        return Duration.ofSeconds(10);
    }

}
