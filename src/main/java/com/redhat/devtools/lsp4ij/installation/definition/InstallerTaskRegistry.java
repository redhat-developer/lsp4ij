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
package com.redhat.devtools.lsp4ij.installation.definition;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.redhat.devtools.lsp4ij.JSONUtils;
import com.redhat.devtools.lsp4ij.internal.MinLsp4ijVersion;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.StringReader;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Installer task registry.
 */
public class InstallerTaskRegistry {

    private static final @NotNull String INSTALLER_ID_JSON_PROPERTY = "id";
    private static final @NotNull String INSTALLER_NAME_JSON_PROPERTY = "name";
    private static final @NotNull String INSTALLER_EXECUTE_ON_START_SERVER_JSON_PROPERTY = "executeOnStartServer";
    private static final @NotNull String INSTALLER_PROPERTIES_JSON_PROPERTY = "properties";
    private static final @NotNull String INSTALLER_CHECK_JSON_PROPERTY = "check";
    private static final @NotNull String INSTALLER_RUN_JSON_PROPERTY = "run";
    private static final @NotNull String INSTALLER_START_JSON_PROPERTY = "start";
    private static final @NotNull String INSTALLER_SCOPE_JSON_PROPERTY = "scope";
    private static final @NotNull String TASK_REF_JSON_PROPERTY = "ref";


    // Concurrent: EP listener callbacks mutate this on arbitrary threads, readers run on background tasks.
    private final @NotNull Map<String, InstallerTaskFactory> factories = new ConcurrentHashMap<>();
    // Changes each time a factory is registered or unregistered
    private final AtomicLong factoriesModificationCount = new AtomicLong();

    public InstallerTaskRegistry() {
    }

    public void registerFactory(String type, InstallerTaskFactory factory) {
        factories.put(type, factory);
        factoriesModificationCount.incrementAndGet();
    }

    public void unregisterFactory(String type) {
        factories.remove(type);
        factoriesModificationCount.incrementAndGet();
    }

    /**
     * Returns a count which changes each time a factory of installer tasks is registered or unregistered, so that a
     * failed load of an installer, which a factory may have caused, can be tried again with the new factories.
     */
    public long getFactoriesModificationCount() {
        return factoriesModificationCount.get();
    }

    /**
     * Loads the given installer, without the default {@code ${serverDist}}: an installer which takes
     * {@code ${serverDist}} without declaring it is loaded with
     * {@link #loadInstaller(String, ServerInstallerDescriptor.ServerKind)} (#2699).
     *
     * @param json the JSON of the installer.
     * @return the installer.
     */
    public @NotNull ServerInstallerDescriptor loadInstaller(@NotNull String json) {
        return loadInstaller(json, null);
    }

    /**
     * Loads the given installer of the given kind of server, which gives it the default {@code ${serverDist}} when it
     * doesn't declare one (#2699).
     *
     * @param json the JSON of the installer.
     * @param kind what the installer installs, or null for an installer without a default {@code ${serverDist}}.
     * @return the installer.
     */
    public @NotNull ServerInstallerDescriptor loadInstaller(@NotNull String json,
                                                            @Nullable ServerInstallerDescriptor.ServerKind kind) {
        JsonObject installer = loadJson(json);
        return loadInstaller(installer, kind);
    }

    /**
     * Loads the given installer, without the default {@code ${serverDist}}: an installer which takes
     * {@code ${serverDist}} without declaring it is loaded with
     * {@link #loadInstaller(JsonObject, ServerInstallerDescriptor.ServerKind)} (#2699).
     *
     * @param json the JSON of the installer.
     * @return the installer.
     */
    public @NotNull ServerInstallerDescriptor loadInstaller(@NotNull JsonObject json) {
        return loadInstaller(json, null);
    }

    /**
     * Loads the given installer of the given kind of server, which gives it the default {@code ${serverDist}} when it
     * doesn't declare one (#2699).
     *
     * @param json the JSON of the installer.
     * @param kind what the installer installs, or null for an installer without a default {@code ${serverDist}}.
     * @return the installer.
     */
    public @NotNull ServerInstallerDescriptor loadInstaller(@NotNull JsonObject json,
                                                            @Nullable ServerInstallerDescriptor.ServerKind kind) {
        String name = JSONUtils.getString(json, INSTALLER_NAME_JSON_PROPERTY);
        boolean executeOnStartServer = JSONUtils.getBoolean(json, INSTALLER_EXECUTE_ON_START_SERVER_JSON_PROPERTY);
        ServerInstallerDescriptor serverInstallerDescriptor = new ServerInstallerDescriptor(name != null ? name : "Untitled", executeOnStartServer,this);
        serverInstallerDescriptor.setServerKind(kind);
        // The minimum version of LSP4IJ, which an older LSP4IJ refuses the installer for (#2090)
        serverInstallerDescriptor.setMinLsp4ijVersion(MinLsp4ijVersion.read(json));
        // Whether the installer installs into the user's environment outside LSP4IJ, which LSP4IJ asks before (#1958). A
        // scope which isn't a string, as ["global"], is one which LSP4IJ doesn't know: it asks
        var scope = json.get(INSTALLER_SCOPE_JSON_PROPERTY);
        serverInstallerDescriptor.setScope(ServerInstallerDescriptor.Scope.of(scope == null || scope.isJsonNull()
                ? null
                : scope.isJsonPrimitive() && scope.getAsJsonPrimitive().isString() ? scope.getAsString() : ""));
        loadProperties(json, serverInstallerDescriptor);
        if (kind != null && !serverInstallerDescriptor.getProperties().containsKey(ServerInstallerDescriptor.SERVER_DIST_PROPERTY)) {
            // The folder of the server, which the installer doesn't need to declare: ~/.lsp4ij/lsp/<id> or ~/.lsp4ij/dap/<id>
            String serverDist = ServerInstallerDescriptor.getDefaultServerDist(kind,
                    JSONUtils.getString(json, INSTALLER_ID_JSON_PROPERTY));
            if (serverDist != null) {
                serverInstallerDescriptor.addProperty(ServerInstallerDescriptor.SERVER_DIST_PROPERTY, serverDist);
            }
        }
        loadTask(json, INSTALLER_CHECK_JSON_PROPERTY, serverInstallerDescriptor);
        loadTask(json, INSTALLER_RUN_JSON_PROPERTY, serverInstallerDescriptor);
        loadTask(json, INSTALLER_START_JSON_PROPERTY, serverInstallerDescriptor);
        return serverInstallerDescriptor;
    }

    protected void loadProperties(@NotNull JsonObject json,
                                       @NotNull ServerInstallerDescriptor serverInstallerDescriptor) {
        var properties = JSONUtils.getJsonObject(json, INSTALLER_PROPERTIES_JSON_PROPERTY);
        if (properties != null) {
            var entrySet = properties.entrySet();
            for (var propertyObj : entrySet) {
                String propertyName =  propertyObj.getKey();
                JsonElement propertyValue = propertyObj.getValue();
                if (propertyValue.isJsonPrimitive()) {
                    var jsonPrimitive = propertyValue.getAsJsonPrimitive();
                    if (jsonPrimitive.isString()) {
                        serverInstallerDescriptor.addProperty(propertyName, jsonPrimitive.getAsString());
                    } else if (jsonPrimitive.isBoolean()) {
                        serverInstallerDescriptor.addProperty(propertyName, jsonPrimitive.getAsBoolean());
                    } else if (jsonPrimitive.isNumber()) {
                        serverInstallerDescriptor.addProperty(propertyName, jsonPrimitive.getAsInt());
                    }
                } else {
                    serverInstallerDescriptor.addProperty(propertyName, propertyValue);
                }
            }
        }
    }

    /**
     * Returns the JSON object of the given installer, or throws an {@link IllegalArgumentException} which says what is
     * wrong with it, which the "Installer" tab shows (#2480).
     */
    private JsonObject loadJson(@NotNull String installerConfigurationContent) {
        if (installerConfigurationContent.isBlank()) {
            throw new IllegalArgumentException("The installer configuration is empty.");
        }
        JsonElement installerConfiguration;
        try {
            installerConfiguration = JsonParser.parseReader(new StringReader(installerConfigurationContent));
        } catch (JsonParseException e) {
            throw new IllegalArgumentException("The installer configuration isn't valid JSON: "
                    + (e.getCause() != null && e.getCause().getMessage() != null ? e.getCause().getMessage() : e.getMessage()), e);
        }
        if (installerConfiguration.isJsonObject()) {
            return installerConfiguration.getAsJsonObject();
        }
        throw new IllegalArgumentException("The installer configuration isn't a JSON object.");
    }

    private void loadTask(@NotNull JsonObject json,
                          @NotNull String name,
                          @NotNull ServerInstallerDescriptor serverInstallerDescriptor) {
        JsonObject taskObject = JSONUtils.getJsonObject(json, name);
        if (taskObject != null) {
            InstallerTask installerTask = null;
            String ref = JSONUtils.getString(taskObject, TASK_REF_JSON_PROPERTY);
            if (ref != null) {

            } else {
                installerTask = loadTask(taskObject, serverInstallerDescriptor);
            }
            if (installerTask != null) {
                switch (name) {
                    case INSTALLER_RUN_JSON_PROPERTY -> serverInstallerDescriptor.setRun(installerTask);
                    case INSTALLER_START_JSON_PROPERTY -> serverInstallerDescriptor.setStart(installerTask);
                    default -> serverInstallerDescriptor.setCheck(installerTask);
                }
            }
        }
    }

    public InstallerTask loadTask(@Nullable JsonObject stepObject,
                                  @NotNull ServerInstallerDescriptor serverInstallerDeclaration) {
        if (stepObject == null) {
            return null;
        }
        String type = getType(stepObject);
        if (type != null) {
            var factory = factories.get(type);
            if (factory != null) {
                return factory.create(stepObject.get(type).getAsJsonObject(), serverInstallerDeclaration);
            }
            // No factory knows the type yet, as one that a plugin which isn't loaded brings
            serverInstallerDeclaration.markUnresolvedTask();
        }
        return null;
    }

    private @Nullable String getType(@NotNull JsonObject json) {
        var keys = json.keySet();
        if (keys.isEmpty()) {
            return null;
        }
        return keys.iterator().next();
    }
}
