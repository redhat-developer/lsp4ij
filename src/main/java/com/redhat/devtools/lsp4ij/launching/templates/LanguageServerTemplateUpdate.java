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
package com.redhat.devtools.lsp4ij.launching.templates;

import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerSettings;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerStore;
import com.redhat.devtools.lsp4ij.project.FolderRevision;
import com.redhat.devtools.lsp4ij.project.LanguageServerFolderReader;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServerModel;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServers;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.project.StoredInRow;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.ui.ServerMappingsPanel;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import com.redhat.devtools.lsp4ij.templates.ServerTemplateBase;
import com.redhat.devtools.lsp4ij.templates.TemplateUpdate;
import com.redhat.devtools.lsp4ij.templates.TemplateValue;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.PropertyKey;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/**
 * The update of a user-defined language server from the template which it was created from (#2589). Its values are
 * those of {@link LanguageServerTemplateBase}, in the order of the tabs of its settings page: the mappings, merged
 * whole, and the configuration of all projects, its JSON Schema, the initialization options, the client configuration
 * and the installer, merged key by key.
 * <p>
 * The mappings of the template are those which it gives a language server in this IDE, without those of the names of
 * file types which this IDE doesn't know (#2656), and so are those of the base, so that they compare with those which
 * the language server got. The values of the language server have the paths of the application's path macros written
 * as those macros, as the template and the base have them: the storage of the application expands them when it loads
 * the settings.
 * <p>
 * A language server which a project shares in {@code .lsp4ij/lsp/} (#2588) has its values in the files of its folder,
 * which an update compares and merges as the folder has them, and writes so, with its {@code base/} and its
 * {@code template.json}, together, through {@link ProjectLanguageServers}: a path which a file of the folder has written
 * out stays so, rather than become {@code $USER_HOME$}, which LSP4IJ would resolve to the home of each teammate as it
 * sends the value, and a {@code $…$} macro which the file has stays a macro. Its mappings are those which this IDE
 * resolves, as the language server has them: those of the base and of the template are compared without the others,
 * of a language or a file type which this IDE doesn't have, which the folder keeps as they are, for the teammates who
 * have them.
 */
@ApiStatus.Internal
public final class LanguageServerTemplateUpdate extends TemplateUpdate {

    private static final String MAPPINGS = "mappings";
    private static final String CONFIGURATION = "configuration";
    private static final String CONFIGURATION_SCHEMA = "configurationSchema";
    private static final String INITIALIZATION_OPTIONS = "initializationOptions";
    private static final String CLIENT_CONFIGURATION = "clientConfiguration";
    private static final String INSTALLER = "installer";

    private final @NotNull UserDefinedLanguageServerDefinition definition;
    private final @NotNull LanguageServerTemplate template;
    private final @NotNull UserDefinedLanguageServerStore store;

    private LanguageServerTemplateUpdate(@NotNull UserDefinedLanguageServerDefinition definition,
                                         @NotNull LanguageServerTemplate template) {
        super(template, definition.getTemplateBase(), LanguageServerTemplateBase.of(template));
        this.definition = definition;
        this.template = template;
        this.store = UserDefinedLanguageServerStore.of(definition);
    }

    /**
     * Returns the update of the given language server from the template which it was created from.
     *
     * @param definition a user-defined language server.
     * @return the update, or null for a language server created without a template, or from one which LSP4IJ doesn't
     * have, as an imported one, or one which a later LSP4IJ removed.
     */
    public static @Nullable LanguageServerTemplateUpdate of(@NotNull UserDefinedLanguageServerDefinition definition) {
        String templateId = definition.getTemplateId();
        if (StringUtils.isBlank(templateId)) {
            return null;
        }
        var template = LanguageServerTemplateManager.getInstance().findTemplateById(templateId);
        return template != null ? new LanguageServerTemplateUpdate(definition, template) : null;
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
        return LanguageServerBundle.message("language.server.compare.with.template.server", getServerName());
    }

    @Override
    public @NotNull @Nls String getNotificationTitle() {
        return LanguageServerBundle.message("template.update.notification.title.languageServer");
    }

    @Override
    public @NotNull List<TemplateValue> getValues() {
        var settings = getSettings();
        var configuration = store.getConfigurations().getLanguageServerSettings(getServerId());
        var base = definition.getTemplateBase();
        return List.of(
                new TemplateValue(MAPPINGS, LanguageServerBundle.message("template.compare.part.mappings"),
                        false, false,
                        ServerMappingSettings.toTemplateJson(settings != null ? settings.getMappings() : List.of()),
                        base != null ? ServerMappingSettings.toTemplateJson(resolved(getMappingsInThisIde(base))) : null,
                        ServerMappingSettings.toTemplateJson(resolved(ServerMappingsPanel.getMappingsOf(template)))),
                json(CONFIGURATION, "template.compare.part.configuration",
                        configuration != null ? configuration.getConfigurationContent() : null,
                        base, LanguageServerTemplateBase::getConfiguration, template.getConfiguration()),
                json(CONFIGURATION_SCHEMA, "template.compare.part.configurationSchema",
                        configuration != null ? configuration.getConfigurationSchemaContent() : null,
                        base, LanguageServerTemplateBase::getConfigurationSchema, template.getConfigurationSchema()),
                json(INITIALIZATION_OPTIONS, "template.compare.part.initializationOptions",
                        configuration != null ? configuration.getInitializationOptionsContent() : null,
                        base, LanguageServerTemplateBase::getInitializationOptions, template.getInitializationOptions()),
                json(CLIENT_CONFIGURATION, "template.compare.part.clientConfiguration",
                        definition.getClientConfigurationContent(),
                        base, LanguageServerTemplateBase::getClientConfiguration, template.getClientConfiguration()),
                json(INSTALLER, "template.compare.part.installer",
                        definition.getInstallerConfigurationContent(),
                        base, LanguageServerTemplateBase::getInstallerConfiguration, template.getInstallerConfiguration()));
    }

    /**
     * Returns a JSON value of the language server, with the paths of its path macros written as those macros for a
     * language server of the IDE, and as its folder has it for one which a project shares.
     */
    private @NotNull TemplateValue json(@NotNull String name,
                                        @NotNull @PropertyKey(resourceBundle = LanguageServerBundle.BUNDLE) String titleKey,
                                        @Nullable String server,
                                        @Nullable LanguageServerTemplateBase base,
                                        @NotNull Function<LanguageServerTemplateBase, String> baseValue,
                                        @Nullable String template) {
        return new TemplateValue(name, LanguageServerBundle.message(titleKey), true, INSTALLER.equals(name),
                nonNull(definition instanceof ProjectUserDefinedLanguageServerDefinition
                        ? server
                        : CommandUtils.collapsePathMacros(server)),
                base != null ? nonNull(baseValue.apply(base)) : null,
                nonNull(template));
    }

    /**
     * Returns the given mappings of the base or of the template as the language server has them: for one which a
     * project shares, only those which this IDE resolves, as its folder keeps the others apart (#2588); all of them
     * for a language server of the IDE.
     */
    private @NotNull List<ServerMappingSettings> resolved(@NotNull List<ServerMappingSettings> mappings) {
        return definition instanceof ProjectUserDefinedLanguageServerDefinition
                ? mappings.stream().filter(LanguageServerFolderReader::isResolvable).toList()
                : mappings;
    }

    /**
     * Returns the mappings of the given base which a language server created from its template gets in this IDE.
     */
    private static @NotNull List<ServerMappingSettings> getMappingsInThisIde(@NotNull LanguageServerTemplateBase base) {
        Map<Boolean, List<ServerMappingSettings>> byLanguage = base.getMappings().stream()
                .collect(Collectors.partitioningBy(mapping -> StringUtils.isNotBlank(mapping.getLanguage())));
        return ServerMappingsPanel.getMappingsOf(byLanguage.get(true), byLanguage.get(false));
    }

    @Override
    public @Nullable String getIgnoredTemplateVersion() {
        return definition.getIgnoredTemplateVersion();
    }

    @Override
    protected void setIgnoredTemplateVersion(@Nullable String version) {
        if (definition instanceof ProjectUserDefinedLanguageServerDefinition projectServer) {
            // In its template.json alone, which the language server takes from the write: the other files of the folder
            // stay as they are, as those of a base without base/template.json, which the folder has no base for
            if (!Objects.equals(version, projectServer.getModel().ignoredTemplateVersion())) {
                ProjectLanguageServers.getInstance(projectServer.getProject())
                        .writeIgnoredTemplateVersion(projectServer, version);
            }
            return;
        }
        definition.setIgnoredTemplateVersion(version);
        store.setIgnoredTemplateVersion(getServerId(), version);
    }

    @Override
    protected @Nullable ServerTemplateBase getCurrentBase() {
        return definition.getTemplateBase();
    }

    @Override
    protected @Nullable String getCurrentTemplateId() {
        return definition.getTemplateId();
    }

    @Override
    protected @Nullable FolderRevision getFolderRevision() {
        return definition instanceof ProjectUserDefinedLanguageServerDefinition projectServer
                ? projectServer.getRevision()
                : null;
    }

    @Override
    public @Nullable String getSharedFolder() {
        return definition instanceof ProjectUserDefinedLanguageServerDefinition projectServer
                ? StoredInRow.folderText(projectServer.getProject(), projectServer.getFolder())
                : null;
    }

    @Override
    public boolean isRegistered() {
        if (definition instanceof ProjectUserDefinedLanguageServerDefinition projectServer) {
            // In its project, which the registry without a project doesn't see
            var servers = ProjectLanguageServers.getInstanceIfCreated(projectServer.getProject());
            return servers != null && servers.getServerDefinition(getServerId()) == definition;
        }
        return LanguageServersRegistry.getInstance().getServerDefinition(getServerId()) == definition
                && getSettings() != null;
    }

    @Override
    protected void save(@NotNull Project project,
                        @NotNull Map<String, String> values,
                        @NotNull ServerTemplateBase base,
                        @Nullable FolderRevision revision) {
        var newBase = (LanguageServerTemplateBase) base;
        // Read first, as they may not be the JSON of mappings: nothing is saved then
        String mappings = values.get(MAPPINGS);
        if (definition instanceof ProjectUserDefinedLanguageServerDefinition projectServer) {
            var mappingSettings = mappings != null ? ServerMappingSettings.fromTemplateJson(mappings) : null;
            // The files of the folder, of its base and its template.json, in one write, against the revision which the
            // action took as it began; the mappings of languages and file types which this IDE doesn't have, which the
            // update doesn't show, stay as the model has them apart, for the teammates who have them
            writeFolder(projectServer, model -> {
                var updated = model.toBuilder();
                if (mappingSettings != null) {
                    updated.mappings(mappingSettings);
                }
                if (values.containsKey(CONFIGURATION)) {
                    updated.configuration(values.get(CONFIGURATION));
                }
                if (values.containsKey(CONFIGURATION_SCHEMA)) {
                    updated.configurationSchema(values.get(CONFIGURATION_SCHEMA));
                }
                if (values.containsKey(INITIALIZATION_OPTIONS)) {
                    updated.initializationOptions(values.get(INITIALIZATION_OPTIONS));
                }
                if (values.containsKey(CLIENT_CONFIGURATION)) {
                    updated.clientConfiguration(values.get(CLIENT_CONFIGURATION));
                }
                if (values.containsKey(INSTALLER)) {
                    updated.installerConfiguration(values.get(INSTALLER));
                }
                return updated.templateBase(newBase)
                        .ignoredTemplateVersion(getIgnoredVersionAfterUpdate(model.ignoredTemplateVersion(), newBase))
                        .build();
            }, revision);
            return;
        }
        var settings = Objects.requireNonNull(getSettings(), "settings of a registered language server");
        var mappingSettings = mappings != null ? ServerMappingSettings.fromTemplateJson(mappings) : settings.getMappings();

        if (mappings != null || values.containsKey(CLIENT_CONFIGURATION) || values.containsKey(INSTALLER)) {
            // As the settings page saves it, with the values which the update doesn't change as the settings have them
            LanguageServersRegistry.getInstance().updateServerDefinition(
                    new LanguageServersRegistry.UpdateServerDefinitionRequest(project,
                            definition,
                            settings.getServerName(),
                            settings.getServerUrl(),
                            settings.getCommandLine(),
                            settings.getWorkingDir(),
                            settings.getUserEnvironmentVariables(),
                            settings.isIncludeSystemEnvironmentVariables(),
                            mappingSettings,
                            values.getOrDefault(CLIENT_CONFIGURATION, settings.getClientConfigurationContent()),
                            values.getOrDefault(INSTALLER, settings.getInstallerConfigurationContent()),
                            settings.getWorkspaceFolderStrategyConfiguration(),
                            settings.getTransport()),
                    true);
        }

        if (values.containsKey(CONFIGURATION) || values.containsKey(CONFIGURATION_SCHEMA)
                || values.containsKey(INITIALIZATION_OPTIONS)) {
            // The configuration of all projects, its JSON Schema and the initialization options are stored with the
            // settings of all language servers, which keep their other fields
            var configurations = store.getConfigurations();
            var stored = configurations.getLanguageServerSettings(getServerId());
            var updated = stored != null ? stored.copy() : new LanguageServerSettings.LanguageServerDefinitionSettings();
            // An empty configuration clears it
            if (values.containsKey(CONFIGURATION)) {
                updated.setConfigurationContent(values.get(CONFIGURATION));
            }
            if (values.containsKey(CONFIGURATION_SCHEMA)) {
                updated.setConfigurationSchemaContent(values.get(CONFIGURATION_SCHEMA));
            }
            if (values.containsKey(INITIALIZATION_OPTIONS)) {
                updated.setInitializationOptionsContent(values.get(INITIALIZATION_OPTIONS));
            }
            var event = configurations.updateSettings(getServerId(), updated, false);
            if (event != null) {
                configurations.handleChanged(event);
            }
        }

        store.setTemplateBase(getServerId(), newBase);
        definition.setTemplateBase(newBase);
        setIgnoredTemplateVersion(null);
    }

    /**
     * Writes the model which the given change makes of the current one of the given language server of a project to
     * its folder, at once, against the given revision, or the one which its model was made from.
     *
     * @throws NotSavedException if the folder can't be written: nothing changes then, unless the write couldn't put
     *                           back what it changed.
     */
    private static void writeFolder(@NotNull ProjectUserDefinedLanguageServerDefinition projectServer,
                                    @NotNull UnaryOperator<ProjectLanguageServerModel> change,
                                    @Nullable FolderRevision revision) {
        ProjectLanguageServers.getInstance(projectServer.getProject()).writeFromTemplate(projectServer, change, revision);
    }

    private @Nullable UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings getSettings() {
        return store.getItemSettings(getServerId());
    }

    private static @NotNull String nonNull(@Nullable String value) {
        return Objects.requireNonNullElse(value, "");
    }
}
