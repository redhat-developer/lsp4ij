/*******************************************************************************
 * Copyright (c) 2019 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij;

import com.intellij.DynamicBundle;
import com.redhat.devtools.lsp4ij.features.progress.LSPWorkDoneProgress;
import com.google.common.util.concurrent.ThreadFactoryBuilder;
import com.google.gson.JsonObject;
import com.intellij.notification.Notification;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.FileEditorManagerListener;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectUtil;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.ModificationTracker;
import com.intellij.openapi.util.SimpleModificationTracker;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.impl.BulkVirtualFileListenerAdapter;
import com.intellij.psi.PsiFile;
import com.intellij.util.Alarm;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.messages.MessageBusConnection;
import com.redhat.devtools.lsp4ij.client.LanguageClientImpl;
import com.redhat.devtools.lsp4ij.client.TelemetryEventQueue;
import com.redhat.devtools.lsp4ij.client.WorkspaceFolderNotificationManager;
import com.redhat.devtools.lsp4ij.client.features.FileUriSupport;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.console.explorer.TracingMessageConsumer;
import com.redhat.devtools.lsp4ij.features.diagnostics.LSPDiagnosticUtils;
import com.redhat.devtools.lsp4ij.features.diagnostics.LSPProjectErrors;
import com.redhat.devtools.lsp4ij.features.documentContent.DocumentContentFile;
import com.redhat.devtools.lsp4ij.features.files.AbstractLSPFileListener;
import com.redhat.devtools.lsp4ij.features.files.operations.FileOperationsManager;
import com.redhat.devtools.lsp4ij.installation.DeclarativeLanguageServerInstaller;
import com.redhat.devtools.lsp4ij.installation.LanguageServerInstallerBase;
import com.redhat.devtools.lsp4ij.installation.ServerInstallationContext;
import com.redhat.devtools.lsp4ij.installation.ServerInstallationStatus;
import com.redhat.devtools.lsp4ij.installation.ServerInstaller;
import com.redhat.devtools.lsp4ij.installation.ServerInstallerBase;
import com.redhat.devtools.lsp4ij.installation.ServerNotInstalledException;
import com.redhat.devtools.lsp4ij.installation.StartCheckFailedException;
import com.redhat.devtools.lsp4ij.internal.CancellationSupport;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.internal.VirtualFileCancelChecker;
import com.redhat.devtools.lsp4ij.internal.capabilities.ClientCapabilitiesFactory;
import com.redhat.devtools.lsp4ij.internal.notebook.NotebookSupport;
import com.redhat.devtools.lsp4ij.internal.editor.EditorFeatureManager;
import com.redhat.devtools.lsp4ij.internal.editor.EditorFeatureType;
import com.redhat.devtools.lsp4ij.lifecycle.LanguageServerLifecycleManager;
import com.redhat.devtools.lsp4ij.lifecycle.NullLanguageServerLifecycleManager;
import com.redhat.devtools.lsp4ij.server.*;
import com.redhat.devtools.lsp4ij.server.capabilities.TextDocumentServerCapabilityRegistry;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettingsListener;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettingsListener.LanguageServerSettingsChangedEvent;
import com.redhat.devtools.lsp4ij.settings.ProjectLanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import org.eclipse.lsp4j.*;
import org.eclipse.lsp4j.jsonrpc.Launcher;
import org.eclipse.lsp4j.jsonrpc.MessageConsumer;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.jsonrpc.messages.Message;
import org.eclipse.lsp4j.jsonrpc.messages.MessageIssue;
import org.eclipse.lsp4j.jsonrpc.messages.NotificationMessage;
import org.eclipse.lsp4j.jsonrpc.messages.RequestMessage;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseMessage;
import org.eclipse.lsp4j.jsonrpc.json.MessageJsonHandler;
import org.eclipse.lsp4j.jsonrpc.json.StreamMessageConsumer;
import org.eclipse.lsp4j.services.LanguageServer;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.annotations.VisibleForTesting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import static com.redhat.devtools.lsp4ij.LSPIJUtils.findResourceFor;
import static com.redhat.devtools.lsp4ij.features.diagnostics.LSPDiagnosticUtils.clearProblem;
import static com.redhat.devtools.lsp4ij.internal.ApplicationUtils.runCancellableReadAction;
import static com.redhat.devtools.lsp4ij.internal.IntelliJPlatformUtils.getClientInfo;

/**
 * Language server wrapper.
 */
public class LanguageServerWrapper implements Disposable {

    private static final Logger LOGGER = LoggerFactory.getLogger(LanguageServerWrapper.class);

    private static final int MAX_NUMBER_OF_RESTART_ATTEMPTS = 20; // TODO move this max value in settings

    // How long a stop waits for the notifications that the dispatcher holds, and then for the message writer, each
    private static final Duration STOP_WAIT_TIMEOUT = Duration.ofSeconds(1);

    // How long a start with debug waits for the process before, whose shutdown request alone can take 5 seconds
    private static final Duration PREVIOUS_PROCESS_TIMEOUT = Duration.ofSeconds(10);

    // How long a language server which waits for a debugger has to connect to its socket
    private static final Duration DEBUGGER_TIMEOUT = Duration.ofDays(1);

    // IntelliJ Alarm.addRequest accepts an int millisecond delay; longer pending stops are scheduled in chunks
    private static final long MAX_STOP_ALARM_DELAY_MS = Integer.MAX_VALUE;

    /**
     * The most LSP traces that wait for the LSP console to show them.
     */
    @ApiStatus.Internal
    public static final int MAX_PENDING_TRACES = 1_000;

    /**
     * The most lines of the Server Log tab that wait for the LSP console to show them, as before the node of the
     * process of the language server exists (#2725). Lines wait only until the next dispatch of the EDT once the node
     * exists, so the cap matters for a language server whose node never comes.
     */
    @ApiStatus.Internal
    public static final int MAX_PENDING_LOGS = 10_000;

    private static final @NotNull TextDocumentSyncOptions DEFAULT_SYNC_OPTIONS;

    static {
        DEFAULT_SYNC_OPTIONS = new TextDocumentSyncOptions();
        DEFAULT_SYNC_OPTIONS.setOpenClose(true);
        DEFAULT_SYNC_OPTIONS.setChange(TextDocumentSyncKind.None);
        DEFAULT_SYNC_OPTIONS.setSave(true);
    }

    @NotNull
    protected final Project initialProject;
    @NotNull
    protected final Map<URI /* file Uri */, OpenedDocument> openedDocuments;
    @NotNull
    protected final Map<URI /* file Uri */, ClosedDocument> closedDocuments;
    // Lock object to prevent deadlock when accessing both openedDocuments and closedDocuments
    private final Object documentsLock = new Object();
    private final AtomicBoolean notebookPullWarned = new AtomicBoolean();
    // A new synchronizer must not restart at version 1 after close/reopen: a delayed edit for the
    // previous incarnation could then look current. LSP versions only have to increase, not be
    // consecutive, so one counter for all documents of this connection keeps them unique.
    private final AtomicInteger documentVersion = new AtomicInteger();
    // Guarded by documentsLock. Ordinary lookups promote scoped connections to the
    // existing editor/feature lifetime; a temporary request must never close those.
    private final Map<URI, ScopedDocumentConnection> scopedDocuments = new HashMap<>();

    private static final class ScopedDocumentConnection {
        private int owners;
        private boolean persistent;

        private ScopedDocumentConnection(boolean persistent) {
            this.persistent = persistent;
        }
    }

    private record DocumentConnectionClaim(URI uri, ScopedDocumentConnection connection,
                                           AtomicBoolean released) {
    }
    @Nullable
    protected final URI initialPath;
    private final @Nullable WorkspaceFolder instanceRoot;
    private volatile @Nullable String instanceLabel;
    // An instance of a definition with several is switched off on its own
    private volatile boolean instanceDisabled;
    // Whether too many failed starts switched this language server off, rather than a stop or its definition
    private volatile boolean disabledByFailedStarts;
    // When the language server last got started, and null while it isn't started
    private volatile @Nullable Instant startedAt;

    // The last stop that runs in the background, for a stop that comes while it is running
    private CompletableFuture<Void> runningStop = CompletableFuture.completedFuture(null);
    protected final InitializeParams initParams = new InitializeParams();
    @NotNull
    private final LanguageServerDefinition serverDefinition;
    private final ExecutorService dispatcher;
    private final Object notificationLock = new Object();
    private @NotNull CompletableFuture<LanguageServer> lastNotification = CompletableFuture.completedFuture(null);
    private final ExecutorService listener;
    private final ExecutorService messageWriter;
    // The waits of a stop for the dispatcher and the message writer, which only a test changes
    private volatile @NotNull Duration stopWaitTimeout = STOP_WAIT_TIMEOUT;
    private final SimpleModificationTracker modificationTracker = new SimpleModificationTracker();
    /**
     * Map containing unregistration handlers for dynamic capability registrations.
     */
    private final @NotNull
    Map<String, Runnable> dynamicRegistrations = new HashMap<>();
    /**
     * The dynamic registrations that wait for their installation, by id, guarded by {@link #dynamicRegistrations}. The
     * language server gets its answer before LSP4IJ installs them, which waits until the server is initialized, and can
     * unregister one meanwhile: the unregistration removes it from here, and its installation then installs nothing.
     */
    private final @NotNull Map<String, Registration> pendingRegistrations = new HashMap<>();
    private final LSPFileListener fileListener;
    private final AtomicInteger keepAliveCounter = new AtomicInteger();
    // The connections of documents under way: those of a start that connects the open documents again, as a restart
    // does, from before its stop, and each connection of a document. Until then the language server lacks their
    // documents, so a stop for idleness asked for meanwhile, as by the end of a lease or by the stop scheduled after the
    // last document when it comes due, is decided once they are connected or the connections have ended without that
    private final Object idleStopHoldLock = new Object();
    private int idleStopHolds;
    private boolean idleStopAskedWhileHeld;
    // The starts that a stop has stopped so far, under idleStopHoldLock. That stop decides the stop for idleness asked
    // for before it, also one that the end of the connections took already, which waits for this wrapper's monitor
    private int stoppedStarts;
    protected StreamConnectionProvider lspStreamProvider;
    private volatile MessageBusConnection messageBusConnection;
    private Future<?> launcherFuture;
    // The restarts within the last restart window
    private int numberOfRestartAttempts;
    // When each restart within the last restart window began, as System.nanoTime(). An older restart no longer counts,
    // so that a language server which fails now and then, as one which crashes once a day, is never disabled, while
    // one which keeps failing is: its restarts, with their pauses, take about 7.5 minutes
    private final ArrayDeque<Long> restartNanos = new ArrayDeque<>();
    private @NotNull Duration restartWindow = Duration.ofMinutes(10);
    // A start which follows a failed restart too soon waits, so that the features of the open files, each of which
    // starts the language server, don't use up its restarts in a moment, as while a language server which LSP4IJ
    // attaches to doesn't run yet. The first restart is at once; from the second on, the pause doubles up to the last.
    private @NotNull Duration firstRestartPause = Duration.ofSeconds(1);
    private @NotNull Duration maxRestartPause = Duration.ofSeconds(30);
    // Read without the monitor, as by getStartedServer() and by getInitializedServer() after start()
    private volatile @Nullable CompletableFuture<Void> initializeFuture;
    private volatile LanguageServer languageServer;
    private LanguageClientImpl languageClient;
    private ServerCapabilities serverCapabilities;
    private volatile @Nullable ServerInfo serverInfo;
    private volatile @Nullable Alarm stopAlarm = null;
    private final Object stopTimerLock = new Object();
    private long stopTimerGeneration;
    private volatile @Nullable Instant pendingStopAt;
    private volatile @NotNull Clock clock = Clock.systemDefaultZone();
    // The LSP requests sent to the language server that it hasn't answered yet, which its stop cancels
    private final Set<CompletableFuture<?>> pendingRequests = ConcurrentHashMap.newKeySet();
    private ServerStatus serverStatus;
    private volatile boolean disposed;

    private LanguageServerException serverError;
    private volatile @Nullable ServerNotInstalledException notInstalledError;
    private Long currentProcessId;
    private List<String> currentProcessCommandLines;
    private String connectionDescription;
    private boolean initiallySupportsWorkspaceFolders = false;
    // The dynamic 'workspace/didChangeWorkspaceFolders' registrations of the current server capabilities that hold the
    // workspace folders on, guarded by this wrapper
    private int workspaceFoldersRegistrations;
    private FileOperationsManager fileOperationsManager;
    private WorkspaceFolderNotificationManager workspaceFolderNotificationManager;

    private LSPClientFeatures clientFeatures;
    // The telemetry/event notifications of the language server, which its restarts keep, as they keep its client
    // features, so that the events of the client before a restart and of the one after it come in order (#2248)
    private final TelemetryEventQueue telemetryEvents = new TelemetryEventQueue(this);
    // error notification displayed when server start fails.
    private volatile @Nullable Notification errorNotification;
    // The start error which was last reported without a notification, as the error reporting of the language server
    // asks, in the log or not at all, so that a start() which finds the same error doesn't report it again (#2616)
    private volatile @Nullable Exception errorReportedWithoutNotification;
    private @Nullable TracingMessageConsumer tracing;
    private volatile @Nullable ConcurrentLinkedQueue<LSPTrace> traces;
    // The size of traces, which ConcurrentLinkedQueue.size() counts one by one
    private final AtomicInteger traceCount = new AtomicInteger();
    // The number of the last start of the language server, which each of its traces and log lines keeps, and each of
    // its ends: an end comes after those of its start, and before those of the next one (#2921)
    private final AtomicInteger starts = new AtomicInteger();
    // The trace level which the user chose for one run, or null for the one of the settings (#3073)
    private final AtomicReference<RunTrace> runTrace = new AtomicReference<>();
    // The start which restartWithDebug makes, while it makes it, and otherwise null (#3077)
    private @Nullable JavaDebugRun.Options debugStart;

    // The process which the last stop ended, or still ends
    private volatile @Nullable ProcessHandle previousProcess;
    // True if the last start took its debug options with JavaProcessCommandBuilder
    private volatile boolean usesJavaDebugOptions;
    // Kept, as the project can be disposed when the listener goes
    private final ProjectLanguageServerSettings projectSettings;
    // Not the one of the language client, which goes with each stop
    private final LanguageServerSettingsListener traceSettingListener = this::removeRunTraceIfSettingChanged;
    // The number of the last start which LSP4IJ didn't try again by itself after a failed one: a line of the Server Log
    // tab from before it doesn't say why that start failed (#2910)
    private volatile int lastChosenStart;
    // The ends of the language server which the tab LSP Trace, and the tab Server Log, haven't shown yet, oldest first
    private final ConcurrentLinkedQueue<ServerEnd> traceEnds = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<ServerEnd> logEnds = new ConcurrentLinkedQueue<>();
    // Held to remove a trace and read it, so that the traces are read in their order
    private final Object traceLock = new Object();
    private @Nullable Alarm traceFlushAlarm;
    // The lines of its Server Log tab which the LSP console hasn't shown yet, as the lines of its standard error before
    // the console has the node of its process (#2725), oldest first
    private final ConcurrentLinkedQueue<LSPLogMessage> pendingLogs = new ConcurrentLinkedQueue<>();
    // The size of pendingLogs, which ConcurrentLinkedQueue.size() counts one by one
    private final AtomicInteger pendingLogCount = new AtomicInteger();
    private volatile @Nullable InitializingContext currentInitializingContext;
    // Where the connection of a document runs once its start attempt is initialized: the executor that
    // thenComposeAsync uses by default, which a test can replace to run the connection when it chooses
    private @NotNull Executor connectionExecutor = CompletableFuture.completedFuture(null).defaultExecutor();
    // Runs as a connection has checked the place of its file, before it registers the document, for a test
    private volatile @Nullable Runnable beforeRegistration;
    private volatile @Nullable Runnable beforeDidOpen;
    // The last switch of a notebook between a notebook and a text document, which tests wait for
    private volatile CompletableFuture<Void> lastNotebookSwitch = CompletableFuture.completedFuture(null);
    private @NotNull TextDocumentSyncOptions syncOptions;

    /* Backwards compatible constructor */
    public LanguageServerWrapper(@NotNull Project project, @NotNull LanguageServerDefinition serverDefinition) {
        this(project, serverDefinition, null);
    }

    public LanguageServerWrapper(@NotNull Project project,
                                 @NotNull LanguageServerDefinition serverDefinition,
                                 @Nullable URI initialPath) {
        this(project, serverDefinition, initialPath, null);
    }

    /**
     * Creates the language server instance with the given root.
     *
     * @param project          the project.
     * @param serverDefinition the language server definition.
     * @param instanceRoot     the root of this instance.
     * @return the language server instance with the given root.
     * @see com.redhat.devtools.lsp4ij.features.workspaceFolder.WorkspaceFolderStrategy#hasServerInstances()
     */
    @ApiStatus.Internal
    public static @NotNull LanguageServerWrapper forInstanceRoot(@NotNull Project project,
                                                                 @NotNull LanguageServerDefinition serverDefinition,
                                                                 @NotNull WorkspaceFolder instanceRoot) {
        return new LanguageServerWrapper(project, serverDefinition, null, instanceRoot);
    }

    /**
     * Unified private constructor to set sensible defaults in all cases
     */
    private LanguageServerWrapper(@NotNull Project project,
                                  @NotNull LanguageServerDefinition serverDefinition,
                                  @Nullable URI initialPath,
                                  @Nullable WorkspaceFolder instanceRoot) {
        this.initialProject = project;
        this.initialPath = initialPath;
        this.instanceRoot = instanceRoot;
        this.serverDefinition = serverDefinition;
        this.openedDocuments = new ConcurrentHashMap<>();
        this.closedDocuments = new ConcurrentHashMap<>();
        this.fileListener = new LSPFileListener(this);
        // Deprecated from IntelliJ 2027.1 for addAsyncFileListenerBackgroundable, which is experimental in 2025.3 and
        // stable in 2026.2, and which runs the listener off the EDT: the workspace/will*Files edits that it applies
        // before a change would then need a write action of their own (#2799)
        VirtualFileManager.getInstance().addAsyncFileListener(fileListener, this);

        String projectName = sanitize(!serverDefinition.isSingleton() ? ("@" + project.getName()) : "");  //$NON-NLS-1$//$NON-NLS-2$
        if (instanceRoot != null) {
            projectName += sanitize("@" + instanceRoot.getName());
        }

        // Worker threads must not inherit the plugin classloader, or they pin it and block dynamic unload.
        var workerCtxClassLoader = ApplicationManager.class.getClassLoader();
        String dispatcherThreadNameFormat = "LS-" + serverDefinition.getId() + projectName + "#dispatcher"; //$NON-NLS-1$ //$NON-NLS-2$
        this.dispatcher = Executors.newSingleThreadExecutor(new ThreadFactoryBuilder()
                .setNameFormat(dispatcherThreadNameFormat)
                .setThreadFactory(r -> {
                    var t = new Thread(r);
                    t.setContextClassLoader(workerCtxClassLoader);
                    return t;
                })
                .build());

        // Executor service passed through to the LSP4j layer when we attempt to start the LS. It will be used
        // to create a listener that sits on the input stream and processes inbound messages (responses, or server-initiated
        // requests).
        String messageWriterThreadNameFormat = "LS-" + serverDefinition.getId() + projectName + "#messageWriter"; //$NON-NLS-1$ //$NON-NLS-2$
        this.messageWriter = Executors.newSingleThreadExecutor(new ThreadFactoryBuilder()
                .setNameFormat(messageWriterThreadNameFormat)
                .setThreadFactory(r -> {
                    var t = new Thread(r);
                    t.setContextClassLoader(workerCtxClassLoader);
                    return t;
                })
                .build());

        String listenerThreadNameFormat = "LS-" + serverDefinition.getId() + projectName + "#listener-%d"; //$NON-NLS-1$ //$NON-NLS-2$
        this.listener = Executors.newCachedThreadPool(new ThreadFactoryBuilder()
                .setNameFormat(listenerThreadNameFormat)
                .setThreadFactory(r -> {
                    var t = new Thread(r);
                    t.setContextClassLoader(workerCtxClassLoader);
                    return t;
                })
                .build());
        updateStatus(ServerStatus.none);
        this.projectSettings = ProjectLanguageServerSettings.getInstance(project);
        projectSettings.addSettingsListener(traceSettingListener);

        // When project is disposed, we dispose the language server
        // But the language server should be disposed before because when project is closing
        // We do that to be sure that language server is disposed.
        Disposer.register(project, this);
    }

    /**
     * Removes '%' from the given name
     */
    private static String sanitize(String name) {
        return name.replace("%", "");
    }

    private static boolean supportsWorkspaceFolders(ServerCapabilities serverCapabilities) {
        return serverCapabilities != null && serverCapabilities.getWorkspace() != null
                && serverCapabilities.getWorkspace().getWorkspaceFolders() != null
                && Boolean.TRUE.equals(serverCapabilities.getWorkspace().getWorkspaceFolders().getSupported());
    }

    /**
     * Returns the parent process id (process id of Intellij).
     *
     * @return the parent process id (process id of Intellij).
     */
    private static int getParentProcessId() {
        return (int) ProcessHandle.current().pid();
    }

    @NotNull
    public Project getProject() {
        return initialProject;
    }

    void stopDispatcher() {
        this.dispatcher.shutdownNow();
        this.messageWriter.shutdownNow();

        // Only really needed for testing - the listener (an instance of ConcurrentMessageProcessor) should exit
        // as soon as the input stream from the LS is closed, and a cached thread pool will recycle idle
        // threads after a 60 second timeout - or immediately in response to JVM shutdown.
        // If we don't do this then a full test run will generate a lot of threads because we create new
        // instances of this class for each test
        this.listener.shutdownNow();

        // Wait briefly for threads to actually exit. All waits share one 2-second deadline.
        long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        try {
            if (!this.dispatcher.awaitTermination(Math.max(0L, deadlineNanos - System.nanoTime()), TimeUnit.NANOSECONDS)) {
                LOGGER.warn("Dispatcher executor for language server '{}' did not terminate within 2s; classloader unload may be blocked",
                        serverDefinition.getId());
            }
            if (!this.messageWriter.awaitTermination(Math.max(0L, deadlineNanos - System.nanoTime()), TimeUnit.NANOSECONDS)) {
                LOGGER.warn("Message writer executor for language server '{}' did not terminate within 2s; classloader unload may be blocked",
                        serverDefinition.getId());
            }
            if (!this.listener.awaitTermination(Math.max(0L, deadlineNanos - System.nanoTime()), TimeUnit.NANOSECONDS)) {
                LOGGER.warn("Listener executor for language server '{}' did not terminate within 2s; classloader unload may be blocked",
                        serverDefinition.getId());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public synchronized void stopAndDisable() {
        stopAndRefreshEditorFeature(true, true);
    }

    /**
     * Stops the language server and removes the code vision, inlay hints and folding of its open editors, as
     * {@link #stopAndDisable()} does, without switching it off: for a stop of its definition, which switches the
     * definition off instead, and for a definition that the user switched off in its settings, which keep it off, see
     * {@link LanguageServerManager#stopAndRefreshEditorFeature(LanguageServerDefinition)}.
     */
    synchronized void stopAndRefreshEditorFeature() {
        stopAndRefreshEditorFeature(true, false);
    }

    /**
     * Starts the language server if it is switched on, in one step with {@link #stopAndDisable()}, which can switch it
     * off meanwhile.
     */
    synchronized void startIfEnabled() {
        if (isEnabled()) {
            start();
        }
    }

    /**
     * Stop the language server, disable it and
     * remove IJ code vision, inlay hints, folding
     * for all opened editors which edit the files associated to the language server.
     */
    private synchronized CompletableFuture<Void> stopAndRefreshEditorFeature(boolean refreshEditorFeature, boolean disable) {
        // Collect opened files before stopping the language server
        List<VirtualFile> openedFiles = refreshEditorFeature ?
                new ArrayList<>(openedDocuments.values())
                .stream()
                .map(OpenedDocument::getFile)
                .toList() : Collections.emptyList();

        // Disable the language server
        if (disable) {
            setEnabled(false);
        }

        // Stop the language server
        var stopped = stop();

        if (!openedFiles.isEmpty()) {
            // remove IJ code vision, inlay hints, folding
            // for all opened editors which edit the files associated to the language server.
            for (var file : openedFiles) {
                // refresh IJ code visions, inlay hints, folding
                EditorFeatureManager.getInstance(getProject())
                        .refreshEditorFeature(file, EditorFeatureType.ALL, true, new VirtualFileCancelChecker(file));
            }
        }
        return stopped;
    }

    /**
     * Stops the language server and then disposes it, for a language server that goes while the project stays. Unlike
     * {@link #dispose(boolean)}, the language server still gets shutdown and exit: a disposed language server no longer
     * sends messages.
     *
     * @param refreshEditorFeature true to refresh the code vision, inlay hints and folding of the opened editors.
     */
    @ApiStatus.Internal
    public void stopAndDispose(boolean refreshEditorFeature) {
        // On the UI thread: while it processes a VFS event, the platform goes through a live view of the async file
        // listeners, so removing the listener of this language server from another thread can make the event fail
        stopAndRefreshEditorFeature(refreshEditorFeature, false)
                .whenComplete((unused, error) -> ApplicationManager.getApplication()
                        .invokeLater(() -> Disposer.dispose(this), ModalityState.any()));
    }

    /**
     * Enable the language server, restart it and refresh ode vision, inlay hints, folding for all opened editors
     * which edit the files associated to the language server.
     */
    public synchronized void restart() {
        restart(false);
    }

    /**
     * Restarts this language server instance as {@link #restart()} does, but connects again only the open files that it
     * serves, so that the other instances of its definition stay as they are, also when they are stopped.
     */
    @ApiStatus.Internal
    public synchronized void restartOnItsOwn() {
        restart(true);
    }

    /**
     * Restarts this language server with the given debug options, for this start only: nothing is saved, and no later
     * start has them, not even the one after a crash, as nobody may attach a debugger then (#3077). An instance of a
     * definition with several restarts on its own.
     *
     * @param options the debug options.
     */
    @ApiStatus.Internal
    public synchronized void restartWithDebug(@NotNull JavaDebugRun.Options options) {
        debugStart = options;
        try {
            restart(instanceRoot != null);
        } finally {
            debugStart = null;
        }
    }

    /**
     * Returns true if the plugin of this language server built the command of its last start with
     * {@link com.redhat.devtools.lsp4ij.server.JavaProcessCommandBuilder}, so that a debug port has an effect.
     */
    @ApiStatus.Internal
    public boolean canRestartWithDebug() {
        return usesJavaDebugOptions && !isDisposed();
    }

    /**
     * Returns the debug options which the user chose for this run only, or null if the language server has the ones of
     * the settings, or doesn't run.
     */
    @ApiStatus.Internal
    public @Nullable JavaDebugRun.Options getDebugOptionsOfThisRun() {
        var context = currentInitializingContext;
        return context != null ? context.debugOptions : null;
    }

    /**
     * Returns true while the process of this language server starts with the debug options of this run, which make it
     * wait for a debugger before it runs.
     */
    @ApiStatus.Internal
    public boolean isWaitingForDebugger() {
        var context = currentInitializingContext;
        return context != null && context.waitsForDebugger && serverStatus == ServerStatus.starting;
    }

    /**
     * Returns the start of the process of this language server, while it starts or runs, which each start has one of
     * its own of, or null if it doesn't run, or if its connection provider doesn't say how it starts it.
     */
    @ApiStatus.Internal
    public @Nullable ServerProcessStart getRunningStart() {
        var context = currentInitializingContext;
        return (serverStatus == ServerStatus.started || serverStatus == ServerStatus.starting) && context != null
                && context.provider instanceof ServerProcessStart start ? start : null;
    }

    /**
     * Restarts this language server if it still runs with the given start, so that it takes the version of its runtime
     * which was set for the project since (#2973), and not if it was stopped, or started again, meanwhile.
     */
    @ApiStatus.Internal
    public synchronized void restartIfRunning(@NotNull ServerProcessStart start) {
        if (!isDisposed() && getRunningStart() == start) {
            restartOnItsOwn();
        }
    }

    /**
     * Returns the notification which says that this language server can't start, while it shows, or null.
     */
    @ApiStatus.Internal
    public @Nullable Notification getStartError() {
        var notification = errorNotification;
        return notification != null && !notification.isExpired() ? notification : null;
    }

    private synchronized void restart(boolean onItsOwn) {
        // From before the stop, which disconnects the open documents, until they are connected again or the start ends
        // without that
        var reconnected = holdIdleStopsUntilConnected();
        try {
            restartNanos.clear();
            numberOfRestartAttempts = 0;
            serverError = null;
            notInstalledError = null;
            setEnabled(true);
            if (askAgainToInstall()) {
                // The installer starts the language server once the user installs it
                reconnected.run();
                return;
            }
            if (serverStatus != ServerStatus.installed && serverStatus != ServerStatus.installing) {
                stop();
            }
            // start the language server
            getInitializedServer()
                    .thenCompose(unused -> {
                        // The language server is started.
                        // For all opened files of the project:
                        // 1. send a textDocument/didOpen notification
                        // 2. refresh code vision, inlay hints, folding for all opened editors
                        // which edit the files associated to the language server.
                        Project p = getProject();
                        if (p.isDefault() || p.isDisposed()) {
                            return CompletableFuture.completedFuture(null);
                        }
                        if (onItsOwn) {
                            return LanguageServiceAccessor.getInstance(p).sendDidOpenAndRefreshEditorFeatureForOpenedFiles(this);
                        }
                        return LanguageServiceAccessor.getInstance(p).
                                sendDidOpenAndRefreshEditorFeatureForOpenedFiles(serverDefinition, p);
                    })
                    // Off the thread that completes the start: a failed start completes it in its failure handler, which
                    // a stop for idleness asked for meanwhile must not come in the middle of
                    .whenCompleteAsync((unused, error) -> reconnected.run(), AppExecutorUtil.getAppExecutorService());
        } catch (RuntimeException | Error e) {
            reconnected.run();
            throw e;
        }
    }

    public boolean isEnabled() {
        // The settings apart: a definition whose isEnabled doesn't ask them must not start a language server which the
        // user switched off there
        return !isDisposed()
                && !instanceDisabled
                && !serverDefinition.isDisabledInSettings(initialProject)
                && serverDefinition.isEnabled(initialProject);
    }

    /**
     * Switches this language server on or off. An instance of a definition with several is switched off on its own, as
     * by a stop or too many failed starts, so that the other instances keep working. Switching it on also switches the
     * definition on, which would keep it off otherwise.
     */
    private void setEnabled(boolean enabled) {
        disabledByFailedStarts = false;
        if (instanceRoot != null) {
            instanceDisabled = !enabled;
            if (!enabled) {
                return;
            }
        }
        this.serverDefinition.setEnabled(enabled, initialProject);
    }

    /**
     * Starts a language server and triggers initialization. If language server is
     * started and active, does nothing. If language server is inactive, restart it.
     *
     * @throws LanguageServerException thrown when the language server cannot be started
     */
    public synchronized void start() throws LanguageServerException {
        // The end of the hold of a start that connects the open documents again, which a start that fails at once ends
        var reconnection = new AtomicReference<Runnable>();
        try {
            start(reconnection);
        } catch (RuntimeException | Error e) {
            var reconnected = reconnection.get();
            if (reconnected != null) {
                reconnected.run();
            }
            throw e;
        }
    }

    private void start(@NotNull AtomicReference<Runnable> reconnection) {
        if (!isEnabled()) {
            // A language server that is switched off, as by stopAndDisable(), by a stop of its definition or by too
            // many failed starts, starts again only once it is switched on, as restart() does. A feature can still
            // hold it, as the quick fixes of the diagnostics that it showed do: started by the feature, it would run
            // while switched off, and the stop that switched it off would never end as stopped. A disposed language
            // server is not enabled either, and never starts again: nothing would stop the connection it created,
            // and no one would read what it answered. getInitializedServer() and connect() then give no language
            // server, as for one that cannot start.
            return;
        }
        if (isWaitingForTheUserToInstall()) {
            // Its installer, which installs it into the user's environment outside LSP4IJ, waits for the answer to its
            // question, or the user answered Not now (#1958): it doesn't start, and no restart counts, as the installer
            // starts it once installed, and it said why when the user answered. A restart asks again
            return;
        }
        // Switched on, as by its settings, since too many failed starts switched it off
        disabledByFailedStarts = false;
        // Check for errors in LSP messages
        // launcherFuture manages request/reponse LSP messages from the server
        if (serverError == null) {
            // If the launcher is done, check if there was an error
            if (launcherFuture != null && launcherFuture.isDone()) {
                // There is an error with messages. Ex: invalid int id)
                // {
                //  "id" : 1779401475267,
                //  "jsonrpc" : "2.0",
                //  "method" : "client/registerCapability",
                //  "params" : {
                try {
                    // Try to get the result with a short timeout
                    launcherFuture.get(5, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    // Interrupted - no action needed
                } catch (ExecutionException e) {
                    // An error occurred in LSP message processing
                    serverError = new LanguageServerException(e.getCause());
                } catch (TimeoutException e) {
                    // Timeout - no error detected
                }
                // Show error notification if serverError was set
                // The server will be stopped automatically after several attempts
                showNotificationStartServerError();
            }
        }
        if (serverError != null) {
            if (this.initializeFuture != null && !this.initializeFuture.isDone()) {
                // A restart attempt is still initializing: serverError is only cleared once it
                // succeeds, so stopping here would kill that attempt and spawn another process
                // on every start() call (e.g. on each Search Everywhere keystroke).
                // See: https://github.com/redhat-developer/lsp4ij/issues/1673
                return;
            }
            long now = System.nanoTime();
            while (!restartNanos.isEmpty() && now - restartNanos.peekFirst() >= restartWindow.toNanos()) {
                restartNanos.pollFirst();
            }
            numberOfRestartAttempts = restartNanos.size();
            var pause = restartPause(numberOfRestartAttempts, firstRestartPause, maxRestartPause);
            // System.nanoTime() is only compared with an earlier one: before a first restart, there is none
            if (!pause.isZero() && now - restartNanos.getLast() < pause.toNanos()) {
                // Too soon after the last restart: the language server stays as its failed start left it, without a
                // language server, and the start counts no restart
                return;
            }
            // Here the language server has been not possible
            // we stop it and attempts a new restart if needed, which keeps the trace level of the run
            stop(isStopping());
            if (numberOfRestartAttempts > MAX_NUMBER_OF_RESTART_ATTEMPTS - 1) {
                // Disable the language server
                setEnabled(false);
                disabledByFailedStarts = true;
                showNotificationDisabled(serverError);
                return;
            } else {
                restartNanos.addLast(now);
                numberOfRestartAttempts = restartNanos.size();
            }
        }
        final var filesToReconnect = new ArrayList<VirtualFile>();
        if (this.languageServer != null) {
            if (isActive()) {
                return;
            }
            for (Map.Entry<URI /* file Uri */, OpenedDocument> entry : this.openedDocuments.entrySet()) {
                filesToReconnect.add(entry.getValue().getFile());
            }
        }
        // As for a restart: from before the stop, which disconnects the documents, until they are connected again or
        // the start ends without that
        final Runnable reconnected = filesToReconnect.isEmpty() ? null : holdIdleStopsUntilConnected();
        reconnection.set(reconnected);
        if (this.languageServer != null) {
            stop(isStopping());
        }
        boolean submitted = false;

        if (this.initializeFuture == null) {
            final VirtualFile rootURI = getRootURI();
            runTrace.updateAndGet(trace -> trace != null ? trace.begin() : null);
            this.launcherFuture = new CompletableFuture<>();
            @NotNull var context = new InitializingContext();
            @Nullable var debug = debugStart;
            context.debugOptions = debug;
            this.currentInitializingContext = context;
            CompletableFuture<Void> previousStop = runningStop;
            // The process before can have the same debug port, without which this one would end at once (#3079)
            boolean waitsForTheEnd = debug != null || hasDebugPortInSettings();
            // Use IntelliJ pooled thread instead of ForkJoinPool.commonPool() to avoid
            // ForkJoinPool.helpAsyncBlocker() executing blocking operations (like OSProcessHandler.waitFor())
            // in the current thread when called from ReadAction.
            // We cannot use 'dispatcher' (single thread executor) as it's reserved for ordered notification dispatch.
            // See: https://github.com/redhat-developer/lsp4ij/issues/1442
            CompletableFuture<InitializingContext> startFuture = new CompletableFuture<>();
            Runnable startTask = () -> {
                try (var debugRun = JavaDebugRun.begin(serverDefinition.getId(), context.debugOptions,
                        () -> waitForDebugger(context))) {
                        var initializingContext = context;
                        // Starting process, unless a stop replaced this start before a pooled thread ran its task: the
                        // status then stays as the stop left it, since no later step of this start would set it back,
                        // and the start ends without connecting to the language server
                        synchronized (this) {
                            if (isDisposed() || currentInitializingContext != initializingContext) {
                                startFuture.cancel(false);
                                return;
                            }
                            updateStatus(ServerStatus.starting);
                        }
                        if (waitsForTheEnd) {
                            waitForTheEnd(previousStop);
                            synchronized (this) {
                                if (isDisposed() || currentInitializingContext != initializingContext) {
                                    startFuture.cancel(false);
                                    return;
                                }
                            }
                        }

                        // Initialize LSP traces
                        if (tracing != null) {
                            tracing = null;
                        }

                        var provider = instanceRoot != null ?
                                serverDefinition.createConnectionProvider(initialProject, instanceRoot) :
                                serverDefinition.createConnectionProvider(initialProject);
                        initializingContext.provider = provider;
                        if (debugRun.isUsed()) {
                            usesJavaDebugOptions = true;
                        }
                        // Before the process starts, what its installer checks then, as the runtime that the language
                        // server needs, in the directory where it starts (#2502)
                        checkBeforeStart(provider);
                        initParams.setInitializationOptions(provider.getInitializationOptions(rootURI));

                        // Add error log
                        provider.addLogErrorHandler(new LanguageServerLogErrorHandler() {
                            @Override
                            public void logError(String error) {
                                ServerMessageHandler.logStandardError(LanguageServerWrapper.this, error);
                            }

                            @Override
                            public void logInfo(String message) {
                                ServerMessageHandler.logMessage(LanguageServerWrapper.this, new MessageParams(MessageType.Info, message));
                            }
                        });
                        // The one which ends, also if the user restarts it before the handler gets to run
                        int endingStart = starts.get();
                        provider.addUnexpectedServerStopHandler(() -> {
                            // There is an unexpected stop of the connection
                            // 1. the process was killed outside IntelliJ
                            // 2. the start command takes some times and fails
                            // -->
                            // Stop the language server
                            var error = new ServerWasStoppedException("The server was stopped unexpectedly.");
                            serverError = error;
                            // Its last messages can still be on their way while it stops, and it can start again
                            var end = beginServerEnd(error, endingStart);
                            try {
                                stop(initializingContext);
                            } finally {
                                end.complete = true;
                            }
                            // Show a notification error with "The server was stopped unexpectedly." error message.
                            showNotificationStartServerError();
                            // The LSP console shows it too, for a process which ended without a word (#2910)
                            getLanguageServerLifecycleManager().onError(LanguageServerWrapper.this, error);
                        });

                        this.currentProcessId = null;
                        this.currentProcessCommandLines = null;
                        synchronized (this) {
                            if (isDisposed() || currentInitializingContext != initializingContext) {
                                // A stop while the plugin created the connection couldn't stop it: a process which
                                // started now would run, or wait for a debugger, with nobody to end it
                                provider.stop();
                                startFuture.cancel(false);
                                return;
                            }
                        }
                        if (debugRun.isUsed()) {
                            // Before the start, which returns only once the language server connects to a socket
                            waitForDebugger(initializingContext);
                        }
                        provider.start();
                        // Only now, as a plugin can also build the command as the process starts
                        usesJavaDebugOptions = debugRun.isUsed();
                        if (debug != null && !debugRun.isUsed()) {
                            startedWithoutDebug(initializingContext, debug);
                        }
                        if (getClientFeatures().getServerInstaller()
                                instanceof DeclarativeLanguageServerInstaller installer) {
                            // Once a day at most, in the background (#2835)
                            installer.checkForNewerRelease();
                        }

                        // As process can be stopped, we loose pid and command lines information
                        // when server is stopped, we store them here.
                        // to display them in the Language server explorer even if process is killed.
                        if (provider instanceof ProcessDataProvider data) {
                            this.currentProcessId = ProcessDataProvider.pidOf(data);
                            this.currentProcessCommandLines = data.getCommands();
                        }
                        this.connectionDescription = provider.getConnectionDescription();

                        synchronized (this) {
                            if (isDisposed() || currentInitializingContext != initializingContext) {
                                // The language server was stopped or disposed while the connection was created, or
                                // before this start: that stop could not close the connection, which did not exist
                                // yet, and nothing else will, so close it here
                                provider.stop();
                                startFuture.cancel(false);
                                return;
                            }
                        }

                        // Throws the CannotStartProcessException exception if process is not alive.
                        // This use case comes for instance when the start process command fails (not a valid start command)
                        provider.ensureIsAlive();
                        startFuture.complete(context);
                } catch (Exception e) {
                    startFuture.completeExceptionally(e);
                }
            };
            this.initializeFuture = startFuture
                    .thenApply(initializingContext -> {
                        var languageClient = instanceRoot != null ?
                                serverDefinition.createLanguageClient(initialProject, instanceRoot) :
                                serverDefinition.createLanguageClient(initialProject);
                        initializingContext.languageClient = languageClient;
                        languageClient.setServerWrapper(this);
                        initParams.setProcessId(getParentProcessId());

                        if (rootURI != null) {
                            initParams.setRootUri(toUriString(rootURI));
                            initParams.setRootPath(rootURI.getPath());
                        }

                        var provider = initializingContext.provider;
                        // wrapMessages applies this wrapper to both directions:
                        // outgoing (StreamMessageConsumer) and incoming (RemoteEndpoint).
                        // Separate by direction so incoming server requests are never
                        // blocked behind a slow outgoing write.
                        // wrapMessages applies this wrapper to both directions:
                        // outgoing (StreamMessageConsumer) and incoming (RemoteEndpoint).
                        // Outgoing: single FIFO queue preserves message ordering
                        // (didOpen before didChange before didClose, requests after
                        // their preceding notifications).
                        // Incoming: handle on the listener thread so server-initiated
                        // requests (e.g. workspace/configuration) are never blocked
                        // behind a slow outgoing notification write that saturates
                        // the pipe.
                        var outgoingMessages = new OutgoingMessages();
                        UnaryOperator<MessageConsumer> wrapper = consumer -> {
                            boolean outgoing = consumer instanceof StreamMessageConsumer;
                            return message -> {
                                // Once the language server is disposed, as when its project closes, nothing reads
                                // what it sends any more, and its LSP console is gone. Its stop still sends it the
                                // notifications queued before it, the shutdown request and the exit notification,
                                // untraced, so that it can end as LSP says (#2538)
                                boolean disposed = isDisposed();
                                if (disposed && !outgoing) {
                                    return;
                                }
                                // A message that would follow the shutdown request is neither traced nor sent
                                if (outgoing && !outgoingMessages.accepts(message)) {
                                    OutgoingMessages.refuse(message);
                                    return;
                                }
                                // A message is traced before it is queued, so that the trace of a request comes before
                                // the trace of its answer. A $/cancelRequest, which the stop sends as it starts the
                                // shutdown, is traced once it is queued, as the shutdown request can be queued in
                                // between; nothing answers it, so its trace has no answer to come before
                                boolean cancelRequest = outgoing && OutgoingMessages.isCancelRequest(message);
                                if (!cancelRequest && !disposed) {
                                    logMessage(message, consumer);
                                }
                                boolean queued = true;
                                try {
                                    if (outgoing) {
                                        Runnable write = () -> CompletableFuture.runAsync(
                                                        () -> consumer.consume(message), messageWriter)
                                                .exceptionally(e -> {
                                                    getLanguageServerLifecycleManager().onError(this, e);
                                                    return null;
                                                });
                                        queued = outgoingMessages.queue(message, write);
                                        if (queued && cancelRequest && !disposed) {
                                            logMessage(message, consumer);
                                        }
                                    } else {
                                        consumer.consume(message);
                                    }
                                } catch (Throwable e) {
                                    getLanguageServerLifecycleManager().onError(this, e);
                                    throw e;
                                }
                                if (!queued) {
                                    // The shutdown request was queued since the check above: the message, unless it
                                    // is a $/cancelRequest, is traced, but not sent
                                    OutgoingMessages.refuse(message);
                                    return;
                                }
                                if (provider != null && !disposed && isActive()) {
                                    provider.handleMessage(message, this.languageServer, rootURI);
                                }
                            };
                        };

                        Launcher<LanguageServer> launcher = getClientFeatures().createLauncherBuilder() //
                                .setLocalService(languageClient)//
                                .setRemoteInterface(serverDefinition.getServerInterface())//
                                .setInput(provider.getInputStream())//
                                .setOutput(provider.getOutputStream())//
                                .setExecutorService(listener)//
                                .wrapMessages(wrapper)//
                                .create();
                        var languageServer = launcher.getRemoteProxy();
                        initializingContext.languageServer = languageServer;
                        languageClient.connect(languageServer);
                        initializingContext.launcherFuture = launcher.startListening();
                        return initializingContext;
                    })
                    .thenCompose(initializingContext -> initServer(rootURI, initializingContext))
                    .thenApply(initializingContext -> {
                        synchronized (this) {
                            // An attempt that a stop replaced while it initialized must not clear the error that the
                            // current attempt restarts for, set the capabilities of its own server, nor send that
                            // server, which the stop is shutting down, initialized
                            requireCurrent(initializingContext);
                            serverError = null;
                            errorReportedWithoutNotification = null;
                            if (errorNotification != null) {
                                // Close the current error notification
                                // displayed when server start fails.
                                errorNotification.expire();
                                errorNotification = null;
                            }
                            serverCapabilities = initializingContext.initializeResult.getCapabilities();
                            serverInfo = initializingContext.initializeResult.getServerInfo();
                            syncOptions = createSyncOptions();
                            getClientFeatures().setServerCapabilities(serverCapabilities);
                            this.initiallySupportsWorkspaceFolders = supportsWorkspaceFolders(serverCapabilities);
                            this.workspaceFoldersRegistrations = 0;
                            initializingContext.languageServer.initialized(new InitializedParams());
                        }
                        return initializingContext;
                    })
                    .thenApply(initializingContext -> {
                        synchronized (this) {
                            // An attempt that a stop replaced while it initialized must not install its connection, which
                            // the stop is shutting down, over the current attempt's
                            requireCurrent(initializingContext);
                            messageBusConnection = ApplicationManager.getApplication().getMessageBus().connect(this);
                            messageBusConnection.subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, fileListener);

                            fileOperationsManager = new FileOperationsManager(this);
                            fileOperationsManager.setServerCapabilities(serverCapabilities);

                            workspaceFolderNotificationManager = new WorkspaceFolderNotificationManager(this);

                            this.lspStreamProvider = initializingContext.provider;
                            this.languageClient = initializingContext.languageClient;
                            this.languageServer = initializingContext.languageServer;
                            this.launcherFuture = initializingContext.launcherFuture;

                            updateStatus(ServerStatus.started);
                        }
                        initializingContext.languageClient.updateWorkspaceDiagnosticProviders();
                        return initializingContext;
                    })
                    .thenAccept(initializingContext -> {
                        List<CompletableFuture<?>> reconnections = new ArrayList<>(filesToReconnect.size());
                        try {
                            for (VirtualFile fileToReconnect : filesToReconnect) {
                                synchronized (this) {
                                    // A stop after the install must not have the reconnection start the server again.
                                    // The stop takes this monitor too, so it comes before the check or after the
                                    // connect call, which takes documentsLock after this monitor, as the stop does
                                    if (currentInitializingContext != initializingContext) {
                                        return;
                                    }
                                    reconnections.add(connect(fileToReconnect, new LSPFileConnectionInfo(null, null, null, true)));
                                }
                            }
                        } finally {
                            if (reconnected != null) {
                                CompletableFuture.allOf(reconnections.toArray(CompletableFuture[]::new))
                                        .whenComplete((unused, error) -> reconnected.run());
                            }
                        }
                    })
                    .exceptionally(e -> {
                        try {
                            if (e instanceof CompletionException) {
                                e = e.getCause();
                            }
                            if (e instanceof CannotStartProcessException) {
                                serverError = (CannotStartProcessException) e;
                            } else {
                                serverError = new CannotStartServerException("Error while starting language server '" + serverDefinition.getId() + "' (pid=" + getCurrentProcessId() + ")", e);
                            }
                            addServerEnd(e);
                            showNotificationStartServerError();
                            initializeFuture.completeExceptionally(serverError);
                            getLanguageServerLifecycleManager().onError(this, e);
                            stop(context);
                            return null;
                        } finally {
                            // Once the failed start is stopped: a stop for idleness asked for meanwhile would otherwise
                            // come in the middle of this handler
                            if (reconnected != null) {
                                reconnected.run();
                            }
                        }
                    });
            if (reconnected != null) {
                // A stop of this start cancels initializeFuture, which then neither connects the documents again nor
                // runs the failure handler. Off the thread that completes it, as a failure does in its handler, which a
                // stop for idleness asked for meanwhile must not come in the middle of
                this.initializeFuture.whenCompleteAsync((unused, error) -> {
                    if (error != null) {
                        reconnected.run();
                    }
                }, AppExecutorUtil.getAppExecutorService());
            }
            // Submitted only now that initializeFuture is set: a start which fails at once runs the failure handler
            // above, which fails initializeFuture and then stops the server, clearing it
            ApplicationManager.getApplication().executeOnPooledThread(startTask);
            submitted = true;
        }
        if (!submitted && reconnected != null) {
            reconnected.run();
        }
    }

    /**
     * Returns how long a start waits after the last of the given number of restarts: not at all after none, the first
     * pause after one, and from then on twice as long after each, up to the last pause.
     */
    static @NotNull Duration restartPause(int restarts, @NotNull Duration first, @NotNull Duration max) {
        if (restarts == 0) {
            return Duration.ZERO;
        }
        // No more doublings than it takes to reach any pause in practice, so that it never overflows
        Duration pause = first.multipliedBy(1L << Math.min(restarts - 1, 20));
        return pause.compareTo(max) > 0 ? max : pause;
    }

    /**
     * Sets how long a stop of this language server waits for the notifications that its dispatcher holds, and then for
     * its message writer, each, instead of a second, so that a test sees the messages that the stop waits for however
     * slowly the dispatcher and the writer run.
     *
     * @param stopWaitTimeout how long a stop waits for the dispatcher, and then for the message writer.
     */
    @TestOnly
    public void setStopWaitTimeout(@NotNull Duration stopWaitTimeout) {
        this.stopWaitTimeout = stopWaitTimeout;
    }

    @TestOnly
    synchronized void setRestartPauses(@NotNull Duration first, @NotNull Duration max) {
        this.firstRestartPause = first;
        this.maxRestartPause = max;
    }

    @TestOnly
    synchronized void setRestartWindow(@NotNull Duration restartWindow) {
        this.restartWindow = restartWindow;
    }

    @TestOnly
    public void setServerError(@Nullable LanguageServerException serverError) {
        this.serverError = serverError;
    }

    /**
     * Sets where the connection of a document runs once its start attempt is initialized, so that a test can run it
     * when it chooses, as after a stop.
     *
     * @param connectionExecutor the executor.
     */
    @TestOnly
    void setConnectionExecutor(@NotNull Executor connectionExecutor) {
        this.connectionExecutor = connectionExecutor;
    }

    /**
     * Sets what runs as a connection has checked the place of its file, under documentsLock, before it registers the
     * document, so that a test can move the file then.
     *
     * @param beforeRegistration what runs, or null for nothing.
     */
    @TestOnly
    void setBeforeRegistration(@Nullable Runnable beforeRegistration) {
        this.beforeRegistration = beforeRegistration;
    }

    /**
     * Sets what runs once a connection has registered the document, or found it connected, and released documentsLock,
     * before it asks for the didOpen, so that a test can stop the server then.
     *
     * @param beforeDidOpen what runs, or null for nothing.
     */
    @TestOnly
    void setBeforeDidOpen(@Nullable Runnable beforeDidOpen) {
        this.beforeDidOpen = beforeDidOpen;
    }

    /**
     * Throws a {@link CancellationException} unless the given start attempt is still the current one. A stop, or a
     * stop and a newer start, replaces an attempt, but cancels only the last stage of its start chain, so the stages
     * before it still run when the attempt's initialize reply comes. The caller holds this wrapper's monitor, which
     * stop() takes to replace the attempt.
     *
     * @param initializingContext the start attempt.
     */
    private void requireCurrent(@NotNull InitializingContext initializingContext) {
        if (currentInitializingContext != initializingContext) {
            throw new CancellationException("The start attempt was replaced by a stop or a newer start");
        }
    }

    /**
     * Show a notification error when server cannot be started.
     */
    private void showNotificationStartServerError() {
        if (serverError == null) {
            return;
        }
        if (errorNotification == null && serverError == errorReportedWithoutNotification) {
            return;
        }
        // Show the notification if needed
        boolean showNotification = errorNotification == null ||
                errorNotification.getBalloon() == null ||
                errorNotification.isExpired() ||
                // The content which the notification of the same error has, as the HTML of what the installer checks
                // before the start says (#2502)
                !errorNotification.getContent().equals(CancellationSupport.getNotificationContent(serverError));
        if (showNotification) {
            // Close old error notification if needed
            if (errorNotification != null && !errorNotification.isExpired()) {
                errorNotification.expire();
            }
            // Show start server error notification, or report it as the error reporting of the language server asks
            var notification = CancellationSupport.showNotificationStartError(this, "Cannot start server", serverError);
            errorNotification = notification;
            errorReportedWithoutNotification = notification == null ? serverError : null;
            if (notification != null && isDisposed()) {
                // A dispose while it was shown didn't see it, and its actions would keep this language server
                errorNotification = null;
                notification.expire();
            }
        }
    }

    /**
     * Runs what the installer of this language server checks before each start of its process, as the {@code start} of
     * its {@code installer.json}, which checks that the runtime that the language server needs runs in the directory
     * where it starts (#2502). The start fails if it fails: the notification which says that the language server can't
     * start shows what the installer says, with its actions, as one which sets a version of the runtime for the
     * project, and then restarts the language server.
     *
     * @param provider the connection provider, which says the command and the directory of the start.
     * @throws StartCheckFailedException if the check fails.
     */
    private void checkBeforeStart(@NotNull StreamConnectionProvider provider) throws StartCheckFailedException {
        if (!(getClientFeatures().getServerInstaller() instanceof ServerInstallerBase installer)
                || !installer.hasStartCheck()) {
            return;
        }
        if (!(provider instanceof ServerProcessStart start)) {
            // The connection provider of another plugin, which doesn't say how it starts the language server
            LOGGER.info("The installer of '{}' checks before the start, but its connection provider doesn't say how it "
                    + "starts the language server: the check doesn't run", serverDefinition.getDisplayName());
            return;
        }
        String command = start.getStartCommand();
        if (command == null) {
            // LSP4IJ connects to a language server which runs already
            return;
        }
        var failure = installer.checkStart(initialProject, command, start.getStartDirectory(),
                start.getStartEnvironment(), this::restart, start::setStartPath);
        if (failure != null) {
            throw new StartCheckFailedException(failure);
        }
    }

    /**
     * Returns true if the installer of this language server, which installs it into the user's environment outside
     * LSP4IJ, waits for the answer to its question whether to install it, or if the user answered Not now, and false
     * otherwise (#1958).
     */
    boolean isWaitingForTheUserToInstall() {
        return getClientFeatures().getServerInstaller() instanceof ServerInstallerBase installer
                && (installer.isAskingToInstall() || installer.isInstallationDeclined());
    }

    /**
     * Returns true if the installer of this language server checks whether it is installed, or asks whether to install
     * it, as after the user changed its settings (#2924): the language server starts once it is installed.
     */
    boolean isStartedByItsInstaller() {
        return getClientFeatures().getServerInstaller() instanceof ServerInstallerBase installer
                && installer.isCheckingOrAsking();
    }

    /**
     * Expires the notification which says that this language server couldn't start, as it isn't installed, which its
     * installer checks again, or asks again.
     */
    void expireStartError() {
        if (errorNotification != null && !errorNotification.isExpired()) {
            errorNotification.expire();
        }
    }

    /**
     * Asks the user again whether to install this language server, if the user answered Not now to the question of its
     * installer, which installs it into the user's environment outside LSP4IJ, as a restart, which the user asks for,
     * does: the installer then starts the language server once it installed it (#1958). While the question waits for
     * its answer, it asks it again, as the user may have lost it, as with a balloon which closed before it could see
     * that.
     *
     * @return true if it asks again, and false otherwise.
     */
    private boolean askAgainToInstall() {
        if (!(getClientFeatures().getServerInstaller() instanceof ServerInstallerBase installer)) {
            return false;
        }
        if (installer.askAgainIfAsking()) {
            // Without the monitor of this language server: what depends on the installation which waits for the
            // answer runs as it's cancelled, as the start of the other instances of a language server
            return true;
        }
        if (!installer.askAgainIfDeclined()) {
            return false;
        }
        if (errorNotification != null && !errorNotification.isExpired()) {
            // The notification which said that it isn't installed
            errorNotification.expire();
        }
        if (installer instanceof LanguageServerInstallerBase languageServerInstaller) {
            languageServerInstaller.setCommandsProject(getProject());
        }
        installer.checkInstallation();
        return true;
    }

    /**
     * Reports that this language server isn't installed, as the user answered Not now to the question of its
     * installer, which installs it into the user's environment outside LSP4IJ (#1958): the "Cannot start server"
     * notification and the LSP console show the given error, which says how to install it, as for a start which fails.
     * No start was attempted, so no restart counts.
     *
     * @param error the error which says that the language server isn't installed, and how to install it.
     */
    @ApiStatus.Internal
    public void reportNotInstalled(@NotNull ServerNotInstalledException error) {
        if (isDisposed()) {
            return;
        }
        if (errorNotification != null && !errorNotification.isExpired()) {
            errorNotification.expire();
        }
        var notification = CancellationSupport.showNotificationStartError(this, "Cannot start server", error);
        // A start which succeeds, or a dispose, expires it
        errorNotification = notification;
        if (notification != null && isDisposed()) {
            errorNotification = null;
            notification.expire();
        }
        notInstalledError = error;
        addServerEnd(error);
        getLanguageServerLifecycleManager().onError(this, error);
    }

    /**
     * Returns the error which said last that this language server isn't installed, and how to install it, or null if
     * there is none since its last restart.
     */
    @ApiStatus.Internal
    public @Nullable ServerNotInstalledException getNotInstalledError() {
        return notInstalledError;
    }

    /**
     * Shows that too many failed starts disabled this language server, in place of the notification of its last
     * failed start.
     */
    private void showNotificationDisabled(@NotNull Exception error) {
        if (errorNotification != null && !errorNotification.isExpired()) {
            errorNotification.expire();
        }
        var notification = CancellationSupport.showNotificationDisabled(this, error, MAX_NUMBER_OF_RESTART_ATTEMPTS);
        // A start which succeeds, or a dispose, expires it
        errorNotification = notification;
        if (isDisposed()) {
            errorNotification = null;
            notification.expire();
        }
    }

    private CompletableFuture<InitializingContext> initServer(final VirtualFile rootURI,
                                                              @NotNull InitializingContext initializingContext) {
        var provider = initializingContext.provider;
        initParams.setCapabilities(ClientCapabilitiesFactory
                .create(provider.getExperimentalFeaturesPOJO()));
        initParams.getCapabilities().getTextDocument().getSemanticTokens()
                .setAugmentsSyntaxTokens(getClientFeatures().getSemanticTokensFeature().getAugmentsSyntaxTokens());
        initParams.setClientInfo(getClientInfo());
        // The language of the IDE, as its language pack sets it, which a language server such as basedpyright gives its
        // messages in (#2948)
        initParams.setLocale(DynamicBundle.getLocale().toLanguageTag());
        // A token for the progress of the start, as VS Code sends one, which a language server such as clojure-lsp
        // reports its start on (#2244): LSPProgressManager shows it as a background task. The initializeParams hook of
        // the client features can replace or remove it.
        initParams.setWorkDoneToken(LSPWorkDoneProgress.newToken());
        initParams.setTrace(getInitialTrace(provider.getTrace(rootURI)));

        var folders = getClientFeatures()
            .getWorkspaceFolderFeature()
            .getInitialWorkspaceFolders(initialProject);
        initParams.setWorkspaceFolders(folders);

        // Customize initialize params if needed
        getClientFeatures().initializeParams(initParams);

        // no then...Async future here as we want this chain of operation to be sequential and "atomic"-ish
        var languageServer = initializingContext.languageServer;
        return languageServer.initialize(initParams)
                .thenApply(initializeResult -> {
                    initializingContext.initializeResult = initializeResult;
                    return initializingContext;
                });
    }

    @Nullable
    private VirtualFile getRootURI() {
        if (instanceRoot != null) {
            return FileUriSupport.findFileByUri(instanceRoot.getUri(), getClientFeatures());
        }
        var roots = LSPIJUtils.getRoots(getProject());
        if (roots.size() == 1) {
            return roots.iterator().next();
        }
        return null;
    }

    private void logMessage(Message message, MessageConsumer consumer) {
        getLanguageServerLifecycleManager().logLSPMessage(message, consumer, this);
    }

    /**
     * Traces the given message of the language server, which LSP4J could not parse: LSP4J hands such a message to its
     * issue handler instead of to the message consumers, which trace the messages that it parses (#584).
     *
     * @param message  the message, as far as LSP4J parsed it.
     * @param issues   the issues that LSP4J found in the message.
     * @param consumer the consumer of the messages that LSP4IJ receives.
     */
    @ApiStatus.Internal
    public void logMessageIssues(@NotNull Message message,
                                 @NotNull List<MessageIssue> issues,
                                 @NotNull MessageConsumer consumer) {
        if (isDisposed()) {
            return;
        }
        getLanguageServerLifecycleManager().logLSPMessage(message, issues, consumer, this);
    }

    /**
     * Cancels the stop scheduled after the last document disconnected, if any. The status is left as it is: a pending
     * stop doesn't change it.
     */
    void removeStopTimer() {
        boolean changed;
        synchronized (stopTimerLock) {
            stopTimerGeneration++;
            Alarm stopAlarm = this.stopAlarm;
            if (stopAlarm != null) {
                stopAlarm.cancelAllRequests();
            }
            changed = this.pendingStopAt != null;
            this.pendingStopAt = null;
        }
        if (changed) {
            notifyPendingStopChanged();
        }
    }

    public void updateStatus(@NotNull ServerStatus serverStatus) {
        boolean statusChanged = (this.serverStatus != serverStatus) && (serverStatus != ServerStatus.none);
        // Before the listeners hear of the status, which the LSP Consoles show with the start time
        if (serverStatus != ServerStatus.started) {
            startedAt = null;
        } else if (statusChanged) {
            startedAt = clock.instant();
        }
        this.serverStatus = serverStatus;
        // If this is an "interesting" status change, increment the project-level modification tracker and the wrapper's
        // modification tracker before firing events
        if (statusChanged) {
            if (serverStatus == ServerStatus.starting) {
                int start = starts.incrementAndGet();
                if (serverError == null) {
                    lastChosenStart = start;
                }
            }
            Project p = getProject();
            if (!p.isDefault() && !p.isDisposed()) {
                LanguageServiceAccessor.getInstance(p).incrementModificationCount();
            }
            incrementModificationCount();
            getLanguageServerLifecycleManager().onStatusChanged(this);
            if (languageClient != null) {
                languageClient.handleServerStatusChanged(serverStatus);
            }
            getClientFeatures().handleServerStatusChanged(serverStatus);
        }
    }

    /**
     * Schedules the stop of the language server after lastDocumentDisconnectedTimeout. The status stays as it is until
     * the stop runs: the server is still running and usable while the stop is pending, and a document once it is
     * connected, or a lease, cancels it.
     */
    void startStopTimer() {
        int timeoutSeconds = serverDefinition.getLastDocumentDisconnectedTimeout();
        boolean changed;
        synchronized (stopTimerLock) {
            if (isDisposed()) {
                return;
            }
            long generation = ++stopTimerGeneration;
            Alarm alarm = getStopAlarm();
            alarm.cancelAllRequests();
            if (timeoutSeconds > 0) {
                Instant now = clock.instant();
                Instant newStopAt = now.plusSeconds(timeoutSeconds);
                changed = !Objects.equals(this.pendingStopAt, newStopAt);
                this.pendingStopAt = newStopAt;
                scheduleStopChunk(alarm, generation, now, newStopAt);
            } else {
                changed = this.pendingStopAt != null;
                this.pendingStopAt = null;
                alarm.addRequest(() -> onStopTimerFired(generation), 0);
            }
        }
        if (changed) {
            notifyPendingStopChanged();
        }
    }

    private void scheduleStopChunk(@NotNull Alarm alarm,
                                   long generation,
                                   @NotNull Instant now,
                                   @NotNull Instant targetStopAt) {
        long remainingMs = ceilingMillis(Duration.between(now, targetStopAt));
        int delayMs = (int) Math.min(MAX_STOP_ALARM_DELAY_MS, remainingMs);
        alarm.addRequest(() -> onStopTimerFired(generation), delayMs);
    }

    static long ceilingMillis(@NotNull Duration duration) {
        if (duration.isZero() || duration.isNegative()) {
            return 0L;
        }
        long millis = duration.toMillis();
        if (duration.getNano() % 1_000_000 != 0 && millis < Long.MAX_VALUE) {
            millis++;
        }
        return millis;
    }

    private void onStopTimerFired(long generation) {
        boolean changed;
        synchronized (stopTimerLock) {
            if (stopTimerGeneration != generation || isDisposed()) {
                return;
            }
            Instant targetStopAt = this.pendingStopAt;
            if (targetStopAt != null) {
                Instant now = clock.instant();
                if (now.isBefore(targetStopAt)) {
                    scheduleStopChunk(getStopAlarm(), generation, now, targetStopAt);
                    return;
                }
            }
            changed = targetStopAt != null;
            this.pendingStopAt = null;
        }
        if (changed) {
            notifyPendingStopChanged();
        }
        performStopIfNotKeptAlive();
    }

    /**
     * Stops the language server once the delay after its last document disconnected has passed, unless something keeps
     * it alive by then, such as {@link LSPClientFeatures#keepServerAlive()}, which is asked again here. A check that
     * fails keeps the server, as a yes does: it is not stopped on an error, and stops when its last document or lease
     * goes next.
     */
    void stopIfNotKeptAlive() {
        clearPendingStop();
        performStopIfNotKeptAlive();
    }

    private void clearPendingStop() {
        boolean changed;
        synchronized (stopTimerLock) {
            changed = this.pendingStopAt != null;
            this.pendingStopAt = null;
        }
        if (changed) {
            notifyPendingStopChanged();
        }
    }

    private void performStopIfNotKeptAlive() {
        if (isKeptAlive()) {
            return;
        }
        try {
            synchronized (this) {
                // Asked again: a connection that ended its hold since the check above has registered its document
                if (!deferIdleStopWhileHeld() && !isKeptByDocumentsOrLeases()) {
                    stop();
                }
            }
        } catch (Throwable t) {
            LOGGER.error("Failed to stop language server {}", serverDefinition.getId(), t);
        }
    }

    private void notifyPendingStopChanged() {
        getLanguageServerLifecycleManager().onPendingStopChanged(this);
    }

    private @NotNull Alarm getStopAlarm() {
        synchronized (stopTimerLock) {
            if (stopAlarm == null) {
                stopAlarm = new Alarm(Alarm.ThreadToUse.POOLED_THREAD, this);
            }
            return stopAlarm;
        }
    }

    /**
     * @return whether the underlying connection to language server is still active
     */
    public boolean isActive() {
        return this.launcherFuture != null && !this.launcherFuture.isDone() && !this.launcherFuture.isCancelled();
    }

    /**
     * Check whether this LS is suitable for provided project. Starts the LS if not
     * already started.
     *
     * @return whether this language server can operate on the given project
     * @since 0.5
     */
    public boolean canOperate(Project project) {
        if (project != null && project.equals(this.initialProject)) {
            return true;
        }

        return serverDefinition.isSingleton();
    }

    /**
     * Connect the given file to the language server and returns the language server instance when:
     *
     * <ul>
     *     <li>language server is initialized</li>
     *     <li>didOpen for the given file Uri happens</li>
     * </ul>
     *
     * <p>
     *     In other case (ex : language server initialize future is null, file cannot be retrieved by the given Uri),
     *     the method return a CompletableFuture which returns null.
     * </p>
     *
     * @param file               the file to connect to the language server
     * @param fileConnectionInfo the document of the file and null otherwise. In the null case, the document will be retrieved from the file
     *                           by using a blocking read action.
     * @return the completable future with the language server instance or null.
     */
    CompletableFuture<@Nullable LanguageServer> connect(@NotNull VirtualFile file,
                                                        @NotNull LanguageServerWrapper.LSPFileConnectionInfo fileConnectionInfo) {
        // Before the lock: the URI support can take a read action, and the write action of a move waits for the lock
        URI fileUri = toUri(file);
        synchronized (documentsLock) {
            promoteConnection(fileUri);
        }
        return connectDocument(file, fileConnectionInfo, null, null, null, null);
    }

    /**
     * Connects the file as {@link #connect(VirtualFile, LSPFileConnectionInfo)} does, for a connection asked for when
     * the last editor of the file had closed the given number of times. A close of the file's last editor since then
     * disconnects the file, which this connection then leaves disconnected: it gives no language server. So does a
     * move of the file from the place with the given URL, which this language server, and this instance of it, were
     * chosen for: the new place of the file decides again.
     */
    CompletableFuture<@Nullable LanguageServer> connect(@NotNull VirtualFile file,
                                                        @NotNull LSPFileConnectionInfo fileConnectionInfo,
                                                        int editorCloses,
                                                        @Nullable String chosenUrl) {
        return connectDocument(file, fileConnectionInfo, null, editorCloses, chosenUrl, null);
    }

    CompletableFuture<@Nullable LanguageServer> connect(@NotNull VirtualFile file,
                                                        @NotNull LSPFileConnectionInfo info,
                                                        @NotNull DocumentConnectionScope scope,
                                                        @Nullable String chosenUrl) {
        URI uri = toUri(file);
        if (uri == null) {
            return CompletableFuture.completedFuture(null);
        }
        DocumentConnectionClaim claim;
        synchronized (documentsLock) {
            var connection = scopedDocuments.computeIfAbsent(uri,
                    ignored -> new ScopedDocumentConnection(openedDocuments.containsKey(uri)));
            connection.owners++;
            claim = new DocumentConnectionClaim(uri, connection, new AtomicBoolean());
        }
        scope.register(() -> releaseConnection(file, claim));
        // The connection of an editor isn't made once the editor has closed since it asked for it (#2717)
        return connectDocument(file, info, claim, scope.getEditorCloses(), chosenUrl, null);
    }

    private void promoteConnection(@Nullable URI uri) {
        var connection = scopedDocuments.get(uri);
        if (connection != null) {
            connection.persistent = true;
        }
    }

    private boolean isCurrent(@Nullable DocumentConnectionClaim claim) {
        return claim == null || (!claim.released().get()
                && scopedDocuments.get(claim.uri()) == claim.connection());
    }

    /**
     * Returns true if the last editor of the file in the project of this language server has closed since a connection
     * was asked for, when it had closed the given number of times. A connection with no number is not checked. A close
     * is counted before its disconnection takes documentsLock, so a caller that holds the lock and finds no new close
     * connects the file before the close disconnects it.
     */
    private boolean isEditorClosedSince(@NotNull VirtualFile file, @Nullable Integer editorCloses) {
        return editorCloses != null
                && ConnectDocumentToLanguageServerSetupParticipant.getEditorCloses(file, initialProject) != editorCloses;
    }

    private void releaseConnection(@NotNull VirtualFile file, @NotNull DocumentConnectionClaim claim) {
        if (!claim.released().compareAndSet(false, true)) {
            return;
        }
        // File opening and the final editor-ownership check are serialized on the EDT.
        // Do not wait for the EDT here: formatting can run under a read action during save.
        ApplicationManager.getApplication().invokeLater(() -> {
            synchronized (documentsLock) {
                var connection = scopedDocuments.get(claim.uri());
                if (connection != claim.connection() || --connection.owners != 0) {
                    return;
                }
                scopedDocuments.remove(claim.uri());
                // A tab of the file, or an editor outside a tab, as a preview, keeps it connected: the release of the
                // last such editor disconnects it (DisconnectDocumentOnEditorReleaseListener)
                if (connection.persistent || (!initialProject.isDisposed()
                        && (FileEditorManager.getInstance(initialProject).isFileOpen(file)
                        || LSPIJUtils.editorsForFile(file, initialProject).length > 0))) {
                    return;
                }
                disconnect(claim.uri(), false);
            }
            // As when an editor closes, a server started only for this request then follows the
            // idle-shutdown policy. Stopping takes this wrapper's monitor before documentsLock,
            // so it runs after the lock is released.
            if (!isDisposed()) {
                maybeShutdown();
            }
        }, ModalityState.any());
    }

    /**
     * Connects the file. With a start attempt, as for the switch of a notebook, the file is connected only if that
     * start is still the current one: a stop since, as by the Pause action of the LSP console, leaves it disconnected,
     * without starting the server again.
     * <p>
     * A stop for idleness that comes until the document is connected, or the connection has ended without that, is
     * decided then, so that it doesn't stop the server under the connection. The pending stop is cancelled only once
     * the document is connected: a connection that connects nothing, as one asked for before the last editor of the
     * file closed, leaves it pending, and one that waits for a restart leaves it to the reconnection of the restart.
     */
    private CompletableFuture<@Nullable LanguageServer> connectDocument(@NotNull VirtualFile file,
                                                                        @NotNull LSPFileConnectionInfo fileConnectionInfo,
                                                                        @Nullable DocumentConnectionClaim claim,
                                                                        @Nullable Integer editorCloses,
                                                                        @Nullable String chosenUrl,
                                                                        @Nullable InitializingContext startedAttempt) {
        var connecting = holdIdleStopsUntilConnected();
        CompletableFuture<@Nullable LanguageServer> connection;
        try {
            connection = connectDocument(file, fileConnectionInfo, claim, editorCloses, chosenUrl, startedAttempt,
                    connecting);
        } catch (RuntimeException | Error e) {
            try {
                connecting.run();
            } catch (RuntimeException | Error ended) {
                e.addSuppressed(ended);
            }
            throw e;
        }
        if (connection.isDone()) {
            connecting.run();
        } else {
            // Off the thread that completes it: a stop that cancels the start completes it under this wrapper's monitor,
            // which a stop for idleness asked for meanwhile must not come in the middle of
            connection.whenCompleteAsync((server, error) -> connecting.run(), AppExecutorUtil.getAppExecutorService());
        }
        return connection;
    }

    /**
     * Connects the file as {@link #connectDocument(VirtualFile, LSPFileConnectionInfo, DocumentConnectionClaim, Integer,
     * String, InitializingContext)} does, and runs the given end of the connection once the document is connected,
     * outside documentsLock: the document keeps the server alive from then on.
     */
    private CompletableFuture<@Nullable LanguageServer> connectDocument(@NotNull VirtualFile file,
                                                                        @NotNull LSPFileConnectionInfo fileConnectionInfo,
                                                                        @Nullable DocumentConnectionClaim claim,
                                                                        @Nullable Integer editorCloses,
                                                                        @Nullable String chosenUrl,
                                                                        @Nullable InitializingContext startedAttempt,
                                                                        @NotNull Runnable connecting) {
        // Before the URI: the registration compares this URL with the one of the file then, which asks no URI support
        // under documentsLock, and a move between the two calls then shows too
        String fileUrl = file.getUrl();
        URI fileUri = toUri(file);
        if (fileUri == null) {
            // Invalid file uri
            return CompletableFuture.completedFuture(null);
        }

        boolean waitForDidOpen = fileConnectionInfo.waitForDidOpen();
        DocumentContentSynchronizer connected;
        InitializingContext connectedAttempt;
        synchronized (documentsLock) {
            if (!isCurrent(claim) || isEditorClosedSince(file, editorCloses)) {
                return CompletableFuture.completedFuture(null);
            }
            if (claim == null) {
                promoteConnection(fileUri);
            }
            connected = getConnectedSynchronizer(fileUri);
            // The start which a connected document is on: a stop sets it to null before it disconnects the documents
            // under this lock, and a later start comes after their disconnection
            connectedAttempt = currentInitializingContext;
        }
        if (connected != null) {
            removeStopTimer();
            connecting.run();
            runBeforeDidOpen();
            // After the lock: the didOpen takes the wrapper's monitor, which stop() holds before documentsLock. As
            // for a document which this connection registers, it takes the server of the start of the document
            InitializingContext documentAttempt = connectedAttempt;
            return getLanguageServerWhenDidOpen(connected, waitForDidOpen, () -> getInitializedServer(documentAttempt));
        }

        // start language server if needed, and take the start attempt that the connection is for
        InitializingContext attempt;
        CompletableFuture<Void> initialized;
        LanguageServerException failure;
        synchronized (this) {
            // Under the monitor, which stop() holds: a stop comes before this check, or after start() below, and the
            // checks of the attempt further on then see it
            if (startedAttempt != null && currentInitializingContext != startedAttempt) {
                return CompletableFuture.completedFuture(null);
            }
            start();
            attempt = currentInitializingContext;
            initialized = this.initializeFuture;
            failure = failureWithoutRestart();
        }

        if (initialized == null) {
            // The "initialize" future is not initialized: no language server, or in the pause after a failed restart,
            // the error of the last start, as getInitializedServer() gives
            return failure != null ? CompletableFuture.failedFuture(failure) : CompletableFuture.completedFuture(null);
        }

        return initialized.thenComposeAsync(theVoid -> {
            // Here, the "initialize" future is initialized

            // A stop, as by stopAndDisable(), can replace the attempt before this runs: the connection is then
            // dropped, so that it neither starts the server again nor connects the document to a stopped server
            if (currentInitializingContext != attempt) {
                return CompletableFuture.completedFuture(null);
            }

            // Here the file is not already connected
            // To connect the file, we need the document instance to add LSP document listener to manage didOpen, didChange, etc.
            Document optionalDocument = fileConnectionInfo.document();
            Document document = optionalDocument != null ? optionalDocument : LSPIJUtils.getDocument(file);
            if (document == null) {
                return CompletableFuture.completedFuture(null);
            }

            // Compute workspace folder BEFORE synchronized block to avoid slow I/O operations in critical section
            WorkspaceFolder folderToNotify = null;
            if (workspaceFolderNotificationManager != null) {
                folderToNotify = workspaceFolderNotificationManager.computeWorkspaceFolderToNotify(file);
            }

            // Before the lock: getInitializedServer() calls the synchronized start(), and stop() takes that
            // monitor before documentsLock. Under that monitor, a stop comes before the check or after the call, so
            // that the call does not start the server again.
            CompletableFuture<LanguageServer> initializedServer = null;
            if (folderToNotify != null) {
                synchronized (this) {
                    if (currentInitializingContext != attempt) {
                        return CompletableFuture.completedFuture(null);
                    }
                    initializedServer = getInitializedServer();
                }
            }
            // Before the lock, as the URI of the file: the URI support can take a read action, and the write action of
            // a move waits for the lock
            String fileUriString = toUriString(fileUri);
            DocumentContentSynchronizer synchronizer;
            // What a connection that doesn't wait for the didOpen gives once it has registered the document
            CompletableFuture<@Nullable LanguageServer> registered = null;
            synchronized (documentsLock) {
                // A stop which replaced the attempt after this check disconnects the document once this lock is
                // released, as it disconnects every opened document. So does a close of the file's last editor.
                if (!isCurrent(claim) || currentInitializingContext != attempt
                        || isEditorClosedSince(file, editorCloses)) {
                    return CompletableFuture.completedFuture(null);
                }
                String url = file.getUrl();
                if ((chosenUrl != null && !chosenUrl.equals(url)) || !fileUrl.equals(url)) {
                    // The file moved since the connection was asked for, or since this language server, and this
                    // instance of it, were chosen for it. Opened with the URI of its earlier place, which the move found
                    // no document for, or by a language server that matched only its earlier place, or on the
                    // instance of its earlier place, it would stay with this language server. Its new place decides.
                    // The move found no document to take along, so this connects an open file as the move connects a
                    // moved document, once the lock is released
                    ApplicationManager.getApplication().invokeLater(() -> fileListener.reconnectMovedDocument(file),
                            ModalityState.any());
                    return CompletableFuture.completedFuture(null);
                }
                var hook = beforeRegistration;
                if (hook != null) {
                    hook.run();
                }
                if (!file.isValid()) {
                    // The file was deleted since the connection was asked for, as while it waited for the language
                    // server to start. The delete disconnected the documents of the files it removed, under this lock,
                    // so a document registered now would stay connected
                    return CompletableFuture.completedFuture(null);
                }
                if (claim == null) {
                    promoteConnection(fileUri);
                }
                // Remove from closed documents and check if already opened
                var closedDocument = closedDocuments.remove(fileUri);
                boolean droppedErrors = closedDocument != null && closedDocument.hasErrors();

                // Check again if file is already opened (within synchronized block)
                var alreadyConnected = getConnectedSynchronizer(fileUri);
                if (alreadyConnected != null) {
                    synchronizer = alreadyConnected;
                    if (closedDocument != null) {
                        // The errors of the dropped closed document leave Project Errors (#443)
                        LSPProjectErrors.clear(this, file);
                    }
                    reportProblemOfDroppedDocument(file, droppedErrors);
                } else {

                    // Mark the workspace folder as notified and queue its notification before the document's
                    // didOpen, so that the server knows the folder first. Queuing does not wait.
                    if (folderToNotify != null && workspaceFolderNotificationManager.markFolderAsNotified(folderToNotify)) {
                        sendNotification(initializedServer, workspaceFolderNotificationManager.folderAddedNotification(folderToNotify));
                    }

                    synchronizer = createDocumentContentSynchronizer(fileUriString, file, document, fileConnectionInfo);
                    // Synchronizer usually is disposed when document editor is closed.
                    // But in case of closing the project, it does not close all editors,
                    // so to ensure synchronizer is disposed we also register it here
                    Disposer.register(this, synchronizer);
                    document.addDocumentListener(synchronizer, synchronizer);
                    OpenedDocument data = new OpenedDocument(new LanguageServerItem(languageServer, this), file, synchronizer);
                    // It replaces an opened document which held only the diagnostics published before the connection
                    var replaced = LanguageServerWrapper.this.openedDocuments.put(fileUri, data);
                    invalidateWorkspaceDiagnosticCache(fileUri);
                    // The new opened document has no diagnostics yet: the errors listed for the file in Project Errors
                    // are those of the documents it dropped, which leave until the server reports it (#443)
                    LSPProjectErrors.clear(this, file);
                    reportProblemOfDroppedDocument(file, droppedErrors || (replaced != null && replaced.hasErrors()));
                    if (!waitForDidOpen) {
                        registered = CompletableFuture.completedFuture(languageServer);
                    }
                }
            }
            // After the lock: the pending stop notifies its listeners, and the end of the connection can stop the server,
            // which takes this wrapper's monitor before documentsLock
            removeStopTimer();
            connecting.run();
            if (registered != null) {
                return registered;
            }
            runBeforeDidOpen();
            // After the lock: the didOpen takes the wrapper's monitor, which stop() holds before documentsLock. It
            // takes the server of the start which the document was registered on, so that a stop since then, which
            // disconnected the document, doesn't make the didOpen start the server again
            return getLanguageServerWhenDidOpen(synchronizer, waitForDidOpen, () -> getInitializedServer(attempt));
        }, connectionExecutor);
    }

    /**
     * Returns a cancelled future, without starting the server again, if a stop has replaced the given start of the
     * server, or there is none, and otherwise the server that {@link #getInitializedServer()} gives.
     */
    private CompletableFuture<LanguageServer> getInitializedServer(@Nullable InitializingContext attempt) {
        synchronized (this) {
            if (attempt == null || currentInitializingContext != attempt) {
                return CompletableFuture.failedFuture(
                        new CancellationException("The language server stopped before the document was opened"));
            }
            return getInitializedServer();
        }
    }

    private void runBeforeDidOpen() {
        var hook = beforeDidOpen;
        if (hook != null) {
            hook.run();
        }
    }

    /**
     * Reports the file to the problems of the Project view again when the connection of the file dropped a document of
     * it which had errors: its closed document, or an opened document which held only published diagnostics. The file
     * is a problem file for those errors, and no update of the new opened document reports a change unless that one
     * gets errors. The report, which runs later, reads what the language servers hold for the file, so it is made once
     * the new opened document is installed.
     *
     * @param file          the file.
     * @param droppedErrors whether a dropped document of the file had errors.
     */
    private void reportProblemOfDroppedDocument(@NotNull VirtualFile file, boolean droppedErrors) {
        if (droppedErrors && getClientFeatures().getDiagnosticFeature().canReportProblem(file)) {
            LSPDiagnosticUtils.reportProblem(file, null, getProject());
        }
    }

    /**
     * Returns the synchronizer of the document if it is already connected, and null otherwise. The caller holds
     * documentsLock.
     */
    private @Nullable DocumentContentSynchronizer getConnectedSynchronizer(@Nullable URI fileUri) {
        if (fileUri == null) {
            return null;
        }
        var openedDocument = openedDocuments.get(fileUri);
        return openedDocument != null ? openedDocument.getSynchronizer() : null;
    }

    /**
     * Returns the language server once the connected document can be used with it. The caller must not hold
     * documentsLock: asking for the didOpen can start the server, in the synchronized start(), and stop() takes that
     * monitor before documentsLock.
     */
    private CompletableFuture<LanguageServer> getLanguageServerWhenDidOpen(@NotNull DocumentContentSynchronizer synchronizer,
                                                                          boolean waitForDidOpen) {
        return getLanguageServerWhenDidOpen(synchronizer, waitForDidOpen, this::getInitializedServer);
    }

    /**
     * As {@link #getLanguageServerWhenDidOpen(DocumentContentSynchronizer, boolean)}, with a didOpen, if it isn't
     * asked for yet, which is sent to the server that the given supplier gives.
     */
    private CompletableFuture<LanguageServer> getLanguageServerWhenDidOpen(@NotNull DocumentContentSynchronizer synchronizer,
                                                                          boolean waitForDidOpen,
                                                                          @NotNull Supplier<CompletableFuture<LanguageServer>> initializedServer) {
        if (!waitForDidOpen) {
            // The caller can hold a write action, so wait only for the changes already sent, which needs
            // no read access. LanguageServiceAccessor sends the pending ones before it connects.
            var changesSent = synchronizer.getLastChangeSent();
            return changesSent.isDone() ? CompletableFuture.completedFuture(languageServer) : whenChangesSent(changesSent);
        }
        // The file is already connected.
        // returns the language server instance when didOpen, and the changes made since, have been sent
        var didOpenFuture = synchronizer.getDidOpenFuture(initializedServer);
        if (didOpenFuture.isDone() && !didOpenFuture.isCompletedExceptionally()) {
            // The didOpen has happened, no need to wait for the didOpen
            // to return the language server, only for the changes made since
            var changesSent = synchronizer.getChangesSent();
            if (changesSent.isDone()) {
                return CompletableFuture.completedFuture(languageServer);
            }
            return whenChangesSent(changesSent);
        }
        // The didOpen has not happened, or it failed, as for a document closed before it was opened:
        // wait for the end of didOpen to return the language server, or its failure
        return didOpenFuture
                .thenCompose(ls -> whenChangesSent(synchronizer.getChangesSent()));
    }

    /**
     * Returns the language server once the given changes have been dispatched, so that a request sent
     * with it reaches the server after them. A change that could not be sent does not fail the request.
     */
    private CompletableFuture<LanguageServer> whenChangesSent(@NotNull CompletableFuture<Void> changesSent) {
        // Continue on a pooled thread, not on the dispatcher that completed the changes
        return changesSent.handleAsync((result, error) -> languageServer);
    }

    /**
     * Allocates a document version on the current connection, unique across documents and reopen.
     * File opens and document notifications can originate on different threads.
     */
    int nextDocumentVersion() {
        return documentVersion.updateAndGet(Math::incrementExact);
    }

    @NotNull
    private DocumentContentSynchronizer createDocumentContentSynchronizer(@NotNull String fileUri,
                                                                          @NotNull VirtualFile file,
                                                                          @NotNull Document document,
                                                                          @NotNull LSPFileConnectionInfo connectionInfo) {
        return new DocumentContentSynchronizer(this, fileUri, file, document,
                connectionInfo.documentText(), connectionInfo.documentModificationStamp(), connectionInfo.languageId());
    }

    /**
     * Passes the diagnostics published for a notebook cell to the notebook which has the cell.
     *
     * @param params the diagnostics of a cell.
     */
    @ApiStatus.Internal
    public void publishNotebookCellDiagnostics(@NotNull PublishDiagnosticsParams params) {
        for (var openedDocument : getOpenedDocuments()) {
            var synchronizer = openedDocument.getSynchronizer();
            if (synchronizer != null && synchronizer.publishCellDiagnostics(params)) {
                return;
            }
        }
    }

    // Replaces the published diagnostics of the document of the notebook synchronizer with those of its cells, if the
    // document is still connected as this looks it up. Without documentsLock, as for published diagnostics: the URI
    // support can take a read action, and the write action of a move waits for the lock
    void updateNotebookDiagnostics(@NotNull DocumentContentSynchronizer synchronizer,
                                   @NotNull Supplier<List<Diagnostic>> diagnostics) {
        for (var entry : openedDocuments.entrySet()) {
            var document = entry.getValue();
            if (document.getSynchronizer() == synchronizer) {
                // Not for a file which moved, as for published diagnostics
                if (entry.getKey().equals(FileUriSupport.getFileUri(document.getFile(), getClientFeatures()))) {
                    updateDiagnostics(document.getFile(), entry.getKey(), document,
                            LSPDocumentBase.PUBLISH_DIAGNOSTIC_IDENTIFIER, diagnostics.get(), null);
                }
                return;
            }
        }
    }

    // Connects the file of the notebook synchronizer again, once it is to be synchronized in another way: as a text
    // document once the IDE gives no cells for it anymore or the last cell which the server selects it for is removed,
    // or as a notebook once it has such a cell. The server gets the didClose of the one, and then the didOpen of the other. The operations which hold
    // the document in a scope hold the new connection
    void reconnectNotebook(@NotNull DocumentContentSynchronizer synchronizer) {
        var switched = new CompletableFuture<Void>();
        lastNotebookSwitch = switched;
        // Off the UI thread, which the connection must not block
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            VirtualFile file = null;
            int editorCloses = 0;
            String url = null;
            DocumentConnectionClaim claim = null;
            InitializingContext attempt = null;
            synchronized (documentsLock) {
                for (var entry : openedDocuments.entrySet()) {
                    if (entry.getValue().getSynchronizer() == synchronizer) {
                        file = entry.getValue().getFile();
                        // Read under the lock: a close or a move from now on leaves the file to its own disconnection
                        editorCloses = ConnectDocumentToLanguageServerSetupParticipant.getEditorCloses(file, initialProject);
                        url = file.getUrl();
                        // The start of the server which has the document: a stop from now on, as by the Pause action
                        // of the LSP console, leaves the file disconnected, as it disconnects the other files
                        attempt = currentInitializingContext;
                        URI uri = entry.getKey();
                        var scoped = scopedDocuments.get(uri);
                        disconnect(uri, false);
                        if (scoped != null) {
                            // The scopes keep their record, which the disconnection removed. This switch holds it
                            // too, so that the end of the last scope meanwhile still disconnects the new connection
                            scopedDocuments.put(uri, scoped);
                            scoped.owners++;
                            claim = new DocumentConnectionClaim(uri, scoped, new AtomicBoolean());
                        }
                        break;
                    }
                }
            }
            // Null if the document was disconnected meanwhile
            if (file == null) {
                switched.complete(null);
                return;
            }
            var info = new LSPFileConnectionInfo(null, null, null, true);
            VirtualFile reconnected = file;
            DocumentConnectionClaim switching = claim;
            CompletableFuture<@Nullable LanguageServer> connection;
            Error error = null;
            try {
                // Without a start, the server was stopping: the file stays disconnected. Otherwise only on the start
                // read above. For a document in a scope, with the claim of the switch, not as an ordinary connection,
                // which would keep the document after the end of the scopes; otherwise as connect() does, which a
                // close of the file's last editor since then leaves disconnected
                connection = attempt == null
                        ? CompletableFuture.completedFuture(null)
                        : connectDocument(reconnected, info, switching, switching == null ? editorCloses : null, url,
                                attempt);
            } catch (RuntimeException | Error e) {
                // As a URI support of the client which fails: as a connection which fails later, which releases the
                // claim of the switch. An error is thrown again once the switch is over
                connection = CompletableFuture.failedFuture(e);
                error = e instanceof Error thrown ? thrown : null;
            }
            if (switching != null) {
                connection = connection.whenComplete((server, failure) -> releaseConnection(reconnected, switching));
            }
            finishNotebookSwitch(reconnected, connection, switched);
            if (error != null) {
                throw error;
            }
        });
    }

    // The didClose is sent by now, and nothing else waits for the new connection. The features of the file are asked
    // again, as when a file is connected: a request during the switch, as for its inlay hints, went without this
    // server, and its result is kept for the text of the file, which the switch doesn't change
    private void finishNotebookSwitch(@NotNull VirtualFile file,
                                      @NotNull CompletableFuture<@Nullable LanguageServer> connection,
                                      @NotNull CompletableFuture<Void> switched) {
        connection.whenComplete((server, error) -> {
            try {
                Throwable cause = error instanceof CompletionException && error.getCause() != null
                        ? error.getCause() : error;
                if (cause instanceof LanguageServerException) {
                    // The server which failed to start has said so to the user
                    LOGGER.debug("The language server '" + getServerDefinition().getDisplayName()
                            + "' failed to start to connect the notebook " + file.getUrl() + " again", cause);
                } else if (cause != null && !(cause instanceof CancellationException)
                        && !(cause instanceof ProcessCanceledException)) {
                    LOGGER.warn("The language server '" + getServerDefinition().getDisplayName()
                            + "' failed to connect the notebook " + file.getUrl() + " again", cause);
                } else if (server != null && !initialProject.isDisposed()) {
                    refreshFeaturesAfterNotebookSwitch(file);
                }
            } finally {
                switched.complete(null);
            }
        });
    }

    private void refreshFeaturesAfterNotebookSwitch(@NotNull VirtualFile file) {
        try {
            EditorFeatureManager.getInstance(initialProject)
                    .refreshEditorFeature(file, EditorFeatureType.ALL, true, new VirtualFileCancelChecker(file));
        } catch (CancellationException e) {
            // The project was disposed meanwhile, or the refresh was cancelled, as a ProcessCanceledException is
        } catch (RuntimeException e) {
            // Nothing waits for the refresh, which would drop the failure
            LOGGER.warn("The features of the notebook " + file.getUrl() + " failed to refresh after its switch", e);
        }
    }

    /**
     * Returns the end of the last switch of a notebook between a notebook and a text document.
     */
    @TestOnly
    @NotNull
    CompletableFuture<Void> getLastNotebookSwitch() {
        return lastNotebookSwitch;
    }

    /**
     * Returns the language server of the current start once it is initialized, or null if it isn't started, without
     * starting it as {@link #getInitializedServer()} does. For a caller which holds documentsLock, as the close of a
     * document: start() waits for this wrapper's monitor, which stop() holds while it waits for documentsLock. And for
     * one which a stopped language server is of no use to, as the quick fixes of a diagnostic that it published: a
     * start for them would have no document, and nothing would stop it again.
     */
    @ApiStatus.Internal
    @Nullable
    public CompletableFuture<LanguageServer> getStartedServer() {
        var initialized = initializeFuture;
        return initialized != null ? initialized.thenApply(r -> this.languageServer) : null;
    }

    // LSP4IJ asks for no diagnostics of notebook cells yet, and some language servers publish none to a client which
    // supports pull diagnostics: say it once, so that notebooks without diagnostics can be explained
    void warnOnceThatCellDiagnosticsAreNotPulled(@NotNull VirtualFile file) {
        if (getClientFeatures().getDiagnosticFeature().isDiagnosticSupported(file)
                && notebookPullWarned.compareAndSet(false, true)) {
            LOGGER.warn("The language server '" + getServerDefinition().getDisplayName() + "' supports pull "
                    + "diagnostics, which LSP4IJ doesn't ask for notebook cells. If it publishes none for them, turn "
                    + "its pull diagnostics off in its settings, as with the initialization option "
                    + "{\"disablePullDiagnostics\": true} of basedpyright.");
        }
    }

    // Whether the file is synchronized with this language server as a notebook, which it then doesn't have as a text
    // document
    boolean isSynchronizedAsNotebook(@NotNull VirtualFile file) {
        if (!NotebookSupport.isNotebookFile(file)) {
            // Asked for every file of every feature request: the URI of other files isn't worth computing
            return false;
        }
        URI uri = toUri(file);
        var openedDocument = uri != null ? openedDocuments.get(uri) : null;
        var synchronizer = openedDocument != null ? openedDocument.getSynchronizer() : null;
        return synchronizer != null && synchronizer.isNotebookDocument();
    }

    public @NotNull TextDocumentSyncOptions getSyncOptions() {
        if (syncOptions != null) {
            return syncOptions;
        }
        syncOptions = createSyncOptions();
        return syncOptions;
    }

    public boolean isSaveSupported() {
        if (this.serverCapabilities == null) {
            // Language server is not started, save is not supported
            return false;
        }
        var saveOptions = getSyncOptions().getSave();
        if (saveOptions == null) {
            return false;
        }
        return (saveOptions.isLeft() && saveOptions.getLeft()) || (saveOptions.isRight() && saveOptions.getRight() != null);
    }

    private @NotNull TextDocumentSyncOptions createSyncOptions() {
        Either<TextDocumentSyncKind, TextDocumentSyncOptions> syncOptions = initializeFuture == null ? null
                : this.serverCapabilities.getTextDocumentSync();
        if (syncOptions != null) {
            if (syncOptions.isLeft()) {
                TextDocumentSyncKind change = syncOptions.getLeft();
                TextDocumentSyncOptions newSyncOptions = new TextDocumentSyncOptions();
                newSyncOptions.setOpenClose(true);
                newSyncOptions.setChange(change);
                newSyncOptions.setSave(true);
                return newSyncOptions;
            } else if (syncOptions.isRight()) {
                return syncOptions.getRight();
            }
        }
        return DEFAULT_SYNC_OPTIONS;
    }

    void disconnect(@NotNull VirtualFile file, boolean stopIfNoOpenedFiles) {
        URI fileUri = toUri(file);
        disconnect(fileUri, stopIfNoOpenedFiles);
    }

    void disconnect(@Nullable URI fileUri, boolean stopIfNoOpenedFiles) {
        if (fileUri == null) {
            return;
        }
        synchronized (documentsLock) {
            scopedDocuments.remove(fileUri);
            OpenedDocument openedDocument = this.openedDocuments.remove(fileUri);
            if (openedDocument != null) {
                // Remove the listener from the old document stored in synchronizer
                DocumentContentSynchronizer synchronizer = openedDocument.getSynchronizer();
                if (synchronizer != null) {
                    Disposer.dispose(synchronizer);
                }
                clearProblem(Collections.singleton(fileUri), getClientFeatures(), getProject());
                // As its opened document's diagnostics, its errors leave Project Errors
                LSPProjectErrors.clear(this, openedDocument.getFile());
                invalidateWorkspaceDiagnosticCache(fileUri);
            }
        }
        if (stopIfNoOpenedFiles) {
            maybeShutdown();
        }
    }

    /**
     * Disconnects the file as {@link #disconnect(VirtualFile, boolean)} does, for a connection that the file no longer
     * needs since its last editor closed, unless an operation holds the document in a scope: the end of that scope then
     * disconnects the document, as it does for a file that no editor shows.
     */
    void disconnectUnlessScoped(@NotNull VirtualFile file, boolean stopIfNoOpenedFiles) {
        disconnectUnlessScoped(toUri(file), stopIfNoOpenedFiles);
    }

    void disconnectUnlessScoped(@Nullable URI fileUri, boolean stopIfNoOpenedFiles) {
        if (fileUri == null) {
            return;
        }
        synchronized (documentsLock) {
            var connection = scopedDocuments.get(fileUri);
            if (connection != null) {
                // The connection that this disconnection is for no longer keeps the document
                connection.persistent = false;
                return;
            }
            disconnect(fileUri, false);
        }
        if (stopIfNoOpenedFiles) {
            maybeShutdown();
        }
    }

    /**
     * Disconnects the document with the given URI if this language server has it connected, and returns whether it
     * had. The check and the disconnection hold documentsLock, as a connection does as it checks the place of its file
     * and registers the document: a connection then either registers the document before, which this finds, or checks
     * the place of its file after, and sees where the file is now.
     *
     * @param fileUri the URI of the document.
     * @return true if the document was connected and false otherwise.
     */
    boolean disconnectIfConnected(@NotNull URI fileUri) {
        synchronized (documentsLock) {
            if (!openedDocuments.containsKey(fileUri)) {
                return false;
            }
            disconnect(fileUri, false);
            return true;
        }
    }

    /**
     * Disconnects each document whose file the given filter accepts and has another URI now than the one that it was
     * connected with, and returns their files. The documents are taken under documentsLock, as a connection checks the
     * place of its file and registers the document: a connection then either registered the document before, which
     * this finds, or checks the place of its file after, and sees where the file is now.
     *
     * @param files the filter of the files whose documents are checked.
     * @return the files whose documents were disconnected.
     */
    @NotNull
    List<VirtualFile> disconnectMovedDocuments(@NotNull Predicate<VirtualFile> files) {
        Map<URI, OpenedDocument> documents = new HashMap<>();
        synchronized (documentsLock) {
            openedDocuments.forEach((uri, document) -> {
                if (files.test(document.getFile())) {
                    documents.put(uri, document);
                }
            });
        }
        List<VirtualFile> moved = new ArrayList<>();
        documents.forEach((uri, document) -> {
            // Outside the lock: the URI support can take a read action, and the write action of a move waits for
            // the lock
            if (uri.equals(toUri(document.getFile()))) {
                return;
            }
            synchronized (documentsLock) {
                if (openedDocuments.get(uri) == document) {
                    disconnect(uri, false);
                    moved.add(document.getFile());
                }
            }
        });
        return moved;
    }

    /**
     * Disconnects each document whose file is no longer valid, as the files that a delete removed, and returns whether
     * it disconnected any. The documents are taken under documentsLock, after the delete, and a connection checks under
     * it that its file is valid before it registers the document: so a connection either registered the document
     * before, which this finds, or sees that its file is deleted.
     *
     * @return true if a document was disconnected and false otherwise.
     */
    boolean disconnectDeletedDocuments() {
        synchronized (documentsLock) {
            var deleted = openedDocuments.entrySet().stream()
                    .filter(entry -> !entry.getValue().getFile().isValid())
                    .map(Map.Entry::getKey)
                    .toList();
            deleted.forEach(uri -> disconnect(uri, false));
            return !deleted.isEmpty();
        }
    }

    /**
     * Stops this language server if it has no document left and nothing keeps it alive, once the time that its
     * definition gives after the last document has passed, or at once. The caller must not hold documentsLock: the stop
     * takes this wrapper's monitor before it.
     */
    void maybeShutdown() {
        maybeShutdown(() -> true);
    }

    /**
     * Stops this language server as {@link #maybeShutdown()} does, if the given check, made under this wrapper's
     * monitor, says that the stop is still asked for.
     */
    private void maybeShutdown(@NotNull BooleanSupplier stillAsked) {
        if (isKeptAlive()) {
            return;
        }
        // A restart starts its reconnection under this monitor, so it comes before the check or after the stop or its
        // scheduling, which the stop of the restart cancels
        synchronized (this) {
            // Asked again: a connection that ended its hold since the check above has registered its document
            if (!stillAsked.getAsBoolean() || deferIdleStopWhileHeld() || isKeptByDocumentsOrLeases()) {
                return;
            }
            if (this.serverDefinition.getLastDocumentDisconnectedTimeout() > 0 && !ApplicationManager.getApplication().isUnitTestMode()) {
                startStopTimer();
            } else {
                stop();
            }
        }
    }

    /**
     * Holds off the stops for idleness while documents connect to this language server: the open documents that a
     * start connects again, as a restart does, which has none until then, or the document of a connection. A stop asked
     * for meanwhile is decided once the returned end runs, when the documents are connected, or the start or the
     * connection has ended without that. A language server that no stop was asked for keeps running, as it did before.
     *
     * @return the end of the connection, which runs once, however often it is called.
     */
    private @NotNull Runnable holdIdleStopsUntilConnected() {
        synchronized (idleStopHoldLock) {
            idleStopHolds++;
        }
        var ended = new AtomicBoolean();
        return () -> {
            if (!ended.compareAndSet(false, true)) {
                return;
            }
            boolean asked;
            int stopped;
            synchronized (idleStopHoldLock) {
                asked = --idleStopHolds == 0 && idleStopAskedWhileHeld;
                if (idleStopHolds == 0) {
                    idleStopAskedWhileHeld = false;
                }
                stopped = stoppedStarts;
            }
            if (asked && !isDisposed()) {
                // Under the monitor, unless a stop of the start has come since, as by the Pause action of the LSP
                // console, which a start without a document can follow: that stop decides it
                maybeShutdown(() -> {
                    synchronized (idleStopHoldLock) {
                        return stoppedStarts == stopped;
                    }
                });
            }
        };
    }

    /**
     * Returns true if documents connect, as {@link #holdIdleStopsUntilConnected()} says, and notes the stop for idleness
     * asked for, which is decided once they are connected.
     */
    private boolean deferIdleStopWhileHeld() {
        synchronized (idleStopHoldLock) {
            if (idleStopHolds == 0) {
                return false;
            }
            idleStopAskedWhileHeld = true;
            return true;
        }
    }

    /**
     * Returns true if something keeps this language server alive: {@link LSPClientFeatures#keepServerAlive()}, an
     * opened document or a lease. A check that fails keeps the server, as a yes does: it is not stopped on an error.
     */
    private boolean isKeptAlive() {
        try {
            return getClientFeatures().keepServerAlive() || isKeptByDocumentsOrLeases();
        } catch (RuntimeException e) {
            LOGGER.error("Failed to check whether language server {} is kept alive", serverDefinition.getId(), e);
            return true;
        }
    }

    /**
     * Returns true if an opened document or a lease keeps this language server alive. A stop for idleness asks again,
     * under this wrapper's monitor, once no connection holds it off: a connection registers its document before its
     * hold ends, so one that ended its hold since {@link #isKeptAlive()} was asked holds the server by its document, as
     * a lease taken meanwhile does. keepServerAlive(), the client's code, isn't asked under the monitor.
     */
    private boolean isKeptByDocumentsOrLeases() {
        return !this.openedDocuments.isEmpty() || this.keepAliveCounter.get() > 0;
    }

    void incrementKeepAlive() {
        keepAliveCounter.incrementAndGet();
        // A lease taken while the last document's stop is pending keeps the server, as a document once connected does
        removeStopTimer();
    }

    void decrementKeepAlive() {
        keepAliveCounter.decrementAndGet();
        maybeShutdown();
    }

    /**
     * checks if the wrapper is already connected to the document at the given path
     */
    public boolean isConnectedTo(URI fileUri) {
        return openedDocuments.containsKey(fileUri);
    }

    /**
     * Returns the document opened in the editor for the given file URI.
     * <p>
     * If the document is already open, it is returned immediately otherwise it returns null
     *
     * @param fileUri the file URI
     * @return the {@link OpenedDocument} representing the opened editor document, or {@code null} if not found
     */
    public @Nullable OpenedDocument getOpenedDocument(@Nullable URI fileUri) {
        return getOpenedDocument(fileUri, false);
    }

    /**
     * Returns the document opened in the editor for the given file URI.
     * <p>
     * If the document is already open, it is returned immediately. If not, and {@code force} is
     * {@code true}, this method will try to locate the file and open it in the context of the language server.
     *
     * @param fileUri the file URI
     * @param force   if {@code true}, attempt to open the document if it is not already opened
     * @return the {@link OpenedDocument} representing the opened editor document, or {@code null} if not found
     */
    public @Nullable OpenedDocument getOpenedDocument(@Nullable URI fileUri, boolean force) {
        var openedDocument = fileUri != null ? openedDocuments.get(fileUri) : null;
        if (openedDocument != null) {
            // Document is already opened (with or without synchronization with the LSP server when content changes)
            return openedDocument;
        }
        if (!force) {
            return null;
        }
        String uri = getClientFeatures().toString(fileUri, false);
        if (uri != null) {
            VirtualFile file = getClientFeatures().findFileByUri(uri);
            if (file != null) {
                openedDocument = new OpenedDocument(new LanguageServerItem(languageServer, this), file, null);
                openedDocuments.put(fileUri, openedDocument);
                invalidateWorkspaceDiagnosticCache(fileUri);
            }
        }
        return openedDocument;
    }

    /**
     * Returns the lock of the opened and closed documents of this language server. A document synchronizer that applies
     * a pulled report takes it before the lock of its diagnostics, in the order of {@link #disconnect(URI, boolean)},
     * which disposes the synchronizer holding it.
     *
     * @return the lock of the opened and closed documents of this language server.
     */
    @NotNull Object getDocumentsLock() {
        return documentsLock;
    }

    private void invalidateWorkspaceDiagnosticCache(@NotNull URI fileUri) {
        var client = languageClient;
        if (client != null) {
            client.invalidateWorkspaceDiagnosticCache(fileUri);
        }
    }

    /**
     * Returns all LSP files connected to this language server.
     *
     * @return all LSP files connected to this language server.
     */
    public Collection<OpenedDocument> getOpenedDocuments() {
        // Create a new array list to avoid ConcurrentModificationException
        return new ArrayList<>(openedDocuments.values());
    }

    /**
     * Returns the LSP file data coming from this language server for the given file uri.
     *
     * @param fileUri the file Uri.
     * @return the LSP file data coming from this language server for the given file uri.
     */
    public @Nullable ClosedDocument getClosedDocument(URI fileUri, boolean force) {
        var closedDocument = closedDocuments.get(fileUri);
        if (closedDocument == null && force) {
            synchronized (documentsLock) {
                closedDocument = closedDocuments.get(fileUri);
                if (closedDocument == null) {
                    closedDocument = new ClosedDocument();
                    closedDocuments.put(fileUri, closedDocument);
                }
            }
        }
        return closedDocument;
    }

    public LanguageServer getLanguageServer() {
        return languageServer;
    }

    /**
     * Returns the listener that sends the file operations and the watched file changes to this server.
     */
    @ApiStatus.Internal
    public @NotNull AbstractLSPFileListener getFileListener() {
        return fileListener;
    }

    /**
     * Starts the language server and returns a CompletableFuture waiting for the
     * server to be initialized. If done in the UI stream, a job will be created
     * displaying that the server is being initialized
     */
    @NotNull
    public CompletableFuture<LanguageServer> getInitializedServer() {
        try {
            start();
        } catch (LanguageServerException ex) {
            // The language server cannot be started, return a null language server
            return CompletableFuture.completedFuture(null);
        }
        var initialized = initializeFuture;
        if (initialized != null) {
            // Also once it is done: a failed initialization then reaches the caller, instead of a
            // server that never initialized
            return initialized.thenApply(r -> this.languageServer);
        }
        var failure = failureWithoutRestart();
        if (failure != null) {
            return CompletableFuture.failedFuture(failure);
        }
        return CompletableFuture.completedFuture(this.languageServer);
    }

    /**
     * Returns the error of the last start when start() leaves the language server without one and starts nothing, as
     * in the pause after a failed restart, and null otherwise. A request then fails as the restart would have, so that
     * a feature keeps no empty result for the file, and asks again after the pause.
     */
    private synchronized @Nullable LanguageServerException failureWithoutRestart() {
        return this.languageServer == null && this.initializeFuture == null && serverError != null && isEnabled()
                ? serverError
                : null;
    }

    /**
     * Sends a notification to the wrapped language server
     *
     * @param fn LS notification to send
     * @return
     */
    public CompletableFuture<LanguageServer> sendNotification(@NotNull Function<LanguageServer, LanguageServer> fn) {
        // Enqueues a notification on the dispatch thread associated with the wrapped language server. This
        // ensures the interleaving of document updates and other requests in the UI is mirrored in the
        // order in which they get dispatched to the server
        return sendNotification(getInitializedServer(), fn);
    }

    /**
     * Sends a notification to the given initialized server, after the notifications sent before it.
     * Unlike {@link #sendNotification(Function)}, this neither starts the server nor takes any lock other
     * than the one ordering the notifications, so a caller can hold its own lock while sending.
     *
     * @param initializedServer the server, as returned by {@link #getInitializedServer()}
     * @param fn                LS notification to send
     */
    CompletableFuture<LanguageServer> sendNotification(@NotNull CompletableFuture<LanguageServer> initializedServer,
                                                       @NotNull Function<LanguageServer, LanguageServer> fn) {
        synchronized (notificationLock) {
            // Each notification is dispatched after the previous one. Waiting for the initialized
            // server alone does not keep their order: the dependents of one future complete in
            // reverse order of registration, so notifications queued during initialization would
            // reach the dispatcher last to first. A failed notification does not hold back the next.
            CompletableFuture<LanguageServer> notification = lastNotification
                    .handle((result, error) -> null)
                    .thenCompose(previous -> initializedServer)
                    .thenApplyAsync(fn, this.dispatcher);
            lastNotification = notification;
            return notification;
        }
    }

    /**
     * Returns the server capabilities if it is ready and null otherwise.
     *
     * @return the server capabilities if it is ready and null otherwise.
     */
    @Nullable
    public ServerCapabilities getServerCapabilitiesSync() {
        return serverCapabilities;
    }

    /**
     * Returns the server information returned by the language server upon initialization,
     * or {@code null} if the server has not initialized yet or did not provide server info.
     *
     * @return the server information, or {@code null}
     */
    @Nullable
    public ServerInfo getServerInfo() {
        return serverInfo;
    }

    /**
     * Updates workspace diagnostic providers from this server's capabilities.
     * Does nothing until a language client is attached.
     */
    @ApiStatus.Internal
    public void updateWorkspaceDiagnosticProviders() {
        var client = languageClient;
        if (client != null) {
            client.updateWorkspaceDiagnosticProviders();
        }
    }

    public void registerCapability(RegistrationParams params) {
        registerCapability(params, null);
    }

    /**
     * Returns the language client of the language server once it has started, and null otherwise.
     *
     * @return the language client of the language server, or null.
     */
    @ApiStatus.Internal
    public @Nullable LanguageClientImpl getLanguageClient() {
        return languageClient;
    }

    /**
     * Registers the capabilities that the server of the given client asks for, unless that client's connection has
     * stopped.
     *
     * @param params the registrations
     * @param client the client that received them, and null not to check which connection they come from
     */
    public void registerCapability(RegistrationParams params, @Nullable LanguageClientImpl client) {
        var registrationContext = currentInitializingContext;
        var initialization = initializeFuture;
        if (initialization == null || registrationContext == null
                || client != null && registrationContext.languageClient != client) {
            // A registration from a connection that has stopped, as after a restart
            return;
        }
        // Recorded before the language server gets its answer, which comes before the installation while the server
        // initializes: an unregistration meanwhile then withdraws the registration
        synchronized (dynamicRegistrations) {
            params.getRegistrations().forEach(reg -> pendingRegistrations.put(reg.getId(), reg));
        }
        initialization.thenRun(() -> {
            // The registrations that the language server had not withdrawn when their installation began, with what
            // undoes the installation of each once it has done its work. Kept here until the installation ends, so that
            // an installation which the server withdrew never touches what a registration again of its id recorded
            Map<Registration, Runnable> installing = new LinkedHashMap<>();
            params.getRegistrations().forEach(reg -> {
                synchronized (dynamicRegistrations) {
                    if (pendingRegistrations.get(reg.getId()) != reg) {
                        // Withdrawn by the language server before its installation, which installs nothing
                        return;
                    }
                }
                installing.put(reg, null);
                if (LSPNotificationConstants.WORKSPACE_DID_CHANGE_WORKSPACE_FOLDERS.equals(reg.getMethod())) {
                    // register 'workspace/didChangeWorkspaceFolders' capability
                    assert serverCapabilities != null :
                            "Dynamic capability registration failed! Server not yet initialized?"; //$NON-NLS-1$
                    if (initiallySupportsWorkspaceFolders) {
                        // Can treat this as a NOP since nothing can disable it dynamically if it was
                        // enabled on initialization.
                    } else {
                        registerWorkspaceFolders();
                        installing.put(reg, this::unregisterWorkspaceFolders);
                    }
                } else if (LSPNotificationConstants.WORKSPACE_DID_CHANGE_WATCHED_FILES.equals(reg.getMethod())) {
                    // register 'workspace/didChangeWatchedFiles' capability
                    try {
                        DidChangeWatchedFilesRegistrationOptions options = JSONUtils.getLsp4jGson()
                                .fromJson((JsonObject) reg.getRegisterOptions(),
                                        DidChangeWatchedFilesRegistrationOptions.class);
                        synchronized (LanguageServerWrapper.this) {
                            // The callback can run once its server has stopped, and stop() has dropped its watchers
                            if (isDisposed() || registrationContext != currentInitializingContext) {
                                return;
                            }
                            synchronized (dynamicRegistrations) {
                                // Withdrawn since its installation began: a registration again of the id can have
                                // added its watchers already, which these, registered by id, would replace
                                if (pendingRegistrations.get(reg.getId()) != reg) {
                                    return;
                                }
                            }
                            // Undoes only the watchers of this registration: the server can still withdraw it, and a
                            // registration again of the id, which waits for this monitor, then replaces them before
                            // they are undone
                            installing.put(reg, fileListener.addFileSystemWatchers(reg.getId(), options.getWatchers()));
                        }
                    } catch (Exception e) {
                        LOGGER.error("Error while getting 'workspace/didChangeWatchedFiles' capability", e);
                    }
                } else if (LSPRequestConstants.WORKSPACE_TEXT_DOCUMENT_CONTENT.equals(reg.getMethod())) {
                    // register 'workspace/textDocumentContent' capability
                    try {
                        TextDocumentContentRegistrationOptions options = JSONUtils.getLsp4jGson()
                                .fromJson((JsonObject) reg.getRegisterOptions(),
                                        TextDocumentContentRegistrationOptions.class);
                        List<String> schemes = options.getSchemes();
                        if (schemes != null && !schemes.isEmpty()) {
                            synchronized (LanguageServerWrapper.this) {
                                // The callback can run once its server has stopped, whose schemes must not
                                // reach the capabilities of the next connection
                                if (isDisposed() || registrationContext != currentInitializingContext) {
                                    return;
                                }
                                registerDocumentContentSchemes(schemes);
                                installing.put(reg, () -> unregisterDocumentContentSchemes(schemes));
                            }
                        }
                    } catch (Exception e) {
                        LOGGER.error("Error while getting 'workspace/textDocumentContent' capability", e);
                    }
                } else if (LSPRequestConstants.WORKSPACE_EXECUTE_COMMAND.equals(reg.getMethod())) {
                    // register 'workspace/executeCommand' capability
                    try {
                        ExecuteCommandOptions executeCommandOptions = JSONUtils.getLsp4jGson()
                                .fromJson((JsonObject) reg.getRegisterOptions(),
                                        ExecuteCommandOptions.class);
                        List<String> newCommands = executeCommandOptions.getCommands();
                        if (newCommands != null && !newCommands.isEmpty()) {
                            registerCommands(newCommands);
                            installing.put(reg, () -> unregisterCommands(newCommands));
                        }
                    } catch (Exception e) {
                        LOGGER.error("Error while getting 'workspace/executeCommand' capability", e);
                    }
                } else if (FileOperationsManager.isFileOperation(reg.getMethod())) {
                    // register 'workspace/didCreateFiles', 'workspace/didDeleteFiles', 'workspace/willRenameFiles'
                    // or 'workspace/didRenameFiles' capability
                    String method = reg.getMethod();
                    try {
                        JsonObject registerOptions = (JsonObject) reg.getRegisterOptions();
                        FileOperationOptions options = registerOptions != null
                                ? JSONUtils.getLsp4jGson().fromJson(registerOptions, FileOperationOptions.class)
                                : new FileOperationOptions(List.of());
                        synchronized (LanguageServerWrapper.this) {
                            // The callback can run once its server has stopped, whose filters must not reach the file
                            // operations of the next connection
                            if (isDisposed() || registrationContext != currentInitializingContext
                                    || fileOperationsManager == null) {
                                return;
                            }
                            Runnable unregistration = fileOperationsManager.registerFileOperation(method, options);
                            if (unregistration == null) {
                                LOGGER.debug("Dynamic registration of '{}' ignored: LSP4IJ doesn't announce it", method); //$NON-NLS-1$
                                return;
                            }
                            installing.put(reg, unregistration);
                        }
                    } catch (Exception e) {
                        LOGGER.error("Error while getting '{}' capability", method, e);
                    }
                } else {
                    String method = reg.getMethod();
                    try {
                        final TextDocumentServerCapabilityRegistry<? extends TextDocumentRegistrationOptions> registry = getClientFeatures().getCapabilityRegistry(method);
                        if (registry != null) {
                            // register 'textDocument/*' capability
                            JsonObject registerOptions = (JsonObject) reg.getRegisterOptions();
                            if (registerOptions == null) {
                                // ex:
                                // {
                                //  "registrations": [
                                //    {
                                //      "id": "5d54639d-a478-422f-bfb8-112c4b8a93ee",
                                //      "method": "textDocument/hover"
                                //    }
                                //  ]
                                //}
                                registerOptions = new JsonObject();
                            }
                            final TextDocumentRegistrationOptions options = registry.registerCapability(registerOptions);
                            installing.put(reg, () -> registry.unregisterCapability(options));
                        }
                    } catch (Exception e) {
                        LOGGER.error("Error while getting '{}' capability", method, e);
                    }
                }
            });
            installing.forEach((reg, unregistration) -> endInstallation(reg, unregistration, registrationContext));
        });
    }

    /**
     * Ends the installation of a dynamic registration, once it has done all its work. Unless the language server
     * withdrew the registration meanwhile, this records what undoes the installation, which an unregistration of its
     * id runs from then on. Otherwise this runs it at once, as the unregistration found nothing to undo, and leaves in
     * place what a registration again of the id has recorded under it since.
     *
     * @param reg                 the registration
     * @param unregistration      what undoes the installation, and null if it installed nothing
     * @param registrationContext the start whose language server asked for the registration
     */
    private void endInstallation(@NotNull Registration reg, @Nullable Runnable unregistration,
                                 @NotNull InitializingContext registrationContext) {
        String regId = reg.getId();
        synchronized (dynamicRegistrations) {
            if (pendingRegistrations.get(regId) == reg) {
                // Not withdrawn
                pendingRegistrations.remove(regId);
                if (unregistration != null) {
                    assert !dynamicRegistrations.containsKey(regId) : "Registration id is not unique"; //$NON-NLS-1$
                    dynamicRegistrations.put(regId, unregistration);
                }
                return;
            }
            if (registrationContext != currentInitializingContext) {
                // Dropped by a stop, which drops the registrations of its start without undoing them
                return;
            }
        }
        if (unregistration != null) {
            unregistration.run();
        }
    }

    synchronized void setWorkspaceFoldersEnablement(boolean enable) {
        if (serverCapabilities == null) {
            this.serverCapabilities = new ServerCapabilities();
        }
        WorkspaceServerCapabilities workspace = serverCapabilities.getWorkspace();
        if (workspace == null) {
            workspace = new WorkspaceServerCapabilities();
            serverCapabilities.setWorkspace(workspace);
        }
        WorkspaceFoldersOptions folders = workspace.getWorkspaceFolders();
        if (folders == null) {
            folders = new WorkspaceFoldersOptions();
            workspace.setWorkspaceFolders(folders);
        }
        folders.setSupported(enable);
    }

    /**
     * Turns the workspace folders on for a dynamic 'workspace/didChangeWorkspaceFolders' registration, until
     * {@link #unregisterWorkspaceFolders()} has undone each such registration.
     */
    synchronized void registerWorkspaceFolders() {
        workspaceFoldersRegistrations++;
        setWorkspaceFoldersEnablement(true);
    }

    /**
     * Turns the workspace folders off once no dynamic 'workspace/didChangeWorkspaceFolders' registration holds them on.
     * A registration which the language server withdrew while LSP4IJ installed it is undone only once installed, when
     * the server can have registered them again.
     */
    synchronized void unregisterWorkspaceFolders() {
        if (--workspaceFoldersRegistrations == 0) {
            setWorkspaceFoldersEnablement(false);
        }
    }

    synchronized void registerCommands(@NotNull List<String> newCommands) {
        ServerCapabilities serverCapabilities = this.getServerCapabilitiesSync();
        if (serverCapabilities != null) {
            ExecuteCommandOptions commandProvider = serverCapabilities.getExecuteCommandProvider();
            if (commandProvider == null) {
                commandProvider = new ExecuteCommandOptions(new ArrayList<>());
                serverCapabilities.setExecuteCommandProvider(commandProvider);
            }
            List<String> existingCommands = commandProvider.getCommands();
            for (String newCmd : newCommands) {
                // Can be there already: a registration which the language server withdrew while LSP4IJ installed it
                // keeps its commands until its installation ends, and the server can register them again meanwhile
                existingCommands.add(newCmd);
            }
        }
    }

    public void unregisterCapability(UnregistrationParams params) {
        params.getUnregisterations().forEach(reg -> {
            String id = reg.getId();
            Runnable unregisters;
            synchronized (dynamicRegistrations) {
                unregisters = dynamicRegistrations.get(id);
                dynamicRegistrations.remove(id);
                // A registration that waits for its installation is withdrawn
                pendingRegistrations.remove(id);
            }
            if (unregisters != null) {
                unregisters.run();
            }
        });
    }

    void unregisterCommands(@NotNull List<String> commands) {
        ServerCapabilities serverCapabilities = this.getServerCapabilitiesSync();
        if (serverCapabilities != null) {
            ExecuteCommandOptions commandProvider = serverCapabilities.getExecuteCommandProvider();
            if (commandProvider != null) {
                List<String> existingCommands = commandProvider.getCommands();
                // Once per registered command: a later registration can have added the same command
                commands.forEach(existingCommands::remove);
            }
        }
    }

    /**
     * Adds the URI schemes of a dynamic 'workspace/textDocumentContent' registration to the server capabilities, which
     * the document content provider reads them from.
     */
    synchronized void registerDocumentContentSchemes(@NotNull List<String> schemes) {
        ServerCapabilities serverCapabilities = this.getServerCapabilitiesSync();
        if (serverCapabilities != null) {
            WorkspaceServerCapabilities workspace = serverCapabilities.getWorkspace();
            if (workspace == null) {
                workspace = new WorkspaceServerCapabilities();
                serverCapabilities.setWorkspace(workspace);
            }
            TextDocumentContentRegistrationOptions content = workspace.getTextDocumentContent();
            if (content == null) {
                content = new TextDocumentContentRegistrationOptions(new ArrayList<>());
                workspace.setTextDocumentContent(content);
            }
            List<String> existingSchemes = new ArrayList<>(content.getSchemes() != null ? content.getSchemes() : List.of());
            existingSchemes.addAll(schemes);
            content.setSchemes(existingSchemes);
        }
    }

    /**
     * Removes the URI schemes of a dynamic 'workspace/textDocumentContent' registration, and retires the documents
     * of the schemes the server no longer provides.
     */
    void unregisterDocumentContentSchemes(@NotNull List<String> schemes) {
        synchronized (this) {
            ServerCapabilities serverCapabilities = this.getServerCapabilitiesSync();
            WorkspaceServerCapabilities workspace = serverCapabilities != null ? serverCapabilities.getWorkspace() : null;
            TextDocumentContentRegistrationOptions content = workspace != null ? workspace.getTextDocumentContent() : null;
            if (content != null && content.getSchemes() != null) {
                // Once per registered scheme: another registration can provide the same scheme
                List<String> remainingSchemes = new ArrayList<>(content.getSchemes());
                schemes.forEach(remainingSchemes::remove);
                content.setSchemes(remainingSchemes);
            }
        }
        // Outside this monitor: retiring reads the schemes, and closes editors later on the EDT
        getClientFeatures().retireUnprovidedDocumentContent();
    }

    /**
     * Returns the root of this language server instance, and null if one instance serves the whole project.
     *
     * @return the root of this language server instance, and null if one instance serves the whole project.
     */
    public @Nullable WorkspaceFolder getInstanceRoot() {
        return instanceRoot;
    }

    /**
     * Returns true if this is an instance of a definition with several instances whose client features wait for the
     * check of the installation, see {@link LSPClientFeatures#isWaitingForServerInstallation()}, and false otherwise.
     * Client features that weren't created yet wait for nothing.
     */
    boolean isWaitingForItsInstallation() {
        var features = clientFeatures;
        return instanceRoot != null && features != null && features.isWaitingForServerInstallation();
    }

    /**
     * Returns the name of this language server instance for the user: the path of its root relative to the project's
     * directory, the name of its root if that is the project's directory, or its full path outside the project.
     *
     * @return the name of this language server instance, and null if one instance serves the whole project.
     */
    @ApiStatus.Internal
    public @Nullable String getInstanceLabel() {
        var root = instanceRoot;
        if (root == null) {
            return null;
        }
        var label = instanceLabel;
        if (label == null) {
            var directory = LSPIJUtils.findResourceFor(root.getUri());
            if (directory == null) {
                label = root.getName();
            } else {
                var projectDirectory = ProjectUtil.guessProjectDir(initialProject);
                var relativePath = projectDirectory != null && !projectDirectory.equals(directory)
                        // With the separator of the full path that a root outside the project gets
                        ? VfsUtilCore.getRelativePath(directory, projectDirectory, File.separatorChar)
                        : null;
                if (relativePath != null) {
                    label = relativePath;
                } else if (directory.equals(projectDirectory)) {
                    label = directory.getName();
                } else {
                    label = FileUtil.getLocationRelativeToUserHome(directory.getPresentableUrl());
                }
            }
            instanceLabel = label;
        }
        return label;
    }

    /**
     * Returns true if the language server got the given file with didOpen and follows its changes. Unlike
     * {@link #isConnectedTo(URI)}, this doesn't count an entry that only keeps what the language server reported about
     * a file that is open in the editor.
     *
     * @param file the file.
     * @return true if the language server got the given file with didOpen.
     */
    @ApiStatus.Internal
    public boolean isSynchronizing(@NotNull VirtualFile file) {
        var fileUri = toUri(file);
        var openedDocument = fileUri != null ? openedDocuments.get(fileUri) : null;
        return openedDocument != null && openedDocument.getSynchronizer() != null;
    }

    /**
     * Returns true if the language server provides the given document through workspace/textDocumentContent. Such a
     * document isn't part of a folder, so no workspace folder strategy can tell which instance it belongs to.
     *
     * @param file the file.
     * @return true if the language server provides the given document.
     */
    @ApiStatus.Internal
    public boolean providesDocument(@NotNull VirtualFile file) {
        return file instanceof DocumentContentFile document
                && getClientFeatures().findFileByUri(document.getUri().toString()) == file;
    }

    public boolean canOperate(@NotNull VirtualFile file) {
        if (this.isConnectedTo(toUri(file))) {
            return true;
        }
        if (this.openedDocuments.isEmpty()) {
            return true;
        }
        if (file.exists()) {
            return true;
        }
        return serverDefinition.isSingleton();
    }

    private @NotNull LanguageServerLifecycleManager getLanguageServerLifecycleManager() {
        Project project = initialProject;
        if (project.isDisposed()) {
            return NullLanguageServerLifecycleManager.INSTANCE;
        }
        var manager = LanguageServerLifecycleManager.getInstance(project);
        return manager == null ? NullLanguageServerLifecycleManager.INSTANCE : manager;
    }

    /**
     * Returns the current process id and null otherwise.
     *
     * @return the current process id and null otherwise.
     */
    public Long getCurrentProcessId() {
        return currentProcessId;
    }

    public @Nullable String getConnectionDescription() {
        return connectionDescription;
    }

    public List<String> getCurrentProcessCommandLine() {
        return currentProcessCommandLines;
    }

    /**
     * Returns the server status.
     *
     * @return the server status.
     */
    public ServerStatus getServerStatus() {
        return serverStatus;
    }

    /**
     * Returns the instant at which a pending idle stop is scheduled to run, or {@code null} if no stop is pending.
     *
     * @return the scheduled stop instant, or {@code null}
     */
    @ApiStatus.Internal
    public @Nullable Instant getPendingStopAt() {
        return pendingStopAt;
    }

    @ApiStatus.Internal
    public @NotNull ZoneId getClockZone() {
        return clock.getZone();
    }

    /**
     * Returns the current time of the clock with which this language server times its stop and its start.
     *
     * @return the current time of the clock of this language server.
     */
    @ApiStatus.Internal
    public @NotNull Instant getClockInstant() {
        return clock.instant();
    }

    @TestOnly
    public void setClock(@NotNull Clock clock) {
        this.clock = clock;
    }

// ------------------ Current Process information.

    public LanguageServerException getServerError() {
        return serverError;
    }

    public int getNumberOfRestartAttempts() {
        return numberOfRestartAttempts;
    }

// ------------------ Server status information .

    public int getMaxNumberOfRestartAttempts() {
        return MAX_NUMBER_OF_RESTART_ATTEMPTS;
    }

    /**
     * Returns true if too many failed starts switched this language server off, see
     * {@link #getMaxNumberOfRestartAttempts()}, and it is still off. A stop which switches it off gives false. It stays
     * true when the user switches its definition off in its settings since, which keeps it off too: the callers which
     * say why it is off check {@link LanguageServerDefinition#isDisabledInSettings(Project)} first.
     *
     * @return true if too many failed starts switched this language server off.
     */
    @ApiStatus.Internal
    public boolean isDisabledByFailedStarts() {
        return disabledByFailedStarts && !isEnabled();
    }

    /**
     * Returns when the language server last got started, and null while it isn't started.
     *
     * @return when the language server last got started, and null while it isn't started.
     */
    @ApiStatus.Internal
    public @Nullable Instant getStartedAt() {
        return startedAt;
    }

    /**
     * Returns the language server definition.
     *
     * @return the language server definition.
     */
    @NotNull
    public LanguageServerDefinition getServerDefinition() {
        return serverDefinition;
    }

    /**
     * Returns true if the given file support the 'workspace/willCreateFiles' and false otherwise.
     *
     * @param file the file.
     * @return true if the given file support the 'workspace/willCreateFiles' and false otherwise.
     */
    public boolean isWillCreateFilesSupported(@NotNull VirtualFile file) {
        if (fileOperationsManager == null) {
            return false;
        }
        var uri = LSPIJUtils.toUri(file);
        if (uri == null) {
            return false;
        }
        return fileOperationsManager.canWillCreateFiles(uri, file.isDirectory());
    }
    
    /**
     * Returns true if the given file support the 'workspace/didCreateFiles' and false otherwise.
     *
     * @param file the file.
     * @return true if the given file support the 'workspace/didCreateFiles' and false otherwise.
     */
    public boolean isDidCreateFilesSupported(@NotNull VirtualFile file) {
        if (fileOperationsManager == null) {
            return false;
        }
        var uri = LSPIJUtils.toUri(file);
        if (uri == null) {
            return false;
        }
        return fileOperationsManager.canDidCreateFiles(uri, file.isDirectory());
    }

    /**
     * Returns true if the given file support the 'workspace/willDeleteFiles' and false otherwise.
     *
     * @param file the file.
     * @return true if the given file support the 'workspace/willDeleteFiles' and false otherwise.
     */
    public boolean isWillDeleteFilesSupported(@NotNull VirtualFile file) {
        if (fileOperationsManager == null) {
            return false;
        }
        var uri = LSPIJUtils.toUri(file);
        if (uri == null) {
            return false;
        }
        return fileOperationsManager.canWillDeleteFiles(uri, file.isDirectory());
    }
    
    /**
     * Returns true if the given file support the 'workspace/didDeleteFiles' and false otherwise.
     *
     * @param file the file.
     * @return true if the given file support the 'workspace/didDeleteFiles' and false otherwise.
     */
    public boolean isDidDeleteFilesSupported(@NotNull VirtualFile file) {
        if (fileOperationsManager == null) {
            return false;
        }
        var uri = LSPIJUtils.toUri(file);
        if (uri == null) {
            return false;
        }
        return fileOperationsManager.canDidDeleteFiles(uri, file.isDirectory());
    }

    /**
     * Returns true if the given file support the 'workspace/willRenameFiles' and false otherwise.
     *
     * @param file the file.
     * @return true if the given file support the 'workspace/willRenameFiles' and false otherwise.
     */
    public boolean isWillRenameFilesSupported(@NotNull VirtualFile file) {
        if (fileOperationsManager == null) {
            return false;
        }
        var uri = LSPIJUtils.toUri(file);
        if (uri == null) {
            return false;
        }
        return fileOperationsManager.canWillRenameFiles(uri, file.isDirectory());
    }

    /**
     * Returns true if the given file support the 'workspace/willRenameFiles' and false otherwise.
     *
     * @param file the file.
     * @return true if the given file support the 'workspace/willRenameFiles' and false otherwise.
     */
    public boolean isWillRenameFilesSupported(@NotNull PsiFile file) {
        if (fileOperationsManager == null) {
            return false;
        }
        var uri = LSPIJUtils.toUri(file);
        if (uri == null) {
            return false;
        }
        return fileOperationsManager.canWillRenameFiles(uri, file.isDirectory());
    }

    /**
     * Returns true if the given file support the 'workspace/didRenameFiles' and false otherwise.
     *
     * @param file the file.
     * @return true if the given file support the 'workspace/didRenameFiles' and false otherwise.
     */
    public boolean isDidRenameFilesSupported(@NotNull VirtualFile file) {
        if (fileOperationsManager == null) {
            return false;
        }
        var uri = LSPIJUtils.toUri(file);
        if (uri == null) {
            return false;
        }
        return fileOperationsManager.canDidRenameFiles(uri, file.isDirectory());
    }

    /**
     * Returns true if the given file support the 'workspace/didRenameFiles' and false otherwise.
     *
     * @param file the file.
     * @return true if the given file support the 'workspace/didRenameFiles' and false otherwise.
     */
    public boolean isDidRenameFilesSupported(@NotNull PsiFile file) {
        if (fileOperationsManager == null) {
            return false;
        }
        var uri = LSPIJUtils.toUri(file);
        if (uri == null) {
            return false;
        }
        return fileOperationsManager.canDidRenameFiles(uri, file.isDirectory());
    }

    public boolean canCreateFilesSupported() {
        return fileOperationsManager != null && (fileOperationsManager.canWillCreateFiles() || fileOperationsManager.canDidCreateFiles());
    }

    public boolean canDeleteFilesSupported() {
        return fileOperationsManager != null && (fileOperationsManager.canWillDeleteFiles() || fileOperationsManager.canDidDeleteFiles());
    }

    public boolean canRenameFilesSupported() {
        return fileOperationsManager != null && (fileOperationsManager.canWillRenameFiles() || fileOperationsManager.canDidRenameFiles());
    }

    /**
     * Returns true if the language server may ask for 'workspace/willRenameFiles', in its server capabilities or with a
     * dynamic registration, and false otherwise. Each renamed file is then checked against the filters.
     *
     * @return true if the language server may ask for 'workspace/willRenameFiles' and false otherwise.
     */
    public boolean canWillRenameFiles() {
        var manager = fileOperationsManager;
        return manager != null && manager.canWillRenameFiles();
    }

    /**
     * Updates a file's cached diagnostics for one provider.
     *
     * @param file        the file whose diagnostic cache is updated
     * @param identifier  the diagnostic provider's cache identifier
     * @param diagnostics the replacement diagnostics; an empty list clears this
     *                    provider's diagnostics
     * @param version     the report's document version, or {@code null} if
     *                    absent
     */
    public void updateDiagnostics(@NotNull VirtualFile file,
                                  @NotNull String identifier,
                                  @NotNull List<Diagnostic> diagnostics,
                                  @Nullable Integer version) {
        var clientFeatures = getClientFeatures();
        var fileUri = FileUriSupport.getFileUri(file, clientFeatures);
        if (fileUri == null) {
            return;
        }
        updateDiagnostics(file, fileUri, identifier, diagnostics, version);
    }

    /**
     * Updates a file's cached diagnostics for one provider, under the given URI of the file, which the language server
     * published them for. The file may have moved since: the diagnostics of its earlier place are then dropped, so that
     * they go to no document at its new place, where this language server may not have it, nor to Project Errors.
     *
     * @param file        the file whose diagnostic cache is updated
     * @param fileUri     the URI of the file that the diagnostics are for
     * @param identifier  the diagnostic provider's cache identifier
     * @param diagnostics the replacement diagnostics; an empty list clears this
     *                    provider's diagnostics
     * @param version     the report's document version, or {@code null} if
     *                    absent
     */
    @ApiStatus.Internal
    public void updateDiagnostics(@NotNull VirtualFile file,
                                  @NotNull URI fileUri,
                                  @NotNull String identifier,
                                  @NotNull List<Diagnostic> diagnostics,
                                  @Nullable Integer version) {
        if (!fileUri.equals(FileUriSupport.getFileUri(file, getClientFeatures()))) {
            // The file moved since the URI was taken: the diagnostics of its earlier place go to no document, nor to
            // Project Errors or the problems of the file at its new place
            return;
        }
        boolean isOpen = getOpenedDocument(fileUri, false) != null
                || FileEditorManager.getInstance(getProject()).isFileOpen(file);
        final LSPDocumentBase openedOrClosedDocument = isOpen ? getOpenedDocument(fileUri, true) : getClosedDocument(fileUri, true);
        if (openedOrClosedDocument == null) {
            return;
        }
        updateDiagnostics(file, fileUri, openedOrClosedDocument, identifier, diagnostics, version);
    }

    /**
     * Clears a removed workspace provider's diagnostics from cached documents.
     * Retains other providers and open-document diagnostics owned by an active
     * document pull provider with the same identifier.
     *
     * @param identifier the provider identifier, or {@code null} for the
     *                   default pull provider
     */
    @ApiStatus.Internal
    public void clearDocumentDiagnostics(@Nullable String identifier) {
        clearClosedDocumentDiagnostics(identifier);
        String cacheIdentifier = identifier != null ? identifier : LSPDocumentBase.PULL_DIAGNOSTIC_IDENTIFIER;
        for (var entry : Map.copyOf(openedDocuments).entrySet()) {
            var document = entry.getValue();
            var synchronizer = document.getSynchronizer();
            if (synchronizer != null && synchronizer.isPullDiagnosticsSupported()
                    && Objects.equals(identifier, getClientFeatures().getDiagnosticFeature().getDiagnosticIdentifier())) {
                continue;
            }
            updateDiagnostics(document.getFile(), entry.getKey(), document, cacheIdentifier, List.of(), null);
        }
    }

    /**
     * Clears one provider's diagnostics from all cached closed documents.
     * Diagnostics from other providers are retained.
     *
     * @param identifier the provider identifier, or {@code null} for the
     *                   default pull provider
     */
    @ApiStatus.Internal
    public void clearClosedDocumentDiagnostics(@Nullable String identifier) {
        String cacheIdentifier = identifier != null ? identifier : LSPDocumentBase.PULL_DIAGNOSTIC_IDENTIFIER;
        for (var entry : closedDocuments.entrySet()) {
            clearClosedDocumentDiagnostics(entry.getKey(), entry.getValue(), cacheIdentifier);
        }
    }

    /**
     * Clears one provider's diagnostics from a cached closed document.
     * Retains other providers, other files and open-document diagnostics.
     *
     * @param identifier the provider identifier, or {@code null} for the
     *                   default pull provider
     * @param uri        the URI of the closed document to clear
     */
    @ApiStatus.Internal
    public void clearClosedDocumentDiagnostics(@Nullable String identifier, @NotNull String uri) {
        var features = getClientFeatures();
        VirtualFile file = FileUriSupport.findFileByUri(uri, features);
        URI fileUri = file != null ? FileUriSupport.getFileUri(file, features) : URI.create(uri);
        var document = fileUri != null ? getClosedDocument(fileUri, false) : null;
        if (document != null) {
            String cacheIdentifier = identifier != null ? identifier : LSPDocumentBase.PULL_DIAGNOSTIC_IDENTIFIER;
            clearClosedDocumentDiagnostics(fileUri, document, cacheIdentifier);
        }
    }

    private void clearClosedDocumentDiagnostics(URI fileUri, ClosedDocument document, String cacheIdentifier) {
        var features = getClientFeatures();
        String uri = FileUriSupport.toString(fileUri, features);
        VirtualFile file = uri != null ? FileUriSupport.findFileByUri(uri, features) : null;
        if (file != null && file.isValid() && !getProject().isDisposed()) {
            updateDiagnostics(file, fileUri, document, cacheIdentifier, List.of(), null);
        } else {
            document.updateDiagnostics(cacheIdentifier, List.of(), null);
        }
    }

    private void updateDiagnostics(@NotNull VirtualFile file, @NotNull URI fileUri,
                                   @NotNull LSPDocumentBase openedOrClosedDocument,
                                   @NotNull String identifier, @NotNull List<Diagnostic> diagnostics,
                                   @Nullable Integer version) {
        var clientFeatures = getClientFeatures();
        // Asked before the lock of the document's cache is taken
        boolean reportsProblems = clientFeatures.getDiagnosticFeature().canReportProblem(file);
        boolean hasErrors;
        synchronized (openedOrClosedDocument) {
            hasErrors = openedOrClosedDocument.hasErrors();
            openedOrClosedDocument.updateDiagnostics(identifier, diagnostics, version);
            var updated = List.copyOf(openedOrClosedDocument.getDiagnostics());
            try {
                // Notify in cache-update order, using the accepted/merged cache
                // rather than the incoming report (which may have been stale).
                clientFeatures.getDiagnosticFeature().diagnosticsUpdated(file, updated);
            } catch (Exception e) {
                LOGGER.warn("Failed to notify diagnostic update for {}", file, e);
            }
        }
        listProjectErrors(file, fileUri, openedOrClosedDocument, reportsProblems);

        if ((hasErrors != openedOrClosedDocument.hasErrors()) && reportsProblems) {
            // Report problem in the Project View if the opened/closed document
            // has at least one diagnosis with a severity of error
            LSPDiagnosticUtils.reportProblem(file, openedOrClosedDocument, getProject());
        }
    }

    /**
     * Lists the errors of the given document of the given file in the Problems window's Project Errors, as its
     * diagnostics are now (#443). It holds documentsLock, under which a close, a connection that drops the document and
     * a stop take the document and its errors out: a report that selected the document before then lists nothing. The
     * diagnostics are read under that lock too, so that of two concurrent updates of the document, the one that lists
     * last lists what the document holds after both.
     *
     * @param file            the file.
     * @param fileUri         the URI of the file, under which this language server holds the document.
     * @param document        the opened or closed document of the file.
     * @param reportsProblems whether the client reports the problems of the file.
     */
    private void listProjectErrors(@NotNull VirtualFile file, @NotNull URI fileUri,
                                   @NotNull LSPDocumentBase document, boolean reportsProblems) {
        if (!LSPProjectErrors.isAvailable()) {
            return;
        }
        // documentsLock comes before the lock of the document's cache, as for a pulled report
        synchronized (documentsLock) {
            if (openedDocuments.get(fileUri) != document && closedDocuments.get(fileUri) != document) {
                return;
            }
            List<Diagnostic> diagnostics;
            synchronized (document) {
                diagnostics = reportsProblems ? List.copyOf(document.getDiagnostics()) : List.of();
            }
            LSPProjectErrors.update(this, file, diagnostics);
        }
    }

    /**
     * Returns the queue of the telemetry/event notifications of this language server, which its restarts keep.
     *
     * @return the queue of the telemetry events of this language server.
     */
    @ApiStatus.Internal
    public @NotNull TelemetryEventQueue getTelemetryEvents() {
        return telemetryEvents;
    }

    @NotNull
    public LSPClientFeatures getClientFeatures() {
        if (clientFeatures == null) {
            clientFeatures = getOrCreateClientFeatures();
        }
        return clientFeatures;
    }

    @NotNull
    private synchronized LSPClientFeatures getOrCreateClientFeatures() {
        if (clientFeatures != null) {
            return clientFeatures;
        }
        LSPClientFeatures clientFeatures = getServerDefinition().createClientFeatures();
        clientFeatures.setServerWrapper(this);
        return clientFeatures;
    }

    /**
     * Converts the given {@link VirtualFile} to a {@link URI}, taking into account client-specific features.
     *
     * @param file the virtual file to convert, must not be {@code null}
     * @return the corresponding URI, or {@code null} if the conversion fails
     */
    @Nullable
    public URI toUri(@NotNull VirtualFile file) {
        return FileUriSupport.getFileUri(file, getClientFeatures());
    }

    /**
     * Converts the given {@link URI} to its string representation using client-specific formatting rules.
     *
     * @param uri the URI to convert, must not be {@code null}
     * @return the string representation of the URI
     */
    public String toUriString(@NotNull URI uri) {
        return FileUriSupport.toString(uri, getClientFeatures());
    }

    /**
     * Converts the given {@link VirtualFile} to its URI string representation using client-specific formatting rules.
     *
     * @param file the virtual file to convert, must not be {@code null}
     * @return the URI string representation of the virtual file
     */
    public String toUriString(@NotNull VirtualFile file) {
        return FileUriSupport.toString(file, getClientFeatures());
    }

    /**
     * Returns the language server wrapper's modification tracker.
     *
     * @return the modification tracker
     */
    @NotNull
    ModificationTracker getModificationTracker() {
        return modificationTracker;
    }

    /**
     * Increments the language server wrapper's modification tracker.
     */
    @ApiStatus.Internal
    public void incrementModificationCount() {
        modificationTracker.incModificationCount();
    }

    /**
     * Add LSP trace in the cached LSP traces.
     * <p>
     * The traces are kept until the LSP console shows them, which can be later, as when it opens after the language
     * server started. If more than {@link #MAX_PENDING_TRACES} wait, as for a language server whose LSP console never
     * opens, the oldest goes; it is still read, so that the trace of the response to a request it dropped shows the
     * method and the latency of the request. A trace keeps the time of its message, which it shows when it is read.
     *
     * @param message         the LSP request/response message to display in the LSP consle.
     * @param messageConsumer the message consumer.
     * @return true if trace has been add in the LSP cache traces and false otherwise.
     */
    public boolean addTrace(@NotNull Message message,
                            @NotNull MessageConsumer messageConsumer) {
        return addTrace(message, List.of(), messageConsumer);
    }

    /**
     * Add LSP trace in the cached LSP traces, as {@link #addTrace(Message, MessageConsumer)} does, for a message that
     * LSP4J could not parse for the given issues, or that it parsed if there are none.
     *
     * @param message         the LSP request/response message to display in the LSP consle.
     * @param issues          the issues that LSP4J found in the message, which are empty if it parsed it.
     * @param messageConsumer the message consumer.
     * @return true if trace has been add in the LSP cache traces and false otherwise.
     */
    @ApiStatus.Internal
    public boolean addTrace(@NotNull Message message,
                            @NotNull List<MessageIssue> issues,
                            @NotNull MessageConsumer messageConsumer) {
        ServerTrace serverTrace = getServerTrace();
        if (serverTrace == ServerTrace.off) {
            return false;
        }
        initLSPTracesIfNeeded();
        if (traces == null || tracing == null) {
            // This case can occur when language server is restarted
            return false;
        }
        traces.add(new LSPTrace(message, messageConsumer, serverTrace, tracing, Instant.now(), issues,
                starts.get()));
        if (traceCount.incrementAndGet() > MAX_PENDING_TRACES) {
            removeOldestTrace();
        }
        return true;
    }

    /**
     * Removes the oldest LSP trace that the LSP console hasn't shown yet, and returns its message, or null if there is
     * none. The message says whether the trace is of an error, which the tab "Errors" of the LSP console shows too. An
     * end of the language server among them, see {@link #addServerEnd(Throwable)}, comes in its place.
     * <p>
     * The LSP console and {@link #addTrace(Message, MessageConsumer)} remove and read the traces one at a time, so
     * that the trace of a request is read before the trace of its response, which then shows the method and the
     * latency of the request.
     *
     * @return the message of the oldest LSP trace that the LSP console hasn't shown yet, or null.
     */
    @ApiStatus.Internal
    public @Nullable LSPTraceMessage pollTraceMessage() {
        synchronized (traceLock) {
            // The trace before the end: the language server ends before it starts again, so if this trace is from the
            // next start, the end is there
            var traces = this.traces;
            var trace = traces != null ? traces.peek() : null;
            var end = traceEnds.peek();
            if (end != null && (trace == null || trace.start() > end.start)) {
                if (!end.complete) {
                    // More traces from before it can come
                    return null;
                }
                traceEnds.remove(end);
                return new LSPTraceMessage("", false, end.error);
            }
            return trace != null ? removeOldestTrace() : null;
        }
    }

    private @Nullable LSPTraceMessage removeOldestTrace() {
        synchronized (traceLock) {
            var traces = this.traces;
            LSPTrace trace = traces != null ? traces.poll() : null;
            if (trace == null) {
                return null;
            }
            traceCount.decrementAndGet();
            return new LSPTraceMessage(trace.toMessage(), trace.isError());
        }
    }

    /**
     * Keeps that this language server didn't start or stopped unexpectedly until the LSP console shows it, after the
     * traces and the log lines of its last start, and before those of the next one, see {@link #pollTraceMessage()} and
     * {@link #pollPendingLog()} (#2921).
     *
     * @param error why the language server ended.
     */
    @ApiStatus.Internal
    public void addServerEnd(@NotNull Throwable error) {
        beginServerEnd(error, starts.get()).complete = true;
    }

    /**
     * Keeps an end of this language server, as {@link #addServerEnd(Throwable)} does, which the LSP console shows once
     * it is complete, as its last messages can still come until then.
     *
     * @param start the number of the start which ends, see {@link #getStartNumber()}.
     */
    @VisibleForTesting
    @NotNull ServerEnd beginServerEnd(@NotNull Throwable error, int start) {
        var end = new ServerEnd(start, error);
        for (var ends : List.of(traceEnds, logEnds)) {
            ends.add(end);
            // As LSP4IJ tries a failed start again, for a language server whose LSP console never opens
            while (ends.size() > MAX_NUMBER_OF_RESTART_ATTEMPTS) {
                ends.poll();
            }
        }
        return end;
    }

    @TestOnly
    int getStartNumber() {
        return starts.get();
    }

    /**
     * An end of the language server, after the start with the given number.
     */
    static final class ServerEnd {

        private final int start;
        private final @NotNull Throwable error;
        // Whether no trace or log line from before it comes anymore
        volatile boolean complete;

        private ServerEnd(int start, @NotNull Throwable error) {
            this.start = start;
            this.error = error;
        }
    }

    /**
     * Keeps the given line of the Server Log tab until the LSP console shows it, which can be later, as when the
     * Language Servers window opens after the language server wrote it, or loads the node of its process after it
     * (#2725). If more than {@link #MAX_PENDING_LOGS} lines wait, the oldest goes.
     *
     * @param params the line, with its type.
     * @param error  true if the tab "Errors" shows the line too.
     */
    @ApiStatus.Internal
    public void addPendingLog(@NotNull MessageParams params, boolean error) {
        pendingLogs.add(new LSPLogMessage(params, error, starts.get(), null));
        if (pendingLogCount.incrementAndGet() > MAX_PENDING_LOGS) {
            removeOldestLog();
        }
    }

    /**
     * Removes the oldest line of the Server Log tab that the LSP console hasn't shown yet, and returns it, or null if
     * there is none.
     *
     * @return the oldest line that the LSP console hasn't shown yet, or null.
     */
    @ApiStatus.Internal
    public @Nullable LSPLogMessage pollPendingLog() {
        synchronized (pendingLogs) {
            // As pollTraceMessage()
            var log = pendingLogs.peek();
            var end = logEnds.peek();
            if (end != null && (log == null || log.start() > end.start)) {
                if (!end.complete) {
                    return null;
                }
                logEnds.remove(end);
                return new LSPLogMessage(null, false, end.start, end.error);
            }
            return log != null ? removeOldestLog() : null;
        }
    }

    private @Nullable LSPLogMessage removeOldestLog() {
        synchronized (pendingLogs) {
            var log = pendingLogs.poll();
            if (log != null) {
                pendingLogCount.decrementAndGet();
            }
            return log;
        }
    }

    /**
     * Returns true if the given line of the Server Log tab is from before the last start of this language server, other
     * than one which LSP4IJ tries again by itself after a failed one: it doesn't say why that start fails, if it does.
     *
     * @param log the line.
     * @return true if the line is from before the last start of this language server.
     */
    @ApiStatus.Internal
    public boolean isFromBeforeTheLastStart(@NotNull LSPLogMessage log) {
        return log.start() < lastChosenStart;
    }

    /**
     * Returns true if some LSP traces wait for the LSP console to show them and false otherwise.
     *
     * @return true if some LSP traces wait for the LSP console to show them and false otherwise.
     */
    @ApiStatus.Internal
    public boolean hasTraces() {
        var traces = this.traces;
        return (traces != null && !traces.isEmpty()) || !traceEnds.isEmpty();
    }

    private void initLSPTracesIfNeeded() {
        if (traces == null || tracing == null) {
            synchronized (this) {
                if (traces == null) {
                    traces = new ConcurrentLinkedQueue<>();
                }
                if (tracing == null) {
                    tracing = new TracingMessageConsumer();
                }
            }
        }
    }

    /**
     * Returns the LSP cached traces.
     *
     * @return the LSP cached traces.
     */
    public ConcurrentLinkedQueue<LSPTrace> getTraces() {
        initLSPTracesIfNeeded();
        return traces;
    }

    // ------------- LSP Traces

    /**
     * Returns the trace that the initialize request asks the language server for: the one that its connection provider
     * asks for, when it asks for more than <code>off</code>, and otherwise the Trace setting of the language server,
     * which <code>$/setTrace</code> sends again when it changes, as VS Code does with its <code>trace.server</code>
     * setting.
     *
     * @param providerTrace the trace that the connection provider asks for.
     * @return the trace that the initialize request asks the language server for.
     */
    private @NotNull String getInitialTrace(@Nullable String providerTrace) {
        var trace = getServerTrace();
        // The level which the user chose for the run, as before a crash, goes before the one of the plugin
        boolean onlyThisRun = trace != getSavedServerTrace();
        return providerTrace != null && !TraceValue.Off.equals(providerTrace) && !onlyThisRun ? providerTrace
                : trace.name();
    }

    /**
     * Returns the trace level of the language server: the one of its run, if the user chose one in the LSP Consoles,
     * and otherwise the configured one.
     *
     * @return the trace level of the language server.
     */
    public @NotNull ServerTrace getServerTrace() {
        var saved = getSavedServerTrace();
        var trace = runTrace.get();
        // A change of the setting is the newer choice
        return trace != null && trace.saved() == saved ? trace.level() : saved;
    }

    /**
     * Sets the trace level for this run only, without saving it, and tells the language server if it runs (#3073). It
     * ends with a stop or a restart, but not with a crash, after which the language server starts again by itself. A
     * language server which doesn't run gets it for its next run.
     *
     * @param level the trace level.
     */
    @ApiStatus.Internal
    public void setServerTraceForThisRun(@NotNull ServerTrace level) {
        // A stop or a start comes before or after this, so that the level is for the one run or the other
        synchronized (this) {
            if (level == getServerTrace()) {
                return;
            }
            var saved = getSavedServerTrace();
            var context = currentInitializingContext;
            runTrace.set(level == saved ? null
                    : new RunTrace(level, saved, context != null ? RunTrace.Phase.RUNS : RunTrace.Phase.NEXT_RUN));
            var client = context != null ? context.languageClient : null;
            if (client != null) {
                client.sendServerTrace();
            }
        }
    }

    /**
     * Takes over the trace level which the user chose for the next run of the given language server, which is disposed,
     * as this one runs in its place.
     */
    @ApiStatus.Internal
    public void takeOverServerTraceOfNextRun(@NotNull LanguageServerWrapper disposed) {
        var trace = disposed.runTrace.getAndSet(null);
        if (trace != null && trace.phase() == RunTrace.Phase.NEXT_RUN && trace.saved() == getSavedServerTrace()) {
            setServerTraceForThisRun(trace.level());
        }
    }

    private void removeRunTraceIfSettingChanged(@NotNull LanguageServerSettingsChangedEvent event) {
        if (event.serverTraceChanged() && serverDefinition.getId().equals(event.languageServerId())) {
            // Also if it changes back to what it was when the user chose the level of the run
            runTrace.set(null);
        }
    }

    private void removeEndedRunTrace() {
        runTrace.updateAndGet(trace -> trace != null && trace.phase() == RunTrace.Phase.ENDS ? null : trace);
    }

    /**
     * Returns the trace level of the settings, which a run can have another one than.
     */
    @ApiStatus.Internal
    public @NotNull ServerTrace getSavedServerTrace() {
        ServerTrace serverTrace = null;
        ProjectLanguageServerSettings.LanguageServerDefinitionSettings settings =
                ProjectLanguageServerSettings.getInstance(getProject()).getLanguageServerSettings(getServerDefinition().getId());
        if (settings != null) {
            serverTrace = settings.getServerTrace();
        }
        return serverTrace != null ? serverTrace : ServerTrace.getDefaultValue();
    }

    public Alarm getTraceFlushAlarm() {
        if (traceFlushAlarm == null) {
            synchronized (this) {
                if (isDisposed()) {
                    // As a language server which is removed while it stops unexpectedly
                    return null;
                }
                if (traceFlushAlarm == null) {
                    traceFlushAlarm = new Alarm(Alarm.ThreadToUse.POOLED_THREAD, this);
                }
            }
        }
        return traceFlushAlarm.isDisposed() ? null : traceFlushAlarm;
    }

    /**
     * Installs the language server using the provided {@link ServerInstallationContext}.
     * <p>
     * If a {@link ServerInstaller} is available, this method will:
     * <ul>
     *     <li>Stop the language server if it is currently starting or started,</li>
     *     <li>Reset the installer state,</li>
     *     <li>Execute the installation asynchronously,</li>
     *     <li>Restart the language server after installation if it was running beforehand.</li>
     * </ul>
     * If no installer is configured, the method assumes the server is already installed and
     * immediately returns {@link ServerInstallationStatus#INSTALLED}.
     * </p>
     *
     * @param context the context used to control or customize the installation.
     * @return a {@link CompletableFuture} that completes with the {@link ServerInstallationStatus}
     * once the installation process is done.
     */
    public @NotNull CompletableFuture<ServerInstallationStatus> install(@NotNull ServerInstallationContext context) {
        // Get the configured server installer, if any
        var serverInstaller = getClientFeatures().getServerInstaller();
        if (serverInstaller != null) {
            // Determine whether the server was already running before installation, or would have, as when its installer
            // waits for the user to say whether to install it, or the user answered Not now (#1958): it starts once
            // installed, as the user installs it from its settings page as the "isn't installed" error says
            boolean wasStarted = getServerStatus() == ServerStatus.starting || getServerStatus() == ServerStatus.started
                    || isWaitingForTheUserToInstall();

            // Stop the current language server if it's running
            return stop()
                    .thenCompose((unused) -> {
                        // Reset the installer internal state before reinstallation
                        serverInstaller.reset();
                        if (serverInstaller instanceof LanguageServerInstallerBase installer) {
                            installer.setCommandsProject(getProject());
                        }

                        // Perform the installation asynchronously
                        var checkInstallation = serverInstaller.checkInstallation(context);

                        // If the server wasn't started before, no need to restart it afterwards
                        if (!wasStarted) {
                            return checkInstallation;
                        }

                        // If the server was running, restart it after installation completes
                        return checkInstallation.thenApply(status -> {
                            start(); // Restart the server
                            return status;
                        });
                    });

        }

        // If no installer is available, assume the server is already installed
        return CompletableFuture.completedFuture(ServerInstallationStatus.INSTALLED);
    }

    /**
     * Returns true if the language server is stopping and false otherwise.
     *
     * @return true if the language server is stopping and false otherwise.
     */
    public boolean isStopping() {
        return getServerStatus() == ServerStatus.stopping;
    }

    public synchronized CompletableFuture<Void> stop() {
        // Unlike the stop of a crash, after which the language server starts again by itself
        runTrace.updateAndGet(trace -> trace != null ? trace.end() : null);
        boolean alreadyStopping = isStopping();
        if (alreadyStopping && currentInitializingContext == null) {
            removeEndedRunTrace();
        }
        return stop(alreadyStopping);
    }

    private synchronized CompletableFuture<Void> stop(boolean alreadyStopping) {
        if (alreadyStopping && currentInitializingContext == null) {
            return runningStop;
        }
        return stop(currentInitializingContext);
    }

    private synchronized CompletableFuture<Void> stop(@Nullable InitializingContext initializingContext) {
        @Nullable var languageClient = initializingContext != null ? initializingContext.languageClient : null;
        @Nullable var languageServer = initializingContext != null ? initializingContext.languageServer : null;
        @Nullable var lspStreamProvider = initializingContext != null ? initializingContext.provider : null;
        @Nullable var launcherFuture = initializingContext != null ? initializingContext.launcherFuture : null;
        boolean current = initializingContext != null && initializingContext.equals(currentInitializingContext);
        boolean processKnown = rememberProcess(lspStreamProvider);
        try {
            updateStatus(ServerStatus.stopping);
            removeStopTimer();
            // A language client that fails to be disposed doesn't end the stop, which then fails at its end: the
            // connection would stay open, and a later stop, as the dispose makes, would go through it all again
            RuntimeException clientFailure = null;
            if (languageClient != null) {
                try {
                    languageClient.dispose();
                } catch (RuntimeException e) {
                    clientFailure = e;
                }
            }
            if (current) {
                currentInitializingContext = null;
                // This stop decides the stop for idleness asked for while a connection held it off: the end of that
                // connection must not stop the stopped server again, nor a later start that has no document. It also
                // decides one that the end of the connections has taken already, and that waits for this monitor
                synchronized (idleStopHoldLock) {
                    idleStopAskedWhileHeld = false;
                    stoppedStarts++;
                }
                if (this.initializeFuture != null) {
                    CancellationSupport.cancel(this.initializeFuture);
                    this.initializeFuture = null;
                }
                this.serverCapabilities = null;
                synchronized (dynamicRegistrations) {
                    this.dynamicRegistrations.clear();
                    this.pendingRegistrations.clear();
                }
                // Dropping the registrations does not run their unregistration, so drop the watchers they added
                fileListener.clearFileSystemWatchers();
                if (clientFeatures != null) {
                    clientFeatures.getWorkspaceFolderFeature().reset();
                }
            }

            CompletableFuture<Void> stopped;
            // The notifications queued so far for the stopped server, as the didClose of the document whose
            // disconnection stops it, and not those of a start after this
            CompletableFuture<?> queuedNotifications = current ? getLastNotification() : null;
            if (isDisposed()) {
                // When project is closing we shutdown everything in synch mode: the language server still gets the
                // notifications queued before, the shutdown request and the exit notification (#2538)
                shutdownAll(languageServer, lspStreamProvider, launcherFuture, queuedNotifications);
                stopped = CompletableFuture.completedFuture(null);
            } else {
                // We need to shutdown, kill and stop the process in a thread to avoid for instance
                // stopping the new process created with a new start.
                // Use the IntelliJ application pool instead of ForkJoinPool.commonPool() to avoid
                // ForkJoinPool.helpAsyncBlocker() executing the blocking shutdown (up to 5 seconds)
                // in the current thread when stop() is called from a ReadAction.
                // See: https://github.com/redhat-developer/lsp4ij/issues/1672
                runningStop = CompletableFuture.runAsync(() -> {
                    shutdownAll(languageServer, lspStreamProvider, launcherFuture, queuedNotifications);
                    if (!processKnown) {
                        // One which was being created: its provider has waited for that to stop it
                        rememberProcess(lspStreamProvider);
                    }
                    // Only now, so that the trace has the shutdown too, and before the LSP Consoles hear of the status
                    removeEndedRunTrace();
                    boolean delayedCurrent = currentInitializingContext == null || currentInitializingContext.equals(initializingContext);
                    if (delayedCurrent) {
                        updateStatus(ServerStatus.stopped);
                    }
                }, AppExecutorUtil.getAppExecutorService());
                stopped = runningStop;
            }
            if (clientFailure != null) {
                throw clientFailure;
            }
            return stopped;
        } finally {
            if (current) {
                this.launcherFuture = null;
                this.lspStreamProvider = null;
                synchronized (documentsLock) {
                    scopedDocuments.clear();
                }
                disposeFileSupports(this.openedDocuments.values().stream()
                        .map(OpenedDocument::getFile)
                        .toList());
                cancelPendingRequests();
                while (!this.openedDocuments.isEmpty()) {
                    disconnect(this.openedDocuments.keySet().iterator().next(), false);
                }
                // Old replies are refused by connection identity, so the new connection can start afresh.
                documentVersion.set(0);
                if (!closedDocuments.isEmpty()) {
                    Set<URI> fileUris = new HashSet<>(closedDocuments.keySet());
                    closedDocuments.clear();
                    clearProblem(fileUris, getClientFeatures(), getProject());
                }
                // The errors of all the documents that it held leave Project Errors, under the lock under which a
                // report lists the errors of a document that this language server still holds
                synchronized (documentsLock) {
                    LSPProjectErrors.clear(this);
                }
                this.languageServer = null;
                this.languageClient = null;

                if (messageBusConnection != null) {
                    messageBusConnection.disconnect();
                    messageBusConnection = null;
                }
            }
        }
    }

    /**
     * Cancels the given LSP request, sent to this language server, if the language server stops before it answers.
     * LSP4J does not complete the requests which are still pending when the connection closes. The stop disposes the
     * supports of the files of the language server, which ends their requests and drops their cached results; a
     * request which isn't held by the support of a file, as {@code workspace/symbol} for Search Everywhere, would
     * never complete without this, and so neither would the requests to the other language servers that it is merged
     * with (#722). A request of the support of a file is left to its disposal: cancelled earlier, it would complete
     * before its cached result is dropped, and the file would get it again as a result of the restarted server.
     * <p>
     * A request sent to a language server which is no longer the current one is cancelled at once: the language server
     * stopped, or restarted, after the request was sent to it, and its stop didn't find the request to cancel it.
     *
     * @param server  the LSP4J language server which the request was sent to.
     * @param request the LSP request, which isn't held by the support of a file.
     */
    @ApiStatus.Internal
    public void cancelOnStop(@NotNull LanguageServer server, @NotNull CompletableFuture<?> request) {
        if (request.isDone()) {
            return;
        }
        if (!keepUntilStop(server, request)) {
            CancellationSupport.cancel(request);
            return;
        }
        request.whenComplete((result, error) -> pendingRequests.remove(request));
    }

    /**
     * Keeps the given request for the stop of the given language server, if it is still the current one. The stop takes
     * this monitor too, and drops the language server once it has cancelled the kept requests: so a request is either
     * kept before the stop, which cancels it, or refused after it.
     */
    private synchronized boolean keepUntilStop(@NotNull LanguageServer server, @NotNull CompletableFuture<?> request) {
        if (server != this.languageServer) {
            return false;
        }
        pendingRequests.add(request);
        return true;
    }

    /**
     * Cancels the LSP requests that the stopped language server hasn't answered: a cancelled request gives no result.
     */
    private void cancelPendingRequests() {
        for (var request : pendingRequests) {
            CancellationSupport.cancel(request);
        }
        pendingRequests.clear();
    }

    /**
     * Disposes the LSP file support of the given files, which were connected to the stopped language server: it
     * cancels their pending LSP requests and drops their cached results. LSP4J does not complete the requests which are
     * still pending when the connection closes, so without this they would never complete, and each file would return
     * them from its cache, even after a restart, until it is modified.
     *
     * @param files the files which were connected to the stopped language server.
     */
    private void disposeFileSupports(@NotNull List<VirtualFile> files) {
        Project project = getProject();
        if (files.isEmpty() || project.isDisposed()) {
            return;
        }
        // stop() holds the monitor of this wrapper, so it must not wait for a read action to find the Psi files
        ReadAction.nonBlocking(() -> {
                    for (VirtualFile file : files) {
                        PsiFile psiFile = LSPIJUtils.getPsiFile(file, project);
                        if (psiFile != null && LSPFileSupport.hasSupport(psiFile)) {
                            LSPFileSupport.getSupport(psiFile).dispose();
                        }
                    }
                    return null;
                })
                // Not expireWith(project), which registers on the project in a read action taken at submission, as
                // EditorFeatureManager.refreshEditorFeature says: the stop would wait for a write action with the monitor
                .expireWhen(project::isDisposed)
                .submit(AppExecutorUtil.getAppExecutorService());
    }

    /**
     * Says that the process of a start with debug has no debug port, as when its plugin keeps the command of the first
     * start.
     */
    private void startedWithoutDebug(@NotNull InitializingContext context, @NotNull JavaDebugRun.Options options) {
        context.debugOptions = null;
        LOGGER.warn("The language server '{}' started without the debug port {}, as its plugin didn't create its "
                + "command with JavaProcessCommandBuilder", serverDefinition.getId(), options.port());
        ServerMessageHandler.logMessage(this, new MessageParams(MessageType.Warning, LanguageServerBundle.message(
                "lsp.console.debug.not.used", String.valueOf(options.port()))));
    }

    /**
     * Says that the process of a start with debug waits for a debugger, if it has Suspend, and gives a language server
     * which connects to a socket, or which LSP4IJ connects to, the time which that takes. It does nothing before the
     * plugin has created the connection, and for a start with the debug options of the settings.
     */
    private void waitForDebugger(@NotNull InitializingContext context) {
        var options = context.debugOptions;
        if (options == null || !options.suspend() || context.provider == null || context.waitsForDebugger) {
            return;
        }
        if (context.provider instanceof SocketStreamConnectionProvider socketProvider) {
            // A stop of the language server ends the wait
            socketProvider.setStartTimeout(DEBUGGER_TIMEOUT);
        }
        context.waitsForDebugger = true;
        // The status stays starting until a debugger lets the process run, and the LSP Consoles say why
        getLanguageServerLifecycleManager().onWaitingForDebugger(this);
    }

    private boolean hasDebugPortInSettings() {
        var settings = ProjectLanguageServerSettings.getInstance(initialProject)
                .getLanguageServerSettings(serverDefinition.getId());
        return settings != null && !StringUtils.isEmpty(settings.getDebugPort());
    }

    /**
     * Keeps the process of the given connection for {@link #waitForTheEnd}, and returns false if it has none yet.
     */
    private boolean rememberProcess(@Nullable StreamConnectionProvider provider) {
        var pid = provider instanceof ProcessDataProvider data ? ProcessDataProvider.pidOf(data) : null;
        if (pid == null) {
            return false;
        }
        // Not one which ended by itself, as on a taken port: the process before it can still hold that port
        ProcessHandle.of(pid).filter(ProcessHandle::isAlive).ifPresent(process -> previousProcess = process);
        return true;
    }

    /**
     * Waits until the given stop is done and the process before ended, for {@link #PREVIOUS_PROCESS_TIMEOUT} at most.
     */
    private void waitForTheEnd(@NotNull CompletableFuture<Void> stop) {
        // The process only once the stop is done, which can be the first to know it
        var ended = stop.handle((unused, error) -> previousProcess)
                // onExit alone would wait for another process which has the pid meanwhile
                .thenCompose(process -> process != null && process.isAlive()
                        ? process.onExit() : CompletableFuture.completedFuture(process));
        try {
            ended.get(PREVIOUS_PROCESS_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | CancellationException e) {
            // The start goes on, and tells if the port is taken
        } catch (TimeoutException e) {
            LOGGER.warn("The previous process of the language server still runs, and may keep the debug port");
        }
    }

    private void shutdownAll(LanguageServer languageServerInstance, StreamConnectionProvider provider, Future<?> serverFuture,
                             @Nullable CompletableFuture<?> queuedNotifications) {
        if (languageServerInstance != null && provider != null && provider.isAlive()) {
            // The LSP language server instance and the process which starts the language server is alive. Process
            // - shutdown
            // - exit

            // shutdown the language server
            if (provider.isAlive()) {
                // Only the exit notification may follow the shutdown request, and a notification sent after it could
                // reach the connection after it closes, so the server would never read it
                waitForTheNotifications(queuedNotifications);
                try {
                    shutdownLanguageServerInstance(languageServerInstance);
                } catch (Exception ex) {
                    getLanguageServerLifecycleManager().onError(this, ex);
                }

                // exit the language server
                // Consume language server exit() before cancelling launcher future (serverFuture.cancel())
                // to avoid having error like "The pipe is being closed".
                try {
                    exitLanguageServerInstance(languageServerInstance);
                } catch (Exception ex) {
                    getLanguageServerLifecycleManager().onError(this, ex);
                }
                // The message writer sends the exit notification on its own thread: let it do so before the
                // connection closes, which would fail the write and leave the language server without it
                waitForTheMessageWriter();
            }
        }

        CancellationSupport.cancel(serverFuture);

        if (provider != null) {
            provider.stop();
        }

    }

    /**
     * Waits until the dispatcher has handed the given notifications to the message writer, for a second at most
     * ({@link #STOP_WAIT_TIMEOUT}), so that a request sent after this is written after them. A disposed language
     * server is waited for too: its stop still sends it the notifications queued before it (#2538).
     *
     * @param notifications the last of the notifications to wait for, as {@link #getLastNotification()} gave it, or
     *                      null for none.
     */
    private void waitForTheNotifications(@Nullable CompletableFuture<?> notifications) {
        if (notifications == null) {
            return;
        }
        try {
            notifications.get(stopWaitTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | CancellationException | TimeoutException ex) {
            // A notification that failed was not sent, and one that the dispatcher holds back longer is left behind
        }
    }

    /**
     * Returns the last notification queued, which completes once the dispatcher has handed it, and every notification
     * queued before it, to the message writer.
     */
    private @NotNull CompletableFuture<LanguageServer> getLastNotification() {
        synchronized (notificationLock) {
            return lastNotification;
        }
    }

    /**
     * Waits until the message writer has sent the messages queued so far, for a second at most
     * ({@link #STOP_WAIT_TIMEOUT}). A disposed language server is waited for too: its stop still sends it the shutdown
     * request and the exit notification (#2538).
     */
    private void waitForTheMessageWriter() {
        try {
            // The writer has one thread, so it runs this once the messages before it are sent
            CompletableFuture.runAsync(() -> {
            }, messageWriter).get(stopWaitTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException | RejectedExecutionException ex) {
            // A writer which is stopped or blocked: the connection closes anyway
        }
    }

    private void shutdownLanguageServerInstance(LanguageServer languageServerInstance) throws Exception {
        CompletableFuture<Object> shutdown = languageServerInstance.shutdown();
        // Nothing reads the answer of a disposed language server
        if (!isDisposed()) {
            try {
                shutdown.get(5, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } catch (TimeoutException ex) {
                String message = "Timeout error while shutdown the language server '" + serverDefinition.getId() + "'";
                LOGGER.warn(message, ex);
                throw new Exception(message, ex);
            } catch (Exception ex) {
                String message = "Error while shutdown the language server '" + serverDefinition.getId() + "'";
                LOGGER.warn(message, ex);
                throw new Exception(message, ex);
            }
        }
    }

    private void exitLanguageServerInstance(LanguageServer languageServerInstance) throws Exception {
        try {
            languageServerInstance.exit();
        } catch (Exception ex) {
            String message = "Error while exit the language server '" + serverDefinition.getId() + "'";
            LOGGER.error(message, ex);
            throw new Exception(message, ex);
        }
    }

    @Override
    public void dispose() {
        dispose(false);
    }

    public void dispose(boolean refreshEditorFeature) {
        if (disposed) {
            return;
        }
        this.disposed = true;
        try {
            removeStopTimer();
            projectSettings.removeSettingsListener(traceSettingListener);
            fileListener.disposeFileSystemWatchers();
            try {
                // A language server that never started has nothing to stop, and no status to report
                if (currentInitializingContext != null || getServerStatus() != ServerStatus.none) {
                    stopAndRefreshEditorFeature(refreshEditorFeature, false);
                }
            } finally {
                // Also when the stop fails, as when the connection fails to stop: the executors would keep their threads
                stopDispatcher();
                if (clientFeatures != null) {
                    clientFeatures.dispose();
                    clientFeatures = null;
                }
                serverInfo = null;
            }
        } finally {
            // Also when the stop or the cleanup fails: a language server that is disposed is never disposed again
            var notification = errorNotification;
            if (notification != null) {
                // Its actions would keep this language server, which no longer starts
                errorNotification = null;
                notification.expire();
            }
            getLanguageServerLifecycleManager().onDisposed(this);
        }
    }

    public boolean isDisposed() {
        return disposed;
    }

    /**
     * Carries the didOpen text and its editor stamp together across asynchronous connection setup.
     * A stamp of -1 means no stamp was captured; when text is null, both are read at didOpen.
     */
    record LSPFileConnectionInfo(@Nullable Document document, @Nullable String documentText,
                                long documentModificationStamp, @Nullable String languageId, boolean waitForDidOpen) {
        LSPFileConnectionInfo(@Nullable Document document, @Nullable String documentText,
                              @Nullable String languageId, boolean waitForDidOpen) {
            this(document, documentText, -1, languageId, waitForDidOpen);
        }
    }

    public LanguageServerWrapper.@NotNull LSPFileConnectionInfo createFileConnectionInfo(@NotNull VirtualFile file,
                                                                                         @NotNull Document document,
                                                                                         boolean waitForDidOpen) {
        // Capture both under one read action. Using a later stamp with this text could authorize
        // an edit for content the server never saw. The consumer must not reread text during a VFS rename.
        if (ApplicationManager.getApplication().isReadAccessAllowed()) {
            return captureFileConnectionInfo(file, document, waitForDidOpen);
        }
        // The capture has no side effects, so a cancellable read can retry it after a pending write action.
        return runCancellableReadAction(() -> captureFileConnectionInfo(file, document, waitForDidOpen), this);
    }

    private @NotNull LSPFileConnectionInfo captureFileConnectionInfo(@NotNull VirtualFile file,
                                                                   @NotNull Document document,
                                                                   boolean waitForDidOpen) {
        String text = document.getText();
        long modificationStamp = document.getModificationStamp();
        String languageId = getServerDefinition().getLanguageId(file, getProject());
        return new LSPFileConnectionInfo(document, text, modificationStamp, languageId, waitForDidOpen);
    }

    // LSP traces; the issues are those that kept LSP4J from parsing the message, and are empty if it parsed it. The
    // start is the number of the start of the language server which the message is from
    public record LSPTrace(@NotNull Message message,
                           @NotNull MessageConsumer messageConsumer,
                           @NotNull ServerTrace serverTrace,
                           @NotNull TracingMessageConsumer tracing,
                           @NotNull Instant time,
                           @NotNull List<MessageIssue> issues,
                           int start) {

        public LSPTrace(@NotNull Message message,
                        @NotNull MessageConsumer messageConsumer,
                        @NotNull ServerTrace serverTrace,
                        @NotNull TracingMessageConsumer tracing,
                        @NotNull Instant time) {
            this(message, messageConsumer, serverTrace, tracing, time, List.of(), 0);
        }

        public String toMessage() {
            return issues.isEmpty() ?
                    tracing.log(message, messageConsumer, serverTrace, time) :
                    tracing.logIssues(message, issues, serverTrace, time);
        }

        /**
         * Returns true if the trace is of an error: a response with an error, or a message which LSP4J couldn't parse.
         * The answer to a request which was cancelled, or whose document changed, is no error: requests are cancelled
         * all the time while the user types.
         *
         * @return true if the trace is of an error.
         */
        public boolean isError() {
            if (!issues.isEmpty()) {
                return true;
            }
            if (!(message instanceof ResponseMessage response) || response.getError() == null) {
                return false;
            }
            int code = response.getError().getCode();
            return code != ResponseErrorCode.RequestCancelled.getValue()
                    && code != ResponseErrorCode.ServerCancelled.getValue()
                    && code != ResponseErrorCode.ContentModified.getValue();
        }
    }

    /**
     * The message of an LSP trace, as the LSP console shows it.
     *
     * @param text      the message.
     * @param error     true if the trace is of an error, as {@link LSPTrace#isError()} says.
     * @param serverEnd why the language server ended, for its end among the traces, which has no text, or null.
     */
    @ApiStatus.Internal
    public record LSPTraceMessage(@NotNull String text, boolean error, @Nullable Throwable serverEnd) {

        public LSPTraceMessage(@NotNull String text, boolean error) {
            this(text, error, null);
        }
    }

    /**
     * A line of the Server Log tab of the LSP console, which waits for the console to show it.
     *
     * @param params    the line, with its type, or null for an end of the language server among the lines.
     * @param error     true if the tab "Errors" shows the line too.
     * @param start     the number of the start of the language server which wrote it.
     * @param serverEnd why the language server ended, for its end among the lines, or null.
     */
    @ApiStatus.Internal
    public record LSPLogMessage(@Nullable MessageParams params, boolean error, int start,
                                @Nullable Throwable serverEnd) {
    }

    /**
     * The trace level of one run of the language server.
     *
     * @param level the level.
     * @param saved the level of the settings when the user chose it.
     * @param phase where the run is.
     */
    private record RunTrace(@NotNull ServerTrace level, @NotNull ServerTrace saved, @NotNull Phase phase) {

        private enum Phase {
            /** The user chose the level while the language server didn't run. */
            NEXT_RUN,
            RUNS,
            /** The language server was asked to stop, and still shuts down. */
            ENDS
        }

        private @Nullable RunTrace begin() {
            return phase == Phase.ENDS ? null : new RunTrace(level, saved, Phase.RUNS);
        }

        private @NotNull RunTrace end() {
            return phase == Phase.RUNS ? new RunTrace(level, saved, Phase.ENDS) : this;
        }
    }

    private class InitializingContext {

        public volatile @Nullable JavaDebugRun.Options debugOptions;
        public volatile boolean waitsForDebugger;
        public StreamConnectionProvider provider;
        public LanguageClientImpl languageClient;
        public LanguageServer languageServer;
        public Future<?> launcherFuture;
        public InitializeResult initializeResult;
    }

    /**
     * Queues the messages that one connection sends to the message writer, which writes them in the order they are
     * queued. LSP allows only the {@code exit} notification after the {@code shutdown} request, so once it is queued,
     * only {@code exit} and the responses to the requests of the language server still are:
     * <ul>
     * <li>A request that would follow it ends at once, cancelled, as the requests of a stopped language server do: the
     * language server, which shuts down, would not answer it.</li>
     * <li>A notification that would follow it is dropped. For a {@code $/cancelRequest}, the request that it would
     * cancel ends all the same, as LSP4J cancels the future of a request once it has handed over the
     * notification.</li>
     * </ul>
     */
    private static final class OutgoingMessages {

        // Set under the monitor, which orders it with the messages queued; read without it by accepts
        private volatile boolean shutdownQueued;

        /**
         * Returns true if the given message may be queued: any message until the {@code shutdown} request is queued,
         * and then only the {@code exit} notification and the responses to the requests of the language server.
         *
         * @param message the message.
         * @return true if the message may be queued, and false otherwise.
         */
        boolean accepts(@NotNull Message message) {
            return !shutdownQueued || message instanceof ResponseMessage || isExit(message);
        }

        /**
         * Queues the given message with the given action, unless the {@code shutdown} request is queued and the message
         * may not follow it.
         *
         * @param message the message.
         * @param queue   the action that queues the message to the message writer.
         * @return true if the message is queued, and false if it is refused, which {@link #refuse(Message)} ends.
         */
        synchronized boolean queue(@NotNull Message message, @NotNull Runnable queue) {
            if (!accepts(message)) {
                return false;
            }
            if (message instanceof RequestMessage request && "shutdown".equals(request.getMethod())) {
                shutdownQueued = true;
            }
            queue.run();
            return true;
        }

        /**
         * Ends the given message, which is refused as it would follow the {@code shutdown} request. A request ends at
         * once with a {@link CancellationException}: LSP4J completes the future of a request with the exception that
         * its send throws. A notification is dropped.
         *
         * @param message the refused message.
         * @throws CancellationException if the message is a request.
         */
        static void refuse(@NotNull Message message) {
            if (message instanceof RequestMessage request) {
                throw new CancellationException("The request '" + request.getMethod()
                        + "' is not sent: it would follow the shutdown request of its language server");
            }
        }

        private static boolean isExit(@NotNull Message message) {
            return message instanceof NotificationMessage notification && "exit".equals(notification.getMethod());
        }

        static boolean isCancelRequest(@NotNull Message message) {
            return message instanceof NotificationMessage notification
                    && MessageJsonHandler.CANCEL_METHOD.getMethodName().equals(notification.getMethod());
        }
    }


}
