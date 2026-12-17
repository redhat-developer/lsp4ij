/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.descriptors.templates;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterStore;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import com.redhat.devtools.lsp4ij.templates.ServerTemplateBase;
import com.redhat.devtools.lsp4ij.templates.TemplateUpdate;
import com.redhat.devtools.lsp4ij.templates.TemplateValue;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The update of a user-defined debug adapter from the template which it was created from (#2589). Its values are
 * those of {@link DAPTemplateBase}, in the order of the tabs of its settings page: the mappings, merged whole, each
 * debug configuration, by the name of its file in the template, as {@code debugConfiguration/launch.json}, and the
 * installer, merged key by key. A debug configuration which the template adds is added, and one which it removes, and
 * the user didn't change, is removed.
 * <p>
 * The values of the debug adapter have the paths of the application's path macros written as those macros, as the
 * template and the base have them: the storage of the application expands them when it loads the settings.
 */
@ApiStatus.Internal
public final class DebugAdapterTemplateUpdate extends TemplateUpdate {

    private static final String MAPPINGS = "mappings";
    private static final String DEBUG_CONFIGURATION = "debugConfiguration/";
    private static final String INSTALLER = "installer";

    private final @NotNull UserDefinedDebugAdapterServerDefinition definition;
    private final @NotNull DAPTemplate template;
    private final @NotNull UserDefinedDebugAdapterStore store;

    private DebugAdapterTemplateUpdate(@NotNull UserDefinedDebugAdapterServerDefinition definition,
                                       @NotNull DAPTemplate template) {
        super(template, definition.getTemplateBase(), DAPTemplateBase.of(template));
        this.definition = definition;
        this.template = template;
        this.store = UserDefinedDebugAdapterStore.of(definition);
    }

    /**
     * Returns the update of the given debug adapter from the template which it was created from.
     *
     * @param definition a user-defined debug adapter.
     * @return the update, or null for a debug adapter created without a template, or from one which LSP4IJ doesn't
     * have, as one which a later LSP4IJ removed.
     */
    public static @Nullable DebugAdapterTemplateUpdate of(@NotNull UserDefinedDebugAdapterServerDefinition definition) {
        String templateId = definition.getTemplateId();
        if (StringUtils.isBlank(templateId)) {
            return null;
        }
        var template = DAPTemplateManager.getInstance().findTemplateById(templateId);
        return template != null ? new DebugAdapterTemplateUpdate(definition, template) : null;
    }

    @Override
    public @NotNull String getServerId() {
        return definition.getId();
    }

    @Override
    public @NotNull String getServerName() {
        return definition.getDisplayName();
    }

    @Override
    public @NotNull @Nls String getServerTitle() {
        return DAPBundle.message("dap.settings.compare.with.template.server", getServerName());
    }

    @Override
    public @NotNull @Nls String getNotificationTitle() {
        return DAPBundle.message("dap.template.update.notification.title");
    }

    @Override
    public @NotNull List<TemplateValue> getValues() {
        var base = definition.getTemplateBase();
        List<TemplateValue> values = new ArrayList<>();
        values.add(new TemplateValue(MAPPINGS, LanguageServerBundle.message("template.compare.part.mappings"), false,
                ServerMappingSettings.toTemplateJson(getMappings()),
                base != null ? ServerMappingSettings.toTemplateJson(base.getMappings()) : null,
                ServerMappingSettings.toTemplateJson(template.getAllMappings())));
        // Those of the debug adapter in their order, then those which only the template, or the base, has
        Map<String, LaunchConfiguration> server = byId(definition.getLaunchConfigurations());
        Map<String, LaunchConfiguration> baseConfigurations = byId(base != null ? base.getLaunchConfigurations() : null);
        Map<String, LaunchConfiguration> templateConfigurations = byId(template.getLaunchConfigurations());
        Set<String> ids = new LinkedHashSet<>(server.keySet());
        ids.addAll(templateConfigurations.keySet());
        ids.addAll(baseConfigurations.keySet());
        for (String id : ids) {
            String name = Stream.of(server.get(id), templateConfigurations.get(id), baseConfigurations.get(id))
                    .filter(Objects::nonNull)
                    .map(LaunchConfiguration::getName)
                    .findFirst()
                    .orElse(id);
            values.add(new TemplateValue(DEBUG_CONFIGURATION + id,
                    DAPBundle.message("dap.settings.compare.with.template.debugConfiguration", name, id), true,
                    content(server.get(id)),
                    base != null ? content(baseConfigurations.get(id)) : null,
                    content(templateConfigurations.get(id))));
        }
        values.add(new TemplateValue(INSTALLER, LanguageServerBundle.message("template.compare.part.installer"), true,
                nonNull(CommandUtils.collapsePathMacros(definition.getInstallerConfiguration())),
                base != null ? nonNull(base.getInstallerConfiguration()) : null,
                nonNull(template.getInstallerConfiguration())));
        return values;
    }

    private @NotNull List<ServerMappingSettings> getMappings() {
        return Stream.concat(definition.getLanguageMappings().stream(), definition.getFileTypeMappings().stream())
                .toList();
    }

    private static @NotNull Map<String, LaunchConfiguration> byId(@Nullable List<LaunchConfiguration> configurations) {
        return Objects.requireNonNullElse(configurations, List.<LaunchConfiguration>of()).stream()
                .filter(configuration -> configuration.getId() != null)
                .collect(Collectors.toMap(LaunchConfiguration::getId, Function.identity(), (first, second) -> first,
                        LinkedHashMap::new));
    }

    private static @NotNull String content(@Nullable LaunchConfiguration configuration) {
        return configuration != null ? nonNull(CommandUtils.collapsePathMacros(configuration.getContent())) : "";
    }

    @Override
    public @Nullable String getIgnoredTemplateVersion() {
        return definition.getIgnoredTemplateVersion();
    }

    @Override
    protected void setIgnoredTemplateVersion(@Nullable String version) {
        definition.setIgnoredTemplateVersion(version);
        store.setIgnoredTemplateVersion(getServerId(), version);
    }

    @Override
    public boolean isRegistered() {
        return DebugAdapterManager.getInstance().getDebugAdapterServerById(getServerId()) == definition
                && getSettings() != null;
    }

    @Override
    protected void save(@NotNull Project project,
                        @NotNull Map<String, String> values,
                        @NotNull ServerTemplateBase base) {
        var settings = Objects.requireNonNull(getSettings(), "settings of a registered debug adapter");
        // Read first, as they may not be the JSON of mappings: nothing is saved then
        String mappings = values.get(MAPPINGS);
        List<ServerMappingSettings> languageMappings = definition.getLanguageMappings();
        List<ServerMappingSettings> fileTypeMappings = definition.getFileTypeMappings();
        if (mappings != null) {
            Map<Boolean, List<ServerMappingSettings>> byLanguage = ServerMappingSettings.fromTemplateJson(mappings)
                    .stream()
                    .collect(Collectors.partitioningBy(mapping -> StringUtils.isNotBlank(mapping.getLanguage())));
            languageMappings = byLanguage.get(true);
            fileTypeMappings = byLanguage.get(false);
        }
        var newBase = (DAPTemplateBase) base;

        // As the settings page saves it, with the values which the update doesn't change as the settings have them
        DebugAdapterManager.getInstance().updateServerDefinition(
                new DebugAdapterManager.UpdateDebugAdapterServerRequest(
                        definition,
                        settings.getServerName(),
                        settings.getServerUrl(),
                        settings.getUserEnvironmentVariables(),
                        settings.isIncludeSystemEnvironmentVariables(),
                        settings.getCommandLine(),
                        settings.getConnectTimeout(),
                        settings.getDebugServerReadyPattern(),
                        languageMappings,
                        fileTypeMappings,
                        getLaunchConfigurations(values, newBase),
                        settings.getAttachAddress(),
                        settings.getAttachPort(),
                        settings.isAttachStartServer(),
                        values.getOrDefault(INSTALLER, settings.getInstallerConfiguration()),
                        settings.getTransport()),
                true);

        store.setTemplateBase(getServerId(), newBase);
        definition.setTemplateBase(newBase);
    }

    /**
     * Returns the debug configurations of the debug adapter with the given merged ones: a merged debug configuration
     * replaces the one of its id, or is added, with its type and its name, which its JSON has, and an empty one is
     * removed.
     */
    private @NotNull List<LaunchConfiguration> getLaunchConfigurations(@NotNull Map<String, String> values,
                                                                       @NotNull DAPTemplateBase newBase) {
        Map<String, LaunchConfiguration> configurations = byId(definition.getLaunchConfigurations());
        // Those which have no id, as none of a template has, are kept as they are
        List<LaunchConfiguration> withoutId = Objects.requireNonNullElse(definition.getLaunchConfigurations(),
                        List.<LaunchConfiguration>of()).stream()
                .filter(configuration -> configuration.getId() == null)
                .toList();
        Map<String, LaunchConfiguration> templateConfigurations = byId(newBase.getLaunchConfigurations());
        values.forEach((name, content) -> {
            if (!name.startsWith(DEBUG_CONFIGURATION)) {
                return;
            }
            String id = name.substring(DEBUG_CONFIGURATION.length());
            if (content.isBlank()) {
                configurations.remove(id);
                return;
            }
            var existing = configurations.containsKey(id) ? configurations.get(id) : templateConfigurations.get(id);
            // As the template manager reads the type of a debug configuration from the name of its file otherwise
            DebugMode type = existing != null ? existing.getType()
                    : id.startsWith(DAPTemplate.ATTACH_FILE_START_NAME) ? DebugMode.ATTACH : DebugMode.LAUNCH;
            String defaultName = existing != null ? existing.getName() : id;
            configurations.put(id, new LaunchConfiguration(id, getName(content, defaultName), content, type));
        });
        List<LaunchConfiguration> result = new ArrayList<>(configurations.values());
        result.addAll(withoutId);
        return result;
    }

    /**
     * Returns the name of a debug configuration, which its JSON has as {@code name}, as for one of a template, or the
     * given one if it has none.
     */
    private static @NotNull String getName(@NotNull String content, @NotNull String defaultName) {
        try {
            JsonElement json = JsonParser.parseString(content);
            if (json.isJsonObject() && json.getAsJsonObject().get("name") instanceof JsonElement name
                    && name.isJsonPrimitive()) {
                return name.getAsString();
            }
        } catch (RuntimeException e) {
            // A debug configuration which isn't JSON keeps the name it had
        }
        return defaultName;
    }

    private @Nullable UserDefinedDebugAdapterServerSettings.ItemSettings getSettings() {
        return store.getItemSettings(getServerId());
    }

    private static @NotNull String nonNull(@Nullable String value) {
        return Objects.requireNonNullElse(value, "");
    }
}
