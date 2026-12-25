/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.templates;

import com.google.common.reflect.TypeToken;
import com.google.gson.*;
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.redhat.devtools.lsp4ij.JSONUtils;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.internal.MinLsp4ijVersion;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Type;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static com.redhat.devtools.lsp4ij.templates.ServerTemplate.*;

/**
 * Abstract class for LSP/DAP server template JSON deserializer.
 * @param <T>
 */
public abstract class ServerTemplateJsonDeserializer<T extends ServerTemplate>  implements JsonDeserializer<T>  {

    private final @NotNull String baseUrl;

    public ServerTemplateJsonDeserializer(@NotNull String baseUrl) {
        this.baseUrl = baseUrl;
    }

    @Override
    public final T deserialize(JsonElement jsonElement,
                               Type type,
                               JsonDeserializationContext jsonDeserializationContext) throws JsonParseException {
        JsonObject jsonObject = jsonElement.getAsJsonObject();

        // Create LSP/DAP server template
        T serverTemplate = createServerTemplateInstance();

        // Fill template with commons fields id, name, url
        fillServerIdentifier(jsonObject, serverTemplate);
        // The minimum version of LSP4IJ, which an older LSP4IJ refuses the template for (#2090)
        serverTemplate.setMinLsp4ijVersion(MinLsp4ijVersion.read(jsonObject));
        // The release in which the template last changed, its version, which a server created from it stores (#2589)
        serverTemplate.setLastChanged(JSONUtils.getString(jsonObject, LAST_CHANGED_JSON_PROPERTY));
        // Fill template with commons file mappings
        fillServerMappings(jsonObject, serverTemplate);
        // Fill template with custom Json data
        deserializeCustom(serverTemplate, jsonObject, type, jsonDeserializationContext);
        return serverTemplate;
    }

    private void fillServerIdentifier(@NotNull JsonObject jsonObject, @NotNull T serverTemplate) {
        var id = jsonObject.get(ID_JSON_PROPERTY);
        serverTemplate.setId(id != null ? id.getAsString() : null);
        var name = jsonObject.get(NAME_JSON_PROPERTY);
        serverTemplate.setName(name != null ? name.getAsString() : null);
        serverTemplate.setUrl(getUrl(jsonObject, serverTemplate.getId()));
        serverTemplate.setDev(JSONUtils.getBoolean(jsonObject, DEV_JSON_PROPERTY));
        // What the Choose template popup shows (#2762)
        serverTemplate.setLanguage(JSONUtils.getString(jsonObject, LANGUAGE_JSON_PROPERTY));
        serverTemplate.setType(JSONUtils.getString(jsonObject, TYPE_JSON_PROPERTY));
        serverTemplate.setShortDescription(JSONUtils.getString(jsonObject, DESCRIPTION_JSON_PROPERTY));
    }

    private void fillServerMappings(@NotNull JsonObject jsonObject, @NotNull T serverTemplate) {
        ServerMappingSettings.readTemplateMappings(jsonObject, serverTemplate::addLanguageMapping,
                serverTemplate::addFileTypeMapping);
    }

    protected abstract void deserializeCustom(@NotNull T serverTemplate,
                                              @NotNull JsonObject jsonObject,
                                              Type type,
                                              JsonDeserializationContext jsonDeserializationContext) throws JsonParseException;

    private @Nullable String getUrl(@NotNull JsonObject jsonObject,
                                    @Nullable String id) {
        if (jsonObject.has(URL_JSON_PROPERTY)) {
            JsonElement url = jsonObject.get(URL_JSON_PROPERTY);
            // "url": null gives no link. JsonNull isn't a JsonPrimitive
            if (url.isJsonNull()) {
                return null;
            }
            if (url.isJsonPrimitive() && url.getAsJsonPrimitive().isString()) {
                return url.getAsJsonPrimitive().getAsString();
            }
        }
        if (id != null && StringUtils.isNotBlank(id)) {
            return baseUrl + id + ".md";
        }
        return null;
    }

    protected @Nullable EnvironmentVariablesData deserializeEnvData(@NotNull JsonObject jsonObject) {
        JsonElement env = jsonObject.get(ENV_JSON_PROPERTY);
        if (env != null && env.isJsonObject()) {
            JsonObject envObject = env.getAsJsonObject();
            // includeSystemEnvironmentVariables
            boolean includeSystemEnvironmentVariables = false;
            JsonElement includeSystem = envObject.get(ENV_INCLUDE_SYSTEM_JSON_PROPERTY);
            if (includeSystem != null && includeSystem.isJsonPrimitive() && includeSystem.getAsJsonPrimitive().isBoolean()) {
                includeSystemEnvironmentVariables = includeSystem.getAsJsonPrimitive().getAsBoolean();
            }
            // variables
            Map<String, String> envs = Collections.emptyMap();
            JsonElement variables = envObject.get(ENV_VARIABLES_JSON_PROPERTY);
            if (variables != null && variables.isJsonObject()) {
                Gson gson = new Gson();
                Type mapType = new TypeToken<Map<String, String>>() {
                }.getType();
                envs = gson.fromJson(variables, mapType);
            }
            return EnvironmentVariablesData.create(envs , includeSystemEnvironmentVariables);
        }
        return null;
    }

    /**
     * Returns the transport of the "socket" object of the template, and the standard input and output without one.
     * A mode which isn't known, or none, is the standard input and output, and a port which isn't a number from 0 to
     * 65535 lets LSP4IJ choose a free one; each is added to the given problems. A debug adapter says how LSP4IJ talks
     * to it as a language server does (#2588).
     */
    protected static @NotNull UserDefinedTransport deserializeSocket(@NotNull JsonObject jsonObject,
                                                                     @NotNull List<String> problems) {
        JsonObject socket = JSONUtils.getJsonObject(jsonObject, SOCKET_JSON_PROPERTY);
        if (socket == null) {
            return UserDefinedTransport.STDIO;
        }
        String modeId = JSONUtils.getString(socket, SOCKET_MODE_JSON_PROPERTY);
        var mode = UserDefinedTransport.Mode.fromId(modeId);
        if (modeId == null) {
            problems.add(LanguageServerBundle.messageHtmlBody("language.server.template.socket.mode.missing"));
        } else if (!mode.getId().equals(modeId)) {
            problems.add(LanguageServerBundle.messageHtmlBody("language.server.template.socket.mode", modeId));
        }
        return UserDefinedTransport.of(mode, JSONUtils.getString(socket, SOCKET_HOST_JSON_PROPERTY), port(socket, problems));
    }

    /**
     * Returns the port of the "socket" object, and 0, which lets LSP4IJ choose a free one, without a port.
     */
    private static int port(@NotNull JsonObject socket, @NotNull List<String> problems) {
        if (!socket.has(SOCKET_PORT_JSON_PROPERTY)) {
            return 0;
        }
        Integer port = JSONUtils.getInteger(socket, SOCKET_PORT_JSON_PROPERTY);
        if (port == null || port < 0 || port > 65_535) {
            problems.add(LanguageServerBundle.messageHtmlBody("language.server.template.socket.port", socket.get(SOCKET_PORT_JSON_PROPERTY)));
            return 0;
        }
        return port;
    }

    protected abstract T createServerTemplateInstance();
}
