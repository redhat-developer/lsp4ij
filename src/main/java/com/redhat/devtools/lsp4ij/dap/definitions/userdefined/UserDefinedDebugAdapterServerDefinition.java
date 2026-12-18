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
package com.redhat.devtools.lsp4ij.dap.definitions.userdefined;

import com.google.common.collect.Streams;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterStreamConnectionProvider;
import com.redhat.devtools.lsp4ij.dap.DebugServerWaitStrategy;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.configurations.extractors.NetworkAddressExtractor;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateBase;
import com.redhat.devtools.lsp4ij.installation.CommandLineUpdater;
import com.redhat.devtools.lsp4ij.installation.ServerStarter;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerManager;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import com.redhat.devtools.lsp4ij.server.definition.ServerMapping;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import static com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils.resolveCommandLine;
import static com.redhat.devtools.lsp4ij.templates.ServerMappingSettings.toServerMappings;

/**
 * Represents a user-defined debug adapter server definition.
 * <p>
 * This class allows users to define custom debug adapter servers with specific configurations,
 * including environment variables, command line options, and mappings for supported languages and file types.
 * It supports defining a custom set of launch configurations and server mappings.
 * </p>
 *
 * <p>Key features:</p>
 * <ul>
 *     <li>Customizable environment variables for the language server process.</li>
 *     <li>Support for including system environment variables.</li>
 *     <li>Configurable command line, timeout, and ready pattern for the debug server.</li>
 *     <li>Allows defining mappings for languages and file types.</li>
 *     <li>Generates server mappings based on user-defined settings.</li>
 * </ul>
 *
 * @see LaunchConfiguration
 * @see ServerMappingSettings
 * @see UserDefinedDebugAdapterDescriptorFactory
 */
public class UserDefinedDebugAdapterServerDefinition extends DebugAdapterServerDefinition implements CommandLineUpdater {

    public static final UserDefinedDebugAdapterServerDefinition NONE = new UserDefinedDebugAdapterServerDefinition("none", "NONE", "", Collections.emptyList(), Collections.emptyList());

    /**
     * A socket on a port which LSP4IJ chooses, when the command takes it as {@value UserDefinedTransport#PORT_MACRO},
     * or else which the debug adapter chooses and prints, as its ready pattern finds it (#2563).
     */
    @ApiStatus.Internal
    public static final @NotNull UserDefinedTransport SOCKET_AUTO = socket(0);

    // Server
    private Map<String, String> userEnvironmentVariables;
    // As the settings of a debug adapter have it, so that a run configuration which uses the environment of a debug
    // adapter created in code, without it, gets the one of the IDE too
    private boolean includeSystemEnvironmentVariables = true;
    private String commandLine;
    private int connectTimeout;
    private String debugServerReadyPattern;
    // How LSP4IJ talks to the debug adapter which it starts with the command (#2563), or null for a debug adapter
    // created without one, as in code, whose transport follows its command and its ready pattern as they change
    private @Nullable UserDefinedTransport transport;

    // Mappings
    private @NotNull List<ServerMappingSettings> languageMappings;
    private @NotNull List<ServerMappingSettings> fileTypeMappings;

    // Configuration
    private List<LaunchConfiguration> launchConfigurations;
    private List<ServerMapping> serverMappings;
    private String attachAddress;
    private String attachPort;
    private boolean attachStartServer;

    // Installer
    private @Nullable String installerConfiguration;
    private @Nullable String url;
    private @Nullable ServerInstallerDescriptor serverInstallerDescriptor;

    // The id of the template which the debug adapter was created from, which is the same on every machine (#2604)
    private @Nullable String templateId;
    // The values of the template which the debug adapter was created from, which its settings store (#2604)
    private @Nullable DAPTemplateBase templateBase;
    // The version of its template which the user chose to ignore, which its settings store (#2589)
    private @Nullable String ignoredTemplateVersion;

    // Set by the migration of the DAP run configurations for the debug adapters which it creates, and kept by the
    // settings, where editing the debug adapter doesn't change it: Debug from a file chooses such a debug adapter, made
    // from the run configuration of one project, only for a file which no other debug adapter matches (#2610)
    private boolean createdByMigration;

    // Set by the migration for one which it made from the own values of a run configuration without a debug adapter, as
    // a plugin creates one with a command for one run (#2731): Debug from a file doesn't choose it at all, as no debug
    // adapter debugged the files of its mappings before
    private boolean createdFromRunConfigurationWithoutDebugAdapter;

    /**
     * Creates a user-defined debug adapter server definition.
     *
     * @param id               the unique identifier for the server (must not be null)
     * @param name             the display name of the server (must not be null)
     * @param commandLine      the command line to start the language server (must not be null)
     * @param languageMappings the list of language mappings (must not be null)
     * @param fileTypeMappings the list of file type mappings (must not be null)
     */
    public UserDefinedDebugAdapterServerDefinition(@NotNull String id,
                                                   @NotNull String name,
                                                   @NotNull String commandLine,
                                                   @NotNull List<ServerMappingSettings> languageMappings,
                                                   @NotNull List<ServerMappingSettings> fileTypeMappings) {
        super(id, name);
        this.commandLine = commandLine;
        this.languageMappings = languageMappings;
        this.fileTypeMappings = fileTypeMappings;
    }

    /**
     * Creates a factory for this debug adapter server definition.
     *
     * @return the {@link UserDefinedDebugAdapterDescriptorFactory} for this server
     */
    @Override
    protected @NotNull DebugAdapterDescriptorFactory createFactory() {
        return new UserDefinedDebugAdapterDescriptorFactory();
    }

    /**
     * Returns the list of server mappings, which are generated based on language and file type mappings.
     *
     * @return a list of {@link ServerMapping} instances
     */
    @Override
    protected List<ServerMapping> getServerMappings() {
        if (serverMappings != null) {
            return serverMappings;
        }
        var allMappings = Streams.concat(getLanguageMappings().stream(),
                        getFileTypeMappings().stream())
                .toList();
        serverMappings = toServerMappings(getId(), allMappings);
        return serverMappings;
    }

    /**
     * Sets the display name for this server definition.
     *
     * @param name the new display name (must not be null)
     */
    @Override
    public void setName(@NotNull String name) {
        super.setName(name);
    }

    /**
     * Returns the user environment variables used to start the language server process.
     *
     * @return a map of user-defined environment variables, or an empty map if none are defined
     */
    @NotNull
    public Map<String, String> getUserEnvironmentVariables() {
        return userEnvironmentVariables != null ? userEnvironmentVariables : Collections.emptyMap();
    }

    /**
     * Sets the user environment variables to be used when starting the language server process.
     *
     * @param userEnvironmentVariables the user-defined environment variables
     */
    public void setUserEnvironmentVariables(Map<String, String> userEnvironmentVariables) {
        this.userEnvironmentVariables = userEnvironmentVariables;
    }

    /**
     * Returns whether system environment variables should be included when starting the language server process.
     *
     * @return {@code true} if system environment variables should be included, {@code false} otherwise
     */
    public boolean isIncludeSystemEnvironmentVariables() {
        return includeSystemEnvironmentVariables;
    }

    /**
     * Sets whether system environment variables should be included when starting the language server process.
     *
     * @param includeSystemEnvironmentVariables {@code true} to include system environment variables, {@code false} otherwise
     */
    public void setIncludeSystemEnvironmentVariables(boolean includeSystemEnvironmentVariables) {
        this.includeSystemEnvironmentVariables = includeSystemEnvironmentVariables;
    }

    /**
     * Returns the command line used to start the DAP server.
     *
     * @return the command line string
     */
    @Override
    public String getCommandLine() {
        return commandLine;
    }

    /**
     * Sets the command line used to start the DAP server.
     *
     * @param commandLine the new command line
     */
    @Override
    public void setCommandLine(String commandLine) {
        this.commandLine = commandLine;
    }

    /**
     * Returns how LSP4IJ starts the DAP server, with the command line, environment, wait strategy and transport it has
     * when the {@code initialize} task of its installer runs: over a socket to the port of {@code ${port}}, to its
     * fixed port, or to the address which the DAP server prints, as the debug server ready pattern says if the server
     * is waited for with it, and otherwise over the standard input and output of its process (#2563).
     *
     * @return how LSP4IJ starts the DAP server.
     */
    @Override
    public @NotNull ServerStarter getServerStarter() {
        return new ServerStarter(getId(), ServerStarter.Protocol.DAP, project -> {
            var waitForTrace = getDebugServerWaitStrategy() == DebugServerWaitStrategy.TRACE;
            // Read once, so that the command and the transport are those of one moment, also while an installer sets
            // others
            var launch = getCommandLineAndTransport();
            String commandLine = launch.commandLine();
            return new DebugAdapterStreamConnectionProvider(resolveCommandLine(commandLine != null ? commandLine : "", project),
                    getUserEnvironmentVariables(),
                    includeSystemEnvironmentVariables,
                    waitForTrace ? new NetworkAddressExtractor(debugServerReadyPattern) : null,
                    launch.transport());
        });
    }

    /**
     * Returns the command and the transport with which this debug adapter starts, read once for its start, or for the
     * run which compares the command which it starts with the one of this debug adapter, which takes both from the
     * same moment: those of the settings, as they are.
     *
     * @return the command and the transport of this debug adapter.
     */
    @ApiStatus.Internal
    public @NotNull CommandLineAndTransport getCommandLineAndTransport() {
        // Through the getters, which a subclass may override, as the run took them before
        return new CommandLineAndTransport(getCommandLine(), getTransport());
    }

    /**
     * Returns how LSP4IJ talks to the debug adapter which it starts with its command (#2563): over the standard input
     * and output of its process, or over a socket, which the debug adapter listens on and LSP4IJ connects to, on a port
     * which is Auto or fixed. A debug adapter created without a transport, as in code, has the one which its command
     * and its ready pattern give it ({@link #inferTransport(String, int, String)}), as they change.
     *
     * @return how LSP4IJ talks to the debug adapter.
     */
    public @NotNull UserDefinedTransport getTransport() {
        var set = transport;
        return set != null ? set : inferTransport(commandLine, connectTimeout, debugServerReadyPattern);
    }

    /**
     * Sets how LSP4IJ talks to the debug adapter which it starts with its command ({@link #getTransport()}). A socket
     * is one which LSP4IJ connects to, without a host, whatever the mode of the given one.
     *
     * @param transport the transport, or null for the one which the command and the ready pattern give.
     */
    public void setTransport(@Nullable UserDefinedTransport transport) {
        this.transport = transport != null ? toDebugAdapterTransport(transport) : null;
    }

    /**
     * Returns the transport which a debug adapter stored without one has (#2563), which talks to it as LSP4IJ talked to
     * it before the transport existed: a socket on a port which LSP4IJ chooses, if the command takes
     * {@value UserDefinedTransport#PORT_MACRO}; a socket on the port which the debug adapter prints, if the client waits
     * for its ready pattern and the pattern has {@value UserDefinedTransport#PORT_MACRO}, as for Go Delve; and
     * otherwise its standard input and output.
     *
     * @param commandLine             the command of the debug adapter.
     * @param connectTimeout          the connect timeout of the debug adapter, which, above 0, is used instead of the
     *                                ready pattern.
     * @param debugServerReadyPattern the ready pattern of the debug adapter.
     * @return the transport which the command and the ready pattern give.
     */
    @ApiStatus.Internal
    public static @NotNull UserDefinedTransport inferTransport(@Nullable String commandLine,
                                                               int connectTimeout,
                                                               @Nullable String debugServerReadyPattern) {
        boolean commandTakesPort = commandLine != null && commandLine.contains(UserDefinedTransport.PORT_MACRO);
        return commandTakesPort || readyPatternTakesPort(connectTimeout, debugServerReadyPattern)
                ? SOCKET_AUTO
                : UserDefinedTransport.STDIO;
    }

    /**
     * Returns true if the client waits for the ready pattern of a debug adapter with the given connect timeout, which
     * it does without one ({@link #getDebugServerWaitStrategy()}), and the pattern finds the port which the debug
     * adapter prints, as {@value UserDefinedTransport#PORT_MACRO}.
     *
     * @param connectTimeout          the connect timeout of the debug adapter.
     * @param debugServerReadyPattern the ready pattern of the debug adapter.
     * @return true if the ready pattern which the client waits for finds the port.
     */
    @ApiStatus.Internal
    public static boolean readyPatternTakesPort(int connectTimeout, @Nullable String debugServerReadyPattern) {
        return connectTimeout <= 0 && StringUtils.isNotBlank(debugServerReadyPattern)
                && debugServerReadyPattern.contains(UserDefinedTransport.PORT_MACRO);
    }

    /**
     * Returns the transport to use with a command which an installer sets (#2563): a debug adapter which talks over its
     * standard input and output, and whose new command takes {@value UserDefinedTransport#PORT_MACRO}, talks over a
     * socket on that port from now on, as such a command listens on it. A socket stays as it is, with a fixed port too,
     * and so does the standard input and output of a command without {@value UserDefinedTransport#PORT_MACRO}: a debug
     * adapter may print the port it listens on, as Go Delve does.
     *
     * @param transport the transport of the debug adapter.
     * @param command   the command which the installer sets.
     * @return the transport to use with that command.
     */
    @ApiStatus.Internal
    public static @NotNull UserDefinedTransport forInstalledCommand(@NotNull UserDefinedTransport transport,
                                                                    @Nullable String command) {
        return transport.mode() == UserDefinedTransport.Mode.STDIO && command != null
                && command.contains(UserDefinedTransport.PORT_MACRO) ? SOCKET_AUTO : transport;
    }

    /**
     * Returns the transport of a debug adapter with the given mode and port, as its settings store them: a socket of
     * any mode is one which LSP4IJ connects to (#2563).
     *
     * @param mode the transport mode.
     * @param port the port of a socket, 0 for Auto.
     * @return the transport of the debug adapter.
     */
    @ApiStatus.Internal
    public static @NotNull UserDefinedTransport toDebugAdapterTransport(@NotNull UserDefinedTransport.Mode mode, int port) {
        return mode == UserDefinedTransport.Mode.STDIO ? UserDefinedTransport.STDIO : socket(port);
    }

    private static @NotNull UserDefinedTransport toDebugAdapterTransport(@NotNull UserDefinedTransport transport) {
        return toDebugAdapterTransport(transport.mode(), transport.port());
    }

    private static @NotNull UserDefinedTransport socket(int port) {
        return new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_CONNECT, null, port);
    }

    /**
     * Returns the list of language mappings for the server.
     *
     * @return a list of {@link ServerMappingSettings} for language mappings
     */
    public @NotNull List<ServerMappingSettings> getLanguageMappings() {
        return languageMappings;
    }

    /**
     * Sets the list of language mappings for the server.
     *
     * @param languageMappings the new list of language mappings
     */
    public void setLanguageMappings(@NotNull List<ServerMappingSettings> languageMappings) {
        this.languageMappings = languageMappings;
        this.serverMappings = null;
    }

    /**
     * Returns the list of file type mappings for the server.
     *
     * @return a list of {@link ServerMappingSettings} for file type mappings
     */
    public @NotNull List<ServerMappingSettings> getFileTypeMappings() {
        return fileTypeMappings;
    }

    /**
     * Sets the list of file type mappings for the server.
     *
     * @param fileTypeMappings the new list of file type mappings
     */
    public void setFileTypeMappings(@NotNull List<ServerMappingSettings> fileTypeMappings) {
        this.fileTypeMappings = fileTypeMappings;
        this.serverMappings = null;
    }

    /**
     * Sets the connection timeout for the server.
     *
     * @param connectTimeout the connection timeout in milliseconds
     */
    public void setConnectTimeout(int connectTimeout) {
        this.connectTimeout = connectTimeout;
    }

    /**
     * Returns the connection timeout for the server.
     *
     * @return the connection timeout in milliseconds
     */
    public int getConnectTimeout() {
        return connectTimeout;
    }

    /**
     * Sets the pattern that the debug server must match to indicate it is ready.
     *
     * @param debugServerReadyPattern the debug server ready pattern
     */
    public void setDebugServerReadyPattern(String debugServerReadyPattern) {
        this.debugServerReadyPattern = debugServerReadyPattern;
    }

    /**
     * Returns the pattern that the debug server must match to indicate it is ready.
     *
     * @return the debug server ready pattern
     */
    public String getDebugServerReadyPattern() {
        return debugServerReadyPattern;
    }

    /**
     * Returns how the client waits for the DAP server to be ready: {@link DebugServerWaitStrategy#TIMEOUT} with a
     * connect timeout, else {@link DebugServerWaitStrategy#TRACE} with a debug server ready pattern, and otherwise
     * {@link DebugServerWaitStrategy#TIMEOUT} without a timeout.
     *
     * @return how the client waits for the DAP server to be ready.
     */
    public @NotNull DebugServerWaitStrategy getDebugServerWaitStrategy() {
        return connectTimeout <= 0 && StringUtils.isNotBlank(debugServerReadyPattern)
                ? DebugServerWaitStrategy.TRACE
                : DebugServerWaitStrategy.TIMEOUT;
    }

    /**
     * Returns the list of launch configurations for the server.
     *
     * @return a list of {@link LaunchConfiguration} instances
     */
    public List<LaunchConfiguration> getLaunchConfigurations() {
        return launchConfigurations;
    }

    /**
     * Sets the list of launch configurations for the server.
     *
     * @param launchConfigurations the new list of launch configurations
     */
    public void setLaunchConfigurations(List<LaunchConfiguration> launchConfigurations) {
        this.launchConfigurations = launchConfigurations;
    }

    public String getAttachAddress() {
        return attachAddress;
    }

    public void setAttachAddress(String attachAddress) {
        this.attachAddress = attachAddress;
    }

    public String getAttachPort() {
        return attachPort;
    }

    public void setAttachPort(String attachPort) {
        this.attachPort = attachPort;
    }

    /**
     * Returns true if an attach starts the command of this Debug Adapter server, as a launch does, instead of connecting
     * to one which runs at the attach address and port.
     *
     * @return true if an attach starts the command of this Debug Adapter server.
     */
    public boolean isAttachStartServer() {
        return attachStartServer;
    }

    public void setAttachStartServer(boolean attachStartServer) {
        this.attachStartServer = attachStartServer;
    }

    public @Nullable String getInstallerConfiguration() {
        return installerConfiguration;
    }

    public void setInstallerConfiguration(@Nullable String installerConfiguration) {
        this.installerConfiguration = installerConfiguration;
        this.serverInstallerDescriptor = null;
    }

    public @Nullable String getUrl() {
        return url;
    }

    public void setUrl(@Nullable String url) {
        this.url = url;
    }

    /**
     * Returns the id of the template which the debug adapter was created from, as a user-defined language server has
     * it: a template of LSP4IJ, whose id is the same on every machine, unlike the id of the debug adapter, which is
     * random.
     *
     * @return the id of the template, or null if the debug adapter wasn't created from a template.
     */
    public @Nullable String getTemplateId() {
        return templateId;
    }

    /**
     * Sets the id of the template which the debug adapter was created from ({@link #getTemplateId()}).
     *
     * @param templateId the id of the template, or null if the debug adapter wasn't created from a template.
     */
    public void setTemplateId(@Nullable String templateId) {
        this.templateId = StringUtils.isNotBlank(templateId) ? templateId : null;
    }

    /**
     * Returns the values of the template which the debug adapter was created from, as the template had them then, and
     * the version of the template, which a later update from the template needs (#2604).
     *
     * @return the base of the debug adapter, or null if it was created without a template, or by an LSP4IJ before
     * 0.31.0.
     */
    public @Nullable DAPTemplateBase getTemplateBase() {
        return templateBase;
    }

    /**
     * Sets the values of the template which the debug adapter is created from ({@link #getTemplateBase()}).
     *
     * @param templateBase the base of the debug adapter, or null if it is created without a template.
     */
    public void setTemplateBase(@Nullable DAPTemplateBase templateBase) {
        this.templateBase = templateBase;
    }

    /**
     * Returns the version of its template which the user chose to ignore for the debug adapter: no update from the template is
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

    @Nullable
    public ServerInstallerDescriptor getServerInstallerDescriptor() {
        if ((serverInstallerDescriptor == null) && (installerConfiguration != null) && !installerConfiguration.isBlank()) {
            try {
                serverInstallerDescriptor = ServerInstallerManager.getInstance().loadInstaller(installerConfiguration,
                        ServerInstallerDescriptor.ServerKind.DEBUG_ADAPTER);
            } catch (Exception e) {
                // Do nothing
            }
        }
        return serverInstallerDescriptor;
    }

    /**
     * Returns true if the migration of the DAP run configurations of an earlier LSP4IJ created this debug adapter
     * (#2556). Debug from a file, which chooses the debug adapter of a file without a run configuration which names
     * one, chooses it only for a file which no other debug adapter matches (#2610), and not at all if the migration made
     * it from a run configuration without a debug adapter ({@link #isCreatedFromRunConfigurationWithoutDebugAdapter()}).
     * A run configuration which refers to it by its id uses it as any other.
     *
     * @return true if the migration of the DAP run configurations created this debug adapter.
     */
    @ApiStatus.Internal
    public boolean isCreatedByMigration() {
        return createdByMigration;
    }

    @ApiStatus.Internal
    public void setCreatedByMigration(boolean createdByMigration) {
        this.createdByMigration = createdByMigration;
    }

    /**
     * Returns true if the migration of the DAP run configurations of an earlier LSP4IJ created this debug adapter from
     * the own values of a run configuration without a debug adapter, or whose debug adapter was removed, rather than
     * as a copy of a debug adapter (#2731). Debug from a file doesn't choose it, nor do the breakpoints of a file
     * which no run configuration of the project debugs: the command of such a run configuration may be one for its
     * own run, as a plugin sets it, and no debug adapter debugged the files of its mappings before LSP4IJ 0.31.0. A
     * run configuration which refers to it by its id uses it as any other.
     *
     * @return true if the migration created this debug adapter from a run configuration without a debug adapter.
     */
    @ApiStatus.Internal
    public boolean isCreatedFromRunConfigurationWithoutDebugAdapter() {
        return createdFromRunConfigurationWithoutDebugAdapter;
    }

    @ApiStatus.Internal
    public void setCreatedFromRunConfigurationWithoutDebugAdapter(
            boolean createdFromRunConfigurationWithoutDebugAdapter) {
        this.createdFromRunConfigurationWithoutDebugAdapter = createdFromRunConfigurationWithoutDebugAdapter;
    }

    /**
     * The command and the transport of a debug adapter, which an installer sets together, and which its start takes
     * together.
     *
     * @param commandLine the command of the debug adapter.
     * @param transport   how LSP4IJ talks to the debug adapter with that command.
     */
    @ApiStatus.Internal
    public record CommandLineAndTransport(@Nullable String commandLine, @NotNull UserDefinedTransport transport) {
    }
}
