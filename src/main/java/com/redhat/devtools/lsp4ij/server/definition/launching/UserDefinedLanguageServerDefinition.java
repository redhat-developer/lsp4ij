/*******************************************************************************
 * Copyright (c) 2024 Red Hat Inc. and others.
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
package com.redhat.devtools.lsp4ij.server.definition.launching;

import com.google.gson.JsonParseException;
import com.google.gson.annotations.SerializedName;
import com.intellij.openapi.diagnostic.ControlFlowException;
import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.JSONUtils;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.client.LanguageClientImpl;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.installation.CommandLineUpdater;
import com.redhat.devtools.lsp4ij.installation.ServerInstaller;
import com.redhat.devtools.lsp4ij.installation.ServerStarter;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerManager;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateBase;
import com.redhat.devtools.lsp4ij.server.SocketStreamConnectionProvider;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import com.redhat.devtools.lsp4ij.server.definition.ClientConfigurableLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.contributors.LanguageServerSettingsContributor;
import com.redhat.devtools.lsp4ij.settings.contributors.ServerConfigurationContributor;
import com.redhat.devtools.lsp4ij.settings.contributors.ServerExperimentalContributor;
import com.redhat.devtools.lsp4ij.settings.contributors.ServerInitializationOptionsContributor;
import com.redhat.devtools.lsp4ij.ui.ServerIcons;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.eclipse.lsp4j.services.LanguageServer;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.Icon;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;

import static com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils.createCommandLine;
import static com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils.resolveCommandLine;
import static com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils.resolveInputs;

/**
 * {@link com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition} implementation to start a
 * language server with a process command defined by the user.
 */
public class UserDefinedLanguageServerDefinition extends LanguageServerDefinition implements ClientConfigurableLanguageServerDefinition, CommandLineUpdater,
        ServerConfigurationContributor, ServerExperimentalContributor, ServerInitializationOptionsContributor {

    private static final Logger LOGGER = LoggerFactory.getLogger(UserDefinedLanguageServerDefinition.class);

    /**
     * The root of the language server in its command and its working directory: with {@code serverInstances}, the
     * root of each instance, and otherwise the project's directory, as {@code $PROJECT_DIR$}. A root in an archive is
     * the project's directory too. A language server without a configured working directory runs in its root.
     */
    public static final @NotNull String INSTANCE_ROOT_MACRO = "${instanceRoot}";
    private final String templateId;
    // The values of the template which the language server was created from, which its settings store (#2604)
    private @Nullable LanguageServerTemplateBase templateBase;
    // The version of its template which the user chose to ignore, which its settings store (#2589)
    private @Nullable String ignoredTemplateVersion;
    @SerializedName("displayName")
    private String name;
    private String url;
    // The icon which the user gave, the text of an SVG image, which is loaded once it is asked for (#3081)
    private volatile @NotNull CustomIcon customIcon = CustomIcon.NONE;
    private String commandLine;
    private String workingDir;
    private Map<String, String> userEnvironmentVariables;
    private boolean includeSystemEnvironmentVariables;

    private final String defaultConfigurationContent;
    private final boolean defaultExpandConfiguration;
    private final String defaultConfigurationSchemaContent;
    private final String defaultInitializationOptionsContent;
    private final String defaultExperimentalContent;

    private String clientConfigurationContent;
    private ClientConfigurationSettings clientConfiguration;
    private final Object serverInstallerDescriptorLock = new Object();
    private @Nullable ServerInstallerDescriptor serverInstallerDescriptor;
    private @Nullable String serverInstallerDescriptorError;
    private boolean serverInstallerDescriptorLoaded;
    // The modification count of the factories of installer tasks at the last load of the installer
    private long serverInstallerDescriptorFactories;
    private String installerConfigurationContent;
    private String workspaceFolderStrategyConfiguration;
    private @NotNull UserDefinedTransport transport = UserDefinedTransport.STDIO;
    // The inputs of the command, which the user or the installer fills in (#2368). Each is replaced as a whole, as the
    // installer sets a value while the language server may start
    private volatile @NotNull List<UserDefinedInput> inputs = List.of();
    private volatile @NotNull Map<String, String> inputValues = Map.of();

    public UserDefinedLanguageServerDefinition(@NotNull String id,
                                               @Nullable String templateId,
                                               @NotNull String name,
                                               @Nullable String url,
                                               @Nullable String description,
                                               @NotNull String commandLine,
                                               @Nullable String workingDir,
                                               @NotNull Map<String, String> userEnvironmentVariables,
                                               boolean includeSystemEnvironmentVariables,
                                               @Nullable String defaultConfigurationContent,
                                               boolean defaultExpandConfiguration,
                                               @Nullable String defaultConfigurationSchemaContent,
                                               @Nullable String defaultInitializationOptionsContent,
                                               @Nullable String defaultExperimentalContent,
                                               @Nullable String clientConfigurationContent,
                                               @Nullable String installerConfigurationContent,
                                               @Nullable String workspaceFolderStrategyConfiguration) {
        super(id, name, description, true, null, false);
        this.name = name;
        this.url = url;
        this.templateId = templateId;
        this.commandLine = commandLine;
        this.workingDir = workingDir;
        this.userEnvironmentVariables = userEnvironmentVariables;
        this.includeSystemEnvironmentVariables = includeSystemEnvironmentVariables;
        this.defaultConfigurationContent = defaultConfigurationContent;
        this.defaultConfigurationSchemaContent = defaultConfigurationSchemaContent;
        this.defaultExpandConfiguration = defaultExpandConfiguration;
        this.defaultInitializationOptionsContent = defaultInitializationOptionsContent;
        this.defaultExperimentalContent = defaultExperimentalContent;
        this.clientConfigurationContent = clientConfigurationContent;
        this.installerConfigurationContent = installerConfigurationContent;
        this.workspaceFolderStrategyConfiguration = workspaceFolderStrategyConfiguration;
    }

    // Backward-compatible signature for clients calling without client configuration content
    public UserDefinedLanguageServerDefinition(@NotNull String id,
                                               @NotNull String name,
                                               @Nullable String description,
                                               @NotNull String commandLine,
                                               @NotNull Map<String, String> userEnvironmentVariables,
                                               boolean includeSystemEnvironmentVariables,
                                               @Nullable String defaultConfigurationContent,
                                               @Nullable String defaultInitializationOptionsContent) {
        this(id,
                null,
                name,
                null,
                description,
                commandLine,
                null,
                userEnvironmentVariables,
                includeSystemEnvironmentVariables,
                defaultConfigurationContent,
                false,
                null,
                defaultInitializationOptionsContent,
                null,
                null,
                null,
                null);
    }

    @Override
    public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
        // The one language server of the project has the project's directory as root
        return createConnectionProvider(project, project.getBasePath(), getCommandLineAndTransport());
    }

    @Override
    public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project,
                                                                      @NotNull WorkspaceFolder instanceRoot) {
        var root = LSPIJUtils.findResourceFor(instanceRoot.getUri());
        String directory = root != null && root.isInLocalFileSystem() ? root.getPath() : null;
        // A root in an archive is no directory to run in or to name: the project's directory stands for it
        return createConnectionProvider(project, directory != null ? directory : project.getBasePath(),
                getCommandLineAndTransport());
    }

    /**
     * Returns the command and the transport with which this language server starts, read once for its start, which
     * takes both from the same moment: those of the settings, as they are.
     *
     * @return the command and the transport of this language server.
     */
    @ApiStatus.Internal
    protected @NotNull CommandLineAndTransport getCommandLineAndTransport() {
        return new CommandLineAndTransport(commandLine, transport);
    }

    /**
     * Creates the connection provider of the language server with the given root. Without a configured working
     * directory, the language server runs in its root, so that it gets the environment of that directory, as with mise
     * or direnv: the root of its instance, or the project's directory. A root which is no directory on disk gives none,
     * as before, so that the language server still starts.
     *
     * @param project the project.
     * @param root    the root of the language server, as {@link #INSTANCE_ROOT_MACRO}, or null if it has none, as the
     *                default project.
     * @param launch  the command of the language server, and how LSP4IJ talks to it, read together.
     * @return the connection provider.
     */
    private @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project,
                                                                       @Nullable String root,
                                                                       @NotNull CommandLineAndTransport launch) {
        String commandLine = launch.commandLine();
        UserDefinedTransport transport = launch.transport();
        String resolvedWorkingDir = workingDir != null && !workingDir.isBlank()
                ? resolve(workingDir, project, root)
                : existingDirectory(root);
        // The inputs first, so that a value can have macros, and before the connection, so that a language server
        // whose required input is empty isn't started, and says which input it is. A language server which runs
        // already doesn't use its command
        String command = transport.startsLanguageServer() ? resolveInputs(commandLine, inputs, inputValues) : commandLine;
        // Read once, as the command: the start check of the installer, which runs before the start, and the start get
        // the same environment, also when the settings of the language server change meanwhile (#2627)
        Map<String, String> environmentVariables = userEnvironmentVariables != null
                ? Collections.unmodifiableMap(new LinkedHashMap<>(userEnvironmentVariables))
                : Map.of();
        boolean includeSystemEnvironment = includeSystemEnvironmentVariables;
        return switch (transport.mode()) {
            case STDIO -> new UserDefinedStreamConnectionProvider(resolve(command, project, root),
                    resolvedWorkingDir,
                    environmentVariables,
                    includeSystemEnvironment,
                    this,
                    project);
            case ATTACH -> new UserDefinedSocketStreamConnectionProvider(SocketStreamConnectionProvider.Direction.CONNECT,
                    // Without a host, both loopback addresses
                    transport.host() != null && !transport.host().isBlank() ? transport.host() : null,
                    transport.port(),
                    null,
                    this,
                    project);
            case START_AND_CONNECT, START_AND_ACCEPT -> new UserDefinedSocketStreamConnectionProvider(
                    transport.mode() == UserDefinedTransport.Mode.START_AND_CONNECT
                            ? SocketStreamConnectionProvider.Direction.CONNECT
                            : SocketStreamConnectionProvider.Direction.ACCEPT,
                    null,
                    transport.port(),
                    // The command line takes the port, which LSP4IJ may only choose when it starts the language server
                    port -> createCommandLine(resolve(UserDefinedTransport.withPort(command, port), project, root),
                            resolvedWorkingDir,
                            environmentVariables,
                            includeSystemEnvironment),
                    this,
                    project);
        };
    }

    /**
     * Returns the given directory if it exists, and null otherwise, as for a project whose directory isn't on disk.
     *
     * @param directory the directory, or null.
     * @return the directory if it exists, and null otherwise.
     */
    private static @Nullable String existingDirectory(@Nullable String directory) {
        if (directory == null) {
            return null;
        }
        try {
            return Files.isDirectory(Path.of(directory)) ? directory : null;
        } catch (InvalidPathException e) {
            return null;
        }
    }

    /**
     * Expands the macros of the command or the working directory, then sets the root for {@link #INSTANCE_ROOT_MACRO}:
     * after the macros, so that a root whose path has a {@code $} isn't taken for one.
     *
     * @param text    the command or the working directory.
     * @param project the project.
     * @param root    the root of the language server, or null if it has none.
     * @return the text with its macros resolved.
     */
    static @NotNull String resolve(@NotNull String text, @NotNull Project project, @Nullable String root) {
        String resolved = resolveCommandLine(text, project);
        return root != null ? resolved.replace(INSTANCE_ROOT_MACRO, root) : resolved;
    }

    /**
     * Returns how LSP4IJ talks to the language server: over the standard input and output of its process, or over a
     * socket.
     *
     * @return how LSP4IJ talks to the language server.
     */
    public @NotNull UserDefinedTransport getTransport() {
        return transport;
    }

    /**
     * Sets how LSP4IJ talks to the language server.
     *
     * @param transport how LSP4IJ talks to the language server.
     */
    public void setTransport(@NotNull UserDefinedTransport transport) {
        this.transport = transport;
    }

    @Override
    public @NotNull LanguageClientImpl createLanguageClient(@NotNull Project project) {
        return new UserDefinedLanguageClient(this, project);
    }

    @Override
    public @NotNull Class<? extends LanguageServer> getServerInterface() {
        return UserDefinedLanguageServer.class;
    }

    @Override
    public @NotNull LSPClientFeatures createClientFeatures() {
        return new UserDefinedClientFeatures();
    }

    /**
     * Returns the template id which has been used to create the language server definition and null otherwise.
     *
     * @return the template id which has been used to create the language server definition and null otherwise.
     */
    @Nullable
    public String getTemplateId() {
        return templateId;
    }

    /**
     * Returns the values of the template which the language server was created from, as the template had them then,
     * and the version of the template, which a later update from the template needs (#2604).
     *
     * @return the base of the language server, or null if it was created without a template, or by an LSP4IJ before
     * 0.31.0.
     */
    public @Nullable LanguageServerTemplateBase getTemplateBase() {
        return templateBase;
    }

    /**
     * Sets the values of the template which the language server is created from ({@link #getTemplateBase()}).
     *
     * @param templateBase the base of the language server, or null if it is created without a template.
     */
    public void setTemplateBase(@Nullable LanguageServerTemplateBase templateBase) {
        this.templateBase = templateBase;
    }

    /**
     * Returns the version of its template which the user chose to ignore for the language server: no update from the template is
     * offered until the template changes again (#2589).
     *
     * @return the ignored version of the template, or null.
     */
    public @Nullable String getIgnoredTemplateVersion() {
        return ignoredTemplateVersion;
    }

    public void setIgnoredTemplateVersion(@Nullable String ignoredTemplateVersion) {
        this.ignoredTemplateVersion = ignoredTemplateVersion;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    /**
     * Returns the icon of the language server: the one which the user gave it, or the default one if they gave none,
     * or one which can't be shown.
     *
     * @return the icon of the language server.
     */
    @Override
    public Icon getIcon() {
        Icon icon = customIcon.get();
        return icon != null ? icon : super.getIcon();
    }

    /**
     * Returns the icon which the user gave the language server, as its settings store it.
     *
     * @return the text of an SVG image, or null for the default icon.
     */
    @ApiStatus.Internal
    public @Nullable String getCustomIcon() {
        return customIcon.text;
    }

    /**
     * Sets the icon which the user gave the language server.
     *
     * @param icon the text of an SVG image, or null for the default icon.
     */
    @ApiStatus.Internal
    public void setCustomIcon(@Nullable String icon) {
        String text = StringUtils.isBlank(icon) ? null : icon;
        if (!Objects.equals(text, customIcon.text)) {
            customIcon = text != null ? new CustomIcon(text) : CustomIcon.NONE;
        }
    }

    /**
     * The icon which the user gave, which is loaded once, when a view shows it first.
     */
    private static final class CustomIcon {

        private static final CustomIcon NONE = new CustomIcon(null);

        private final @Nullable String text;
        private @Nullable Icon icon;
        private boolean loaded;

        private CustomIcon(@Nullable String text) {
            this.text = text;
        }

        private synchronized @Nullable Icon get() {
            if (!loaded) {
                icon = ServerIcons.toIcon(text);
                loaded = true;
            }
            return icon;
        }
    }

    @Override
    public String getCommandLine() {
        return commandLine;
    }

    @Override
    public void setCommandLine(String commandLine) {
        this.commandLine = commandLine;
    }

    /**
     * Sets the value of an input of the command, if the language server has an input of that id. An empty value
     * empties the input.
     *
     * @param id    the id of the input.
     * @param value the value of the input.
     * @return true if the input is set, and false if the language server has no input of that id.
     */
    @Override
    public synchronized boolean setInput(@NotNull String id, @NotNull String value) {
        if (inputs.stream().noneMatch(input -> input.id().equals(id))) {
            return false;
        }
        var values = new HashMap<>(inputValues);
        if (CommandUtils.isEmptyInputValue(value)) {
            values.remove(id);
        } else {
            values.put(id, value);
        }
        this.inputValues = Map.copyOf(values);
        return true;
    }

    /**
     * Returns how LSP4IJ starts the language server, with the command line, working directory, environment and
     * transport it has when the {@code initialize} task of its installer runs. A language server which runs already,
     * which LSP4IJ attaches to, is neither started nor ended by the task.
     *
     * @return how LSP4IJ starts the language server.
     */
    @Override
    public @NotNull ServerStarter getServerStarter() {
        return new ServerStarter(getId(), ServerStarter.Protocol.LSP, project -> {
            // Read once, so that the check and the connection have the same transport, also while the settings change it
            var launch = getCommandLineAndTransport();
            return launch.transport().startsLanguageServer()
                    ? createConnectionProvider(project, project.getBasePath(), launch)
                    : null;
        });
    }

    /**
     * Returns the inputs of the command, as the template of the language server declares them, which the command takes
     * as {@code ${input:id}}.
     *
     * @return the inputs of the command, empty if it has none.
     */
    public @NotNull List<UserDefinedInput> getInputs() {
        return inputs;
    }

    /**
     * Sets the inputs of the command.
     *
     * @param inputs the inputs of the command.
     */
    public void setInputs(@NotNull List<UserDefinedInput> inputs) {
        this.inputs = List.copyOf(inputs);
    }

    /**
     * Returns the values of the inputs of the command, by their id, which the language server starts with. An input
     * without a value is empty.
     *
     * @return the values of the inputs, by their id.
     */
    public @NotNull Map<String, String> getInputValues() {
        return inputValues;
    }

    /**
     * Sets the values of the inputs of the command, by their id.
     *
     * @param inputValues the values of the inputs, by their id.
     */
    public synchronized void setInputValues(@NotNull Map<String, String> inputValues) {
        this.inputValues = Map.copyOf(inputValues);
    }

    public String getWorkingDir() {
        return workingDir;
    }

    public void setWorkingDir(String workingDir) {
        this.workingDir = workingDir;
    }

    public Map<String, String> getUserEnvironmentVariables() {
        return userEnvironmentVariables;
    }

    public void setUserEnvironmentVariables(Map<String, String> userEnvironmentVariables) {
        this.userEnvironmentVariables = userEnvironmentVariables;
    }

    public boolean isIncludeSystemEnvironmentVariables() {
        return includeSystemEnvironmentVariables;
    }

    public void setIncludeSystemEnvironmentVariables(boolean includeSystemEnvironmentVariables) {
        this.includeSystemEnvironmentVariables = includeSystemEnvironmentVariables;
    }

    @Override
    public String getDefaultConfigurationContent() {
        return defaultConfigurationContent;
    }

    @Override
    public boolean isDefaultExpandConfiguration() {
        return defaultExpandConfiguration;
    }

    @Override
    public String getDefaultConfigurationSchemaContent() {
        return defaultConfigurationSchemaContent;
    }

    public String getDefaultInitializationOptionsContent() {
        return defaultInitializationOptionsContent;
    }

    @Override
    public String getDefaultExperimentalContent() {
        return defaultExperimentalContent;
    }

    public String getClientConfigurationContent() {
        return clientConfigurationContent;
    }

    public void setClientConfigurationContent(String clientConfigurationContent) {
        this.clientConfigurationContent = clientConfigurationContent;
        this.clientConfiguration = null;
    }

    public String getInstallerConfigurationContent() {
        return installerConfigurationContent;
    }

    public void setInstallerConfigurationContent(String installerConfigurationContent) {
        synchronized (serverInstallerDescriptorLock) {
            this.installerConfigurationContent = installerConfigurationContent;
            this.serverInstallerDescriptor = null;
            this.serverInstallerDescriptorError = null;
            this.serverInstallerDescriptorLoaded = false;
        }
    }

    public String getWorkspaceFolderStrategyConfiguration() {
        return workspaceFolderStrategyConfiguration;
    }

    public void setWorkspaceFolderStrategyConfiguration(String workspaceFolderStrategyConfiguration) {
        this.workspaceFolderStrategyConfiguration = workspaceFolderStrategyConfiguration;
    }

    @Override
    @Nullable
    public ClientConfigurationSettings getLanguageServerClientConfiguration() {
        if ((clientConfiguration == null) && (clientConfigurationContent != null) && !clientConfigurationContent.isBlank()) {
            try {
                clientConfiguration = JSONUtils.getLsp4jGson().fromJson(clientConfigurationContent, ClientConfigurationSettings.class);
            } catch (Exception e) {
                LOGGER.error("Error while parsing JSON client configuration for the language server '{}'", getId(), e);
            }
        }
        return clientConfiguration;
    }

    @Nullable
    public ServerInstallerDescriptor getServerInstallerDescriptor() {
        synchronized (serverInstallerDescriptorLock) {
            var installerManager = ServerInstallerManager.getInstance();
            if (serverInstallerDescriptorLoaded
                    && (serverInstallerDescriptorError != null
                    || (serverInstallerDescriptor != null && serverInstallerDescriptor.hasUnresolvedTask()))
                    && serverInstallerDescriptorFactories != installerManager.getFactoriesModificationCount()) {
                // The factories of installer tasks changed since a load which failed, as a factory may make it fail, or which
                // found no factory for a task: load it again. A complete load stays
                serverInstallerDescriptorLoaded = false;
            }
            if (!serverInstallerDescriptorLoaded) {
                if ((installerConfigurationContent != null) && !installerConfigurationContent.isBlank()) {
                    long factories = installerManager.getFactoriesModificationCount();
                    try {
                        serverInstallerDescriptor = installerManager.loadInstaller(installerConfigurationContent,
                                ServerInstallerDescriptor.ServerKind.LANGUAGE_SERVER);
                        serverInstallerDescriptorError = null;
                        serverInstallerDescriptorFactories = factories;
                        serverInstallerDescriptorLoaded = true;
                    } catch (RuntimeException e) {
                        if (e instanceof ControlFlowException || e instanceof CancellationException) {
                            throw e;
                        }
                        String safeError = getSafeInstallerParseErrorMessage(e);
                        // Do not log or cache raw exception/Gson messages because they may quote raw JSON tokens or secrets.
                        LOGGER.warn("Error while parsing JSON installer configuration for the language server '{}' ({}): {}",
                                getId(), e.getClass().getSimpleName(), safeError);
                        serverInstallerDescriptor = null;
                        serverInstallerDescriptorError = safeError;
                        serverInstallerDescriptorFactories = factories;
                        serverInstallerDescriptorLoaded = true;
                    }
                } else {
                    serverInstallerDescriptor = null;
                    serverInstallerDescriptorError = null;
                    serverInstallerDescriptorLoaded = true;
                }
            }
            return serverInstallerDescriptor;
        }
    }

    @Nullable
    String getServerInstallerDescriptorError() {
        synchronized (serverInstallerDescriptorLock) {
            getServerInstallerDescriptor();
            return serverInstallerDescriptorError;
        }
    }

    private static @NotNull String getSafeInstallerParseErrorMessage(@NotNull RuntimeException e) {
        return e instanceof JsonParseException
                ? "The installer configuration isn't valid JSON."
                : "The installer configuration has an invalid format or structure.";
    }

    @Override
    public @NotNull String getDisplayName() {
        return name;
    }

    @Override
    public @Nullable ServerInstaller createServerInstaller() {
        return new UserDefinedLanguageServerInstaller(this);
    }

    @Override
    public @Nullable LanguageServerSettingsContributor createLanguageServerSettingsContributor() {
        return new UserDefinedLanguageServerSettingsContributor(this);
    }

    /**
     * The command and the transport of a language server, which an installer sets together, and which its start takes
     * together.
     *
     * @param commandLine the command of the language server.
     * @param transport   how LSP4IJ talks to the language server with that command.
     */
    @ApiStatus.Internal
    public record CommandLineAndTransport(@Nullable String commandLine, @NotNull UserDefinedTransport transport) {
    }
}
