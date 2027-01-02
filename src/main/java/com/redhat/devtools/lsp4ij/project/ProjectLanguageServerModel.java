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
package com.redhat.devtools.lsp4ij.project;

import com.intellij.openapi.fileTypes.FileNameMatcher;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateBase;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import com.redhat.devtools.lsp4ij.server.definition.launching.TransportSupport;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedInput;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * A language server as the folder of a project stores it in {@code .lsp4ij/lsp/<name>/} (#2588), with one file per
 * setting: what the user defined, which the whole team shares.
 * <p>
 * It has no environment variables: those of the user's machine aren't shared, as each machine keeps its own in the
 * workspace of the project ({@link ProjectServerLocalValues}, #2815), so the folder has none, and its {@code env} is
 * ignored. The values of the inputs of the command and whether the installer ran are the machine's own too, and the
 * debug and trace preferences the user's own: they aren't in the folder either.
 *
 * @param id                                   the id of the language server, a UUID, which the project shares.
 * @param name                                 the name of the language server, or null for a folder without one.
 * @param templateId                           the id of the template which it was created from, or null.
 * @param url                                  the link to its documentation, or null.
 * @param command                              the command which starts it, for this OS, with the path macros of
 *                                             {@code $PROJECT_DIR$} and {@code $USER_HOME$}, or null if LSP4IJ doesn't
 *                                             start it.
 * @param workingDir                           its working directory, or null.
 * @param transport                            how LSP4IJ talks to it.
 * @param supportedTransports                  the transports which it supports, empty if the template doesn't say.
 * @param inputs                               the inputs of the command, without their values.
 * @param mappings                             the languages, file types and file name patterns which it serves.
 * @param unresolvedMappings                   the mappings of the folder of languages and file types which this IDE
 *                                             doesn't have, as those of a plugin which isn't installed: the folder
 *                                             keeps them for the teammates who have the plugin.
 * @param expandConfiguration                  whether the configuration is expanded.
 * @param configuration                        settings.json, the configuration.
 * @param configurationSchema                  settings.schema.json, the JSON Schema of the configuration, or null.
 * @param initializationOptions                initializationOptions.json.
 * @param experimental                         experimental.json, the experimental client capabilities.
 * @param clientConfiguration                  clientSettings.json, the configuration of the client.
 * @param installerConfiguration               installer.json, or null.
 * @param workspaceFolderStrategyConfiguration workspaceFolderSettings.json, or null.
 * @param templateBase                         the values of the template when the language server took them, in
 *                                             {@code base/} (#2589), or null; not changed once in the model.
 * @param ignoredTemplateVersion               the version of the template whose update the team ignores, or null.
 * @param icon                                 icon.svg, the icon of the language server, or null for the default one.
 */
@ApiStatus.Internal
public record ProjectLanguageServerModel(@NotNull String id,
                                         @Nullable String name,
                                         @Nullable String templateId,
                                         @Nullable String url,
                                         @Nullable String command,
                                         @Nullable String workingDir,
                                         @NotNull UserDefinedTransport transport,
                                         @NotNull List<TransportSupport> supportedTransports,
                                         @NotNull List<UserDefinedInput> inputs,
                                         @NotNull List<ServerMappingSettings> mappings,
                                         @NotNull List<ServerMappingSettings> unresolvedMappings,
                                         boolean expandConfiguration,
                                         @Nullable String configuration,
                                         @Nullable String configurationSchema,
                                         @Nullable String initializationOptions,
                                         @Nullable String experimental,
                                         @Nullable String clientConfiguration,
                                         @Nullable String installerConfiguration,
                                         @Nullable String workspaceFolderStrategyConfiguration,
                                         @Nullable LanguageServerTemplateBase templateBase,
                                         @Nullable String ignoredTemplateVersion,
                                         @Nullable String icon) {

    public ProjectLanguageServerModel {
        icon = icon == null || icon.isBlank() ? null : icon;
        supportedTransports = List.copyOf(supportedTransports);
        inputs = List.copyOf(inputs);
        // Copies, as a mapping can be changed
        mappings = mappings.stream().map(ServerMappingSettings::copy).toList();
        unresolvedMappings = unresolvedMappings.stream().map(ServerMappingSettings::copy).toList();
    }

    /**
     * Returns the model of the given language server of the IDE, with its default configurations and the transports of
     * its template, as the export of LSP4IJ 0.31.0 wrote them, and its mappings in the order of the definition. A
     * language server of a project has the command, the transport, the configurations and the mappings of its folder
     * instead, with the mappings which this IDE can't resolve: not the command and the transport which an installer may
     * have set on this machine only, which the folder can't take.
     *
     * @param definition a user-defined language server.
     * @return the model of the language server.
     */
    public static @NotNull ProjectLanguageServerModel of(@NotNull UserDefinedLanguageServerDefinition definition) {
        // The configurations of a language server of a project are those of its folder now, which its writes changed
        // since the defaults of the definition took those which it had when it was registered, and so are its
        // mappings, with those of a language or a file type which this IDE doesn't have, as of a plugin which isn't
        // installed, which the definition doesn't have. Its command and its transport are those which the team shares,
        // which the model has together, rather than those of an installer on this machine
        var current = definition instanceof ProjectUserDefinedLanguageServerDefinition projectServer
                ? projectServer.getModel()
                : null;
        List<ServerMappingSettings> mappings = new ArrayList<>();
        if (current != null) {
            mappings.addAll(current.mappings());
        } else {
            for (var language : definition.getLanguageMappings().entrySet()) {
                mappings.add(ServerMappingSettings.createLanguageMappingSettings(language.getKey().getID(),
                        language.getValue()));
            }
            for (var fileType : definition.getFileTypeMappings().entrySet()) {
                mappings.add(ServerMappingSettings.createFileTypeMappingSettings(fileType.getKey().getName(),
                        fileType.getValue()));
            }
            for (var patterns : definition.getFilenameMatcherMappings()) {
                mappings.add(ServerMappingSettings.createFileNamePatternsMappingSettings(
                        patterns.getFirst().stream().map(FileNameMatcher::getPresentableString).toList(),
                        patterns.getSecond()));
            }
        }
        // A language server keeps only its own transport: the others are those of its template, as its settings show
        String templateId = definition.getTemplateId();
        var template = templateId != null ? LanguageServerTemplateManager.getInstance().findTemplateById(templateId) : null;
        return new ProjectLanguageServerModel(definition.getId(), definition.getDisplayName(), templateId,
                definition.getUrl(), current != null ? current.command() : definition.getCommandLine(),
                definition.getWorkingDir(), current != null ? current.transport() : definition.getTransport(),
                template != null ? template.getSupportedTransports() : List.of(), definition.getInputs(), mappings,
                current != null ? current.unresolvedMappings() : List.of(),
                current != null ? current.expandConfiguration() : definition.isDefaultExpandConfiguration(),
                current != null ? current.configuration() : definition.getDefaultConfigurationContent(),
                current != null ? current.configurationSchema() : definition.getDefaultConfigurationSchemaContent(),
                current != null ? current.initializationOptions() : definition.getDefaultInitializationOptionsContent(),
                current != null ? current.experimental() : definition.getDefaultExperimentalContent(),
                definition.getClientConfigurationContent(), definition.getInstallerConfigurationContent(),
                definition.getWorkspaceFolderStrategyConfiguration(), definition.getTemplateBase(),
                definition.getIgnoredTemplateVersion(), definition.getCustomIcon());
    }

    /**
     * Returns this model with the given id, as the folder whose id the folder of another language server has already,
     * as its copy, loads under the id of its own name (G7 of #2588), until that id is written.
     *
     * @param id the id of the language server.
     * @return the model with that id.
     */
    public @NotNull ProjectLanguageServerModel withId(@NotNull String id) {
        return new ProjectLanguageServerModel(id, name, templateId, url, command, workingDir, transport,
                supportedTransports, inputs, mappings, unresolvedMappings, expandConfiguration, configuration,
                configurationSchema, initializationOptions, experimental, clientConfiguration, installerConfiguration,
                workspaceFolderStrategyConfiguration, templateBase, ignoredTemplateVersion, icon);
    }

    /**
     * Returns this model with the paths of the project and of the user's home, which the given codec knows, written as
     * their macros in the strings of the JSON values whose path macros LSP4IJ expands as it uses them: the
     * configuration, the initialization options and the experimental capabilities, whose whole text LSP4IJ expands,
     * and the values of the installer, which its tasks expand. The storage of the IDE expands the path macros of the
     * values of a language server of the IDE as it loads them, as the {@code $USER_HOME$} of its template: its copy in
     * a project has them with their macros again, as the template and its base have them, which a teammate resolves
     * against their own home (#2588). The client settings, the JSON Schema of the configuration and the workspace
     * folder settings, which LSP4IJ reads as they are, stay as they are, and so do the command and the working
     * directory, which the writer of the folder writes with their macros.
     *
     * @param codec the codec of the paths of the project.
     * @return the model with the path macros.
     */
    public @NotNull ProjectLanguageServerModel withPathMacros(@NotNull ProjectServerPathCodec codec) {
        return toBuilder()
                .configuration(collapse(codec::collapseJson, configuration))
                .initializationOptions(collapse(codec::collapseJson, initializationOptions))
                .experimental(collapse(codec::collapseJson, experimental))
                .installerConfiguration(collapse(codec::collapseJsonValues, installerConfiguration))
                .build();
    }

    private static @Nullable String collapse(@NotNull UnaryOperator<String> collapse, @Nullable String json) {
        return json != null ? collapse.apply(json) : null;
    }

    public @NotNull Builder toBuilder() {
        return new Builder(this);
    }

    /**
     * Builds a model which differs from another in some values, as one which the settings of the language server
     * change.
     */
    public static final class Builder {
        private final String id;
        private String name;
        private final String templateId;
        private String url;
        private String command;
        private String workingDir;
        private UserDefinedTransport transport;
        private List<TransportSupport> supportedTransports;
        private List<UserDefinedInput> inputs;
        private List<ServerMappingSettings> mappings;
        private final List<ServerMappingSettings> unresolvedMappings;
        private boolean expandConfiguration;
        private String configuration;
        private String configurationSchema;
        private String initializationOptions;
        private String experimental;
        private String clientConfiguration;
        private String installerConfiguration;
        private String workspaceFolderStrategyConfiguration;
        private LanguageServerTemplateBase templateBase;
        private String ignoredTemplateVersion;
        private String icon;

        private Builder(@NotNull ProjectLanguageServerModel model) {
            id = model.id;
            name = model.name;
            templateId = model.templateId;
            url = model.url;
            command = model.command;
            workingDir = model.workingDir;
            transport = model.transport;
            supportedTransports = model.supportedTransports;
            inputs = model.inputs;
            mappings = model.mappings;
            unresolvedMappings = model.unresolvedMappings;
            expandConfiguration = model.expandConfiguration;
            configuration = model.configuration;
            configurationSchema = model.configurationSchema;
            initializationOptions = model.initializationOptions;
            experimental = model.experimental;
            clientConfiguration = model.clientConfiguration;
            installerConfiguration = model.installerConfiguration;
            workspaceFolderStrategyConfiguration = model.workspaceFolderStrategyConfiguration;
            templateBase = model.templateBase;
            ignoredTemplateVersion = model.ignoredTemplateVersion;
            icon = model.icon;
        }

        public @NotNull Builder name(@Nullable String name) {
            this.name = name;
            return this;
        }

        public @NotNull Builder url(@Nullable String url) {
            this.url = url;
            return this;
        }

        public @NotNull Builder icon(@Nullable String icon) {
            this.icon = icon;
            return this;
        }

        public @NotNull Builder command(@Nullable String command) {
            this.command = command;
            return this;
        }

        public @NotNull Builder workingDir(@Nullable String workingDir) {
            this.workingDir = workingDir;
            return this;
        }

        public @NotNull Builder transport(@NotNull UserDefinedTransport transport) {
            this.transport = transport;
            return this;
        }

        public @NotNull Builder supportedTransports(@NotNull List<TransportSupport> supportedTransports) {
            this.supportedTransports = supportedTransports;
            return this;
        }

        public @NotNull Builder inputs(@NotNull List<UserDefinedInput> inputs) {
            this.inputs = inputs;
            return this;
        }

        public @NotNull Builder mappings(@NotNull List<ServerMappingSettings> mappings) {
            this.mappings = mappings;
            return this;
        }

        public @NotNull Builder configuration(@Nullable String configuration) {
            this.configuration = configuration;
            return this;
        }

        public @NotNull Builder expandConfiguration(boolean expandConfiguration) {
            this.expandConfiguration = expandConfiguration;
            return this;
        }

        public @NotNull Builder configurationSchema(@Nullable String configurationSchema) {
            this.configurationSchema = configurationSchema;
            return this;
        }

        public @NotNull Builder initializationOptions(@Nullable String initializationOptions) {
            this.initializationOptions = initializationOptions;
            return this;
        }

        public @NotNull Builder experimental(@Nullable String experimental) {
            this.experimental = experimental;
            return this;
        }

        public @NotNull Builder clientConfiguration(@Nullable String clientConfiguration) {
            this.clientConfiguration = clientConfiguration;
            return this;
        }

        public @NotNull Builder installerConfiguration(@Nullable String installerConfiguration) {
            this.installerConfiguration = installerConfiguration;
            return this;
        }

        public @NotNull Builder workspaceFolderStrategyConfiguration(@Nullable String workspaceFolderStrategyConfiguration) {
            this.workspaceFolderStrategyConfiguration = workspaceFolderStrategyConfiguration;
            return this;
        }

        public @NotNull Builder templateBase(@Nullable LanguageServerTemplateBase templateBase) {
            this.templateBase = templateBase;
            return this;
        }

        public @NotNull Builder ignoredTemplateVersion(@Nullable String ignoredTemplateVersion) {
            this.ignoredTemplateVersion = ignoredTemplateVersion;
            return this;
        }

        public @NotNull ProjectLanguageServerModel build() {
            return new ProjectLanguageServerModel(id, name, templateId, url, command, workingDir, transport,
                    supportedTransports, inputs, mappings, unresolvedMappings, expandConfiguration, configuration,
                    configurationSchema, initializationOptions, experimental, clientConfiguration, installerConfiguration,
                    workspaceFolderStrategyConfiguration, templateBase, ignoredTemplateVersion, icon);
        }
    }
}
