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
package com.redhat.devtools.lsp4ij.dap.descriptors;

import com.intellij.DynamicBundle;
import com.intellij.execution.ExecutionException;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.configurations.RunConfigurationOptions;
import com.intellij.execution.process.NopProcessHandler;
import com.intellij.execution.process.OSProcessHandler;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.net.NetUtils;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XSourcePosition;
import com.intellij.xdebugger.breakpoints.XBreakpoint;
import com.intellij.xdebugger.breakpoints.XLineBreakpoint;
import com.intellij.xdebugger.evaluation.XDebuggerEditorsProvider;
import com.redhat.devtools.lsp4ij.dap.DAPAdapterProcessHandler;
import com.redhat.devtools.lsp4ij.dap.DAPDebugProcess;
import com.redhat.devtools.lsp4ij.dap.DAPDebuggerEditorsProvider;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.breakpoints.DAPBreakpointHandler;
import com.redhat.devtools.lsp4ij.dap.breakpoints.DAPBreakpointHandlerBase;
import com.redhat.devtools.lsp4ij.dap.breakpoints.DAPDataBreakpointHandler;
import com.redhat.devtools.lsp4ij.dap.breakpoints.DAPFunctionBreakpointHandler;
import com.redhat.devtools.lsp4ij.dap.client.DAPClient;
import com.redhat.devtools.lsp4ij.dap.client.LaunchUtils;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions;
import com.redhat.devtools.lsp4ij.dap.configurations.DebuggableFile;
import com.redhat.devtools.lsp4ij.dap.configurations.options.AttachConfigurable;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.disassembly.breakpoints.DisassemblyBreakpointHandler;
import com.redhat.devtools.lsp4ij.dap.disassembly.breakpoints.DisassemblyBreakpointHandlerBase;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings.FilterItemSettings;
import com.redhat.devtools.lsp4ij.internal.IntelliJPlatformUtils;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import com.redhat.devtools.lsp4ij.dap.breakpoints.BreakpointPositions;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.eclipse.lsp4j.debug.InitializeRequestArguments;
import org.eclipse.lsp4j.debug.InitializeRequestArgumentsPathFormat;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.Map;

import static com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils.createCommandLine;

public abstract class DebugAdapterDescriptor implements DebuggableFile {

    protected static final String $_PORT = "${port}";

    protected static final @NotNull Key<Integer> SERVER_PORT = Key.create("dap.server.port");

    protected final @NotNull RunConfigurationOptions options;
    protected final @NotNull ExecutionEnvironment environment;
    private final @Nullable DebugAdapterServerDefinition serverDefinition;
    private @NotNull DebugAdapterVariableSupport variableSupport;
    // The id of the debug adapter which the run configuration referred to as this descriptor was created, or null: the
    // user can choose another one while the debug session runs
    private final @Nullable String serverIdOfRunConfiguration;

    public DebugAdapterDescriptor(@NotNull RunConfigurationOptions options,
                                  @NotNull ExecutionEnvironment environment,
                                  @Nullable DebugAdapterServerDefinition serverDefinition) {
        this.options = options;
        this.environment = environment;
        this.serverDefinition = serverDefinition;
        this.serverIdOfRunConfiguration = options instanceof DAPRunConfigurationOptions dapOptions
                ? dapOptions.getServerId() : null;
    }

    public String getId() {
        return serverDefinition != null ? serverDefinition.getId() : null;
    }

    // Start the Debug Adapter server.

    /**
     * Start the Debug Adapter server.
     *
     * @return the process of the Debug Adapter server.
     * @throws ExecutionException
     */
    public abstract ProcessHandler startServer() throws ExecutionException;

    /**
     * Start the process of a debug session in the given debug mode. A launch starts the Debug Adapter server
     * ({@link #startServer()}). An attach starts it too when the configuration asks for it
     * ({@link #isServerStartedForAttach()}), for a Debug Adapter that attaches to the program itself. Otherwise an
     * attach starts no process: the client connects to a Debug Adapter that already runs, at the address and port of
     * {@link #getServerReadyConfig(DebugMode)}. A descriptor whose Debug Adapter is reached through its process, as one
     * that carries the session over another connection is, overrides this to start that process for an attach too.
     *
     * @param debugMode the debug mode of the session.
     * @return the process of the session.
     * @throws ExecutionException
     */
    public ProcessHandler startServer(@NotNull DebugMode debugMode) throws ExecutionException {
        return debugMode == DebugMode.ATTACH && !isServerStartedForAttach() ? new NopProcessHandler() : startServer();
    }

    /**
     * Returns true if an attach starts the Debug Adapter server, as a launch does, and connects to it in the same way,
     * before it sends the attach request: the configuration's "Start the debug adapter" setting
     * ({@link AttachConfigurable#isAttachStartServer()}).
     *
     * @return true if an attach starts the Debug Adapter server.
     */
    public boolean isServerStartedForAttach() {
        return options instanceof AttachConfigurable attachOptions && attachOptions.isAttachStartServer();
    }

    /**
     * Start the Debug Adapter server with the given command line.
     *
     * @param commandLine the command line which starts the DAP server.
     * @return the process of the Debug Adapter server.
     * @throws ExecutionException
     */
    protected @NotNull OSProcessHandler startServer(@NotNull GeneralCommandLine commandLine) throws ExecutionException {
        DAPAdapterProcessHandler processHandler = new DAPAdapterProcessHandler(commandLine);
        DAPProcessTerminatedListener.attach(processHandler);
        Integer port = commandLine.getUserData(SERVER_PORT);
        if (port != null) {
            processHandler.putUserData(SERVER_PORT, port);
            // It talks DAP over a socket on that port, and doesn't read its stdin
            processHandler.setSocketTransport();
        }
        return processHandler;
    }

    /**
     * Creates the command line used to launch the DAP server process without a working directory.
     *
     * @param command the command string to execute.
     * @return the initialized command line.
     * @throws ExecutionException if the command string is blank.
     */
    protected @NotNull GeneralCommandLine createStartServerCommandLine(@Nullable String command) throws ExecutionException {
        return createStartServerCommandLine(null, command, Collections.emptyMap(), false);
    }

    /**
     * Creates the command line used to launch the DAP server process without a working directory.
     *
     * @param command the command string to execute.
     * @param userEnvironmentVariables user-configured environment variables.
     * @param includeSystemEnvironmentVariables whether system environment variables should be included.
     * @return the initialized command line.
     * @throws ExecutionException if the command string is blank.
     * @deprecated use {@link #createStartServerCommandLine(String, String, Map, boolean)}, which takes the working
     * directory too.
     */
    @Deprecated(since = "0.30.0", forRemoval = true)
    @ApiStatus.ScheduledForRemoval(inVersion = "0.32.0")
    protected @NotNull GeneralCommandLine createStartServerCommandLine(@Nullable String command,
                                                                       @NotNull Map<String, String> userEnvironmentVariables,
                                                                       boolean includeSystemEnvironmentVariables) throws ExecutionException {
        return createStartServerCommandLine(null, command, userEnvironmentVariables, includeSystemEnvironmentVariables);
    }

    /**
     * Creates the command line used to launch the DAP server process, validating the working
     * directory, in whose environment the executable is looked up.
     *
     * @param workingDirectory the effective working directory, or null if none is configured.
     * @param command the command string to execute.
     * @param userEnvironmentVariables user-configured environment variables.
     * @param includeSystemEnvironmentVariables whether system environment variables should be included.
     * @return the initialized command line.
     * @throws ExecutionException if the command string is blank.
     */
    protected @NotNull GeneralCommandLine createStartServerCommandLine(@Nullable String workingDirectory,
                                                                       @Nullable String command,
                                                                       @NotNull Map<String, String> userEnvironmentVariables,
                                                                       boolean includeSystemEnvironmentVariables) throws ExecutionException {
        return createServerCommandLine(workingDirectory, command, userEnvironmentVariables,
                includeSystemEnvironmentVariables, null);
    }

    /**
     * Creates the command line used to launch the DAP server process with the given transport, as the Server tab of a
     * user-defined debug adapter sets it (#2563), validating the working directory, in whose environment the
     * executable is looked up. Over the standard input and output, {@code ${port}} stays as it is. Over a socket, it is
     * replaced with the fixed port of the transport, which the client connects to also when the command doesn't take
     * it, or else with a free port; a command without it gives none, and the client connects to the port which the
     * DAP server prints, as its ready pattern finds it.
     *
     * @param workingDirectory the effective working directory, or null if none is configured.
     * @param command the command string to execute.
     * @param userEnvironmentVariables user-configured environment variables.
     * @param includeSystemEnvironmentVariables whether system environment variables should be included.
     * @param transport how the client talks to the DAP server.
     * @return the initialized command line.
     * @throws ExecutionException if the command string is blank.
     */
    protected @NotNull GeneralCommandLine createStartServerCommandLine(@Nullable String workingDirectory,
                                                                       @Nullable String command,
                                                                       @NotNull Map<String, String> userEnvironmentVariables,
                                                                       boolean includeSystemEnvironmentVariables,
                                                                       @NotNull UserDefinedTransport transport) throws ExecutionException {
        return createServerCommandLine(workingDirectory, command, userEnvironmentVariables,
                includeSystemEnvironmentVariables, transport);
    }

    /**
     * Creates the command line used to launch the DAP server process, with the given transport, or without one, as for
     * the descriptor of a plugin, by the rule which comes before the transport: {@code ${port}} in the command is a
     * free port.
     */
    private @NotNull GeneralCommandLine createServerCommandLine(@Nullable String workingDirectory,
                                                                @Nullable String command,
                                                                @NotNull Map<String, String> userEnvironmentVariables,
                                                                boolean includeSystemEnvironmentVariables,
                                                                @Nullable UserDefinedTransport transport) throws ExecutionException {
        if (StringUtils.isBlank(command)) {
            throw new ExecutionException("DAP server command must be specified.");
        }

        Integer port = choosePort(command, transport);
        if (port != null) {
            command = command.replace($_PORT, String.valueOf(port));
        }
        command = fillCommandAfterPort(command);

        // Validate the working directory before creating the command line.
        String effectiveWorkingDirectory = null;
        if (StringUtils.isNotBlank(workingDirectory)) {
            File workingDir = new File(workingDirectory);
            if (workingDir.isDirectory()) {
                effectiveWorkingDirectory = workingDirectory;
            }
        }

        // With the working directory, the executable is looked up in the environment that the process gets there
        GeneralCommandLine commandLine = createCommandLine(command, effectiveWorkingDirectory,
                userEnvironmentVariables, includeSystemEnvironmentVariables);

        if (port != null) {
            commandLine.putUserData(DebugAdapterDescriptor.SERVER_PORT, port);
        }
        return commandLine;
    }

    /**
     * Returns the given command, whose {@code ${port}} is replaced already, with what goes in it last, so that a
     * {@code ${port}} in that, as in the path of a file, stays as it is. The default descriptor puts the file of
     * {@code ${file}} in it.
     *
     * @param command the command which starts the DAP server, with its {@code ${port}} replaced.
     * @return the command, here as it is.
     */
    protected @NotNull String fillCommandAfterPort(@NotNull String command) {
        return command;
    }

    /**
     * Returns the port which the client connects to, as the command line is created: none over the standard input and
     * output, the fixed port of a socket, else a free port for {@code ${port}} in the command, as without a transport,
     * and otherwise none, as the DAP server may print the port it listens on.
     */
    private static @Nullable Integer choosePort(@NotNull String command, @Nullable UserDefinedTransport transport) {
        if (transport != null && transport.mode() == UserDefinedTransport.Mode.STDIO) {
            return null;
        }
        if (transport != null && transport.port() > 0) {
            return transport.port();
        }
        return command.contains($_PORT) ? getAvailablePort() : null;
    }

    private static int getAvailablePort() {
        try {
            return NetUtils.findAvailableSocketPort();
        } catch (IOException e) {
            return 1234;
        }
    }

    @NotNull
    public DAPClient createClient(@NotNull DAPDebugProcess debugProcess,
                                  @NotNull Map<String, Object> dapParameters,
                                  boolean isDebug,
                                  @NotNull DebugMode debugMode,
                                  @NotNull ServerTrace serverTrace,
                                  @Nullable DAPClient parentClient) {
        return new DAPClient(debugProcess, dapParameters, isDebug, debugMode, serverTrace, parentClient);
    }


    /**
     * Returns the port used by the DAP server and null otherwise.
     * <p>
     * It is public for LSP4IJ's {@code DAPServerReadyTracker}, which waits for the DAP server, and not for plugins: a
     * descriptor says how to wait for its DAP server with {@link #getServerReadyConfig(DebugMode)} (#2750).
     *
     * @param processHandler the process which starts the DAP sever.
     * @return the port used by the DAP server and null otherwise.
     */
    @ApiStatus.Internal
    @Nullable
    public static Integer getServerPort(ProcessHandler processHandler) {
        return processHandler.getUserData(DebugAdapterDescriptor.SERVER_PORT);
    }

    public @NotNull InitializeRequestArguments createInitializeRequestArguments(@NotNull Map<String, Object> dapParameters) {
        final var args = new InitializeRequestArguments();
        args.setClientID("lsp4ij.debug");
        args.setClientName(IntelliJPlatformUtils.getClientInfo().getName());
        String adapterId = "adapterId";
        if (dapParameters.get("type") instanceof String type) {
            adapterId = type;
        }
        args.setAdapterID(adapterId);
        // The language of the IDE, as its language pack sets it (#2948)
        args.setLocale(DynamicBundle.getLocale().toLanguageTag());
        args.setPathFormat(InitializeRequestArgumentsPathFormat.PATH);
        args.setSupportsVariableType(true);
        // A large variable's indexed children are asked for a page at a time (DAPVariableChildren)
        args.setSupportsVariablePaging(true);
        args.setLinesStartAt1(true);
        args.setColumnsStartAt1(true);
        args.setSupportsStartDebuggingRequest(true);
        args.setSupportsRunInTerminalRequest(true);
        // A variable or an evaluated expression may have a memory reference, which the Memory view opens, and the
        // debug adapter may say which memory changed (#2112)
        args.setSupportsMemoryReferences(true);
        args.setSupportsMemoryEvent(true);
        // The arguments of a runInTerminal request which says argsCanBeInterpretedByShell go to the shell of the
        // terminal as they are, unquoted, so that it interprets them (RunInTerminalService.isArgsInterpretedByShell)
        args.setSupportsArgsCanBeInterpretedByShell(true);
        args.setSupportsInvalidatedEvent(true);
        // The debug console decodes the ANSI escape sequences of the output (DAPOutputDecoder)
        args.setSupportsANSIStyling(true);
        // The progress events of the DAP server show as background tasks (DAPProgressManager)
        args.setSupportsProgressReporting(true);
        return args;
    }

    /**
     * Returns the DAP variable support.
     *
     * @return the DAP variable support.
     */
    @NotNull
    public final DebugAdapterVariableSupport getVariableSupport() {
        if (variableSupport == null) {
            initVariableSupport();
        }
        return variableSupport;
    }

    private synchronized void initVariableSupport() {
        if (variableSupport != null) {
            return;
        }
        setVariableSupport(new DebugAdapterVariableSupport());
    }

    /**
     * Initialize the DAP variable support.
     *
     * @param variableSupport the DAP variable support.
     * @return the server descriptor.
     */
    public final DebugAdapterDescriptor setVariableSupport(@NotNull DebugAdapterVariableSupport variableSupport) {
        variableSupport.setServerDescriptor(this);
        this.variableSupport = variableSupport;
        return this;
    }

    @NotNull
    public abstract Map<String, Object> getDapParameters();

    /**
     * Returns the debug mode (launch or attach).
     *
     * @return the debug mode (launch or attach).
     */
    @NotNull
    public DebugMode getDebugMode() {
        return DebugMode.LAUNCH;
    }

    @NotNull
    public ServerTrace getServerTrace() {
        if (options instanceof DAPRunConfigurationOptions dapOptions) {
            var serverTrace = dapOptions.getServerTrace();
            if (serverTrace != null) {
                return serverTrace;
            }
        }
        return ServerTrace.getDefaultValue();
    }

    /**
     * Returns the strategy to use to know when DAP server is started and DAP client can connect to it.
     *
     * @return the strategy to use to know when DAP server is started and DAP client can connect to it.
     */
    @NotNull
    public ServerReadyConfig getServerReadyConfig(@NotNull DebugMode debugMode) {
        if (options instanceof AttachConfigurable dapOptions && !dapOptions.isAttachStartServer()) {
            if (debugMode == DebugMode.ATTACH) {
                String address = LaunchUtils.resolveAttachAddress(getAttachAddress(dapOptions), getDapParameters());
                int port = LaunchUtils.resolveAttachPort(getAttachPort(dapOptions), getDapParameters());
                return new ServerReadyConfig(address, port);
            }
        }
        if (options instanceof DAPRunConfigurationOptions dapOptions) {
            // As the run configuration waits, else as its debug adapter does: read once, as the settings of the debug
            // adapter may change meanwhile
            var wait = dapOptions.resolveDebugServerWait();
            return switch (wait.strategy()) {
                case TIMEOUT -> new ServerReadyConfig(wait.connectTimeout());
                case TRACE -> isStdio(resolveRunTransport(dapOptions)) && dapOptions.getOwnDebugServerWait() == null
                        // The line of a debug adapter which talks over its standard input and output only says that it
                        // is ready (#2563). The ready pattern of the run configuration itself, which overrides the
                        // debug adapter's one, still gives the address, as it did before the transport existed
                        ? ServerReadyConfig.readyPatternOnly(dapOptions.getNetworkAddressExtractor(wait.readyPattern()))
                        : new ServerReadyConfig(dapOptions.getNetworkAddressExtractor(wait.readyPattern()));
                default -> new ServerReadyConfig(0);
            };
        }
        return new ServerReadyConfig(500);
    }

    /**
     * Returns the attach address of a DAP run configuration, else the one of its user-defined debug adapter.
     */
    private static @Nullable String getAttachAddress(@NotNull AttachConfigurable options) {
        return options instanceof DAPRunConfigurationOptions runOptions
                ? runOptions.resolveAttachAddress() : options.getAttachAddress();
    }

    /**
     * Returns the attach port of a DAP run configuration, else the one of its user-defined debug adapter.
     */
    private static @Nullable String getAttachPort(@NotNull AttachConfigurable options) {
        return options instanceof DAPRunConfigurationOptions runOptions
                ? runOptions.resolveAttachPort() : options.getAttachPort();
    }

    /**
     * Returns where a session which the debug adapter starts with 'startDebugging', and has attach, connects to, when
     * the given configuration of that session names it as an attach configuration of this debug adapter does: with the
     * parameters which its attach address and port refer to, as {@code $connect.host} and {@code $connect.port} of
     * debugpy, for each process that the debugged program starts (#2947).
     * <p>
     * An address or a port which is no reference, but the address or the port itself, is the one of a running program
     * which the user attaches to: a run which attaches to it connects its other sessions there too. A run which
     * launches the program uses what the debug adapter refers to only, as the fields of the run configuration are
     * disabled and keep what an earlier attach had.
     *
     * @param configuration the configuration of the session.
     * @return the address, which can be blank, and the port, or null if the configuration names no port: the session
     * then connects as the one which starts it.
     */
    @ApiStatus.Internal
    public @Nullable ServerReadyConfig getChildSessionAddress(@NotNull Map<String, Object> configuration) {
        if (!(options instanceof AttachConfigurable attachOptions)) {
            return null;
        }
        String attachAddress = getAttachAddress(attachOptions);
        String attachPort = getAttachPort(attachOptions);
        if (options instanceof DAPRunConfigurationOptions runOptions && runOptions.getDebugMode() == DebugMode.LAUNCH
                && runOptions.getDebugAdapterServer() instanceof UserDefinedDebugAdapterServerDefinition server) {
            attachAddress = getReference(server.getAttachAddress());
            attachPort = getReference(server.getAttachPort());
        }
        int port = LaunchUtils.getParameterKey(attachPort) != null
                ? LaunchUtils.resolveAttachPort(attachPort, configuration) : -1;
        if (port <= 0) {
            return null;
        }
        String address = LaunchUtils.resolveAttachAddress(attachAddress, configuration);
        // "?" says that the configuration doesn't have it: this machine
        return new ServerReadyConfig("?".equals(address) ? "" : address, port);
    }

    /**
     * Returns the given value if it is a reference into the DAP parameters, else null.
     */
    private static @Nullable String getReference(@Nullable String value) {
        return LaunchUtils.getParameterKey(value) != null ? value : null;
    }

    /**
     * Returns the transport which the run talks to the debug adapter with: the one which it had when the start check of
     * its installer checked the command which the run starts ({@link DefaultDebugAdapterDescriptor#CHECKED_TRANSPORT}),
     * else the current one, or null if the run doesn't start the command of a user-defined debug adapter (#2563).
     */
    @Nullable UserDefinedTransport resolveRunTransport(@NotNull DAPRunConfigurationOptions dapOptions) {
        return environment.getUserData(DefaultDebugAdapterDescriptor.CHECKED_COMMAND) != null
                ? environment.getUserData(DefaultDebugAdapterDescriptor.CHECKED_TRANSPORT)
                : dapOptions.resolveTransport();
    }

    private static boolean isStdio(@Nullable UserDefinedTransport transport) {
        return transport != null && transport.mode() == UserDefinedTransport.Mode.STDIO;
    }

    public abstract @Nullable FileType getFileType();

    /**
     * Returns the DAP server name.
     *
     * @return the DAP server name.
     */
    @Nullable
    public String getServerName() {
        return serverDefinition != null ? serverDefinition.getName() : null;
    }

    public @Nullable DebugAdapterServerDefinition getServerDefinition() {
        return serverDefinition;
    }

    /**
     * Returns the exception breakpoint filters which the debug sessions of this descriptor chose, with their
     * conditions, which the Exception Breakpoints tab of a session shows and changes in place: those of the run
     * configuration once the user changed them in one of its debug sessions (#2774), and otherwise those which the
     * settings of the IDE keep under the id of this descriptor, the last ones which the user chose for it, or new ones,
     * which they then keep there.
     *
     * @return the exception breakpoint filters of the debug sessions of this descriptor.
     */
    @ApiStatus.Internal
    public @NotNull FilterItemSettings getExceptionFilterSettings() {
        if (getServerDefinition() != null && options instanceof DAPRunConfigurationOptions dapOptions) {
            var own = dapOptions.getExceptionFiltersOfDebugAdapter();
            if (own != null) {
                return own;
            }
        }
        var settings = UserDefinedDebugAdapterServerSettings.getInstance();
        String id = getId();
        var filters = settings.getFilterSettings(id);
        if (filters == null) {
            filters = new FilterItemSettings();
            settings.setFilterSettings(id, filters);
        }
        return filters;
    }

    /**
     * Keeps the given exception breakpoint filters, those of {@link #getExceptionFilterSettings()}, once the user
     * changed them in a debug session, in the run configuration (#2774): not before, so that a run configuration which
     * a team shares doesn't change because it is debugged. The settings of the IDE keep a copy of them under the id of
     * this descriptor, for the run configurations without their own, as one which is made from the next file to debug.
     * <p>
     * Otherwise they stay where they are kept already, as the session changes them in place: in the run configuration,
     * as {@link DefaultDebugAdapterDescriptor} does without a debug adapter or with one of the project, or in the
     * settings of the IDE, as for a run configuration which doesn't name its debug adapter, which one of a type of a
     * plugin can, or which refers to another one since the session started.
     *
     * @param filters the exception breakpoint filters which the user changed.
     */
    @ApiStatus.Internal
    public void keepExceptionFilterSettings(@NotNull FilterItemSettings filters) {
        var serverDefinition = getServerDefinition();
        if (serverDefinition == null || serverDefinition instanceof ProjectUserDefinedDebugAdapterServerDefinition
                || !(options instanceof DAPRunConfigurationOptions dapOptions)
                || !dapOptions.hasDebugAdapterId()
                || !dapOptions.getServerId().equals(serverIdOfRunConfiguration)) {
            return;
        }
        // The filters which the session shows, which it changes in place
        dapOptions.setExceptionFiltersOfDebugAdapter(filters);
        UserDefinedDebugAdapterServerSettings.getInstance().setFilterSettings(getId(), filters.copy());
    }

    @Override
    public boolean isDebuggableFile(@NotNull VirtualFile file, @NotNull Project project) {
        return serverDefinition != null && serverDefinition.isDebuggableFile(file, project);
    }

    /**
     * Returns whether the given breakpoint is a line breakpoint on a file that is debuggable by this
     * DAP server (see {@link #isDebuggableFile}). This is the shared predicate used both to accept a
     * native line breakpoint (in the DAP breakpoint handler) and to decide whether to forward it
     * during a DAP session (in {@code DAPForwardedLineBreakpointHandler}). It intentionally does not
     * look at the breakpoint's type, so each caller keeps control of its own DAP-type handling.
     */
    public boolean isDebuggableLineBreakpoint(@NotNull XBreakpoint<?> breakpoint, @NotNull Project project) {
        if (!(breakpoint instanceof XLineBreakpoint<?> lineBreakpoint)) {
            return false;
        }
        XSourcePosition sourcePosition = BreakpointPositions.of(lineBreakpoint);
        if (sourcePosition == null) {
            return false;
        }
        return isDebuggableFile(sourcePosition.getFile(), project);
    }

    public @NotNull DAPBreakpointHandlerBase<?> createBreakpointHandler(@NotNull XDebugSession session, Project project) {
        return new DAPBreakpointHandler(session, this, project);
    }

    public @NotNull DAPFunctionBreakpointHandler createFunctionBreakpointHandler(@NotNull XDebugSession session, Project project) {
        return new DAPFunctionBreakpointHandler(session, this, project);
    }

    public @NotNull DAPDataBreakpointHandler createDataBreakpointHandler(@NotNull XDebugSession session, Project project) {
        return new DAPDataBreakpointHandler(session, this, project);
    }

    /**
     * Creates the handler of the breakpoints of the Disassembly view, which the guide doesn't describe as a breakpoint
     * handler of a plugin: it stays experimental while the other handlers of this descriptor are stable (#2750).
     *
     * @param session the debug session.
     * @param project the project.
     * @return the handler of the breakpoints of the Disassembly view.
     */
    @ApiStatus.Experimental
    public @NotNull DisassemblyBreakpointHandlerBase<?> createDisassemblyBreakpointHandler(@NotNull XDebugSession session, Project project) {
        return new DisassemblyBreakpointHandler(session, this, project);
    }

    public @NotNull XDebuggerEditorsProvider createDebuggerEditorsProvider(@Nullable FileType fileType,
                                                                           @NotNull DAPDebugProcess debugProcess) {
        return new DAPDebuggerEditorsProvider(fileType, debugProcess);
    }

    /**
     * Returns true if Evaluate Expression evaluates while the program runs, with no stopped frame to evaluate in. It
     * then sends an 'evaluate' request with the context {@code repl} and no 'frameId', which DAP evaluates in the global
     * scope: the same request as a line typed in the Debug console while the program runs.
     * <p>
     * A Debug Adapter which takes such a line as the input of the running program, as one that passes the lines of the
     * Debug console to the program's standard input, can't tell the two apart: it would take an expression to evaluate
     * as a line of input. Its descriptor returns false: Evaluate Expression is then not available while the program
     * runs, as before LSP4IJ 0.31.0. Evaluation in a stopped frame, watches, the values shown by hovers and the lines of
     * the Debug console are the same either way.
     *
     * @return true if Evaluate Expression evaluates while the program runs, which is the default.
     * @since 0.31.1
     */
    public boolean isGlobalEvaluationEnabled() {
        return true;
    }

    /**
     * Returns true if "Installer" tab must be shown and false otherwise.
     *
     * @return true if "Installer" tab must be shown and false otherwise.
     */
    public boolean isShowInstallerTab() {
        return false;
    }
}
