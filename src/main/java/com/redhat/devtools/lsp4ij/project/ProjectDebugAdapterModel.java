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

import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateBase;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * A debug adapter as the folder of a project stores it in {@code .lsp4ij/dap/<name>/} (#2588), with one file per
 * setting: what the user defined, which the whole team shares.
 * <p>
 * It has no environment variables: those of the user's machine aren't shared, as each machine keeps its own in the
 * workspace of the project ({@link ProjectServerLocalValues}, #2815), so the folder has none, and its {@code env} is
 * ignored. Nor has it the marks of the migration of the DAP run
 * configurations of an earlier LSP4IJ, which made debug adapters of the IDE only: a debug adapter of a project is never
 * one which the migration created.
 *
 * @param id                      the id of the debug adapter, a UUID, which the project shares.
 * @param name                    the name of the debug adapter, or null for a folder without one.
 * @param templateId              the id of the template which it was created from, or null.
 * @param url                     the link to its documentation, or null.
 * @param command                 the command which starts it, for this OS, with the path macros of {@code $PROJECT_DIR$}
 *                                and {@code $USER_HOME$}, or null for none.
 * @param transport               how LSP4IJ talks to it: over its standard input and output, or over a socket which it
 *                                listens on, as its settings store it (#2563).
 * @param connectTimeout          the time to wait for it to be ready, in milliseconds, or 0 to wait for its ready pattern.
 * @param debugServerReadyPattern the pattern of its output which says that it is ready, or null.
 * @param mappings                the languages, file types and file name patterns which it debugs.
 * @param unresolvedMappings      the mappings of the folder of languages and file types which this IDE doesn't have, as
 *                                those of a plugin which isn't installed: the folder keeps them for the teammates who
 *                                have the plugin.
 * @param launchConfigurations    its debug configurations, each in a file {@code launch*.json} or {@code attach*.json}
 *                                whose name is its id, with its name in its JSON.
 * @param attachAddress           the address of an attach, or null.
 * @param attachPort              the port of an attach, or null.
 * @param attachStartServer       whether an attach starts the command, as a launch does.
 * @param installerConfiguration  installer.json, or null.
 * @param templateBase            the values of the template when the debug adapter took them, in {@code base/} (#2589),
 *                                or null; not changed once in the model.
 * @param ignoredTemplateVersion  the version of the template whose update the team ignores, or null.
 */
@ApiStatus.Internal
public record ProjectDebugAdapterModel(@NotNull String id,
                                       @Nullable String name,
                                       @Nullable String templateId,
                                       @Nullable String url,
                                       @Nullable String command,
                                       @NotNull UserDefinedTransport transport,
                                       int connectTimeout,
                                       @Nullable String debugServerReadyPattern,
                                       @NotNull List<ServerMappingSettings> mappings,
                                       @NotNull List<ServerMappingSettings> unresolvedMappings,
                                       @NotNull List<LaunchConfiguration> launchConfigurations,
                                       @Nullable String attachAddress,
                                       @Nullable String attachPort,
                                       boolean attachStartServer,
                                       @Nullable String installerConfiguration,
                                       @Nullable DAPTemplateBase templateBase,
                                       @Nullable String ignoredTemplateVersion) {

    public ProjectDebugAdapterModel {
        // A socket of any mode is one which LSP4IJ connects to, without a host, as the settings store it
        transport = UserDefinedDebugAdapterServerDefinition.toDebugAdapterTransport(transport.mode(), transport.port());
        // The settings page stores an empty field as an empty value, which the folder leaves out
        debugServerReadyPattern = blankToNull(debugServerReadyPattern);
        attachAddress = blankToNull(attachAddress);
        attachPort = blankToNull(attachPort);
        // Copies, as a mapping and a debug configuration can be changed
        mappings = mappings.stream().map(ServerMappingSettings::copy).toList();
        unresolvedMappings = unresolvedMappings.stream().map(ServerMappingSettings::copy).toList();
        launchConfigurations = launchConfigurations.stream().map(ProjectDebugAdapterModel::copy).toList();
    }

    /**
     * Returns the model of the given debug adapter of the IDE, without its environment variables, which the folder of
     * a project doesn't store. A debug adapter of a project has the command, the transport and the mappings of its
     * folder instead, with the mappings which this IDE can't resolve: not the command and the transport which an
     * installer may have set on this machine only, which the folder can't take.
     *
     * @param definition a user-defined debug adapter.
     * @return the model of the debug adapter.
     */
    public static @NotNull ProjectDebugAdapterModel of(@NotNull UserDefinedDebugAdapterServerDefinition definition) {
        // The mappings of a debug adapter of a project are those of its folder, in their order there, with those of a
        // language or a file type which this IDE doesn't have, as of a plugin which isn't installed, which the
        // definition doesn't have. Its command and its transport are those which the team shares, which the model has
        // together, rather than those of an installer on this machine
        var current = definition instanceof ProjectUserDefinedDebugAdapterServerDefinition projectAdapter
                ? projectAdapter.getModel()
                : null;
        var mappings = current != null
                ? current.mappings()
                : Stream.concat(definition.getLanguageMappings().stream(), definition.getFileTypeMappings().stream())
                .toList();
        return new ProjectDebugAdapterModel(definition.getId(), definition.getDisplayName(), definition.getTemplateId(),
                definition.getUrl(), current != null ? current.command() : definition.getCommandLine(),
                current != null ? current.transport() : definition.getTransport(),
                definition.getConnectTimeout(), definition.getDebugServerReadyPattern(), mappings,
                current != null ? current.unresolvedMappings() : List.of(),
                Objects.requireNonNullElse(definition.getLaunchConfigurations(), List.of()),
                definition.getAttachAddress(), definition.getAttachPort(), definition.isAttachStartServer(),
                definition.getInstallerConfiguration(), definition.getTemplateBase(),
                definition.getIgnoredTemplateVersion());
    }

    /**
     * Returns this model with the given id, as the folder whose id the folder of another debug adapter has already, as
     * its copy, loads under the id of its own name (G7 of #2588), until that id is written.
     *
     * @param id the id of the debug adapter.
     * @return the model with that id.
     */
    public @NotNull ProjectDebugAdapterModel withId(@NotNull String id) {
        return new ProjectDebugAdapterModel(id, name, templateId, url, command, transport, connectTimeout,
                debugServerReadyPattern, mappings, unresolvedMappings, launchConfigurations, attachAddress, attachPort,
                attachStartServer, installerConfiguration, templateBase, ignoredTemplateVersion);
    }

    /**
     * Returns this model with the paths of the project and of the user's home, which the given codec knows, written as
     * their macros in the string values of the JSON whose path macros LSP4IJ expands as it uses them: the installer and
     * the debug configurations, whose names, as the paths of the source map of CodeLLDB, LSP4IJ doesn't expand. The
     * storage of the IDE expands the path macros of the values of a debug adapter of the IDE as it loads them, as the
     * {@code $USER_HOME$} of the installer of its template: its copy in a project has them with their macros again, as
     * the template and its base have them, which a teammate resolves against their own home (#2588), as
     * {@link ProjectLanguageServerModel#withPathMacros} does for a language server. The command stays as it is, which
     * the writer of the folder writes with its macros.
     *
     * @param codec the codec of the paths of the project.
     * @return the model with the path macros.
     */
    public @NotNull ProjectDebugAdapterModel withPathMacros(@NotNull ProjectServerPathCodec codec) {
        return toBuilder()
                .installerConfiguration(installerConfiguration != null
                        ? codec.collapseJsonValues(installerConfiguration)
                        : null)
                .launchConfigurations(launchConfigurations.stream()
                        .map(configuration -> {
                            String content = configuration.getContent();
                            return new LaunchConfiguration(configuration.getId(), configuration.getName(),
                                    content != null ? codec.collapseJsonValues(content) : null,
                                    configuration.getType());
                        })
                        .toList())
                .build();
    }

    public @NotNull Builder toBuilder() {
        return new Builder(this);
    }

    private static @NotNull LaunchConfiguration copy(@NotNull LaunchConfiguration configuration) {
        return new LaunchConfiguration(configuration.getId(), configuration.getName(), configuration.getContent(),
                configuration.getType());
    }

    private static @Nullable String blankToNull(@Nullable String value) {
        return StringUtils.isBlank(value) ? null : value;
    }

    /**
     * Builds a model which differs from another in some values, as one which the settings of the debug adapter change.
     */
    public static final class Builder {
        private final String id;
        private String name;
        private final String templateId;
        private String url;
        private String command;
        private UserDefinedTransport transport;
        private int connectTimeout;
        private String debugServerReadyPattern;
        private List<ServerMappingSettings> mappings;
        private final List<ServerMappingSettings> unresolvedMappings;
        private List<LaunchConfiguration> launchConfigurations;
        private String attachAddress;
        private String attachPort;
        private boolean attachStartServer;
        private String installerConfiguration;
        private DAPTemplateBase templateBase;
        private String ignoredTemplateVersion;

        private Builder(@NotNull ProjectDebugAdapterModel model) {
            id = model.id;
            name = model.name;
            templateId = model.templateId;
            url = model.url;
            command = model.command;
            transport = model.transport;
            connectTimeout = model.connectTimeout;
            debugServerReadyPattern = model.debugServerReadyPattern;
            mappings = model.mappings;
            unresolvedMappings = model.unresolvedMappings;
            launchConfigurations = model.launchConfigurations;
            attachAddress = model.attachAddress;
            attachPort = model.attachPort;
            attachStartServer = model.attachStartServer;
            installerConfiguration = model.installerConfiguration;
            templateBase = model.templateBase;
            ignoredTemplateVersion = model.ignoredTemplateVersion;
        }

        public @NotNull Builder name(@Nullable String name) {
            this.name = name;
            return this;
        }

        public @NotNull Builder url(@Nullable String url) {
            this.url = url;
            return this;
        }

        public @NotNull Builder command(@Nullable String command) {
            this.command = command;
            return this;
        }

        public @NotNull Builder transport(@NotNull UserDefinedTransport transport) {
            this.transport = transport;
            return this;
        }

        public @NotNull Builder connectTimeout(int connectTimeout) {
            this.connectTimeout = connectTimeout;
            return this;
        }

        public @NotNull Builder debugServerReadyPattern(@Nullable String debugServerReadyPattern) {
            this.debugServerReadyPattern = debugServerReadyPattern;
            return this;
        }

        public @NotNull Builder attachAddress(@Nullable String attachAddress) {
            this.attachAddress = attachAddress;
            return this;
        }

        public @NotNull Builder attachPort(@Nullable String attachPort) {
            this.attachPort = attachPort;
            return this;
        }

        public @NotNull Builder attachStartServer(boolean attachStartServer) {
            this.attachStartServer = attachStartServer;
            return this;
        }

        public @NotNull Builder installerConfiguration(@Nullable String installerConfiguration) {
            this.installerConfiguration = installerConfiguration;
            return this;
        }

        public @NotNull Builder mappings(@NotNull List<ServerMappingSettings> mappings) {
            this.mappings = mappings;
            return this;
        }

        public @NotNull Builder launchConfigurations(@NotNull List<LaunchConfiguration> launchConfigurations) {
            this.launchConfigurations = launchConfigurations;
            return this;
        }

        public @NotNull Builder templateBase(@Nullable DAPTemplateBase templateBase) {
            this.templateBase = templateBase;
            return this;
        }

        public @NotNull Builder ignoredTemplateVersion(@Nullable String ignoredTemplateVersion) {
            this.ignoredTemplateVersion = ignoredTemplateVersion;
            return this;
        }

        public @NotNull ProjectDebugAdapterModel build() {
            return new ProjectDebugAdapterModel(id, name, templateId, url, command, transport, connectTimeout,
                    debugServerReadyPattern, mappings, unresolvedMappings, launchConfigurations, attachAddress,
                    attachPort, attachStartServer, installerConfiguration, templateBase, ignoredTemplateVersion);
        }
    }
}
