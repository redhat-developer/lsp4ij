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
package com.redhat.devtools.lsp4ij.dap;

import com.google.gson.JsonParseException;
import com.intellij.execution.ExecutionResult;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.filters.HyperlinkInfo;
import com.intellij.execution.process.BaseProcessHandler;
import com.intellij.execution.process.ProcessEvent;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.process.ProcessListener;
import com.intellij.execution.process.ProcessTerminatedListener;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.execution.runners.ExecutionUtil;
import com.intellij.execution.ui.ConsoleView;
import com.intellij.execution.ui.ConsoleViewContentType;
import com.intellij.execution.ui.ExecutionConsole;
import com.intellij.execution.ui.RunContentManager;
import com.intellij.execution.ui.RunnerLayoutUi;
import com.intellij.execution.ui.layout.PlaceInGrid;
import com.intellij.icons.AllIcons;
import com.intellij.ide.actions.ShowLogAction;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.Anchor;
import com.intellij.openapi.actionSystem.Constraints;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.progress.util.ProgressIndicatorUtils;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.text.HtmlChunk;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.AppUIUtil;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.content.Content;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.xdebugger.XDebugProcess;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.XSourcePosition;
import com.intellij.xdebugger.breakpoints.XBreakpoint;
import com.intellij.xdebugger.breakpoints.XBreakpointHandler;
import com.intellij.xdebugger.breakpoints.XBreakpointType;
import com.intellij.xdebugger.breakpoints.XLineBreakpoint;
import com.intellij.xdebugger.breakpoints.XLineBreakpointType;
import com.redhat.devtools.lsp4ij.LSPNotificationConstants;
import com.redhat.devtools.lsp4ij.dap.breakpoints.DAPBreakpointTypeBase;
import com.redhat.devtools.lsp4ij.dap.breakpoints.DAPForwardedLineBreakpointHandler;
import com.intellij.xdebugger.evaluation.XDebuggerEditorsProvider;
import com.intellij.xdebugger.evaluation.XDebuggerEvaluator;
import com.intellij.xdebugger.frame.XStackFrame;
import com.intellij.xdebugger.frame.XSuspendContext;
import com.intellij.xdebugger.stepping.XSmartStepIntoHandler;
import com.intellij.xdebugger.ui.XDebugTabLayouter;
import com.redhat.devtools.lsp4ij.dap.breakpoints.DAPBreakpointHandlerBase;
import com.redhat.devtools.lsp4ij.dap.breakpoints.DAPDataBreakpointHandler;
import com.redhat.devtools.lsp4ij.dap.breakpoints.DAPExceptionBreakpointsPanel;
import com.redhat.devtools.lsp4ij.dap.breakpoints.DAPFunctionBreakpointHandler;
import com.redhat.devtools.lsp4ij.dap.breakpoints.RunToCursorBreakpoint;
import com.redhat.devtools.lsp4ij.dap.client.DAPClient;
import com.redhat.devtools.lsp4ij.dap.client.DAPDropFrameHandler;
import com.redhat.devtools.lsp4ij.dap.client.DAPStackFrame;
import com.redhat.devtools.lsp4ij.dap.client.DAPSuspendContext;
import com.redhat.devtools.lsp4ij.dap.client.files.DAPFileRegistry;
import com.redhat.devtools.lsp4ij.dap.client.files.DAPSourceReferencePosition;
import com.redhat.devtools.lsp4ij.dap.client.variables.DAPValueFormat;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPCommandLineState;
import com.redhat.devtools.lsp4ij.dap.console.DAPConsoleView;
import com.redhat.devtools.lsp4ij.dap.console.DAPOutputDecoder;
import com.redhat.devtools.lsp4ij.dap.console.DAPTraceConsoleView;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptor;
import com.redhat.devtools.lsp4ij.dap.descriptors.DefaultDebugAdapterDescriptor;
import com.redhat.devtools.lsp4ij.dap.disassembly.DAPAlternativeSourceHandler;
import com.redhat.devtools.lsp4ij.dap.disassembly.DisassemblyFile;
import com.redhat.devtools.lsp4ij.dap.disassembly.breakpoints.DisassemblyBreakpointHandlerBase;
import com.redhat.devtools.lsp4ij.dap.evaluation.DAPGlobalEvaluator;
import com.redhat.devtools.lsp4ij.dap.settings.ui.DebugSessionCommandLineUpdater;
import com.redhat.devtools.lsp4ij.dap.sources.LoadedSourcesPanel;
import com.redhat.devtools.lsp4ij.dap.sources.ModulesPanel;
import com.redhat.devtools.lsp4ij.dap.stepping.DAPReverseContinueAction;
import com.redhat.devtools.lsp4ij.dap.stepping.DAPSmartStepIntoHandler;
import com.redhat.devtools.lsp4ij.dap.stepping.DAPStepBackAction;
import com.redhat.devtools.lsp4ij.dap.stepping.DAPStepIntoVariant;
import com.redhat.devtools.lsp4ij.dap.stepping.DAPStepOnlyCurrentThreadAction;
import com.redhat.devtools.lsp4ij.dap.threads.ThreadsPanel;
import com.redhat.devtools.lsp4ij.installation.CommandLineUpdater;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.installation.updates.InstalledReleases;
import com.redhat.devtools.lsp4ij.internal.CancellationSupport;
import com.redhat.devtools.lsp4ij.internal.CompletableFutures;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import com.redhat.devtools.lsp4ij.settings.ui.InstallerPanel;
import com.redhat.devtools.lsp4ij.ui.FormPanelBuilder;
import org.eclipse.lsp4j.debug.BreakpointLocation;
import org.eclipse.lsp4j.debug.LoadedSourceEventArguments;
import org.eclipse.lsp4j.debug.Module;
import org.eclipse.lsp4j.debug.ModuleEventArguments;
import org.eclipse.lsp4j.debug.Source;
import org.eclipse.lsp4j.debug.SteppingGranularity;
import org.eclipse.lsp4j.debug.Thread;
import org.eclipse.lsp4j.debug.ThreadEventArguments;
import org.eclipse.lsp4j.debug.services.IDebugProtocolServer;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.annotations.PropertyKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Debug Adapter Protocol (DAP) debug process.
 */
public class DAPDebugProcess extends XDebugProcess implements Disposable {

    private static final Logger LOGGER = LoggerFactory.getLogger(DAPDebugProcess.class);

    /**
     * The exit code of the debugged program, which the debug adapter reports with the DAP 'exited' event. It is put on
     * the process handler of the session, which is the debug adapter's: the handler LSP4IJ creates shows it when the
     * process ends, and a custom one can read it.
     */
    public static final Key<Integer> PROGRAM_EXIT_CODE = Key.create("lsp4ij.dap.programExitCode");
    // The 'restart' of the 'terminated' event which asked to run the configuration again, on the run configuration,
    // which the next run of it sends as '__restart' in 'launch' or 'attach'
    private static final Key<Object> RESTART_DATA = Key.create("lsp4ij.dap.restartData");

    /**
     * The ID of IntelliJ's "Step Out" action, which Step Back and Reverse Continue follow in the toolbar of the debug
     * session.
     */
    private static final String STEP_OUT_ACTION_ID = "StepOut";

    /**
     * Keeps the exit code that a DAP session's 'exited' event reports on the session's process handler, under
     * {@link #PROGRAM_EXIT_CODE}. The child sessions that 'startDebugging' starts share that process: the exit code of
     * the session that started them wins, and a child's is kept only until that session reports one.
     *
     * @param processHandler the process handler of the debug session.
     * @param exitCode       the exit code that the 'exited' event reports.
     * @param childSession   true for a child session started with 'startDebugging', and false otherwise.
     */
    public static void keepProgramExitCode(@NotNull ProcessHandler processHandler, int exitCode, boolean childSession) {
        if (childSession) {
            processHandler.putUserDataIfAbsent(PROGRAM_EXIT_CODE, exitCode);
        } else {
            processHandler.putUserData(PROGRAM_EXIT_CODE, exitCode);
        }
    }

    private final @NotNull DAPCommandLineState dapState;
    private final @NotNull ExecutionResult executionResult;
    private final @NotNull XDebuggerEditorsProvider editorsProvider;
    private final @NotNull DAPBreakpointHandlerBase<?> breakpointHandler;
    private final @NotNull DAPFunctionBreakpointHandler functionBreakpointHandler;
    private final @NotNull DAPDataBreakpointHandler dataBreakpointHandler;

    private final @NotNull RunToCursorBreakpoint runToCursorBreakpoint;
    private final @NotNull DebugAdapterDescriptor serverDescriptor;
    private final @NotNull DAPServerReadyTracker serverReadyFuture;
    private final ThreadsPanel threadsPanel;
    private final @NotNull LoadedSourcesPanel<DAPClient> loadedSourcesPanel;
    private final @NotNull ModulesPanel<DAPClient> modulesPanel;

    /**
     * The layout of the debug tab, which the Loaded Sources and Modules tabs are added to once the DAP server reports
     * loaded sources or modules.
     */
    private volatile @Nullable RunnerLayoutUi layoutUi;
    // The "Installer" tab of the session, once the layout has it
    private volatile @Nullable Content installerContent;
    // Whether the DAP server reported loaded sources, or modules, which may be before the layout of the debug tab exists
    private volatile boolean loadedSourcesReported;
    private volatile boolean modulesReported;
    private final AtomicBoolean loadedSourcesShown = new AtomicBoolean();
    private final AtomicBoolean modulesShown = new AtomicBoolean();

    // Disassembly
    private final @NotNull DisassemblyBreakpointHandlerBase<?> disassemblyBreakpointHandler;

    // Native line breakpoints (JS, Python, …) forwarded to the DAP server on mapped files
    private final @NotNull java.util.List<XBreakpointHandler<?>> forwardedBreakpointHandlers;
    private final @NotNull DAPAlternativeSourceHandler alternativeSourceHandler;
    private final long sessionId;

    // Smart Step Into
    private DAPSmartStepIntoHandler smartStepIntoHandler;

    // Debug console: the evaluations of the lines typed in it, one after the other, guarded by consoleLock
    private @NotNull CompletableFuture<?> consoleEvaluations = CompletableFuture.completedFuture(null);
    // Debug console: whether what it printed last ends its line, so that a message of LSP4IJ's own starts a line
    private final Object consoleLock = new Object();
    private boolean consoleLineEnded = true;
    // The trace of the session, which the EDT prints in the tab "DAP Trace" (#2923), in the order of the messages
    private final Queue<TracedMessage> tracedMessages = new ConcurrentLinkedQueue<>();
    // The console and the content of that tab, both only used on the EDT: null without a trace, and the content also
    // until the layout of the debug tab exists, which can be after the first messages
    private @Nullable DAPTraceConsoleView traceConsole;
    private @Nullable Content traceContent;

    // Reset Frame
    private final @NotNull DAPDropFrameHandler dropFrameHandler;

    // Volatile, as the start task checks whether the process is stopping after it sets it (#2509)
    private volatile @Nullable CompletableFuture<Void> connectToServerFuture;
    // The task which connects to the DAP server, which start() runs once
    private final @NotNull Task.Backgroundable startTask;
    private final AtomicBoolean started = new AtomicBoolean();
    private volatile Status status;
    private final Object statusLock = new Object();
    private Supplier<TransportStreams> streamsSupplier;
    // Whether the first session talks with the debug adapter over its standard input and output
    private volatile boolean stdioTransport;
    // Set by the task which starts the debug session, and read by stop(), which another thread can run
    private volatile DAPClient parentClient;
    // The evaluator of Evaluate Expression while the program runs
    private @Nullable DAPGlobalEvaluator globalEvaluator;
    private final CompletableFuture<Void> stopCompletion = new CompletableFuture<>();
    // Whether the debug adapter's process ended by itself, and what it wrote to its error output
    private final @NotNull DAPAdapterExitListener adapterExit;
    // How long a debug session which stops before its debug adapter answered 'initialize' waits for the process of the
    // debug adapter to end, as one which closed its connection as it ended
    private static final long START_FAILURE_WAIT_MILLIS = 2000;
    private final @NotNull DAPValueFormat valueFormat = new DAPValueFormat();
    private volatile boolean stepOnlyCurrentThread;
    // Whether this session debugs, and not only runs, the program
    private final boolean isDebug;

    public DAPDebugProcess(@NotNull DAPCommandLineState dapState,
                           @NotNull XDebugSession session,
                           @NotNull ExecutionResult executionResult,
                           boolean isDebug) {
        super(session);
        this.isDebug = isDebug;
        // IntelliJ offers Pause only for a debug process that says it can pause, and every debug adapter must answer
        // the pause request, for which DAP has no capability (#2365). A run without debugging (noDebug) can't pause.
        session.setPauseActionSupported(isDebug);
        this.sessionId = System.currentTimeMillis();
        this.dapState = dapState;
        var project = getSession().getProject();
        this.executionResult = executionResult;
        this.serverDescriptor = dapState.getServerDescriptor();
        this.editorsProvider = serverDescriptor.createDebuggerEditorsProvider(dapState.getFileType(), this);
        this.breakpointHandler = serverDescriptor.createBreakpointHandler(session, project);
        this.forwardedBreakpointHandlers = createForwardedBreakpointHandlers(breakpointHandler, serverDescriptor, project);
        this.functionBreakpointHandler = serverDescriptor.createFunctionBreakpointHandler(session, project);
        this.dataBreakpointHandler = serverDescriptor.createDataBreakpointHandler(session, project);
        this.runToCursorBreakpoint = new RunToCursorBreakpoint(breakpointHandler);
        this.disassemblyBreakpointHandler = serverDescriptor.createDisassemblyBreakpointHandler(session, project);
        this.alternativeSourceHandler = new DAPAlternativeSourceHandler(this);
        this.threadsPanel = new ThreadsPanel(this);
        this.dropFrameHandler = new DAPDropFrameHandler(this);
        this.loadedSourcesPanel = new LoadedSourcesPanel<>(this::openLoadedSource);
        this.modulesPanel = new ModulesPanel<>();
        this.status = Status.NONE;
        if (executionResult.getProcessHandler() instanceof DAPAdapterProcessHandler handler) {
            handler.setStopAction(this::beginStop);
        }

        // At this step, the DAP server process is launched (but we don't know if the process is started correctly)
        serverReadyFuture = DAPServerReadyTracker.getServerReadyTracker(getProcessHandler());
        // Before the session tells the process that it has started, from when its output is read
        this.adapterExit = DAPAdapterExitListener.attach(getProcessHandler());
        Integer port = serverReadyFuture.getPort();
        String address = serverReadyFuture.getAddress();
        String taskTitle = getStartingServerTaskTitle(dapState.getFile(), dapState.getServerName(), address, port, dapState.getDebugMode());
        // Resolved here (not inside the background task) because it accesses DataContext, which requires a read action
        Map<String, Object> resolvedParams = Map.of();
        Exception unresolvedParams = null;
        try {
            resolvedParams = dapState.getDAPParameters();
        } catch (Exception e) {
            unresolvedParams = e;
        }
        var dapParameters = resolvedParams;
        // DAP parameters which can't be resolved, as ones which aren't valid JSON, end the session before it sends the
        // launch or attach request, instead of sending it with none (#2499)
        var dapParametersError = unresolvedParams;
        // Taken once, by the run that a 'terminated' event with 'restart' started
        Object restartData = takeRestartData(dapState.getEnvironment());

        startTask = new Task.Backgroundable(project, taskTitle, true) {

            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                advanceStatus(Status.STARTING);
                print(taskTitle, ConsoleViewContentType.SYSTEM_OUTPUT);
                if (dapParametersError != null) {
                    LOGGER.warn("Cannot resolve the DAP parameters of '{}'", dapState.getServerName(), dapParametersError);
                    print(DAPBundle.message("dap.session.parameters.unresolved", getErrorText(dapParametersError)),
                            ConsoleViewContentType.ERROR_OUTPUT);
                    // Ends the debug adapter which the run started, as the session ends
                    stop();
                    return;
                }

                // The Debug server is launched, create a DAP client and connect to the server when it is ready:
                // - wait for socket port
                // - or wait for some ms

                try {
                    // Wait for DAP server is ready...
                    serverReadyFuture.track();
                    // Throws a failure for the catch below to print, unlike CompletableFutures.awaitWithCheckCanceled
                    ProgressIndicatorUtils.awaitWithCheckCanceled(serverReadyFuture);
                    if (CompletableFutures.isDoneNormally(serverReadyFuture)) {
                        // At this step the DAP server is started and ready to consume it with DAP clients

                        // 1. get socket stream or simple stream
                        streamsSupplier = () -> {
                            try {
                                // Call again serverReadyFuture.getPort() because the trace tracker could extract it.
                                // ex: with Go DAP server, the server start command doesn't define some port, but the DAP server generates
                                // the following trace "DAP server listening at: 127.0.0.1:51694"
                                Integer port = serverReadyFuture.getPort();
                                stdioTransport = port == null;
                                return getTransportStreams(executionResult, serverReadyFuture.getAddress(), port);
                            } catch (IOException e) {
                                throw new RuntimeException(e);
                            }
                        };

                        // 2. Connect DAP client to the DAP server by using Socket port or simple streams.
                        DebugMode debugMode = dapState.getRequest(dapParameters);
                        ServerTrace serverTrace = dapState.getServerTrace();
                        var parameters = launchOrAttachArguments(dapParameters, debugMode, isDebug);
                        if (restartData != null) {
                            // DAP: "the value of the restart attribute of the terminated event"
                            parameters.put("__restart", restartData);
                        }
                        parentClient = serverDescriptor.createClient(DAPDebugProcess.this, parameters, isDebug, debugMode, serverTrace, null);
                        // Stopped since the wait for the server ended: the dispose() of the stop may have run before
                        // there was a client to end, and nothing else would end it (#2509). parentClient is set before
                        // this check, and stop() marks the process stopping before its dispose() reads parentClient,
                        // both volatile: so the check or that dispose() ends the client, or both, which is harmless
                        if (isStopping()) {
                            parentClient.dispose();
                            return;
                        }
                        connectToServerFuture = parentClient.connectToServer(indicator);
                        // Stopped while the client connected: the dispose() of the stop may have run before this
                        // future was set, and then nothing would cancel it, and this task would wait for good for an
                        // answer to 'initialize' (#2509). The same ordering as above holds
                        if (isStopping()) {
                            CancellationSupport.cancel(connectToServerFuture);
                            return;
                        }

                        // Wait for DAP client is connecting to the DAP server...
                        ProgressIndicatorUtils.awaitWithCheckCanceled(connectToServerFuture);
                        advanceStatus(Status.STARTED);

                        // Refresh Threads panel
                        parentClient
                                .getThreads(true);
                    }
                } catch (ProcessCanceledException e) {
                    stop();
                    throw e;
                } catch (CancellationException e) {
                    // Ignore error
                    stop();
                } catch (Throwable e) {
                    Throwable throwable = e;
                    if (throwable instanceof ExecutionException && throwable.getCause() != null) {
                        throwable = throwable.getCause();
                    }
                    // A DAP server which printed no line that matches its ready pattern, and then nothing for the
                    // timeout, didn't start: the stop says so, as for the other DAP servers which didn't start. Nor did
                    // the start fail when the user stopped the session meanwhile: the debug adapter then answers the
                    // 'launch' which the stop interrupted with an error
                    if (serverReadyFuture.getNotReadyFailure() == null && !adapterExit.isAskedToEnd()) {
                        print(throwable.getMessage(), ConsoleViewContentType.LOG_ERROR_OUTPUT);
                    }
                    stop();
                }
            }
        };
        // A session which IntelliJ initializes without its tab, as one that shows its tool window only once it is
        // suspended, isn't told sessionInitialized() before then: its process handler is started once the session has
        // its debug process. The start goes to a pooled thread, as the task may run at once in a headless IDE, and the
        // process handler reads the output of the process, which the task may wait for, only once its listeners return
        getProcessHandler().addProcessListener(new ProcessListener() {
            @Override
            public void startNotified(@NotNull ProcessEvent event) {
                AppExecutorUtil.getAppExecutorService().execute(DAPDebugProcess.this::start);
            }
        });
    }

    /**
     * Connects to the DAP server once IntelliJ has initialized the session. IntelliJ creates this process before it
     * sets it on its session ({@code XDebugSessionImpl.init}): connecting earlier let a DAP server which stops the
     * program as soon as it is configured report the stop to a session without its debug process, whose
     * {@code getDebugProcess()} throws, so that the session didn't show the stop.
     */
    @Override
    public void sessionInitialized() {
        super.sessionInitialized();
        start();
    }

    /**
     * Connects to the DAP server, once: when IntelliJ has initialized the session, or when it starts the process
     * handler, which it does once the session has its debug process.
     */
    private void start() {
        if (started.compareAndSet(false, true)) {
            ProgressManager.getInstance().run(startTask);
        }
    }

    /**
     * Ends what this debug process acquired when IntelliJ failed to initialize its session, as when a breakpoint threw
     * as it was registered (#2654): IntelliJ then neither tells it that the session is initialized nor starts its process
     * handler, and only those connect to the debug adapter, which the stop of the session would end. A start which
     * comes later connects to nothing. Does nothing once the start has come.
     *
     * @return true if the start hadn't come, and what it would have used is ended, false otherwise.
     */
    @ApiStatus.Internal
    public boolean abortStart() {
        if (!started.compareAndSet(false, true)) {
            return false;
        }
        dispose();
        return true;
    }

    /**
     * Returns the title of the task which starts the DAP server, also printed in the console.
     *
     * @param file       the file of the run configuration, or null or blank when it has none.
     * @param serverName the name of the DAP server, or null.
     * @param address    the address of the DAP server, or null.
     * @param port       the port of the DAP server, or null.
     * @param debugMode  launch or attach.
     * @return the title, such as "Launching 'test.ts' with 'VSCode JS Debug' at 127.0.0.1:9999".
     */
    static @NlsContexts.ProgressTitle @NotNull String getStartingServerTaskTitle(@Nullable String file,
                                                                                 @Nullable String serverName,
                                                                                 @Nullable String address,
                                                                                 @Nullable Integer port,
                                                                                 @NotNull DebugMode debugMode) {
        // Ex :
        // Launching 'test.ts' with 'VSCode JS Debug' at 9999 port...
        // Attaching 'test.ts' with 'VSCode JS Debug' at 9999 port...
        StringBuilder title = new StringBuilder(debugMode == DebugMode.ATTACH ? "Attaching" : "Launching");

        // Add file info. A run configuration whose file field is empty has an empty file, not a null one
        boolean hasFile = file != null && !file.isBlank();
        if (hasFile) {
            int index = file.lastIndexOf('/');
            if (index == -1) {
                index = file.lastIndexOf('\\');
            }
            title.append(" '");
            title.append(index != -1 ? file.substring(index + 1) : file);
            title.append("'");
        }

        // Add server info
        title.append(" ");
        if (hasFile) {
            title.append("with ");
        }
        title.append("'");
        title.append(serverName == null ? "DAP server" : serverName);
        title.append("'");

        // Add port info
        if (address != null || port != null) {
            title.append(" at ");
            if (address != null) {
                title.append(address);
                if (port != null) {
                    title.append(":");
                }
            }
            if (port != null) {
                title.append(port);
            }
        }

        return title.toString();
    }

    static TransportStreams getTransportStreams(@NotNull ExecutionResult executionResult,
                                                @Nullable String address,
                                                @Nullable Integer port) throws IOException {
        if (port != null) {
            if (executionResult.getExecutionConsole() instanceof DAPConsoleView console) {
                // The DAP messages go through the socket, so the process output carries none
                console.setSocketTransport();
            }
            if (executionResult.getProcessHandler() instanceof DAPAdapterProcessHandler adapterProcess) {
                // As a debug adapter started on a port of its configuration: its stop won't wait for an EOF it doesn't read
                adapterProcess.setSocketTransport();
            }
            // Without an address, both loopback addresses, as a DAP server which listens on localhost can have either
            return new TransportStreams.SocketTransportStreams(address, port);
        }
        if (executionResult.getExecutionConsole() instanceof DAPConsoleView console) {
            // The DAP messages go through the process's standard output, which the DAP client reads from now on: the
            // console doesn't print them, before the client reads them, so that none leaks into it (#2494)
            console.setStdioTransport();
        }
        var processHandler = executionResult.getProcessHandler();
        DAPProcessListener processListener = new DAPProcessListener();
        processHandler.addProcessListener(processListener);
        return new TransportStreams.DefaultTransportStreams(processListener.getInputStream(), processHandler.getProcessInput());
    }

    @Override
    public @NotNull XDebuggerEditorsProvider getEditorsProvider() {
        return editorsProvider;
    }

    @Nullable
    @Override
    protected ProcessHandler doGetProcessHandler() {
        // Override this method to see traces of the DAP client process (ex: start command, Listening on ...) in the console.
        return executionResult.getProcessHandler();
    }

    @Override
    public @NotNull ExecutionConsole createConsole() {
        // Override this method to avoid creating a new console and use the console from the execution result.
        var console = executionResult.getExecutionConsole();
        if (console instanceof DAPConsoleView dapConsole) {
            // A line typed in the console is evaluated by the debug adapter, as VS Code's Debug Console does
            dapConsole.setInputHandler(this::evaluateConsoleLine);
        }
        return console;
    }

    /**
     * Sends a line typed in the debug console to the debug adapter as an evaluate request with the context repl, in
     * the selected stack frame when the program is stopped, and else in the DAP session which Evaluate Expression
     * evaluates in, and prints its result, or the adapter's error, in the console. The lines are evaluated one after
     * the other, so that the adapter gets them, and the console shows their results, in the order they were typed.
     *
     * @param line the typed line, without its line end.
     */
    private void evaluateConsoleLine(@NotNull String line) {
        DAPStackFrame frame = getCurrentDapStackFrame();
        DAPClient client;
        if (frame != null) {
            client = frame.getClient();
        } else if (parentClient == null) {
            // Typed before the debug session made its client: the line is not dropped silently
            print(DAPClient.CONSOLE_LINE_NOT_SENT, ConsoleViewContentType.ERROR_OUTPUT);
            return;
        } else {
            // While the program runs, the session which Evaluate Expression evaluates in: in a tree of DAP sessions, as
            // vscode-js-debug starts, the root runs no program, and the session of the process or the page does (#2679)
            DAPGlobalEvaluator.Target target = DAPGlobalEvaluator.getTarget(parentClient);
            if (target.client() == null) {
                print(target.error(), ConsoleViewContentType.ERROR_OUTPUT);
                return;
            }
            client = target.client();
        }
        Integer frameId = frame != null ? frame.getFrameId() : null;
        synchronized (consoleLock) {
            consoleEvaluations = consoleEvaluations
                    .handle((ignored, previousError) -> null)
                    // A line still queued when the session stops is not sent to the debug adapter it terminates
                    .thenCompose(ignored -> status == Status.STOPPING || status == Status.STOPPED ?
                            CompletableFuture.completedFuture(null) : client.evaluateConsoleLine(line, frameId))
                    .whenComplete((result, error) -> {
                        if (error != null) {
                            Throwable cause = error instanceof CompletionException && error.getCause() != null ?
                                    error.getCause() : error;
                            print(cause.getMessage(), ConsoleViewContentType.ERROR_OUTPUT);
                        } else if (result != null) {
                            printText(result, ConsoleViewContentType.NORMAL_OUTPUT, true);
                        }
                    });
        }
    }

    @Override
    public void stop() {
        beginStop();
    }

    private @NotNull CompletableFuture<Void> beginStop() {
        runToCursorBreakpoint.ended();
        if (!markStopping()) {
            return stopCompletion;
        }
        if (getProcessHandler() instanceof DAPAdapterProcessHandler adapterProcess) {
            // Before the stop can block on the adapter's stdin, also when the adapter ended the session itself
            adapterProcess.startForcedTerminationDeadline();
        }
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            Throwable failure = null;
            try {
                StartFailureMessage startFailure = getStartFailure();
                if (startFailure != null) {
                    print(startFailure.plain(), ConsoleViewContentType.ERROR_OUTPUT);
                    notifyStartFailure(startFailure.body());
                }
                DAPClient client = parentClient;
                if (client != null) {
                    var handler = getProcessHandler();
                    if (handler instanceof BaseProcessHandler<?> process && !process.getProcess().isAlive()) {
                        // A normal adapter exit can be observed before the protocol reader sees its EOF.
                        client.dispose();
                    } else {
                        client.terminateAsync().get();
                    }
                }
                if (startFailure == null) {
                    // Neutral wording: a session may end before it connected. Process exit is reported by its handler.
                    print(DAPBundle.message("dap.shutdown.session.ended"), ConsoleViewContentType.SYSTEM_OUTPUT);
                }
            } catch (Exception e) {
                // The failure of the end of the session, not the ExecutionException of the wait for it
                failure = e instanceof ExecutionException && e.getCause() != null ? e.getCause() : e;
                print(DAPBundle.message("dap.shutdown.request.failed", failure.getMessage()),
                        ConsoleViewContentType.ERROR_OUTPUT);
            } finally {
                try {
                    dispose();
                } catch (RuntimeException e) {
                    failure = e;
                    print(DAPBundle.message("dap.shutdown.cleanup.failed", e.getMessage()), ConsoleViewContentType.ERROR_OUTPUT);
                }
                status = Status.STOPPED;
                if (failure == null) {
                    stopCompletion.complete(null);
                } else {
                    stopCompletion.completeExceptionally(failure);
                }
                // Completion must precede session.stop(): it can reenter the owned process handler.
                XDebugSession session = getSession();
                if (session != null) {
                    session.stop();
                }
            }
        });
        return stopCompletion;
    }

    /**
     * Returns the message which says that the debug adapter ended by itself before it answered the 'initialize'
     * request, so that the debug session never started, with its exit code and the end of its error output, as a
     * debug adapter which {@code node} runs ends when {@code node} starts but fails (#2481), or null if it didn't. A debug
     * adapter which closed its connection before it answered, and whose process goes on running for longer than the
     * session waits for it to end, or which LSP4IJ didn't start, as one that an attach connects to, didn't start either:
     * the message then says that it closed its connection before the debug session could start (#2503), which also
     * fits a debug adapter that answered 'initialize' with an error before it closed it, whose error only the trace
     * shows. A debug adapter which ends after it has answered, as at the end of the program, or which the session asked
     * to end, as the Stop button asks, is no failure to start.
     * Nor did a debug adapter start which printed lines, none of which matches its ready pattern, and then nothing for
     * the timeout, as one whose pattern doesn't match what it prints: the message names the pattern and the last lines
     * that it printed (#2633).
     *
     * @return the message of a debug adapter which ended before it could start the debug session, or null.
     */
    private @Nullable StartFailureMessage getStartFailure() {
        DAPClient client = parentClient;
        if (client != null && client.hasAnsweredInitialize()) {
            return null;
        }
        var notReady = serverReadyFuture.getNotReadyFailure();
        if (notReady != null) {
            // Its process may run on, waiting for its client, until the stop ends it: not waited for as below
            return getNotReadyMessage(notReady);
        }
        var processHandler = getProcessHandler();
        if (processHandler instanceof BaseProcessHandler<?> && !processHandler.isProcessTerminated()
                && !adapterExit.isAskedToEnd()) {
            // A debug adapter which talks over a socket closes its connection as its process ends: the session can
            // stop as its connection closes, before IntelliJ has seen the process end, with its exit code and the end
            // of its error output. Its process may even look alive still, as one which ends hasn't been reaped yet
            processHandler.waitFor(START_FAILURE_WAIT_MILLIS);
        }
        boolean endedByItself = adapterExit.hasEndedByItself();
        // The session stops as the connection closes, and the Stop button stops it while the connection is open
        boolean closedItsConnection = !endedByItself && client != null && client.isConnectionClosed()
                && !adapterExit.isAskedToEnd();
        if (!endedByItself && !closedItsConnection) {
            return null;
        }
        String serverName = dapState.getServerName();
        StartFailureMessage message;
        if (endedByItself) {
            Integer exitCode = getProcessHandler().getExitCode();
            String exit = exitCode != null ? ProcessTerminatedListener.stringifyExitCode(exitCode) : "?";
            message = serverName != null
                    ? StartFailureMessage.localized("dap.session.adapter.exited", serverName, exit)
                    : StartFailureMessage.localized("dap.session.adapter.exited.unnamed", exit);
        } else {
            message = serverName != null
                    ? StartFailureMessage.localized("dap.session.adapter.closed", serverName)
                    : StartFailureMessage.localized("dap.session.adapter.closed.unnamed");
        }
        String errorOutput = adapterExit.getErrorOutputEnd();
        if (!errorOutput.isEmpty()) {
            message = message.append("\n" + DAPBundle.message("dap.session.adapter.exited.errorOutput")
                    + "\n" + errorOutput);
        }
        return message;
    }

    /**
     * Returns the message which says that the debug adapter printed no line that matches its ready pattern, and then
     * nothing for the timeout, so that the debug session could not start, with the pattern and the last lines that it
     * printed.
     */
    private @NotNull StartFailureMessage getNotReadyMessage(@NotNull DAPServerReadyTracker.NotReadyException notReady) {
        String serverName = dapState.getServerName();
        long seconds = notReady.getTimeout().toSeconds();
        StartFailureMessage message = (serverName != null
                ? StartFailureMessage.localized("dap.session.adapter.notReady", serverName, notReady.getPattern(), seconds)
                : StartFailureMessage.localized("dap.session.adapter.notReady.unnamed", notReady.getPattern(), seconds))
                .append("\n");
        List<String> printedLines = notReady.getPrintedLines();
        if (printedLines.isEmpty()) {
            message = message.append(DAPBundle.message("dap.session.adapter.notReady.blankOutput"));
        } else {
            message = message.append(DAPBundle.message("dap.session.adapter.notReady.output")
                    + "\n" + String.join("\n", printedLines));
        }
        return message;
    }

    private record StartFailureMessage(String plain, String body) {
        private static StartFailureMessage localized(@PropertyKey(resourceBundle = DAPBundle.BUNDLE) String key, Object... params) {
            return new StartFailureMessage(DAPBundle.messagePlain(key, params), DAPBundle.messageHtmlBody(key, params));
        }

        private StartFailureMessage append(String text) {
            return new StartFailureMessage(plain + text, body + HtmlChunk.text(text).toString().replace("\n", "<br>"));
        }
    }

    /**
     * Shows the given message of a debug adapter which ended before it could start the debug session in a balloon, as
     * the console of the session can be hidden behind the other tabs of the Debug tool window.
     *
     * @param message the already escaped HTML fragment, which can have several lines.
     */
    private void notifyStartFailure(@NotNull String message) {
        new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                DAPBundle.message("dap.session.adapter.exited.title"),
                message,
                NotificationType.ERROR)
                .notify(getProject());
    }

    /**
     * Marks the debug process as stopping, and returns true unless it was stopping or stopped already. Two sessions of
     * a tree can end at the same time, and each asks the debug process to stop: only the first one disposes it.
     */
    private boolean markStopping() {
        synchronized (statusLock) {
            if (status == Status.STOPPING || status == Status.STOPPED) {
                return false;
            }
            status = Status.STOPPING;
            return true;
        }
    }

    /**
     * Advances a starting debug process to the given status, unless it has been asked to stop meanwhile: a stop which
     * runs while the debug process starts must not be undone.
     *
     * @param next the next status, STARTING or STARTED.
     */
    private void advanceStatus(@NotNull Status next) {
        synchronized (statusLock) {
            if (status != Status.STOPPING && status != Status.STOPPED) {
                status = next;
            }
        }
    }

    /**
     * Returns true once the debug process has been asked to stop: it is stopping, or it has stopped.
     *
     * @return true once the debug process has been asked to stop, and false otherwise.
     */
    public boolean isStopping() {
        return status == Status.STOPPING || status == Status.STOPPED;
    }

    @Override
    public void startStepOver(@Nullable XSuspendContext context) {
        if (context instanceof DAPSuspendContext dapContext) {
            Integer threadId = dapContext.getThreadId();
            if (threadId != null) {
                DAPClient client = dapContext.getClient();
                var granularity = getSteppingGranularity(client);
                client.next(threadId, granularity, dapContext);
            }
        }
    }

    @Override
    public void startStepOut(@Nullable XSuspendContext context) {
        if (context instanceof DAPSuspendContext dapContext) {
            Integer threadId = dapContext.getThreadId();
            if (threadId != null) {
                DAPClient client = dapContext.getClient();
                var granularity = getSteppingGranularity(client);
                client.stepOut(threadId, granularity, dapContext);
            }
        }
    }

    @Override
    public void startStepInto(@Nullable XSuspendContext context) {
        if (context instanceof DAPSuspendContext dapContext) {
            Integer threadId = dapContext.getThreadId();
            if (threadId != null) {
                DAPClient client = dapContext.getClient();
                var granularity = getSteppingGranularity(client);
                client.stepIn(threadId, null, granularity, dapContext);
            }
        }
    }

    /**
     * Steps the thread of the given suspend context back, with the 'stepBack' request of its debug adapter, when the
     * debug adapter supports it (supportsStepBack). As the other steps, it steps by instruction while the disassembly
     * is shown, and resumes only its thread when "Step Only the Current Thread" is selected.
     *
     * @param context the suspend context of the debug session, or null when it is not suspended.
     */
    public void startStepBack(@Nullable XSuspendContext context) {
        if (canRunBackwards(context) && context instanceof DAPSuspendContext dapContext) {
            DAPClient client = dapContext.getClient();
            client.stepBack(dapContext.getThreadId(), getSteppingGranularity(client));
        }
    }

    /**
     * Runs the program backwards from the thread of the given suspend context, with the 'reverseContinue' request of
     * its debug adapter, when the debug adapter supports it (supportsStepBack).
     *
     * @param context the suspend context of the debug session, or null when it is not suspended.
     */
    public void startReverseContinue(@Nullable XSuspendContext context) {
        if (canRunBackwards(context) && context instanceof DAPSuspendContext dapContext) {
            dapContext.getClient().reverseContinue(dapContext.getThreadId());
        }
    }

    /**
     * Returns true if the program can run backwards from the given suspend context: it is a stop of a debug adapter
     * which supports stepping back (supportsStepBack), with a thread.
     *
     * @param context the suspend context of the debug session, or null when it is not suspended.
     * @return true if the program can run backwards from the given suspend context, and false otherwise.
     */
    public static boolean canRunBackwards(@Nullable XSuspendContext context) {
        return context instanceof DAPSuspendContext dapContext
                && dapContext.getThreadId() != null
                && dapContext.getClient().isSupportsStepBack();
    }

    /**
     * Returns true if the DAP server of this debug session, or that of a child session, supports running the program
     * backwards (supportsStepBack), and false otherwise.
     *
     * @return true if the DAP server of this debug session, or that of a child session, supports stepping back, and
     * false otherwise.
     */
    public boolean isSupportsStepBack() {
        return parentClient != null && parentClient.isSupportsStepBackInSessions();
    }

    /**
     * Returns true if the DAP server of this debug session, or that of a child session, supports Jump to Cursor, with
     * the 'gotoTargets' and 'goto' requests (supportsGotoTargetsRequest), and false otherwise.
     *
     * @return true if the DAP server of this debug session, or that of a child session, supports Jump to Cursor, and
     * false otherwise.
     */
    public boolean isSupportsGotoTargets() {
        return parentClient != null && parentClient.isSupportsGotoTargetsRequestInSessions();
    }

    @Override
    public void startPausing() {
        DAPClient client = parentClient;
        if (client != null) {
            client.pause()
                    .exceptionally(error -> {
                        print("Pausing failed: " + error.getMessage(), ConsoleViewContentType.ERROR_OUTPUT);
                        return null;
                    });
        }
    }

    @Override
    public @Nullable XSmartStepIntoHandler<DAPStepIntoVariant> getSmartStepIntoHandler() {
        if (smartStepIntoHandler == null) {
            smartStepIntoHandler = new DAPSmartStepIntoHandler(getSession());
        }
        return smartStepIntoHandler;
    }

    @Override
    public @NotNull DAPDropFrameHandler getDropFrameHandler() {
        return dropFrameHandler;
    }

    private @Nullable SteppingGranularity getSteppingGranularity(@NotNull DAPClient client) {
        return client.canDisassemble() && getAlternativeSourceHandler()
                .getAlternativeSourceKindState().getValue() ? SteppingGranularity.INSTRUCTION : null;
    }

    @Override
    public void resume(@Nullable XSuspendContext context) {
        if (context instanceof DAPSuspendContext dapContext) {
            Integer threadId = dapContext.getThreadId();
            if (threadId != null) {
                // Continue... the temporary breakpoint of "Run to Cursor" stays until the program next stops, or the DAP
                // server refuses to continue
                DAPClient client = dapContext.getClient();
                client.continue_(threadId, dapContext);
            }
        }
    }

    public Supplier<TransportStreams> getStreamsSupplier() {
        return streamsSupplier;
    }

    /**
     * Connects a new DAP session to the debug adapter, and returns the streams of its connection.
     * <p>
     * A session which the debug adapter starts with 'startDebugging', and has attach, connects to the address which its
     * configuration names, if it names one (#2947). Any other connects to the port of the debug adapter, as the first
     * session. It can't share the standard input and output of the debug adapter with the first session: neither would
     * know which messages are its own.
     *
     * @param childSession  true for a session which the debug adapter starts, and false for the first one.
     * @param debugMode     launch or attach.
     * @param configuration the configuration of the session.
     * @return the streams of the connection.
     * @throws RuntimeException if the connection fails, or the session has none of its own to the debug adapter.
     */
    @ApiStatus.Internal
    public @NotNull TransportStreams connect(boolean childSession,
                                             @NotNull DebugMode debugMode,
                                             @NotNull Map<String, Object> configuration) {
        if (childSession) {
            var address = debugMode == DebugMode.ATTACH ? serverDescriptor.getChildSessionAddress(configuration) : null;
            if (address != null && address.getPort() != null) {
                try {
                    return new TransportStreams.SocketTransportStreams(address.getAddress(), address.getPort());
                } catch (RuntimeException e) {
                    var cause = e.getCause() != null ? e.getCause() : e;
                    String host = StringUtils.isNotBlank(address.getAddress()) ? address.getAddress() : "localhost";
                    throw new IllegalStateException(DAPBundle.message("dap.child.session.connection.failed",
                            host + ":" + address.getPort(),
                            cause.getMessage() != null ? cause.getMessage() : cause.toString()), e);
                }
            }
            if (stdioTransport) {
                throw new IllegalStateException(DAPBundle.message("dap.child.session.without.address"));
            }
        }
        return streamsSupplier.get();
    }

    /**
     * Prints a message of LSP4IJ's own to the debug console, on a line of its own.
     *
     * @param message the message.
     * @param type    the console content type.
     */
    public void print(@Nullable String message, @NotNull ConsoleViewContentType type) {
        printText(message, type, true);
    }

    /**
     * Prints the output of a DAP 'output' event to the debug console as the debug adapter sent it. An output event
     * can carry part of a line, such as a prompt that the program then waits on, or a line that the program writes
     * in pieces, so no line end is added to it.
     *
     * @param output the output.
     * @param type   the console content type.
     */
    public void printOutput(@Nullable String output, @NotNull ConsoleViewContentType type) {
        printText(output, type, false);
    }

    /**
     * Prints the output of a DAP 'output' event to the debug console, which {@link DAPOutputDecoder} decoded into
     * chunks with the console content type of each, such as the colours of its ANSI escape sequences. The chunks are
     * printed together, so that no other text of the console comes between them.
     *
     * @param chunks the chunks of the output.
     */
    public void printOutput(@NotNull List<DAPOutputDecoder.Chunk> chunks) {
        synchronized (consoleLock) {
            chunks.forEach(chunk -> printOutput(chunk.text(), chunk.contentType()));
        }
    }

    /**
     * Prints the output of a DAP 'output' event to the debug console as {@link #printOutput(List)} does, followed by a
     * link to the source location which the debug adapter gives the output, as VS Code shows it at the right of the
     * output. The link is printed before the line end which ends the output, if it ends with one, so that it stays on
     * the line of the output, apart from its text by a space. The output and the link are printed together, so that no
     * other text of the console comes between them. An output without text, such as a line end alone, gets no link.
     *
     * @param chunks   the chunks of the output.
     * @param linkText the text of the link, such as the name of the source and the line.
     * @param link     opens the source location when the link is clicked.
     */
    public void printOutput(@NotNull List<DAPOutputDecoder.Chunk> chunks,
                            @NotNull String linkText,
                            @NotNull HyperlinkInfo link) {
        printOutput(chunks, List.of(new OutputLink(linkText, link)));
    }

    /**
     * A link after the output of a DAP server.
     *
     * @param text        the text of the link.
     * @param info        what the link does when it is clicked.
     * @param withoutText true if the link is printed after output without text too, as the value of structured output,
     *                    which shows something of its own, and false if not, as a source location.
     */
    public record OutputLink(@NotNull String text, @NotNull HyperlinkInfo info, boolean withoutText) {

        /**
         * A link which output without text doesn't get, as a source location.
         *
         * @param text the text of the link.
         * @param info what the link does when it is clicked.
         */
        public OutputLink(@NotNull String text, @NotNull HyperlinkInfo info) {
            this(text, info, false);
        }
    }

    /**
     * Prints the given output of the DAP server, with the given links after it, on its last line: a source location, or
     * the value of structured output (#2168). Output without text, such as a line end alone, gets only the links which
     * show something of their own, as the value of structured output, and output with no text at all ends their line.
     *
     * @param chunks the chunks of the output.
     * @param links  the links, in the order they are printed.
     */
    public void printOutput(@NotNull List<DAPOutputDecoder.Chunk> chunks, @NotNull List<OutputLink> links) {
        boolean withoutText = chunks.stream().allMatch(chunk -> chunk.text().isBlank());
        var printed = withoutText ? links.stream().filter(OutputLink::withoutText).toList() : links;
        if (printed.isEmpty()) {
            printOutput(chunks);
            return;
        }
        // Output with no text at all, as a line end alone, ends the line of its links
        var text = chunks.isEmpty()
                ? List.of(new DAPOutputDecoder.Chunk("\n", ConsoleViewContentType.NORMAL_OUTPUT))
                : chunks;
        var last = text.get(text.size() - 1);
        String lastText = last.text();
        String lineEnd = lastText.endsWith("\r\n") ? "\r\n" : lastText.endsWith("\n") ? "\n" : "";
        synchronized (consoleLock) {
            text.subList(0, text.size() - 1).forEach(chunk -> printOutput(chunk.text(), chunk.contentType()));
            printOutput(lastText.substring(0, lastText.length() - lineEnd.length()), last.contentType());
            for (var link : printed) {
                if (!consoleLineEnded) {
                    printOutput(" ", last.contentType());
                }
                consoleLineEnded = false;
                AppUIUtil.invokeOnEdt(() -> {
                    var consoleView = getSession().getConsoleView();
                    if (consoleView != null) {
                        consoleView.printHyperlink(link.text(), link.info());
                    }
                });
            }
            printOutput(lineEnd, last.contentType());
        }
    }

    /**
     * Starts a group of the output of the given DAP session in the debug console, after the output printed so far,
     * whose last line is the header of the group: the lines which the session prints until the end of the group fold
     * under it.
     *
     * @param session   the DAP session.
     * @param collapsed true if the group starts collapsed ({@code startCollapsed}), and false otherwise.
     */
    public void startOutputGroup(@NotNull Object session, boolean collapsed) {
        runOnDAPConsole(console -> console.startOutputGroup(session, collapsed));
    }

    /**
     * Ends the innermost group of the output of the given DAP session in the debug console, after the output printed
     * so far.
     *
     * @param session the DAP session.
     */
    public void endOutputGroup(@NotNull Object session) {
        runOnDAPConsole(console -> console.endOutputGroup(session));
    }

    /**
     * Prints the trace of a DAP message in the tab "DAP Trace" of the debug session, which has the trace from its first
     * message on, also when the message comes before the tabs of the session exist (#2923).
     *
     * @param trace the trace of the message.
     * @param error the error of the message, if it is the response of a request which failed, or null.
     */
    @ApiStatus.Internal
    public void printTrace(@NotNull String trace, @Nullable String error) {
        tracedMessages.add(new TracedMessage(trace, error));
        // Prints also those which another thread added before, so that one which the EDT sends comes after them
        AppUIUtil.invokeOnEdt(this::printTracedMessages);
    }

    private record TracedMessage(@NotNull String trace, @Nullable String error) {
    }

    private void printTracedMessages() {
        if (getProject().isDisposed()) {
            return;
        }
        showTrace();
        TracedMessage message;
        while ((message = tracedMessages.poll()) != null) {
            if (traceConsole != null) {
                traceConsole.printTrace(message.trace(), message.error());
            }
        }
    }

    /**
     * Creates the console of the trace, and adds its tab once the layout of the debug tab exists. Called on the EDT.
     */
    private void showTrace() {
        if (traceConsole == null) {
            var console = new DAPTraceConsoleView(getProject());
            // Goes with the console of the session, as when its tab is closed, whether the trace has a tab or not
            if (!Disposer.tryRegister(executionResult.getExecutionConsole(), console)) {
                Disposer.dispose(console);
                return;
            }
            traceConsole = console;
        }
        RunnerLayoutUi ui = layoutUi;
        // Not once IntelliJ disposed the consoles of the session, as of one which stops before its layout exists: the
        // component of a disposed console gets a new editor, which nothing would release
        if (ui == null || traceContent != null || traceConsole.isReleased()) {
            return;
        }
        var component = traceConsole.getComponent();
        Content content = ui.createContent("dap-trace-tab", component, DAPBundle.message("dap.panels.trace"), null,
                traceConsole.getPreferredFocusableComponent());
        content.setCloseable(false);
        // As the tab "Console" has them
        content.setActions(new DefaultActionGroup(traceConsole.createConsoleActions()), ActionPlaces.RUNNER_TOOLBAR,
                component);
        ui.addContent(content);
        traceContent = content;
    }

    /**
     * Returns true once the layout of the debug tab exists, which the tabs of the session are added to.
     */
    @TestOnly
    boolean hasLayout() {
        return layoutUi != null;
    }

    /**
     * Returns the content of the tab "DAP Trace", or null if the session has none.
     */
    @TestOnly
    @Nullable Content getTraceContent() {
        return traceContent;
    }

    /**
     * Returns the console of the trace, or null if the session has none.
     */
    @TestOnly
    @Nullable DAPTraceConsoleView getTraceConsole() {
        return traceConsole;
    }

    /**
     * Runs the given prints of the output of a DAP session, and the starts and ends of its output groups among them,
     * as one step in the order of the prints: the output of another session comes before or after them, so that a
     * group starts after its own header.
     *
     * @param prints the prints and the starts and ends of output groups.
     */
    public void printTogether(@NotNull Runnable prints) {
        synchronized (consoleLock) {
            prints.run();
        }
    }

    /**
     * Runs the given action on the DAP console of the debug session, on the EDT, in the order of the prints.
     */
    private void runOnDAPConsole(@NotNull Consumer<DAPConsoleView> action) {
        synchronized (consoleLock) {
            AppUIUtil.invokeOnEdt(() -> {
                if (getSession().getConsoleView() instanceof DAPConsoleView console) {
                    action.accept(console);
                }
            });
        }
    }

    /**
     * Returns the text that the debug console prints for the given message, or null to print nothing.
     *
     * @param message    the message.
     * @param ownMessage true for a message of LSP4IJ's own, which goes on a line of its own, and false for a debug
     *                   adapter's output, which is printed as it was sent.
     * @param lineEnded  true if what the console printed last ends its line.
     * @return the text to print, or null for an empty message.
     */
    static @Nullable String getConsoleText(@Nullable String message, boolean ownMessage, boolean lineEnded) {
        if (StringUtils.isEmpty(message)) {
            return null;
        }
        if (!ownMessage) {
            return message;
        }
        String text = lineEnded ? message : "\n" + message;
        return text.charAt(text.length() - 1) == '\n' ? text : text + "\n";
    }

    private void printText(@Nullable String message, @NotNull ConsoleViewContentType type, boolean ownMessage) {
        synchronized (consoleLock) {
            final String text = getConsoleText(message, ownMessage, consoleLineEnded);
            if (text == null) {
                return;
            }
            consoleLineEnded = text.charAt(text.length() - 1) == '\n';
            printOnEdt(text, type);
        }
    }

    private void printOnEdt(@NotNull String text, @NotNull ConsoleViewContentType type) {
        AppUIUtil.invokeOnEdt(() -> {
            var consoleView = getSession().getConsoleView();
            if (consoleView == null) {
                return;

            }
            printOnConsole(consoleView, text, type);
        });
    }

    /**
     * Prints text of the debug session on the console: LSP4IJ's own messages, the output of 'output' events and the
     * results of evaluations, none of which is the debug adapter's process output, so that a {@link DAPConsoleView}
     * prints it also when it hides the standard output of a debug adapter that talks over its process's stdio, whose
     * DAP messages it is (#2494).
     */
    static void printOnConsole(@NotNull ConsoleView consoleView,
                               @NotNull String text,
                               @NotNull ConsoleViewContentType type) {
        if (consoleView instanceof DAPConsoleView dapConsoleView) {
            dapConsoleView.printUnfiltered(text, type);
        } else {
            consoleView.print(text, type);
        }
    }

    @Override
    public XBreakpointHandler<?> @NotNull [] getBreakpointHandlers() {
        java.util.List<XBreakpointHandler<?>> handlers = new java.util.ArrayList<>();
        handlers.add(breakpointHandler);
        handlers.add(functionBreakpointHandler);
        handlers.add(dataBreakpointHandler);
        handlers.add(disassemblyBreakpointHandler);
        // Forward native line breakpoints (JS, Python, …) on DAP-mapped files while this session runs.
        handlers.addAll(forwardedBreakpointHandlers);
        return handlers.toArray(new XBreakpointHandler<?>[0]);
    }

    public @NotNull DAPBreakpointHandlerBase<?> getBreakpointHandler() {
        return breakpointHandler;
    }

    /**
     * Returns the handler of the function breakpoints, which it sends with 'setFunctionBreakpoints'.
     *
     * @return the handler of the function breakpoints.
     */
    public @NotNull DAPFunctionBreakpointHandler getFunctionBreakpointHandler() {
        return functionBreakpointHandler;
    }

    /**
     * Returns the handler of the data breakpoints, which it sends with 'setDataBreakpoints'.
     *
     * @return the handler of the data breakpoints.
     */
    public @NotNull DAPDataBreakpointHandler getDataBreakpointHandler() {
        return dataBreakpointHandler;
    }

    /**
     * Returns the IntelliJ breakpoint, a line, a function or a data breakpoint, of the given DAP breakpoint id, and
     * null otherwise. Each session numbers its breakpoints itself, so the id is that which the given DAP server gave.
     *
     * @param debugProtocolServer the DAP server which names the breakpoint.
     * @param id                  the DAP breakpoint id.
     * @return the IntelliJ breakpoint of the given DAP breakpoint id, and null otherwise.
     */
    public @Nullable XBreakpoint<?> findBreakpointById(@NotNull IDebugProtocolServer debugProtocolServer, @Nullable Integer id) {
        XBreakpoint<?> breakpoint = breakpointHandler.findBreakpointById(debugProtocolServer, id);
        if (breakpoint == null) {
            breakpoint = functionBreakpointHandler.findBreakpointById(debugProtocolServer, id);
        }
        return breakpoint != null ? breakpoint : dataBreakpointHandler.findBreakpointById(debugProtocolServer, id);
    }

    /**
     * Returns the IntelliJ breakpoints, line, function and data breakpoints, to which the given DAP server gave the
     * given DAP breakpoint id: a debug adapter can give several breakpoints the same id, as when it collapses them to
     * one instruction (#2426).
     *
     * @param debugProtocolServer the DAP server which names the breakpoints.
     * @param id                  the DAP breakpoint id.
     * @return the IntelliJ breakpoints with the DAP breakpoint id, empty if there are none.
     */
    public @NotNull List<XBreakpoint<?>> findBreakpointsById(@NotNull IDebugProtocolServer debugProtocolServer,
                                                             @Nullable Integer id) {
        return Stream.of(breakpointHandler.findBreakpointsById(debugProtocolServer, id),
                        functionBreakpointHandler.findBreakpointsById(debugProtocolServer, id),
                        dataBreakpointHandler.findBreakpointsById(debugProtocolServer, id))
                .<XBreakpoint<?>>flatMap(List::stream)
                .toList();
    }

    /**
     * Returns the IntelliJ breakpoint, a line, a function or a data breakpoint, to which one of the DAP servers gave
     * the given DAP breakpoint id, and null otherwise.
     *
     * @param id the DAP breakpoint id.
     * @return the IntelliJ breakpoint of the given DAP breakpoint id, and null otherwise.
     * @deprecated each session of a tree numbers its breakpoints itself, so two sessions can give two breakpoints the
     * same id: use {@link #findBreakpointById(IDebugProtocolServer, Integer)} with the DAP server which names it.
     */
    @Deprecated(since = "0.30.0", forRemoval = true)
    @ApiStatus.ScheduledForRemoval(inVersion = "0.32.0")
    public @Nullable XBreakpoint<?> findBreakpointById(@Nullable Integer id) {
        XBreakpoint<?> breakpoint = breakpointHandler.findBreakpointById(id);
        if (breakpoint == null) {
            breakpoint = functionBreakpointHandler.findBreakpointById(id);
        }
        return breakpoint != null ? breakpoint : dataBreakpointHandler.findBreakpointById(id);
    }

    /**
     * Returns the temporary breakpoint of "Run to Cursor", which the program removes when it next stops.
     *
     * @return the temporary breakpoint of "Run to Cursor".
     */
    public @NotNull RunToCursorBreakpoint getRunToCursorBreakpoint() {
        return runToCursorBreakpoint;
    }

    public @NotNull DisassemblyBreakpointHandlerBase<?> getDisassemblyBreakpointHandler() {
        return disassemblyBreakpointHandler;
    }

    /**
     * Build one {@link DAPForwardedLineBreakpointHandler} per registered NATIVE line-breakpoint type
     * (every {@link XLineBreakpointType} that is not our own DAP type), so that while this DAP
     * session runs, native breakpoints on files mapped to the DAP server are forwarded via
     * {@code setBreakpoints}. Nothing here is language-specific — it is driven purely by the DAP
     * server's file mappings ({@link DebugAdapterDescriptor#isDebuggableFile}).
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static @NotNull java.util.List<XBreakpointHandler<?>> createForwardedBreakpointHandlers(@NotNull DAPBreakpointHandlerBase<?> sharedHandler,
                                                                                                  @NotNull DebugAdapterDescriptor descriptor,
                                                                                                  @NotNull com.intellij.openapi.project.Project project) {
        java.util.List<XBreakpointHandler<?>> result = new java.util.ArrayList<>();
        try {
            for (XBreakpointType type : XBreakpointType.EXTENSION_POINT_NAME.getExtensionList()) {
                if (!(type instanceof XLineBreakpointType<?>)) {
                    continue; // only line breakpoints
                }
                if (type instanceof DAPBreakpointTypeBase<?>) {
                    continue; // our own DAP breakpoint type is already handled by the DAP handler
                }
                Class<? extends XBreakpointType<XLineBreakpoint<?>, ?>> typeClass =
                        (Class<? extends XBreakpointType<XLineBreakpoint<?>, ?>>) type.getClass();
                result.add(new DAPForwardedLineBreakpointHandler(typeClass, sharedHandler, descriptor, project));
            }
        } catch (Exception e) {
            // Never let breakpoint forwarding break the debug session; fall back to DAP-only breakpoints.
        }
        return result;
    }

    @NotNull
    public DebugAdapterDescriptor getServerDescriptor() {
        return serverDescriptor;
    }

    /**
     * Returns the evaluator of IntelliJ's Evaluate Expression: that of the selected stack frame when there is one, as
     * IntelliJ has it, and, while the program runs, the {@link DAPGlobalEvaluator}, which evaluates in the global scope
     * with an 'evaluate' request without 'frameId', unless the descriptor of the Debug Adapter turns it off
     * ({@link DebugAdapterDescriptor#isGlobalEvaluationEnabled()}). A suspended session without a selected frame has
     * none: an evaluation which is meant for a frame is never sent without it.
     *
     * @return the evaluator of the selected stack frame, the global evaluator while the program runs, if the
     * descriptor of the Debug Adapter doesn't turn it off, or null.
     */
    @Override
    public @Nullable XDebuggerEvaluator getEvaluator() {
        XDebugSession session = getSession();
        XStackFrame frame = session.getCurrentStackFrame();
        if (frame != null) {
            return frame.getEvaluator();
        }
        if (session.isSuspended() || session.isStopped() || isStopping() || parentClient == null
                // The descriptor of a Debug Adapter which would take a global evaluation for a line of the program's
                // input turns it off (#2719)
                || !serverDescriptor.isGlobalEvaluationEnabled()) {
            return null;
        }
        return getGlobalEvaluator();
    }

    private synchronized @NotNull DAPGlobalEvaluator getGlobalEvaluator() {
        if (globalEvaluator == null) {
            globalEvaluator = new DAPGlobalEvaluator(getSession(), () -> parentClient);
        }
        return globalEvaluator;
    }

    public @Nullable DAPStackFrame getCurrentDapStackFrame() {
        XStackFrame stackFrame = getSession().getCurrentStackFrame();
        if (stackFrame instanceof DAPStackFrame dapStackFrame) {
            return dapStackFrame;
        }
        return null;
    }

    @Override
    public void runToPosition(@NotNull XSourcePosition position,
                              @Nullable XSuspendContext context) {
        runToCursorBreakpoint
                .set(position)// Send a temporary breakpoint with the proper position to the DAP server
                .thenApply(unused -> {
                    resume(context); // and resume the debugger
                    return null;
                });
    }

    /**
     * Returns the command line updater of the installer of the "Installer" tab of the given debug session, which gets
     * the command of its debug adapter with {@code ${server.command}} and updates it with {@code configureServer}.
     *
     * @param dapState the state of the debug session.
     * @return the command line updater of the installer of the "Installer" tab of the given debug session.
     */
    static @NotNull CommandLineUpdater createInstallerCommandLineUpdater(@NotNull DAPCommandLineState dapState) {
        if (dapState.getServerDescriptor().getServerDefinition() instanceof UserDefinedDebugAdapterServerDefinition server) {
            return new DebugSessionCommandLineUpdater(server, dapState);
        }
        // Else, as for a debug adapter of an extension, the command of the run configuration
        return dapState;
    }

    /**
     * Creates the panel of the "Installer" tab of a debug session with the given builder, whose console shows what the
     * installer printed at the start of the session, if it ran then (#2296).
     *
     * @param builder                the builder of the tab.
     * @param installerConfiguration the JSON of the installer, or null.
     * @param commandLineUpdater     the command line updater of the installer of the tab.
     * @param project                the project of the debug session.
     * @param installerOutput        what the installer printed at the start of the session, or null.
     * @return the panel of the "Installer" tab, which the caller disposes.
     */
    static @NotNull InstallerPanel createInstallerPanel(@NotNull FormPanelBuilder builder,
                                                        @Nullable String installerConfiguration,
                                                        @NotNull CommandLineUpdater commandLineUpdater,
                                                        @NotNull Project project,
                                                        @Nullable DAPInstallerOutput installerOutput) {
        var installerPanel = new InstallerPanel(builder, true, ServerInstallerDescriptor.ServerKind.DEBUG_ADAPTER, project);
        installerPanel.setCommandLineUpdater(commandLineUpdater);
        if (installerConfiguration != null) {
            // Not once the project is closed, which the session's tab can be created just before
            ApplicationManager.getApplication()
                    .invokeLater(() -> installerPanel.getInstallerConfigurationWidget().setText(installerConfiguration),
                            project.getDisposed());
        }
        if (installerOutput != null) {
            installerOutput.printTo(installerPanel);
        }
        return installerPanel;
    }

    /**
     * Returns the JSON of the installer of the "Installer" tab of the given debug session, or null if there is none:
     * the installer which the debug runner ran at the start of the session, which is the current installer of its
     * user-defined debug adapter. An installer of the run configuration's own, which an older LSP4IJ copied into it,
     * isn't run, and can be older or missing (#2480, #2556). Without a user-defined debug adapter, as for a debug
     * adapter of an extension, it is the installer of the run configuration.
     *
     * @param dapState the state of the debug session.
     * @return the JSON of the installer of the "Installer" tab of the given debug session, or null.
     */
    static @Nullable String getInstallerTabConfiguration(@NotNull DAPCommandLineState dapState) {
        String installerConfiguration =
                dapState.getServerDescriptor().getServerDefinition() instanceof UserDefinedDebugAdapterServerDefinition server
                        ? server.getInstallerConfiguration()
                        : dapState.getInstallerConfiguration();
        return StringUtils.isNotBlank(installerConfiguration) ? installerConfiguration : null;
    }

    /**
     * Fills the given builder of the "Installer" tab of a debug session, and returns its installer panel, which the
     * caller disposes. Without an installer, and without anything that one printed at the start of the session, the tab
     * says that the debug adapter has no installer, without the links which check or run one, and null is returned
     * (#2480). The start of a session of a debug adapter without an installer records an output too, but an empty one:
     * its installer has nothing to check, and prints nothing.
     *
     * @param builder                the builder of the tab.
     * @param installerConfiguration the JSON of the installer, or null.
     * @param commandLineUpdater     the command line updater of the installer of the tab.
     * @param project                the project of the debug session.
     * @param installerOutput        what the installer printed at the start of the session, or null.
     * @return the installer panel of the tab, or null without an installer.
     */
    static @Nullable InstallerPanel createInstallerTabPanel(@NotNull FormPanelBuilder builder,
                                                            @Nullable String installerConfiguration,
                                                            @NotNull CommandLineUpdater commandLineUpdater,
                                                            @NotNull Project project,
                                                            @Nullable DAPInstallerOutput installerOutput) {
        if (StringUtils.isBlank(installerConfiguration) && (installerOutput == null || installerOutput.isEmpty())) {
            builder.addComponent(new JBLabel(DAPBundle.message("dap.installer.tab.no.installer")));
            builder.addComponentFillVertically(new JPanel()).withoutGapAbove();
            return null;
        }
        return createInstallerPanel(builder, installerConfiguration, commandLineUpdater, project, installerOutput);
    }

    /**
     * Returns the action of the notification which says that the installation of the given debug adapter failed,
     * which shows the "Installer" tab of its last debug session in the given project, with what the installer printed
     * at the start of the session (#2296), or, without such a session, the IDE's log.
     *
     * @param project          the project of the debug session.
     * @param serverDefinition the debug adapter.
     * @return the action of the notification.
     */
    public static @NotNull AnAction createShowInstallerTabAction(@NotNull Project project,
                                                                 @NotNull DebugAdapterServerDefinition serverDefinition) {
        return NotificationAction.createSimple(DAPBundle.message("dap.installer.notification.show.installer.tab"), () -> {
            if (!showInstallerTab(project, serverDefinition) && ShowLogAction.isSupported()) {
                ShowLogAction.showLog();
            }
        });
    }

    /**
     * Shows the "Installer" tab of the last debug session of the given debug adapter in the given project, and returns
     * true, or returns false without such a session.
     */
    private static boolean showInstallerTab(@NotNull Project project,
                                            @NotNull DebugAdapterServerDefinition serverDefinition) {
        if (project.isDisposed()) {
            return false;
        }
        XDebugSession[] sessions = XDebuggerManager.getInstance(project).getDebugSessions();
        for (int i = sessions.length - 1; i >= 0; i--) {
            if (sessions[i].getDebugProcess() instanceof DAPDebugProcess process
                    && process.getServerDescriptor().getServerDefinition() == serverDefinition
                    && process.showInstallerTab()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Brings the debug session to the front and selects its "Installer" tab, and returns true, or returns false if it
     * has none.
     */
    private boolean showInstallerTab() {
        RunnerLayoutUi ui = layoutUi;
        Content content = installerContent;
        if (ui == null || content == null) {
            return false;
        }
        // By its process: the descriptor which the session gives is in no tool window since IntelliJ 2026.1 (#2916)
        var runContentManager = RunContentManager.getInstance(getProject());
        var executor = dapState.getEnvironment().getExecutor();
        if (runContentManager.findContentDescriptor(executor, getProcessHandler()) == null) {
            // Since IntelliJ 2026.1, a session which Run started is in the Debug tool window too
            executor = DefaultDebugExecutor.getDebugExecutorInstance();
        }
        runContentManager.toFrontRunContent(executor, getProcessHandler());
        ui.selectAndFocus(content, true, true);
        return true;
    }

    /**
     * Returns true if the "Installer" tab of the debug session is the selected one.
     */
    @TestOnly
    boolean isInstallerTabSelected() {
        Content content = installerContent;
        return content != null && content.isSelected();
    }

    @Override
    public @NotNull XDebugTabLayouter createTabLayouter() {
        return new XDebugTabLayouter() {

            private static @NotNull Content resisterInstallerTab(@NotNull RunnerLayoutUi ui,
                                                                 @Nullable String installerConfiguration,
                                                                 @NotNull CommandLineUpdater commandLineUpdater,
                                                                 @NotNull Project project,
                                                                 @Nullable DAPInstallerOutput installerOutput,
                                                                 @Nullable String debugAdapterId) {
                FormPanelBuilder builder = new FormPanelBuilder();
                var installerPanel = createInstallerTabPanel(builder, installerConfiguration, commandLineUpdater, project,
                        installerOutput);
                if (installerPanel != null && debugAdapterId != null) {
                    // Which shows a newer release of what the installer downloaded, with a link which installs it
                    // (#2835)
                    installerPanel.setInstalledServerKey(InstalledReleases.debugAdapterKey(debugAdapterId));
                }
                Content customTab = ui.createContent(
                        "dap-installer-tab",
                        builder.getPanel(),
                        DAPBundle.message("dap.settings.editor.installer.tab"),
                        AllIcons.Actions.Install,
                        null
                );
                if (installerPanel != null) {
                    // Disposes the console of the tab with the tab
                    customTab.setDisposer(installerPanel);
                }
                ui.addContent(customTab);
                return customTab;
            }

            @Override
            public void registerAdditionalContent(@NotNull RunnerLayoutUi ui) {
                // The "Loaded Sources" and "Modules" panels are added once the DAP server reports any, and those it
                // reported before this layout existed, as when the client connected first, are added now
                layoutUi = ui;
                if (loadedSourcesReported) {
                    showLoadedSources();
                }
                if (modulesReported) {
                    showModules();
                }

                // Register "Exception Breakpoints" panel
                registerBreakpointsPanel(ui);

                // Register "Threads" panel
                registerThreadsPanel(ui);

                if (traceConsole != null || dapState.getServerTrace() != ServerTrace.off) {
                    // Register the "DAP Trace" tab, with the messages which came before this layout existed
                    showTrace();
                }

                if (serverDescriptor.isShowInstallerTab()) {
                    // Register the "Installer" tab, which shows what the installer printed at the start of the session
                    String installerConfiguration = getInstallerTabConfiguration(DAPDebugProcess.this.dapState);
                    var project = DAPDebugProcess.this.getProject();
                    var commandLineUpdater = createInstallerCommandLineUpdater(DAPDebugProcess.this.dapState);
                    var serverDefinition = DAPDebugProcess.this.dapState.getServerDescriptor().getServerDefinition();
                    installerContent = resisterInstallerTab(ui, installerConfiguration, commandLineUpdater, project,
                            DAPInstallerOutput.of(DAPDebugProcess.this.dapState.getEnvironment()),
                            serverDefinition != null ? serverDefinition.getId() : null);
                }
            }

            private void registerBreakpointsPanel(@NotNull RunnerLayoutUi ui) {
                var breakpointsPanel = breakpointHandler.getExceptionBreakpointsPanel();
                final Content breakpointsContent = ui.createContent(
                        DAPExceptionBreakpointsPanel.ID, breakpointsPanel, DAPBundle.message("dap.panels.exception.breakpoints"), null, breakpointsPanel.getDefaultFocusedComponent());
                breakpointsContent.setCloseable(false);
                ui.addContent(breakpointsContent, 0, PlaceInGrid.left, false);
            }

            private void registerThreadsPanel(@NotNull RunnerLayoutUi ui) {
                final Content threadsContent = ui.createContent(
                        "dap-threads-panel", threadsPanel, DAPBundle.message("dap.panels.threads"), null, threadsPanel.getDefaultFocusedComponent());
                threadsContent.setCloseable(false);
                ui.addContent(threadsContent, 0, PlaceInGrid.left, false);
            }
        };
    }

    public CompletableFuture<@Nullable Thread[]> getThreads() {
        if (parentClient != null) {
            return parentClient
                    .getThreads(false);
        }
        return CompletableFuture.completedFuture(null);
    }

    /**
     * Shows the given threads of the root session in the "Threads" panel.
     *
     * @param threads the threads of the root session.
     */
    public void refreshThreads(Thread[] threads) {
        refreshThreads(parentClient, threads);
    }

    /**
     * Shows the given threads in the "Threads" panel, as threads of the given client's DAP session: the sessions of a
     * tree ('startDebugging') number their threads each, and a thread is terminated in its own session.
     *
     * @param client  the client of the DAP session of the threads, or null if it is not known yet.
     * @param threads the threads.
     */
    public void refreshThreads(@Nullable DAPClient client, Thread[] threads) {
        threadsPanel.refreshThreads(client, threads);
    }

    /**
     * Shows a 'thread' event of the root session in the "Threads" panel.
     *
     * @param args the 'thread' event.
     */
    public void refreshThread(ThreadEventArguments args) {
        refreshThread(parentClient, args);
    }

    /**
     * Shows a 'thread' event of the given client's DAP session in the "Threads" panel, when the panel shows the threads
     * of that session.
     *
     * @param client the client of the DAP session which sent the event, or null if it is not known yet.
     * @param args   the 'thread' event.
     */
    public void refreshThread(@Nullable DAPClient client, ThreadEventArguments args) {
        threadsPanel.refreshThread(client, args);
    }

    /**
     * Shows in the "Threads" panel whether each thread of the given client's DAP session runs, is stopped or has
     * exited, as they changed, when the panel shows the threads of that session.
     *
     * @param client the client of the DAP session whose threads changed.
     */
    public void refreshThreadRunStates(@NotNull DAPClient client) {
        threadsPanel.refreshThreadRunStates(client);
    }

    /**
     * Shows the sources which the DAP server of the given client reports as loaded, in the "Loaded Sources" tab, which
     * is added the first time.
     *
     * @param client  the client whose DAP server reports the sources.
     * @param sources the loaded sources.
     */
    public void refreshLoadedSources(@NotNull DAPClient client, @NotNull Source[] sources) {
        loadedSourcesReported = true;
        showLoadedSources();
        loadedSourcesPanel.refresh(client, sources);
    }

    /**
     * Updates the "Loaded Sources" tab, which is added the first time, with a 'loadedSource' event.
     *
     * @param client the client whose DAP server sent the event.
     * @param args   the 'loadedSource' event.
     */
    public void updateLoadedSource(@NotNull DAPClient client, @NotNull LoadedSourceEventArguments args) {
        loadedSourcesReported = true;
        showLoadedSources();
        loadedSourcesPanel.update(client, args);
    }

    /**
     * Shows the modules which the DAP server of the given client reports, in the "Modules" tab, which is added the
     * first time.
     *
     * @param client  the client whose DAP server reports the modules.
     * @param modules the modules.
     */
    public void refreshModules(@NotNull DAPClient client, @NotNull Module[] modules) {
        modulesReported = true;
        showModules();
        modulesPanel.refresh(client, modules);
    }

    /**
     * Updates the "Modules" tab, which is added the first time, with a 'module' event.
     *
     * @param client the client whose DAP server sent the event.
     * @param args   the 'module' event.
     */
    public void updateModule(@NotNull DAPClient client, @NotNull ModuleEventArguments args) {
        modulesReported = true;
        showModules();
        modulesPanel.update(client, args);
    }

    /**
     * @return the "Threads" panel.
     */
    public @NotNull ThreadsPanel getThreadsPanel() {
        return threadsPanel;
    }

    /**
     * @return the "Loaded Sources" panel.
     */
    public @NotNull LoadedSourcesPanel<DAPClient> getLoadedSourcesPanel() {
        return loadedSourcesPanel;
    }

    /**
     * @return the "Modules" panel.
     */
    public @NotNull ModulesPanel<DAPClient> getModulesPanel() {
        return modulesPanel;
    }

    private void showLoadedSources() {
        showContent(loadedSourcesShown, LoadedSourcesPanel.ID, loadedSourcesPanel,
                DAPBundle.message("dap.panels.loaded.sources"), loadedSourcesPanel.getDefaultFocusedComponent());
    }

    private void showModules() {
        showContent(modulesShown, ModulesPanel.ID, modulesPanel,
                DAPBundle.message("dap.panels.modules"), modulesPanel.getDefaultFocusedComponent());
    }

    /**
     * Adds the given panel to the debug tab, once: when the layout of the debug tab does not exist yet, it is added
     * when the layout is created.
     */
    private void showContent(@NotNull AtomicBoolean shown,
                             @NotNull String id,
                             @NotNull JComponent panel,
                             @NotNull String title,
                             @NotNull JComponent focused) {
        RunnerLayoutUi ui = layoutUi;
        if (ui == null || !shown.compareAndSet(false, true)) {
            return;
        }
        ApplicationManager.getApplication().invokeLater(() -> {
            final Content content = ui.createContent(id, panel, title, null, focused);
            content.setCloseable(false);
            ui.addContent(content, 0, PlaceInGrid.left, false);
        });
    }

    /**
     * Opens a loaded source: one with a source reference in the text its DAP server gives for it, another in its file.
     *
     * @param client the client whose DAP server reported the source.
     * @param source the source to open.
     */
    private void openLoadedSource(@NotNull DAPClient client, @NotNull Source source) {
        int sourceReference = source.getSourceReference() != null ? source.getSourceReference() : 0;
        if (sourceReference > 0) {
            var file = DAPFileRegistry.getInstance().getOrCreateDAPFile(getConfigName(), sourceReference, LoadedSourcesPanel.name(source), getProject());
            new DAPSourceReferencePosition(file, sourceReference, 0, client).createNavigatable(getProject()).navigate(true);
            return;
        }
        String path = source.getPath();
        if (path != null) {
            ApplicationManager.getApplication().executeOnPooledThread(() -> {
                VirtualFile file = LocalFileSystem.getInstance().refreshAndFindFileByPath(path);
                if (file != null) {
                    ApplicationManager.getApplication().invokeLater(() -> new OpenFileDescriptor(getProject(), file).navigate(true));
                }
            });
        }
    }

    @Override
    public @Nullable DAPAlternativeSourceHandler getAlternativeSourceHandler() {
        return alternativeSourceHandler;
    }

    /**
     * Returns the format in which the clients of this debug session ask for values.
     *
     * @return the format in which the clients of this debug session ask for values.
     */
    public @NotNull DAPValueFormat getValueFormat() {
        return valueFormat;
    }

    /**
     * Returns true if the DAP server of this debug session, or that of a child session, formats values, and false
     * otherwise.
     *
     * @return true if the DAP server of this debug session, or that of a child session, formats values, and false
     * otherwise.
     */
    public boolean isSupportsValueFormattingOptions() {
        return parentClient != null && parentClient.isSupportsValueFormattingOptionsInSessions();
    }

    /**
     * Returns true if a step resumes only the thread that steps, while the other threads stay stopped, and false if
     * it resumes every thread. It applies to the DAP servers that support single thread execution requests.
     *
     * @return true if a step resumes only the thread that steps, and false if it resumes every thread.
     */
    public boolean isStepOnlyCurrentThread() {
        return stepOnlyCurrentThread;
    }

    /**
     * Sets whether a step resumes only the thread that steps, while the other threads stay stopped.
     *
     * @param stepOnlyCurrentThread true if a step resumes only the thread that steps, and false if it resumes every
     *                              thread.
     */
    public void setStepOnlyCurrentThread(boolean stepOnlyCurrentThread) {
        this.stepOnlyCurrentThread = stepOnlyCurrentThread;
    }

    /**
     * Returns true if the DAP server of this debug session, or that of a child session, supports single thread
     * execution requests, and false otherwise.
     *
     * @return true if the DAP server of this debug session, or that of a child session, supports single thread
     * execution requests, and false otherwise.
     */
    public boolean isSupportsSingleThreadExecutionRequests() {
        return parentClient != null && parentClient.isSupportsSingleThreadExecutionRequestsInSessions();
    }

    /**
     * Returns the locations of the given line of the given file where a breakpoint can be set, as the DAP server of the
     * root session gives them with the 'breakpointLocations' request (#2110), or null when this session can't ask: it
     * has stopped, its DAP server doesn't support the request, or the file isn't one that it debugs.
     *
     * @param file the file.
     * @param line the line, 0-based as IntelliJ's.
     * @return the future of the locations, completed with null when this session can't ask.
     */
    public @NotNull CompletableFuture<BreakpointLocation @Nullable []> getBreakpointLocations(@NotNull VirtualFile file, int line) {
        var client = parentClient;
        if (client == null || getSession().isStopped() || !client.isSupportsBreakpointLocationsRequest()
                || !serverDescriptor.isDebuggableFile(file, getSession().getProject())) {
            return CompletableFuture.completedFuture(null);
        }
        var source = new Source();
        source.setPath(DAPIJUtils.getFilePath(file));
        source.setName(DAPIJUtils.getFileName(file));
        return client.getBreakpointLocations(source, line + 1);
    }

    /**
     * Returns true if the session can restart its program in place: it hasn't stopped, and the DAP server of its root
     * session supports the 'restart' request.
     *
     * @return true if the session can restart its program in place and false otherwise.
     */
    public boolean isSupportsRestartRequest() {
        var client = parentClient;
        return client != null && !getSession().isStopped() && client.isSupportsRestartRequest();
    }

    /**
     * Restarts the program in the same debug session, with the 'restart' request of the DAP server of the root
     * session, which ends or restarts the child sessions it started (#2108). The configuration is resolved again, as
     * a new run resolves it, with the {@code ${file}} of the run.
     *
     * @return the future, completed once the DAP server has answered.
     */
    public @NotNull CompletableFuture<@Nullable Void> restart() {
        var client = parentClient;
        if (client == null) {
            return CompletableFuture.completedFuture(null);
        }
        Map<String, Object> configuration;
        try {
            if (serverDescriptor instanceof DefaultDebugAdapterDescriptor descriptor) {
                // ${file} is the file of the run, which can't send ${file} as it is either
                descriptor.checkFile();
            }
            var parameters = dapState.getDAPParameters();
            configuration = launchOrAttachArguments(parameters, dapState.getRequest(parameters), isDebug);
        } catch (Exception e) {
            print(DAPBundle.message("dap.session.restart.failed", e.getMessage()), ConsoleViewContentType.ERROR_OUTPUT);
            return CompletableFuture.completedFuture(null);
        }
        return client.restart(configuration);
    }

    /**
     * Runs the configuration of this debug session again, as the DAP server asks with the 'restart' attribute of its
     * 'terminated' event (#2108): the new 'launch' or 'attach' request sends the given value as '__restart'.
     *
     * @param restartData the value of the 'restart' attribute of the 'terminated' event.
     */
    public void runAgain(@NotNull Object restartData) {
        var environment = dapState.getEnvironment();
        // Once the process of this run has ended, which the end of the session ends, in the tab of this run. Write-safe,
        // as the Rerun action is: a run saves the documents first
        var ran = new AtomicBoolean();
        Runnable runAgain = () -> {
            if (ran.compareAndSet(false, true)) {
                ApplicationManager.getApplication().invokeLater(() -> {
                    if (environment.getProject().isDisposed()) {
                        return;
                    }
                    try {
                        // The value goes with this run, not with the run configuration, which another run of it, as
                        // the configuration allows parallel runs, could take
                        var restarted = new ExecutionEnvironmentBuilder(environment).build();
                        restarted.putUserData(RESTART_DATA, restartData);
                        restarted.getRunner().execute(restarted);
                    } catch (com.intellij.execution.ExecutionException e) {
                        // The simple name is java.util.concurrent's in this class
                        ExecutionUtil.handleExecutionError(environment, e);
                    }
                }, ModalityState.nonModal());
            }
        };
        var processHandler = getProcessHandler();
        processHandler.addProcessListener(new ProcessListener() {
            @Override
            public void processTerminated(@NotNull ProcessEvent event) {
                runAgain.run();
            }
        });
        // Unless it has ended before the listener was added
        if (processHandler.isProcessTerminated()) {
            runAgain.run();
        }
    }

    /**
     * Returns the value of the 'restart' attribute of the 'terminated' event which asked for the given run, and forgets
     * it, so that a run made from this one, as Rerun makes it, doesn't send it, or null.
     */
    private static @Nullable Object takeRestartData(@NotNull ExecutionEnvironment environment) {
        var restartData = environment.getUserData(RESTART_DATA);
        environment.putUserData(RESTART_DATA, null);
        return restartData;
    }

    /**
     * Returns the text of the error with which the DAP parameters of the run configuration can't be resolved: the
     * message of the JSON parser for parameters which aren't valid JSON, as "Unterminated object at line 1 column 13",
     * and else the message of the error, or its name when it has none.
     *
     * @param error the error with which the DAP parameters can't be resolved.
     * @return the text of the error.
     */
    static @NotNull String getErrorText(@NotNull Throwable error) {
        Throwable shown = error instanceof JsonParseException && error.getCause() != null ? error.getCause() : error;
        String message = shown.getMessage();
        return message != null && !message.isBlank() ? message : shown.getClass().getSimpleName();
    }

    /**
     * Returns the arguments of the 'launch' or 'attach' request, which the 'restart' request sends too: the given
     * configuration, with {@code noDebug} for a launch.
     *
     * @param parameters the launch or attach configuration.
     * @param debugMode  launch or attach.
     * @param isDebug    true if the session debugs the program, and false if it only runs it.
     * @return the arguments of the 'launch' or 'attach' request.
     */
    static @NotNull Map<String, Object> launchOrAttachArguments(@NotNull Map<String, Object> parameters,
                                                             @NotNull DebugMode debugMode,
                                                             boolean isDebug) {
        var configuration = new HashMap<>(parameters);
        if (debugMode == DebugMode.LAUNCH) {
            configuration.put("noDebug", !isDebug); // standard DAP parameter
        }
        return configuration;
    }

    @Override
    public void registerAdditionalActions(@NotNull DefaultActionGroup leftToolbar,
                                          @NotNull DefaultActionGroup topToolbar,
                                          @NotNull DefaultActionGroup settings) {
        super.registerAdditionalActions(leftToolbar, topToolbar, settings);
        var actionManager = ActionManager.getInstance();
        var stepOnlyCurrentThreadAction = actionManager.getAction(DAPStepOnlyCurrentThreadAction.ID);
        if (stepOnlyCurrentThreadAction != null) {
            settings.add(stepOnlyCurrentThreadAction);
        }
        // Added before the capabilities are known: it shows only when the DAP server supports 'restart'
        var restartAction = actionManager.getAction(DAPRestartSessionAction.ID);
        if (restartAction != null) {
            leftToolbar.add(restartAction);
        }
        // Step Back and Reverse Continue follow the steps, and are shown when the DAP server supports them
        var stepBackAction = actionManager.getAction(DAPStepBackAction.ID);
        if (stepBackAction != null) {
            topToolbar.add(stepBackAction, new Constraints(Anchor.AFTER, STEP_OUT_ACTION_ID));
        }
        var reverseContinueAction = actionManager.getAction(DAPReverseContinueAction.ID);
        if (reverseContinueAction != null) {
            topToolbar.add(reverseContinueAction, new Constraints(Anchor.AFTER, DAPStepBackAction.ID));
        }
    }

    public @Nullable DisassemblyFile getDisassemblyFile() {
        if (parentClient == null || !parentClient.canDisassemble()) {
            return null;
        }
        String configName = getConfigName();
        return (DisassemblyFile) DAPFileRegistry.getInstance()
                .getOrCreateDAPFile(configName, DisassemblyFile.FILE_NAME, getProject());
    }

    public @NotNull String getConfigName() {
        return dapState.getEnvironment().getRunProfile().getName();
    }

    public @NotNull Project getProject() {
        return getSession().getProject();
    }

    @Override
    public void dispose() {
        CancellationSupport.cancel(serverReadyFuture);
        CancellationSupport.cancel(connectToServerFuture);
        if (parentClient != null) {
            parentClient.terminate();
        }
        breakpointHandler.dispose();
        functionBreakpointHandler.dispose();
        dataBreakpointHandler.dispose();
        disassemblyBreakpointHandler.dispose();
        // the handler is in the tree of the Disposer, since it is the parent of its message bus connection: dispose it
        // through the Disposer, which takes it out of that tree
        Disposer.dispose(alternativeSourceHandler);
        var disassemblyFile = getDisassemblyFile();
        if (disassemblyFile != null) {
            disassemblyFile.dispose();
        }
    }

    public long getSessionId() {
        return sessionId;
    }

    private enum Status {
        NONE,
        STARTING,
        STARTED,
        STOPPING,
        STOPPED
    }
}
