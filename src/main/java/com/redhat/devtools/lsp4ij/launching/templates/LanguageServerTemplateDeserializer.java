/*******************************************************************************
 * Copyright (c) 2024 Red Hat Inc. and others.
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *  Mitja Leino <mitja.leino@hotmail.com> - Initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.launching.templates;

import com.google.common.reflect.TypeToken;
import com.google.gson.*;
import com.redhat.devtools.lsp4ij.JSONUtils;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import com.redhat.devtools.lsp4ij.server.definition.launching.TransportSupport;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedInput;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.templates.ServerTemplateJsonDeserializer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.*;

public class LanguageServerTemplateDeserializer extends ServerTemplateJsonDeserializer<LanguageServerTemplate> {

    private static final @NotNull String BASE_URL = "https://github.com/redhat-developer/lsp4ij/tree/main/docs/user-defined-ls/";

    public LanguageServerTemplateDeserializer() {
        super(BASE_URL);
    }

    @Override
    protected void deserializeCustom(@NotNull LanguageServerTemplate languageServerTemplate,
                                     @NotNull JsonObject jsonObject,
                                     Type type,
                                     JsonDeserializationContext jsonDeserializationContext) throws JsonParseException {
        // Without programArgs, there is no command, as for a language server which runs already. A value which isn't an
        // object fails the template
        JsonElement programArgs = jsonObject.get(PROGRAM_ARGS_JSON_PROPERTY);
        Map<String, String> programArgsMap = null;
        if (programArgs != null && !programArgs.isJsonNull()) {
            Gson gson = new Gson();
            Type mapType = new TypeToken<Map<String, String>>(){}.getType();
            programArgsMap = gson.fromJson(programArgs.getAsJsonObject(), mapType);
            languageServerTemplate.setProgramArgs(programArgsMap);
        }
        String workingDir = JSONUtils.getString(jsonObject, WORKING_DIR_JSON_PROPERTY);
        if (workingDir != null) {
            languageServerTemplate.setWorkingDir(workingDir);
        }
        languageServerTemplate.setEnvData(deserializeEnvData(jsonObject));
        // What can't be used is reported, instead of a silent fallback
        var problems = new ArrayList<String>();
        var transport = deserializeTransport(jsonObject, problems);
        var supportedTransports = deserializeSupportedTransports(jsonObject, problems);
        if (transport.mode() != UserDefinedTransport.Mode.STDIO && !supportedTransports.isEmpty()
                && supportedTransports.stream().noneMatch(supported -> supported.mode() == transport.mode())) {
            // The socket is then preselected, but the transports of the template may not let the user choose it again
            problems.add(LanguageServerBundle.messageHtmlBody("language.server.template.socket.mode.not.listed",
                    transport.mode().getId()));
        }
        languageServerTemplate.setTransport(transport);
        languageServerTemplate.setSupportedTransports(supportedTransports);
        var inputs = deserializeInputs(jsonObject, problems);
        checkInputReferences(programArgsMap, inputs, problems);
        languageServerTemplate.setInputs(inputs);
        languageServerTemplate.setProblems(problems);

        boolean expandConfiguration = JSONUtils.getBoolean(jsonObject, EXPAND_CONFIGURATION_JSON_PROPERTY);
        languageServerTemplate.setExpandConfiguration(expandConfiguration);

        var jsonDisablePromotionFor = JSONUtils.getJsonArray(jsonObject, DISABLE_PROMOTION_FOR);
        if (jsonDisablePromotionFor != null) {
            var disablePromotionFor =
                    jsonDisablePromotionFor
                    .asList()
                            .stream().map(JsonElement::getAsString)
                            .collect(Collectors.toSet());
            languageServerTemplate.setDisablePromotionFor(disablePromotionFor);
        }
        // Promotable unless the template says false
        JsonElement promotable = jsonObject.get(PROMOTABLE_JSON_PROPERTY);
        if (promotable != null && promotable.isJsonPrimitive() && promotable.getAsJsonPrimitive().isBoolean()) {
            languageServerTemplate.setPromotable(promotable.getAsBoolean());
        }
    }

    /**
     * Returns the transport of the "socket" object of the template, and the standard input and output without one.
     * A mode which isn't known, or none, is the standard input and output, and a port which isn't a number from 0 to
     * 65535 lets LSP4IJ choose a free one; each is added to the given problems.
     */
    private static @NotNull UserDefinedTransport deserializeTransport(@NotNull JsonObject jsonObject,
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

    /**
     * Returns the transports of the "transports" array of the template, and none without the array: the template
     * doesn't say. An entry of a mode which isn't known is skipped, and added to the given problems.
     */
    private static @NotNull List<TransportSupport> deserializeSupportedTransports(@NotNull JsonObject jsonObject,
                                                                                @NotNull List<String> problems) {
        JsonArray transports = JSONUtils.getJsonArray(jsonObject, TRANSPORTS_JSON_PROPERTY);
        if (transports == null) {
            return List.of();
        }
        return transports.asList().stream()
                .filter(JsonElement::isJsonObject)
                .map(JsonElement::getAsJsonObject)
                .flatMap(transport -> {
                    String id = JSONUtils.getString(transport, TRANSPORT_MODE_JSON_PROPERTY);
                    if (id == null) {
                        problems.add(LanguageServerBundle.messageHtmlBody("language.server.template.transports.mode.missing"));
                        return Stream.empty();
                    }
                    var mode = UserDefinedTransport.Mode.fromId(id);
                    // fromId reads an unknown mode as stdio
                    if (!mode.getId().equals(id)) {
                        problems.add(LanguageServerBundle.messageHtmlBody("language.server.template.transports.mode", id));
                        return Stream.empty();
                    }
                    return Stream.of(new TransportSupport(mode, JSONUtils.getString(transport, TRANSPORT_ARGUMENT_JSON_PROPERTY)));
                })
                .toList();
    }

    /**
     * Returns the inputs of the "inputs" array of the template, and none without the array. An input without an id, or
     * whose id an input before it has, is skipped; one without a description shows its id instead, and one whose
     * {@code filledBy} isn't known is filled in by the user. Each is added to the given problems.
     */
    private static @NotNull List<UserDefinedInput> deserializeInputs(@NotNull JsonObject jsonObject,
                                                                    @NotNull List<String> problems) {
        JsonElement inputs = jsonObject.get(INPUTS_JSON_PROPERTY);
        if (inputs == null || inputs.isJsonNull()) {
            return List.of();
        }
        if (!inputs.isJsonArray()) {
            problems.add(LanguageServerBundle.messageHtmlBody("language.server.template.inputs.not.array"));
            return List.of();
        }
        Map<String, UserDefinedInput> inputsById = new LinkedHashMap<>();
        for (JsonElement element : inputs.getAsJsonArray()) {
            if (!element.isJsonObject()) {
                problems.add(LanguageServerBundle.messageHtmlBody("language.server.template.input.not.object"));
                continue;
            }
            JsonObject input = element.getAsJsonObject();
            String id = JSONUtils.getString(input, INPUT_ID_JSON_PROPERTY);
            if (id == null || id.isBlank()) {
                problems.add(LanguageServerBundle.messageHtmlBody("language.server.template.input.id.missing"));
                continue;
            }
            if (inputsById.containsKey(id)) {
                problems.add(LanguageServerBundle.messageHtmlBody("language.server.template.input.id.duplicate", id));
                continue;
            }
            String description = JSONUtils.getString(input, INPUT_DESCRIPTION_JSON_PROPERTY);
            if (description == null || description.isBlank()) {
                problems.add(LanguageServerBundle.messageHtmlBody("language.server.template.input.description.missing", id));
                description = id;
            }
            inputsById.put(id, new UserDefinedInput(id, description,
                    JSONUtils.getBoolean(input, INPUT_OPTIONAL_JSON_PROPERTY),
                    isFilledByInstaller(input, id, problems)));
        }
        return List.copyOf(inputsById.values());
    }

    /**
     * Returns true if the {@code filledBy} of the given input is the installer, and false without one, which means the
     * user. One which isn't known is added to the given problems.
     */
    private static boolean isFilledByInstaller(@NotNull JsonObject input,
                                               @NotNull String id,
                                               @NotNull List<String> problems) {
        JsonElement filledBy = input.get(INPUT_FILLED_BY_JSON_PROPERTY);
        if (filledBy == null || filledBy.isJsonNull()) {
            return false;
        }
        if (filledBy.isJsonPrimitive() && UserDefinedInput.FILLED_BY_INSTALLER.equals(filledBy.getAsString())) {
            return true;
        }
        problems.add(LanguageServerBundle.messageHtmlBody("language.server.template.input.filledBy", id,
                filledBy.isJsonPrimitive() ? filledBy.getAsString() : filledBy.toString()));
        return false;
    }

    /**
     * Adds a problem for each input which a command of the template takes, for any OS, but which the template doesn't
     * declare: a language server created from the template couldn't start with that command.
     */
    private static void checkInputReferences(@Nullable Map<String, String> programArgs,
                                             @NotNull List<UserDefinedInput> inputs,
                                             @NotNull List<String> problems) {
        if (programArgs == null) {
            return;
        }
        Set<String> declared = inputs.stream().map(UserDefinedInput::id).collect(Collectors.toSet());
        programArgs.values().stream()
                .filter(Objects::nonNull)
                .flatMap(command -> CommandUtils.getInputReferences(command).stream())
                .distinct()
                .filter(id -> !declared.contains(id))
                .forEach(id -> problems.add(LanguageServerBundle.messageHtmlBody("language.server.template.input.undeclared",
                        UserDefinedInput.reference(id), id)));
    }

    @Override
    protected LanguageServerTemplate createServerTemplateInstance() {
        return new LanguageServerTemplate();
    }
}
