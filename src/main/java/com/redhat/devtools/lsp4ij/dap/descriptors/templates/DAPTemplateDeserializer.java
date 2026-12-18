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
package com.redhat.devtools.lsp4ij.dap.descriptors.templates;

import com.google.common.reflect.TypeToken;
import com.google.gson.*;
import com.redhat.devtools.lsp4ij.JSONUtils;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.templates.ServerTemplateJsonDeserializer;
import org.jetbrains.annotations.NotNull;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Map;

import static com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate.*;

/**
 * DAP template deserializer.
 */
public class DAPTemplateDeserializer extends ServerTemplateJsonDeserializer<DAPTemplate> {

    private static final @NotNull String BASE_URL = "https://github.com/redhat-developer/lsp4ij/tree/main/docs/dap/user-defined-dap/";

    public DAPTemplateDeserializer() {
        super(BASE_URL);
    }

    @Override
    protected void deserializeCustom(@NotNull DAPTemplate dapTemplate,
                                     @NotNull JsonObject jsonObject,
                                     Type type,
                                     JsonDeserializationContext jsonDeserializationContext) throws JsonParseException {
        // launch
        if (jsonObject.has(LAUNCH_PROPERTY)) {
            JsonObject programArgs = jsonObject.get(LAUNCH_PROPERTY).getAsJsonObject();
            if (programArgs != null) {
                Gson gson = new Gson();
                Type mapType = new TypeToken<Map<String, String>>() {
                }.getType();
                Map<String, String> programArgsMap = gson.fromJson(programArgs, mapType);
                dapTemplate.setProgramArgs(programArgsMap);
            }
            dapTemplate.setEnvData(deserializeEnvData(jsonObject));
        }

        JsonElement connectTimeout = jsonObject.get(CONNECT_TIMEOUT_JSON_PROPERTY);
        if (connectTimeout != null) {
            try {
                dapTemplate.setConnectTimeout(connectTimeout.getAsInt());
            } catch (Exception e) {
                // Do nothing
            }
        }

        JsonElement debugServerReadyPattern = jsonObject.get(DEBUG_SERVER_READY_PATTERN_JSON_PROPERTY);
        if (debugServerReadyPattern != null) {
            dapTemplate.setDebugServerReadyPattern(debugServerReadyPattern.getAsString());
        }

        // Attach
        JsonElement attach = jsonObject.get(ATTACH_PROPERTY);
        if (attach != null&& attach.isJsonObject()) {
            JsonObject attachObject = (JsonObject) attach;
            if (attachObject.has(ATTACH_ADDRESS_PROPERTY)) {
                dapTemplate.setAttachAddress(attachObject.get(ATTACH_ADDRESS_PROPERTY).getAsString());
            }
            if (attachObject.has(ATTACH_PORT_PROPERTY)) {
                dapTemplate.setAttachPort(attachObject.get(ATTACH_PORT_PROPERTY).getAsString());
            }
            if (attachObject.has(ATTACH_START_SERVER_PROPERTY)) {
                dapTemplate.setAttachStartServer(attachObject.get(ATTACH_START_SERVER_PROPERTY).getAsBoolean());
            }
        }

        // The socket, as a language server has it, which the folder of a debug adapter of a project writes when its
        // command and its ready pattern don't give its transport (#2588). Without one, they give it, as before
        if (JSONUtils.getJsonObject(jsonObject, SOCKET_JSON_PROPERTY) != null) {
            var problems = new ArrayList<String>();
            var transport = deserializeSocket(jsonObject, problems);
            // A socket of any mode is one which LSP4IJ connects to, without a host, as the settings store it (#2563)
            dapTemplate.setTransport(UserDefinedDebugAdapterServerDefinition.toDebugAdapterTransport(transport.mode(),
                    transport.port()));
            dapTemplate.setProblems(problems);
        }
    }

    @Override
    protected DAPTemplate createServerTemplateInstance() {
        return new DAPTemplate();
    }

}
