/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.installation.definition.tasks;

import com.intellij.notification.Notification;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectUtil;
import com.intellij.openapi.util.Conditions;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.text.HtmlChunk;
import com.intellij.util.ThreeState;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.ServerMessageHandler;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.installation.ServerInstallerBase;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTask;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.installation.download.InstalledRuntimes;
import com.redhat.devtools.lsp4ij.installation.download.NodejsInstallation;
import com.redhat.devtools.lsp4ij.internal.NotificationLinks;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import java.io.File;
import java.util.HashMap;
import java.util.logging.Level;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static com.intellij.openapi.util.text.StringUtil.escapeXmlEntities;

/**
 * Checks that a runtime which the server needs runs, as {@code node --version} for a server that {@code node} runs
 * (#2502): in the {@code start} of an installer, before each start of the server, in the directory where the server
 * starts, by default, and with the program of the server's command, {@code ${server.command.program}}, when its command
 * says so; or in its {@code check} or {@code run}, in the directory of the project, as an {@code exec}. With a version
 * manager such as mise or asdf, whose shim of a tool runs the version that the directory sets, {@code which node} finds
 * the shim even where no version is set: running the runtime is what tells.
 * <p>
 * When the command fails, the task fails, and its {@code onFail}, if it has one, says why. Otherwise the task says it
 * itself: the runtime doesn't run in that directory, and how to make it run. When the program is a shim of a version
 * manager that {@code versionManagers} names, with the name of the tool for it, its message offers to set the newest
 * version of the tool which the version manager has installed for the project (#2501), which then starts the server
 * again. Before a start, the start reports the message; otherwise the task shows it, as a {@code showMessage} without
 * actions does.
 */
public class CheckRuntimeTask extends InstallerTask {

    /**
     * How long the command may run, in milliseconds, unless the task says otherwise.
     */
    static final int DEFAULT_TIMEOUT_MILLIS = 30_000;

    /**
     * How long the command may run for the list of the runtimes, in milliseconds, whatever the task says, so that a
     * runtime which hangs doesn't hold up the others for long.
     */
    private static final int LOOKUP_TIMEOUT_MILLIS = 10_000;

    /**
     * The property of the program of the runtime, {@code ${runtime.program}}, which a task with a {@code program} has:
     * the program of the server's command when it is the runtime's, and otherwise the name of the runtime's program.
     */
    static final String RUNTIME_PROGRAM_PROPERTY = "runtime.program";

    /**
     * How long the program of a server may run before a start, in milliseconds, to say that no version is set, as a
     * shim does at once.
     */
    private static final int PROGRAM_TIMEOUT_MILLIS = 10_000;

    /**
     * The programs which didn't end with {@code --version}, as they wait for their client, and which don't run again
     * for it in this session of the IDE, so that they don't delay each start.
     */
    private static final Set<Path> PROGRAMS_WHICH_WAIT = ConcurrentHashMap.newKeySet();

    private final @Nullable String runtime;
    private final @Nullable String url;
    private final @NotNull List<String> programs;
    private final @NotNull List<String> command;
    private final @Nullable String workingDir;
    private final @Nullable Integer timeout;
    private final @NotNull Map<String, String> versionManagers;
    private final @Nullable String version;

    /**
     * A version of the tool which a version manager has installed, and the command which sets it for the project.
     *
     * @param manager    the version manager.
     * @param version    the version.
     * @param command    the command which sets the version, as {@code mise use node@22.11.0}.
     * @param projectDir  the directory of the project, where the command runs.
     * @param environment the environment of the server, in which the command runs.
     */
    @VisibleForTesting
    record VersionFix(@NotNull RuntimeVersionManager manager,
                      @NotNull String version,
                      @NotNull List<String> command,
                      @NotNull Path projectDir,
                      @NotNull Map<String, String> environment) {

        VersionFix {
            if (command.isEmpty()) {
                throw new IllegalArgumentException("The command which sets the version starts with its version manager");
            }
            command = List.copyOf(command);
        }

        /**
         * Returns the command as the message shows it, with the name of the version manager in place of its path.
         */
        @NotNull String commandText() {
            List<String> shown = new ArrayList<>(command);
            shown.set(0, manager.getId());
            return String.join(" ", shown);
        }
    }

    public CheckRuntimeTask(@Nullable String id,
                            @Nullable String name,
                            @Nullable InstallerTask onFail,
                            @Nullable InstallerTask onSuccess,
                            @Nullable String runtime,
                            @Nullable String url,
                            @NotNull List<String> programs,
                            @NotNull List<String> command,
                            @Nullable String workingDir,
                            @Nullable Integer timeout,
                            @NotNull Map<String, String> versionManagers,
                            @NotNull ServerInstallerDescriptor serverInstallerDeclaration) {
        this(id, name, onFail, onSuccess, runtime, url, programs, command, workingDir, timeout, versionManagers, null,
                serverInstallerDeclaration);
    }

    /**
     * Creates a task which checks a runtime.
     *
     * @param version the versions of the runtime which the server supports, as {@code >=25}, which only the list of the
     *                runtimes shows and compares (#3007), or null if the installer gives none.
     */
    CheckRuntimeTask(@Nullable String id,
                     @Nullable String name,
                     @Nullable InstallerTask onFail,
                     @Nullable InstallerTask onSuccess,
                     @Nullable String runtime,
                     @Nullable String url,
                     @NotNull List<String> programs,
                     @NotNull List<String> command,
                     @Nullable String workingDir,
                     @Nullable Integer timeout,
                     @NotNull Map<String, String> versionManagers,
                     @Nullable String version,
                     @NotNull ServerInstallerDescriptor serverInstallerDeclaration) {
        super(id, name, onFail, onSuccess, serverInstallerDeclaration);
        this.runtime = runtime;
        this.url = url;
        this.programs = List.copyOf(programs);
        this.command = List.copyOf(command);
        this.workingDir = workingDir;
        this.timeout = timeout;
        this.versionManagers = Map.copyOf(versionManagers);
        this.version = version;
    }

    @Override
    public boolean run(@NotNull InstallerContext context) {
        putRuntimeProgram(context);
        var exec = createExec(timeout != null ? timeout : DEFAULT_TIMEOUT_MILLIS);
        String error = getCommandError(exec, context);
        if (error != null) {
            // Not a runtime which doesn't run: the installer has to be fixed
            fail(context, LanguageServerBundle.message("server.installer.error.title",
                            getServerInstallerDeclaration().getNameWithKind()),
                    "<p>Its check <i>" + escapeXmlEntities(getName() != null ? getName() : "checkRuntime")
                            + "</i> can't run: " + escapeXmlEntities(error) + ".</p>", List.of(), true);
            return false;
        }
        var outcome = useInstalledRuntime(exec, context, exec.runWithoutLock(context));
        if (outcome.succeeded()) {
            return context.getAction() != InstallerContext.InstallerAction.START || checkServerProgram(context);
        }
        // A start which was cancelled meanwhile doesn't look for a version to set
        checkCanceled();
        if (getOnFail() == null) {
            report(context, ExecTask.getWorkingDir(workingDir, context), outcome);
        }
        return false;
    }

    /**
     * Has the commands of an installation, as {@code npm install}, find the Node.js which LSP4IJ installed, when the
     * one of the user is missing or not supported by the server, whose {@code start} this task is (#3017).
     *
     * @param context the context of the installation.
     */
    @ApiStatus.Internal
    public void useInstalledRuntime(@NotNull InstallerContext context) {
        boolean check = context.getAction() == InstallerContext.InstallerAction.CHECK;
        if (findInstalledRuntime() == null && (check || !isDownloadable(context))) {
            return;
        }
        putRuntimeProgram(context);
        var exec = createExec(timeout != null ? timeout : DEFAULT_TIMEOUT_MILLIS);
        if (getCommandError(exec, context) != null) {
            return;
        }
        var outcome = useInstalledRuntime(exec, context, exec.runWithoutLock(context));
        if (check || isSupported(outcome) || !isDownloadable(context)) {
            return;
        }
        checkCanceled();
        var found = outcome.succeeded() ? findVersion(outcome) : null;
        String server = getServerInstallerDeclaration().getNameWithKind();
        String reason = found != null
                ? LanguageServerBundle.message("runtimes.download.reason.version", server, version, found.text())
                : LanguageServerBundle.message("runtimes.download.reason.missing", server);
        if (!context.isUserInitiated()) {
            // No dialog while the user types: the notification of an installation which fails offers it
            context.addFailureNotificationAction(createDownloadAction(reason, context.getStartAgain(),
                    context.getProject()));
            return;
        }
        var indicator = context.getProgressIndicator();
        if (NodejsInstallation.askAndInstall(version, reason, context.getProject(),
                indicator != null ? indicator : new EmptyProgressIndicator()).isPresent()) {
            useInstalledRuntime(exec, context, outcome);
        }
    }

    /**
     * Returns true if the server can use the runtime of the given outcome: it runs, and its version, if it says one, is
     * in the range of this task, if it has one.
     */
    private boolean isSupported(@NotNull ExecTask.Outcome outcome) {
        var found = findVersion(outcome);
        var range = version != null ? RuntimeVersionRange.parse(version) : null;
        return outcome.succeeded() && (range == null || found == null || range.contains(found));
    }

    /**
     * Returns true if LSP4IJ can download the runtime, and the server would then use it: Node.js, of which no version
     * that the server supports is installed, and which the command doesn't name by its path.
     */
    private boolean isDownloadable(@NotNull InstallerContext context) {
        if (!programs.contains("node") || version != null && RuntimeVersionRange.parse(version) == null
                || findInstalledRuntime() != null || !NodejsInstallation.isSupported(context.getProject())) {
            return false;
        }
        putRuntimeProgram(context);
        List<String> resolved = resolveCommand(context);
        return !resolved.isEmpty() && programs.contains(resolved.get(0));
    }

    /**
     * Creates the action which downloads Node.js, after a question, or takes the one which was installed meanwhile, and
     * then starts the server again.
     */
    private @NotNull AnAction createDownloadAction(@NotNull String reason,
                                                   @Nullable Runnable startAgain,
                                                   @Nullable Project project) {
        return NotificationAction.create(LanguageServerBundle.message("runtimes.download.action"),
                (event, notification) -> new Task.Backgroundable(project,
                        LanguageServerBundle.message("runtimes.download.title"), true) {
                    @Override
                    public void run(@NotNull ProgressIndicator indicator) {
                        // As by the same action of another server
                        var installed = findInstalledRuntime() != null
                                || NodejsInstallation.askAndInstall(version, reason, project, indicator).isPresent();
                        if (!installed) {
                            // The notification stays, for a later try
                            return;
                        }
                        notification.expire();
                        if (startAgain != null) {
                            ApplicationManager.getApplication().invokeLater(startAgain,
                                    project != null ? project.getDisposed() : Conditions.alwaysFalse());
                        } else {
                            Notifications.Bus.notify(new Notification(
                                    ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID,
                                    LanguageServerBundle.message("runtimes.download.installed.title"),
                                    LanguageServerBundle.message("runtimes.download.installed.start.again"),
                                    NotificationType.INFORMATION), project);
                        }
                    }
                }.queue());
    }

    /**
     * Runs the command again with the Node.js which LSP4IJ installed first on the PATH, when the given outcome is the
     * one of a runtime which doesn't run or which the server doesn't support. If it then runs, the context keeps that
     * PATH. It doesn't when the command names the runtime by its path, or when a version manager puts its own first.
     *
     * @return the outcome with the runtime which the server gets.
     */
    private @NotNull ExecTask.Outcome useInstalledRuntime(@NotNull ExecTask exec,
                                                          @NotNull InstallerContext context,
                                                          @NotNull ExecTask.Outcome outcome) {
        var installed = findInstalledRuntime();
        if (installed == null) {
            return outcome;
        }
        if (isSupported(outcome)) {
            return outcome;
        }
        checkCanceled();
        Map<String, String> environment = context.getEnvironment();
        String runtimePath = getRuntimePath(installed, environment);
        context.setEnvironment(withPath(environment, runtimePath));
        putRuntimeProgram(context);
        var again = exec.runWithoutLock(context);
        var foundAgain = findVersion(again);
        if (again.succeeded() && foundAgain != null && foundAgain.text().equals(installed.version().text())) {
            context.setRuntimePath(runtimePath);
            context.print("Node.js " + installed.version().text() + " in " + installed.home() + " is used.");
            context.log(Level.INFO, "using Node.js " + installed.version().text() + " in " + installed.home()
                    + ", as the one of the PATH " + (outcome.succeeded() ? "isn't supported" : "doesn't run"));
            return again;
        }
        context.setEnvironment(environment);
        putRuntimeProgram(context);
        return outcome;
    }

    private static @NotNull String getRuntimePath(@NotNull InstalledRuntimes.InstalledRuntime installed,
                                                  @NotNull Map<String, String> environment) {
        String path = CommandUtils.getVariable(environment, "PATH");
        return installed.binDirectory() + (path != null && !path.isEmpty() ? File.pathSeparator + path : "");
    }

    private static @NotNull Map<String, String> withPath(@NotNull Map<String, String> environment,
                                                         @NotNull String path) {
        Map<String, String> result = new HashMap<>(environment);
        if (SystemInfo.isWindows) {
            // As Path
            result.keySet().removeIf("PATH"::equalsIgnoreCase);
        }
        result.put("PATH", path);
        return result;
    }

    /**
     * Returns the newest Node.js which LSP4IJ installed and which the server supports, or null when there is none, or
     * when this task checks another runtime.
     */
    private @Nullable InstalledRuntimes.InstalledRuntime findInstalledRuntime() {
        var range = version != null ? RuntimeVersionRange.parse(version) : null;
        return !programs.contains("node") || version != null && range == null ? null
                : InstalledRuntimes.getInstance().find(range).orElse(null);
    }

    /**
     * Returns the version which the command printed, or null: java -version prints its version on the standard error.
     */
    private static @Nullable RuntimeVersion findVersion(@NotNull ExecTask.Outcome outcome) {
        return outcome.printed().stream()
                .map(RuntimeVersion::find)
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
    }

    private void putRuntimeProgram(@NotNull InstallerContext context) {
        if (!programs.isEmpty()) {
            context.putProperty(RUNTIME_PROGRAM_PROPERTY, getRuntimeProgram(programs,
                    context.getProperty(InstallerContext.SERVER_COMMAND_PROGRAM_PROPERTY), context.getEnvironment()));
        }
    }

    /**
     * Returns the command as an exec, which runs where the server starts, before a start, unless the task says where.
     */
    private @NotNull ExecTask createExec(int timeoutMillis) {
        return new ExecTask(getId(), getName(), null, null, command, workingDir, timeoutMillis, true,
                getServerInstallerDeclaration());
    }

    /**
     * Returns why the command can't say whether the runtime runs, or null if it can: it is empty, as one without a
     * command for this OS, or has a property which the context doesn't have, as {@code ${runtime.program}} without a
     * program.
     */
    private @Nullable String getCommandError(@NotNull ExecTask exec, @NotNull InstallerContext context) {
        return command.isEmpty() ? "it has no command for this OS" : exec.getUnresolvedPropertyError(context);
    }

    private @NotNull List<String> resolveCommand(@NotNull InstallerContext context) {
        return command.stream()
                .map(argument -> CommandUtils.resolveCommandLine(context.resolveValues(argument), context.getProject()))
                .toList();
    }

    /**
     * Looks up the runtime as {@link #run} does, for the list of the runtimes (#3007): it runs the same command, for a
     * shorter time, and says what it finds without a message. It installs, sets and creates nothing, not even the
     * directory where the command runs. Not on the EDT.
     *
     * @param context        the context of a start of the server.
     * @param cache          what the other servers of the list found.
     * @param checkedAtStart whether the start of the server runs this task, and so can use the Node.js of LSP4IJ.
     * @return what is found.
     */
    @NotNull RuntimeLookup lookUp(@NotNull InstallerContext context,
                                  @NotNull RuntimeLookup.Cache cache,
                                  boolean checkedAtStart) {
        var lookup = lookUpInEnvironment(context, cache);
        if (!checkedAtStart) {
            // Its start never looks for the Node.js of LSP4IJ
            return switch (lookup.state()) {
                case MISSING, DOES_NOT_RUN, TOO_OLD, TOO_NEW -> findInstalledRuntime() != null
                        || isDownloadable(context)
                        ? lookup.withProblem(LanguageServerBundle.message("runtimes.problem.old.installer")) : lookup;
                case FOUND, NOT_CHECKED -> lookup;
            };
        }
        var installed = switch (lookup.state()) {
            case MISSING, DOES_NOT_RUN, TOO_OLD, TOO_NEW -> findInstalledRuntime();
            case FOUND, NOT_CHECKED -> null;
        };
        if (installed == null) {
            return switch (lookup.state()) {
                case MISSING, DOES_NOT_RUN, TOO_OLD, TOO_NEW ->
                        isDownloadable(context) ? lookup.asDownloadable() : lookup;
                case FOUND, NOT_CHECKED -> lookup;
            };
        }
        // The one which the server then starts with
        Map<String, String> environment = context.getEnvironment();
        context.setEnvironment(withPath(environment, getRuntimePath(installed, environment)));
        try {
            var again = lookUpInEnvironment(context, cache);
            return again.state() == RuntimeLookup.State.FOUND
                    && installed.version().text().equals(again.version()) ? again : lookup;
        } finally {
            context.setEnvironment(environment);
        }
    }

    private @NotNull RuntimeLookup lookUpInEnvironment(@NotNull InstallerContext context,
                                                       @NotNull RuntimeLookup.Cache cache) {
        putRuntimeProgram(context);
        // Not the timeout of the task, as servers which run the same command share what it says
        var exec = createExec(LOOKUP_TIMEOUT_MILLIS);
        List<String> resolved = resolveCommand(context);
        String runtimeName = runtime != null ? runtime : resolved.isEmpty() ? "" : resolved.get(0);
        String error = getCommandError(exec, context);
        if (error != null) {
            return notChecked(runtimeName, error);
        }
        Path directory;
        try {
            directory = ExecTask.getWorkingDir(workingDir, context);
        } catch (InvalidPathException e) {
            return notChecked(runtimeName, e.getMessage());
        }
        if (directory == null || !Files.isDirectory(directory)) {
            // Where an exec would create it
            return notChecked(runtimeName, LanguageServerBundle.message("runtimes.problem.no.directory",
                    directory != null ? directory : ""));
        }
        var run = new RuntimeLookup.Run(resolved, directory, context.getEnvironment());
        var result = cache.results.get(run);
        if (result == null) {
            result = lookUp(run, exec, context);
            cache.results.put(run, result);
        }
        return describe(runtimeName, result);
    }

    /**
     * Returns the file of the program of the given run, or null when none is found: one with a relative path, as
     * {@code .venv/bin/python}, is in the directory where it runs.
     */
    private static @Nullable Path findProgram(@NotNull RuntimeLookup.Run run) {
        String program = run.command().get(0);
        if (program.contains("/") || program.contains("\\")) {
            try {
                program = run.directory().resolve(program).toString();
            } catch (InvalidPathException e) {
                return null;
            }
        }
        return RuntimeVersionManager.findProgram(program, run.environment());
    }

    private static @NotNull RuntimeLookup.Result lookUp(@NotNull RuntimeLookup.Run run,
                                                        @NotNull ExecTask exec,
                                                        @NotNull InstallerContext context) {
        Path path = findProgram(run);
        var outcome = exec.runWithoutLock(context);
        checkCanceled();
        var manager = path != null ? RuntimeVersionManager.ofShim(path, run.environment()) : null;
        Path executable = manager != null ? manager.findExecutable(run.environment()) : null;
        String target = executable != null
                ? manager.which(executable, path, run.directory(), run.environment(), LOOKUP_TIMEOUT_MILLIS,
                ProgressManager.getGlobalProgressIndicator()) : null;
        checkCanceled();
        return new RuntimeLookup.Result(outcome,
                path != null ? path.toAbsolutePath().normalize() : null,
                manager != null ? manager.getId() : null,
                target);
    }

    private @NotNull RuntimeLookup describe(@NotNull String runtimeName, @NotNull RuntimeLookup.Result result) {
        var outcome = result.outcome();
        var found = findVersion(outcome);
        var range = version != null ? RuntimeVersionRange.parse(version) : null;
        RuntimeLookup.State state;
        String problem = null;
        if (!outcome.succeeded()) {
            state = result.path() == null ? RuntimeLookup.State.MISSING : RuntimeLookup.State.DOES_NOT_RUN;
            problem = outcome.output() != null ? outcome.reason() + ": " + outcome.output() : outcome.reason();
        } else if (version != null && range == null) {
            state = RuntimeLookup.State.NOT_CHECKED;
            problem = LanguageServerBundle.message("runtimes.problem.no.range", version);
        } else if (range != null && found == null) {
            state = RuntimeLookup.State.NOT_CHECKED;
            problem = LanguageServerBundle.message("runtimes.problem.no.version");
        } else if (range != null && range.isTooOld(found)) {
            state = RuntimeLookup.State.TOO_OLD;
        } else if (range != null && range.isTooNew(found)) {
            state = RuntimeLookup.State.TOO_NEW;
        } else {
            state = RuntimeLookup.State.FOUND;
        }
        return new RuntimeLookup(runtimeName, state, found != null ? found.text() : null, result.path(),
                result.shimOf(), result.shimTarget(), version, problem);
    }

    private @NotNull RuntimeLookup notChecked(@NotNull String runtimeName, @Nullable String problem) {
        return new RuntimeLookup(runtimeName, RuntimeLookup.State.NOT_CHECKED, null, null, null, null, version,
                problem);
    }

    /**
     * Ends a start which was cancelled: the one of a debug session, whose task has an indicator, which the start of a
     * language server doesn't have.
     */
    private static void checkCanceled() {
        var indicator = ProgressManager.getGlobalProgressIndicator();
        if (indicator != null) {
            indicator.checkCanceled();
        }
    }

    /**
     * Returns true unless the program of the server is a shim of a version manager which fails, as the project sets no
     * version of its tool, though the runtime runs: the {@code ruby} which the PATH finds then can be the one of the
     * system, while {@code rdbg} is only in the Ruby of mise (#2968). The start says so, and offers to set the version.
     * Not for a task with an {@code onFail}, which is for a runtime which doesn't run.
     */
    private boolean checkServerProgram(@NotNull InstallerContext context) {
        Project project = context.getProject();
        if (project == null || getOnFail() != null
                || !(context.getProperty(InstallerContext.SERVER_COMMAND_PROGRAM_PROPERTY) instanceof String program)
                || program.isBlank() || program.equals(context.getProperty(RUNTIME_PROGRAM_PROPERTY))) {
            return true;
        }
        var fix = findVersionFixOfUnsetVersion(program, ExecTask.getWorkingDir(workingDir, context), project,
                context.getEnvironment(), PROGRAM_TIMEOUT_MILLIS);
        checkCanceled();
        if (fix == null) {
            return true;
        }
        String runtimeName = runtime != null ? runtime : program;
        fail(context, LanguageServerBundle.message("server.installer.version.not.set.title",
                        getServerInstallerDeclaration().getNameWithKind(), project.getName()),
                getUnsetVersionContent(program, runtimeName, fix),
                List.of(createSetVersionAction(fix, runtimeName, context.getStartAgain(), project, program)), false);
        return false;
    }

    /**
     * Returns why the given program, a shim, doesn't run, and what the action does which sets the version, in HTML.
     */
    static @NotNull String getUnsetVersionContent(@NotNull String program,
                                                  @NotNull String runtimeName,
                                                  @NotNull VersionFix fix) {
        return LanguageServerBundle.messageHtmlBody("server.installer.version.not.set.content", program,
                fix.manager().getId(), runtimeName, HtmlChunk.text(getSetVersionText(runtimeName, fix)).italic(),
                fix.commandText());
    }

    /**
     * Says that the runtime doesn't run in the given directory, why, and how to make it run: before a start, the start
     * reports it, and otherwise a notification shows it.
     */
    private void report(@NotNull InstallerContext context, @Nullable Path directory, @NotNull ExecTask.Outcome outcome) {
        @Nullable Project project = context.getProject();
        List<String> resolved = resolveCommand(context);
        String program = resolved.isEmpty() ? "" : resolved.get(0);
        String runtimeName = runtime != null ? runtime : program;
        boolean beforeStart = context.getAction() == InstallerContext.InstallerAction.START;
        VersionFix fix = project != null ? findVersionFix(program, directory, project, context.getEnvironment()) : null;
        String content = getMessage(String.join(" ", resolved), program, runtimeName, directory, beforeStart,
                outcome, fix);
        List<AnAction> actions = new ArrayList<>();
        if (fix != null && project != null) {
            actions.add(createSetVersionAction(fix, runtimeName, beforeStart ? context.getStartAgain() : null, project,
                    null));
        }
        if (isDownloadable(context)) {
            actions.add(createDownloadAction(LanguageServerBundle.message("runtimes.download.reason.missing",
                            getServerInstallerDeclaration().getNameWithKind()),
                    beforeStart ? context.getStartAgain() : null, project));
        }
        fail(context, LanguageServerBundle.message("server.installer.runtime.does.not.run.title", runtimeName),
                content, actions, false);
    }

    /**
     * Says that this task failed, with the given title, in plain text, the given content, in HTML, and the given
     * actions: before a start, the start reports it, and otherwise a notification shows it, as the one of a showMessage
     * without actions.
     */
    private static void fail(@NotNull InstallerContext context,
                             @NotNull String title,
                             @NotNull String content,
                             @NotNull List<AnAction> actions,
                             boolean installerError) {
        context.printError(title + ": " + ShowMessageTask.toPlainText(content));
        // The name of the runtime, or of the installer, comes from the installer, which the user can write
        String htmlTitle = escapeXmlEntities(title);
        if (context.getAction() == InstallerContext.InstallerAction.START) {
            var failure = new InstallerContext.StartFailure(htmlTitle, content, actions);
            if (installerError) {
                context.setInstallerError(failure);
            } else {
                context.setStartFailure(failure);
            }
            return;
        }
        // The links of the message, as the page of the runtime, are actions after the one which sets a version (#2655)
        var message = NotificationLinks.extract(content);
        var notification = new Notification(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID, htmlTitle,
                message.html(), NotificationType.ERROR);
        actions.forEach(notification::addAction);
        notification.addActions(message.actions());
        // The installation ends with this notification, in place of the one of its end, so it has the actions of that
        // one, as Show Installer Output (#2772), and goes to the page which started it, as the balloon of the Settings
        // dialog, which hides those of the IDE, as the notification of a showMessage does
        context.getNotificationActions().forEach(notification::addAction);
        var preparer = context.getNotificationPreparer();
        if (preparer != null) {
            preparer.accept(notification);
        }
        Notifications.Bus.notify(notification, context.getProject());
        var listener = context.getNotificationListener();
        if (listener != null) {
            listener.accept(notification);
        }
        // As a showMessage without actions: no second notification says it
        context.setShowNotification(false);
        context.setMessageShown();
    }

    /**
     * Returns the message which says that the runtime doesn't run in the given directory, and how to make it run.
     */
    @VisibleForTesting
    @NotNull String getMessage(@NotNull String commandText,
                               @NotNull String program,
                               @NotNull String runtimeName,
                               @Nullable Path directory,
                               boolean beforeStart,
                               @NotNull ExecTask.Outcome outcome,
                               @Nullable VersionFix fix) {
        String serverName = escapeXmlEntities(getServerInstallerDeclaration().getName());
        String runtimeText = escapeXmlEntities(runtimeName);
        String programText = escapeXmlEntities(program);
        var message = new StringBuilder("<p><code>").append(escapeXmlEntities(commandText)).append("</code> failed");
        if (directory != null) {
            message.append(" in <code>").append(escapeXmlEntities(directory.toString())).append("</code>, ")
                    .append(beforeStart ? "where <code>" + serverName + "</code> starts" : "where the installer runs it");
        }
        if (outcome.reason() != null) {
            message.append(": it ").append(escapeXmlEntities(outcome.reason()));
        }
        message.append(".</p>");
        if (outcome.output() != null) {
            // What the command said, as the version which a shim of a version manager doesn't have
            message.append("<p>It printed:<br><code>")
                    .append(escapeXmlEntities(outcome.output()).replace("\n", "<br>"))
                    .append("</code></p>");
        }
        message.append("<p><code>").append(serverName).append("</code> needs ")
                .append(url != null ? "<a href=\"" + escapeXmlEntities(url) + "\">" + runtimeText + "</a>"
                        : runtimeText)
                .append(". Install it, and make sure that <code>").append(programText).append("</code> is in your PATH. ")
                .append("With a version manager such as <a href=\"").append(RuntimeVersionManager.MISE.getUrl())
                .append("\">mise</a> or <a href=\"").append(RuntimeVersionManager.ASDF.getUrl())
                .append("\">asdf</a>, whose <code>").append(programText)
                .append("</code> takes its version from the directory, set a ").append(runtimeText)
                .append(" version for that directory, or a global one.</p>");
        if (fix != null) {
            message.append("<p><code>").append(programText).append("</code> is a shim of ")
                    .append(fix.manager().getId()).append(", which has ").append(runtimeText).append(" ")
                    .append(escapeXmlEntities(fix.version())).append(": <i>")
                    .append(escapeXmlEntities(getSetVersionText(runtimeName, fix)))
                    .append("</i> runs <code>").append(escapeXmlEntities(fix.commandText()))
                    .append("</code> in the directory of the project, which records the version there.</p>");
        }
        return message.toString();
    }

    static @NotNull String getSetVersionText(@NotNull String runtimeName, @NotNull VersionFix fix) {
        return LanguageServerBundle.message("server.installer.version.set.action", runtimeName, fix.version());
    }

    /**
     * Returns the name of the runtime, as {@code Ruby}, or null if the task doesn't name it.
     */
    @Nullable String getRuntime() {
        return runtime;
    }

    /**
     * Returns the version of the tool which a version manager can set for the project, so that the given program runs
     * in the given directory, or null: the program must be a shim of a version manager that {@code versionManagers}
     * names, which has a version of its tool installed, and the server must start in the project, where a version set
     * for the project applies.
     */
    @VisibleForTesting
    @Nullable VersionFix findVersionFix(@NotNull String program,
                                        @Nullable Path directory,
                                        @NotNull Project project,
                                        @NotNull Map<String, String> environment) {
        var shim = findShim(program, directory, project, environment);
        if (shim == null) {
            return null;
        }
        var installed = shim.manager().installedVersions(shim.executable(), shim.tool(), shim.projectDir(),
                environment);
        return createVersionFix(shim, RuntimeVersionManager.newest(installed), environment);
    }

    /**
     * Returns the version of the tool which a version manager can set for the project, so that the given program, as
     * the {@code rdbg} of the Ruby of mise, runs there, or null (#2865): the program must be a shim as for
     * {@link #findVersionFix}, which fails since the project sets no version, and the version is one which has the
     * program, as the shim says.
     *
     * @param directory     the directory where the server starts, or null for the one of the project.
     * @param timeoutMillis how long the program may run.
     */
    @Nullable VersionFix findVersionFixOfUnsetVersion(@NotNull String program,
                                                      @Nullable Path directory,
                                                      @NotNull Project project,
                                                      @NotNull Map<String, String> environment,
                                                      int timeoutMillis) {
        var shim = findShim(program, directory, project, environment);
        if (shim == null || PROGRAMS_WHICH_WAIT.contains(shim.program())) {
            return null;
        }
        // Where the server starts, which can have a version of its own below the project. The program runs only if none
        // is set: it can be one which doesn't know --version, and waits for its client
        Path startDirectory = directory != null ? directory : shim.projectDir();
        if (shim.manager().setsNoVersion(shim.executable(), shim.tool(), startDirectory, environment)
                != ThreeState.YES) {
            return null;
        }
        var output = RuntimeVersionManager.run(List.of(shim.program().toString(), "--version"), startDirectory,
                environment, timeoutMillis);
        if (output != null && output.isTimeout()) {
            PROGRAMS_WHICH_WAIT.add(shim.program());
        }
        if (output == null || output.isTimeout() || output.getExitCode() == 0) {
            return null;
        }
        String version = shim.manager().versionToSet(output.getStderr() + "\n" + output.getStdout(), shim.tool());
        return createVersionFix(shim, version, environment);
    }

    /**
     * Returns the newest version of the tool which the version manager has, to set for the project before the given
     * program, as {@code gem}, installs the server, or null (#2968): the program must be a shim as for
     * {@link #findVersionFix}, and the project sets no version. The shim then doesn't fail, as mise runs the program
     * of the system instead, which installs the server for another runtime than the one of the project.
     */
    @Nullable VersionFix findVersionFixBeforeInstall(@NotNull String program,
                                                     @NotNull Project project,
                                                     @NotNull Map<String, String> environment) {
        var shim = findShim(program, null, project, environment);
        if (shim == null || shim.manager().setsNoVersion(shim.executable(), shim.tool(), shim.projectDir(),
                environment) != ThreeState.YES) {
            return null;
        }
        var installed = shim.manager().installedVersions(shim.executable(), shim.tool(), shim.projectDir(),
                environment);
        return createVersionFix(shim, RuntimeVersionManager.newest(installed), environment);
    }

    /**
     * Returns whether the project sets no version of the tool, as the version manager says whose shim the given program
     * is, before a version is set, which must not replace the one that the user set meanwhile (#2865): unsure if the
     * version manager doesn't say it, or if the program is no shim anymore.
     */
    @NotNull ThreeState setsNoVersion(@NotNull String program,
                          @NotNull Project project,
                          @NotNull Map<String, String> environment) {
        var shim = findShim(program, null, project, environment);
        return shim == null ? ThreeState.UNSURE
                : shim.manager().setsNoVersion(shim.executable(), shim.tool(), shim.projectDir(), environment);
    }

    /**
     * A program which is a shim of a version manager that {@code versionManagers} names.
     *
     * @param program    the file of the shim.
     * @param manager    the version manager.
     * @param executable the program of the version manager.
     * @param tool       the name of the tool for the version manager.
     * @param projectDir the directory of the project.
     */
    record Shim(@NotNull Path program,
                        @NotNull RuntimeVersionManager manager,
                        @NotNull Path executable,
                        @NotNull String tool,
                        @NotNull Path projectDir) {
    }

    @Nullable Shim findShim(@NotNull String program,
                                    @Nullable Path directory,
                                    @NotNull Project project,
                                    @NotNull Map<String, String> environment) {
        if (versionManagers.isEmpty()) {
            return null;
        }
        var projectDirectory = ProjectUtil.guessProjectDir(project);
        if (projectDirectory == null || !projectDirectory.isInLocalFileSystem()) {
            return null;
        }
        Path projectDir = projectDirectory.toNioPath().toAbsolutePath().normalize();
        if (directory != null && !directory.toAbsolutePath().normalize().startsWith(projectDir)) {
            // Outside the project, a version set for the project doesn't apply
            return null;
        }
        Path file = RuntimeVersionManager.findProgram(program, environment);
        RuntimeVersionManager manager = file != null ? RuntimeVersionManager.ofShim(file, environment) : null;
        String tool = manager != null ? versionManagers.get(manager.getId()) : null;
        Path executable = tool != null ? manager.findExecutable(environment) : null;
        return executable != null ? new Shim(file, manager, executable, tool, projectDir) : null;
    }

    private static @Nullable VersionFix createVersionFix(@NotNull Shim shim,
                                                         @Nullable String version,
                                                         @NotNull Map<String, String> environment) {
        return version == null ? null : new VersionFix(shim.manager(), version,
                shim.manager().useCommand(shim.executable(), shim.tool(), version, shim.projectDir(), environment),
                shim.projectDir(), environment);
    }

    /**
     * Returns the program of the runtime, which a task with a {@code program} runs as {@code ${runtime.program}}: the
     * program of the server's command when it is one of the runtime's, as a command which starts the path of its
     * {@code node}, or its {@code nodejs}, so that the check runs the program which the server runs; and otherwise the
     * first of the runtime's programs which the PATH of the server's environment finds, as for an npm script which
     * starts with {@code #!/usr/bin/env node}, or the first one if the PATH finds none, whose check then fails.
     *
     * @param programs      the names of the runtime's program, as {@code node} and {@code nodejs}.
     * @param serverProgram the program of the server's command, or null if it is unknown.
     * @param environment   the environment of the server, whose PATH finds the runtime's program.
     * @return the program of the runtime.
     */
    @VisibleForTesting
    static @NotNull String getRuntimeProgram(@NotNull List<String> programs,
                                             @Nullable Object serverProgram,
                                             @NotNull Map<String, String> environment) {
        if (serverProgram instanceof String path && !path.isBlank()) {
            String name = path.substring(Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1);
            String lowerCase = name.toLowerCase(Locale.ROOT);
            for (String extension : List.of(".exe", ".cmd", ".bat")) {
                if (lowerCase.endsWith(extension)) {
                    name = name.substring(0, name.length() - extension.length());
                    break;
                }
            }
            String serverName = name;
            if (programs.stream().anyMatch(serverName::equalsIgnoreCase)) {
                return path;
            }
        }
        return programs.stream()
                .filter(program -> RuntimeVersionManager.findProgram(program, environment) != null)
                .findFirst()
                .orElse(programs.get(0));
    }

    /**
     * Returns the action which sets the version of the given fix for the project, in the background, and then starts
     * the server again with the given runnable, if there is one.
     *
     * @param unsetProgram the program which doesn't run since no version is set, so that one which was set meanwhile
     *                     stays, or null to set the version in place of one which doesn't run.
     */
    private @NotNull AnAction createSetVersionAction(@NotNull VersionFix fix,
                                                     @NotNull String runtimeName,
                                                     @Nullable Runnable startAgain,
                                                     @NotNull Project project,
                                                     @Nullable String unsetProgram) {
        return NotificationAction.createSimpleExpiring(getSetVersionText(runtimeName, fix),
                () -> new Task.Backgroundable(project, getSetVersionText(runtimeName, fix), false) {
                    @Override
                    public void run(@NotNull ProgressIndicator indicator) {
                        if (unsetProgram != null) {
                            setUnsetVersion(fix, runtimeName, unsetProgram, () -> startAgain, project, null);
                        } else {
                            var before = findLanguageServers(fix, project);
                            if (setVersion(fix, runtimeName, () -> startAgain, project)) {
                                checkServersOfTheTool(fix, runtimeName, project, null, before);
                            }
                        }
                    }
                }.queue());
    }

    /**
     * Sets the version of the given fix for the project, unless one was set meanwhile, which stays, says how it went,
     * goes on with the runnable which the given supplier gives then, and checks the other servers of the runtime again.
     * Not on the EDT.
     *
     * @param program the shim which doesn't run since no version is set.
     * @param asker   the installer whose question offers the version, which is checked with the others if there is no
     *                runnable, as after Not now, or null for none.
     */
    void setUnsetVersion(@NotNull VersionFix fix,
                         @NotNull String runtimeName,
                         @NotNull String program,
                         @NotNull Supplier<@Nullable Runnable> whenSet,
                         @NotNull Project project,
                         @Nullable ServerInstallerBase asker) {
        // Before the check, as it runs the version manager for each server: a version set meanwhile stays
        var before = findLanguageServers(fix, project);
        switch (setsNoVersion(program, project, fix.environment())) {
            case YES -> {
                var next = new AtomicReference<@Nullable Runnable>();
                if (setVersion(fix, runtimeName, () -> {
                    next.set(whenSet.get());
                    return next.get();
                }, project)) {
                    checkServersOfTheTool(fix, runtimeName, project, next.get() != null ? asker : null, before);
                }
            }
            case NO -> goOn(whenSet);
            case UNSURE -> notifyUnsure(fix, runtimeName, project);
        }
    }

    /**
     * Says that the version isn't set, since it could replace one which the project sets.
     */
    private static void notifyUnsure(@NotNull VersionFix fix, @NotNull String runtimeName, @NotNull Project project) {
        Notifications.Bus.notify(new Notification(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID,
                escapeXmlEntities(LanguageServerBundle.message("server.installer.version.unsure.title",
                        runtimeName, fix.version())),
                LanguageServerBundle.messageHtmlBody("server.installer.version.unsure.content", fix.commandText(),
                        fix.manager().getId(), runtimeName),
                NotificationType.ERROR), project);
    }

    static void goOn(@NotNull Supplier<@Nullable Runnable> whenSet) {
        var next = whenSet.get();
        if (next != null) {
            ApplicationManager.getApplication().invokeLater(next);
        }
    }

    /**
     * Returns the language servers of the project whose runtime is the tool of the given fix, before it is set.
     */
    private @NotNull LanguageServersOfTool findLanguageServers(@NotNull VersionFix fix, @NotNull Project project) {
        String manager = fix.manager().getId();
        String tool = versionManagers.get(manager);
        return LanguageServersOfTool.find(this, fix.manager(), project,
                installer -> tool != null && usesTool(installer.getDeclaredInstaller(), manager, tool));
    }

    /**
     * Checks the servers of the project again whose runtime is the tool of which the given version was set, as another
     * runtime applies to them from then on, with other packages (#2968), and restarts the language servers which run
     * already, if that version has another program of them (#2973). It runs their checks, so not on the EDT.
     *
     * @param except an installer which goes on by itself, or null for none.
     * @param before the language servers of the tool from before the version was set.
     */
    private void checkServersOfTheTool(@NotNull VersionFix fix,
                                       @NotNull String runtimeName,
                                       @NotNull Project project,
                                       @Nullable ServerInstallerBase except,
                                       @NotNull LanguageServersOfTool before) {
        String manager = fix.manager().getId();
        String tool = versionManagers.get(manager);
        if (tool == null || project.isDisposed()) {
            return;
        }
        Stream.concat(
                        LanguageServersRegistry.getInstance().getServerDefinitions(project).stream()
                                .map(LanguageServerDefinition::getServerInstaller),
                        DebugAdapterManager.getInstance().getDebugAdapterServers(project).stream()
                                .map(DebugAdapterServerDefinition::getServerInstaller))
                .filter(ServerInstallerBase.class::isInstance)
                .map(ServerInstallerBase.class::cast)
                .filter(installer -> installer != except && usesTool(installer.getDeclaredInstaller(), manager, tool))
                .forEach(installer -> {
                    if (installer.checkAgainAfterVersionSet(project)) {
                        // What it says is from before the version, as "Cannot start server" after Not now
                        before.notInstalled().stream().filter(server -> server.installer() == installer)
                                .forEach(server -> server.message().expire());
                    }
                });
        before.restartRunning(fix, runtimeName, project);
    }

    private static boolean usesTool(@Nullable ServerInstallerDescriptor descriptor,
                                    @NotNull String manager,
                                    @NotNull String tool) {
        InstallerTask start = descriptor != null ? descriptor.getStart() : null;
        for (InstallerTask task = start; task != null; task = task.getOnSuccess()) {
            if (task instanceof CheckRuntimeTask checkRuntime
                    && tool.equals(checkRuntime.versionManagers.get(manager))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Sets the version of the given fix for the project, says how it went, and starts the server again with the
     * runnable which the given supplier gives once it is set, if there is one.
     */
    @VisibleForTesting
    static boolean setVersion(@NotNull VersionFix fix,
                              @NotNull String runtimeName,
                              @NotNull Supplier<@Nullable Runnable> whenSet,
                              @NotNull Project project) {
        var output = RuntimeVersionManager.run(fix.command(), fix.projectDir(), fix.environment());
        String commandText = "<code>" + escapeXmlEntities(fix.commandText()) + "</code>";
        boolean set = output != null && output.getExitCode() == 0 && !output.isTimeout();
        Runnable startAgain = set ? whenSet.get() : null;
        Notification notification;
        if (set) {
            notification = new Notification(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID,
                    escapeXmlEntities(runtimeName + " " + fix.version() + " is set for the project"),
                    commandText + " ran in the directory of the project." + (startAgain != null ? "" :
                            " Start the server again, as with a new debug session."),
                    NotificationType.INFORMATION);
        } else {
            String error = output == null ? "it couldn't run" : output.isTimeout() ? "it didn't end in time"
                    : "it exited with " + output.getExitCode() + (output.getStderr().isBlank() ? "" :
                    ":<br>" + escapeXmlEntities(output.getStderr().strip()).replace("\n", "<br>"));
            notification = new Notification(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID,
                    escapeXmlEntities(runtimeName + " " + fix.version() + " isn't set for the project"),
                    commandText + " failed in the directory of the project: " + error,
                    NotificationType.ERROR);
        }
        Notifications.Bus.notify(notification, project);
        if (set && startAgain != null) {
            ApplicationManager.getApplication().invokeLater(startAgain, project.getDisposed());
        }
        return set;
    }
}
