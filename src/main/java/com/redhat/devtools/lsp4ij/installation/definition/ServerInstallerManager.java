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
package com.redhat.devtools.lsp4ij.installation.definition;

import com.intellij.ide.actions.ShowLogAction;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.extensions.ExtensionPointListener;
import com.intellij.openapi.extensions.PluginDescriptor;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.ServerMessageHandler;
import com.redhat.devtools.lsp4ij.installation.ConsoleProvider;
import com.redhat.devtools.lsp4ij.installation.PrintableProgressIndicator;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.CheckRuntimeTask;
import com.redhat.devtools.lsp4ij.installation.updates.InstalledReleases;
import com.redhat.devtools.lsp4ij.internal.NotificationLinks;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import java.util.function.Consumer;
import kotlinx.coroutines.CoroutineScope;
import kotlinx.coroutines.CoroutineScopeKt;
import kotlinx.coroutines.JobKt;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.PropertyKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.logging.Level;

/**
 * Manages the installation of Language Servers(LSP) and Debug Adapter Protocol (DAP) servers
 * for a given IntelliJ project.
 * <p>
 * This manager handles the registration of installer task factories, parses server installer
 * JSON descriptors, and executes the declared tasks (e.g., check or run).
 * </p>
 * <p>
 * Typical use includes verifying the presence of a server or triggering its installation
 * when missing, based on user-defined configurations.
 * </p>
 * <p>
 * This class is registered as a application-level service and can be obtained via
 * {@link #getInstance()}.
 * </p>
 */
public class ServerInstallerManager extends InstallerTaskRegistry implements Disposable {

    private static final Logger LOGGER = LoggerFactory.getLogger(ServerInstallerManager.class);

    // The scope of the extension point listener, which dispose() cancels, so that it ends with this service, as with a
    // Disposable as its parent: ExtensionPoint's overload with a scope is public, unlike ExtensionPointName's, which
    // is internal up to 2026.2 (#2274), and the one with a Disposable is deprecated (#1971). The CoroutineScope that a
    // service can get in its constructor ends earlier: when LSP4IJ is unloaded, before the extensions of the plugins
    // unloaded with it are removed
    private final CoroutineScope extensionPointListenerScope = CoroutineScopeKt.CoroutineScope(JobKt.Job(null));

    private ServerInstallerManager() {
        super();
        var beans = InstallerTaskFactoryPointBean.EP_NAME.getExtensions();
        for (InstallerTaskFactoryPointBean bean : beans) {
            registerFactoryFromBean(bean);
        }
        InstallerTaskFactoryPointBean.EP_NAME.getPoint().addExtensionPointListener(extensionPointListenerScope, false,
                new ExtensionPointListener<>() {
                    @Override
                    public void extensionAdded(@NotNull InstallerTaskFactoryPointBean bean,
                                               @NotNull PluginDescriptor pluginDescriptor) {
                        registerFactoryFromBean(bean);
                    }

                    @Override
                    public void extensionRemoved(@NotNull InstallerTaskFactoryPointBean bean,
                                                 @NotNull PluginDescriptor pluginDescriptor) {
                        unregisterFactory(bean.type);
                    }
                });
    }

    private void registerFactoryFromBean(@NotNull InstallerTaskFactoryPointBean bean) {
        try {
            registerFactory(bean.type, bean.getInstance());
        } catch (Exception e) {
            LOGGER.warn("Failed to instantiate installerTaskFactory for type='{}'", bean.type, e);
        }
    }

    @Override
    public void dispose() {
        // Removes the extension point listener
        CoroutineScopeKt.cancel(extensionPointListenerScope, null);
    }

    /**
     * Returns the server installer manager instance for the given project.
     *
     * @return the server installer manager instance for the given project.
     */
    public static ServerInstallerManager getInstance() {
        return ApplicationManager.getApplication().getService(ServerInstallerManager.class);
    }

    private static @NotNull Notification getNotification(@NotNull ServerInstallerDescriptor installerDescriptor,
                                                         @NotNull InstallerContext context,
                                                         boolean hasError) {
        var message = NotificationLinks.extract(getMessage(context));
        // A warning of a task, as a download which installed the fixed version of its 'url' (#1961)
        boolean hasWarning = context.getStatus().stream().anyMatch(item -> item.level() == Level.WARNING);
        var notification = new Notification(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID,
                getNotificationTitle(installerDescriptor, context.getAction(), hasError),
                message.html(),
                hasError ? NotificationType.ERROR : hasWarning ? NotificationType.WARNING : NotificationType.INFORMATION);
        // The links of the messages of the tasks, as the documentation of a key of the installer, are actions, before
        // those which show what the installation printed (#2655)
        notification.addActions(message.actions());
        // Those of an installation however it ended, as Show Installer Output of a language server, which shows the
        // steps of a success too (#2772)
        context.getNotificationActions().forEach(notification::addAction);
        if (hasError) {
            // What the installation printed, and the IDE's log, which has each step, as its command, its exit code and
            // the output of a step which failed (#2296)
            context.getFailureNotificationActions().forEach(notification::addAction);
            if (ShowLogAction.isSupported()) {
                notification.addAction(ShowLogAction.notificationAction());
            }
        }
        return notification;
    }

    /**
     * Returns the title of the notification which says how the given action ended: Check Installation installs nothing,
     * so it says whether the server is installed, not that an installation completed (#2888).
     */
    private static @NotNull String getNotificationTitle(@NotNull ServerInstallerDescriptor installerDescriptor,
                                                        @NotNull InstallerContext.InstallerAction action,
                                                        boolean hasError) {
        if (action == InstallerContext.InstallerAction.CHECK) {
            return getTitle(hasError ? "server.installer.result.check.failed.title"
                    : "server.installer.result.check.succeeded.title", installerDescriptor);
        }
        return getTitle(hasError ? "server.installer.result.install.failed.title"
                : "server.installer.result.install.succeeded.title", installerDescriptor);
    }

    /**
     * Returns the given title of a notification, in HTML, with the name of the server, and with its kind, as the
     * question whether to install it has them (#3014). The name comes from the installer, which the user can write.
     */
    private static @NotNull String getTitle(
            @NotNull @PropertyKey(resourceBundle = LanguageServerBundle.BUNDLE) String key,
            @NotNull ServerInstallerDescriptor installerDescriptor) {
        return StringUtil.escapeXmlEntities(
                LanguageServerBundle.message(key, installerDescriptor.getNameWithKind()));
    }

    private static @NotNull String getMessage(@NotNull InstallerContext context) {
        StringBuilder message = new StringBuilder();
        var items = context.getStatus();
        boolean hasSeveralMessages = items.size() > 1;
        if (hasSeveralMessages) {
            message.append("<ul>");
        }
        for (var item : context.getStatus()) {
            if (hasSeveralMessages) {
                message.append("<li>");
            }
            message.append(item.message());
            if (hasSeveralMessages) {
                message.append("</li>");
            }
        }
        if (hasSeveralMessages) {
            message.append("</ul>");
        }
        return message.toString();
    }

    public void install(@NotNull String installerConfigurationContent,
                        @NotNull InstallerContext context) {
        install(installerConfigurationContent, null, context);
    }

    /**
     * Installs the server of the given installer, in the background, as the {@code Installer} tab of a language server or
     * a debug adapter does.
     *
     * @param installerConfigurationContent the JSON of the installer.
     * @param kind                          what the installer installs, which gives it the default
     *                                      {@code ${serverDist}} (#2699), or null for none.
     * @param context                       the context of the installation.
     */
    public void install(@NotNull String installerConfigurationContent,
                        @Nullable ServerInstallerDescriptor.ServerKind kind,
                        @NotNull InstallerContext context) {
        final var serverInstallerDescriptor = loadInstaller(installerConfigurationContent, kind);
        String installerName = serverInstallerDescriptor.getName();
        context.setInstallerName(installerName);
        String refusal = serverInstallerDescriptor.checkMinLsp4ijVersion();
        if (refusal != null) {
            // Before its tasks, which an installer that needs a newer LSP4IJ may have of a type unknown here (#2090)
            refuse(serverInstallerDescriptor, refusal, context, true);
            return;
        }
        if (!hasTaskToExecute(serverInstallerDescriptor, context.getAction())) {
            // Else the installation would do nothing, and report that it completed successfully (#1229)
            notifyNothingToExecute(serverInstallerDescriptor, context);
            return;
        }
        StringBuilder title = new StringBuilder();
        switch (context.getAction()) {
            case CHECK -> title.append("Checking '");
            case RUN -> title.append("Running '");
            case CHECK_AND_RUN -> title.append("Checking and running '");
            // A start runs with start(), before the start of the server, which waits for it
            case START -> throw new IllegalArgumentException("A start isn't an installation");
        }
        title.append(installerName);
        title.append("' installation...");

        ProgressManager.getInstance().run(new Task.Backgroundable(context.getProject(), title.toString(), true) {
            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                context.setProgressIndicator(new PrintableProgressIndicator(indicator) {

                    @Override
                    protected void printProgress(@NotNull String progressMessage) {
                        context.printProgress(progressMessage);
                    }
                });
                install(serverInstallerDescriptor, context);
            }
        });
    }

    /**
     * Returns true if the given installer declares the task that the given action is for: {@code check} for a check,
     * {@code run} for a run, with or without a check before it, and {@code start} for a start.
     *
     * @param installerDescriptor the installer.
     * @param action              the action.
     * @return true if the given installer declares the task that the given action is for and false otherwise.
     */
    static boolean hasTaskToExecute(@NotNull ServerInstallerDescriptor installerDescriptor,
                                    @NotNull InstallerContext.InstallerAction action) {
        return switch (action) {
            case CHECK -> installerDescriptor.getCheck() != null;
            case RUN, CHECK_AND_RUN -> installerDescriptor.getRun() != null;
            case START -> installerDescriptor.getStart() != null;
        };
    }

    private static void notify(@NotNull Notification notification, @NotNull InstallerContext context) {
        Notifications.Bus.notify(notification, context.getProject());
        var listener = context.getNotificationListener();
        if (listener != null) {
            listener.accept(notification);
        }
    }

    private static void notifyNothingToExecute(@NotNull ServerInstallerDescriptor installerDescriptor,
                                               @NotNull InstallerContext context) {
        boolean check = context.getAction() == InstallerContext.InstallerAction.CHECK;
        String task = check ? "check" : "run";
        context.clear();
        context.print(installerDescriptor.getName());
        context.printError("The installer has no \"" + task + "\".");
        var notification = new Notification(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID,
                getTitle(check ? "server.installer.nothing.to.check.title"
                        : "server.installer.nothing.to.install.title", installerDescriptor),
                "The installer has no <code>" + task + "</code>.",
                NotificationType.WARNING);
        notify(notification, context);
    }

    /**
     * Refuses the given installer, which needs a newer LSP4IJ, which would misread it (#2090): its console and the log
     * say why, and a notification, if the given flag says so.
     */
    private static void refuse(@NotNull ServerInstallerDescriptor installerDescriptor,
                               @NotNull String refusal,
                               @NotNull InstallerContext context,
                               boolean notify) {
        context.clear();
        context.print(installerDescriptor.getName());
        context.printError(refusal, true);
        context.log(Level.WARNING, refusal);
        if (notify) {
            notify(new Notification(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID,
                    getTitle("server.installer.newer.lsp4ij.title", installerDescriptor),
                    refusal,
                    NotificationType.ERROR), context);
        }
    }

    /**
     * Returns true when the given installer needs a newer LSP4IJ, which would misread it (#2090). A server whose
     * installer is executed at its start then counts it as not checkable, as a server without an installer, rather
     * than as installed or not: the server starts as it is, without the check or the run of its installer. Its first
     * start reports why, with a notification.
     *
     * @param installerDescriptor the installer of the server.
     * @param project             the project of the server, or null.
     * @return true when the installer needs a newer LSP4IJ.
     */
    public boolean isNotCheckable(@NotNull ServerInstallerDescriptor installerDescriptor, @Nullable Project project) {
        String refusal = installerDescriptor.checkMinLsp4ijVersion();
        if (refusal == null) {
            return false;
        }
        LOGGER.warn("{} The server starts without the check and the run of its installer.", refusal);
        if (installerDescriptor.markNewerLsp4ijReported()) {
            Notifications.Bus.notify(new Notification(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID,
                    getTitle("server.installer.not.checked.title", installerDescriptor),
                    refusal + " The server starts without the check and the run of its installer.",
                    NotificationType.WARNING), project);
        }
        return true;
    }

    public boolean install(@NotNull ServerInstallerDescriptor installerDescriptor,
                           @NotNull InstallerContext context) {
        if (context.getAction() == InstallerContext.InstallerAction.START) {
            var commandUpdater = context.getCommandLineUpdater();
            return start(installerDescriptor, commandUpdater != null ? commandUpdater.getCommandLine() : null, null, context);
        }
        context.setInstallerName(installerDescriptor.getName());
        String refusal = installerDescriptor.checkMinLsp4ijVersion();
        if (refusal != null) {
            // Neither the check nor the run, which this LSP4IJ would misread (#2090)
            refuse(installerDescriptor, refusal, context, context.isShowNotification());
            return false;
        }
        if (!hasTaskToExecute(installerDescriptor, context.getAction()) && context.isShowNotification()) {
            notifyNothingToExecute(installerDescriptor, context);
            return false;
        }
        context.log(Level.INFO, switch (context.getAction()) {
            case CHECK -> "checking the installation";
            case RUN -> "running the installation";
            case CHECK_AND_RUN -> "checking and running the installation";
            case START -> throw new IllegalStateException("A start runs with start()");
        });
        var commandUpdater = context.getCommandLineUpdater();
        if (commandUpdater != null) {
            putCommand(commandUpdater.getCommandLine(), context);
        }
        var properties = installerDescriptor.getProperties();
        var entrySet = properties.entrySet();
        for (var entry : entrySet) {
            context.putProperty(entry.getKey(), entry.getValue());
        }
        Boolean checkResult = null;
        Boolean checkRun = null;

        context.clear();
        context.clearDownloadedReleases();
        context.print(installerDescriptor.getName());
        if (installerDescriptor.getStart() instanceof CheckRuntimeTask checkRuntime) {
            checkRuntime.useInstalledRuntime(context);
        }

        try {
            runPreInstallActions(context);
            var action = context.getAction();
            if (action == InstallerContext.InstallerAction.CHECK || action == InstallerContext.InstallerAction.CHECK_AND_RUN) {
                var check = installerDescriptor.getCheck();
                if (check != null) {
                    checkResult = check.execute(context);
                }
            }

            if (action == InstallerContext.InstallerAction.RUN || action == InstallerContext.InstallerAction.CHECK_AND_RUN) {
                var run = installerDescriptor.getRun();
                if (run != null) {
                    checkRun = run.execute(context);
                }
            }
        } finally {
            runPostInstallActions(context);
        }

        boolean hasError = (checkResult != null && !checkResult) || (checkRun != null && !checkRun);
        String installedServerKey = context.getInstalledServerKey();
        if (checkRun != null && !hasError && installedServerKey != null) {
            // What the run installed, for the check of a newer release, which then needs no check for a day (#2835)
            InstalledReleases.getInstance().installed(installedServerKey, context.getDownloadedReleases(),
                    System.currentTimeMillis());
        }
        // How the installation ended, as its notification says, for the log
        context.log(Level.INFO, context.getAction() == InstallerContext.InstallerAction.CHECK
                ? (hasError ? "the check failed" : "the check passed")
                : (hasError ? "the installation failed" : "the installation completed successfully"));
        if (context.isShowNotification()) {
            Notification notification = getNotification(installerDescriptor, context, hasError);
            notify(notification, context);
        }
        return !hasError;
    }

    /**
     * Runs the {@code start} task of the given installer before a start of its server, as a debug session or the start
     * of a language server, in the directory where the server starts (#2502). The task has the properties of the
     * installer, {@code ${server.command}}, the command of the server, {@code ${server.command.program}}, its program,
     * and {@code ${server.workingDir}}, the directory where the server starts. A task which fails records why in the
     * context ({@link InstallerContext#getStartFailure()}), for the start to report it, rather than showing it: a
     * task which fails without saying why gets a message which says that the check before the start failed.
     * <p>
     * An installer without a {@code start}, and one which needs a newer LSP4IJ (#2090), whose server then starts as
     * one without an installer, let the server start.
     *
     * @param installerDescriptor the installer.
     * @param commandLine         the command of the server, or null if it is unknown.
     * @param startDirectory      the directory where the server starts, or null if it starts in the IDE's working
     *                            directory, as a process without a directory of its own.
     * @param context             the context, whose action is {@link InstallerContext.InstallerAction#START}.
     * @return true if the server can start, and false otherwise.
     */
    public boolean start(@NotNull ServerInstallerDescriptor installerDescriptor,
                         @Nullable String commandLine,
                         @Nullable String startDirectory,
                         @NotNull InstallerContext context) {
        if (context.getAction() != InstallerContext.InstallerAction.START) {
            throw new IllegalArgumentException("The action of the context of a start is START, not " + context.getAction());
        }
        var start = installerDescriptor.getStart();
        if (start == null) {
            return true;
        }
        String newerLsp4ij = installerDescriptor.checkMinLsp4ijVersion();
        if (newerLsp4ij != null) {
            // Its server starts as one without an installer, which this LSP4IJ refuses (#2090)
            LOGGER.info("The installer '{}' needs a newer LSP4IJ: its check before the start doesn't run",
                    installerDescriptor.getName());
            return true;
        }
        if (startDirectory != null && !isDirectory(startDirectory)) {
            // The start fails, and says that the directory doesn't exist, which a check there would hide, or create
            LOGGER.info("The installer '{}' doesn't check before the start: the directory where the server starts, {}, "
                    + "doesn't exist", installerDescriptor.getName(), startDirectory);
            return true;
        }
        context.setInstallerName(installerDescriptor.getName());
        // The start reports a failure, in place of the notification of an installation
        context.setShowNotification(false);
        context.log(Level.INFO, "checking before the start of the server");
        String directory = putStartProperties(installerDescriptor, commandLine, startDirectory, context);
        context.print("\n" + installerDescriptor.getName() + ": before the start"
                + (directory != null ? ", in " + directory : ""));
        boolean started = start.execute(context);
        if (!started && context.getStartFailure() == null) {
            // The names come from the installer, which the user can write
            String name = StringUtil.escapeXmlEntities(installerDescriptor.getName());
            context.setStartFailure(new InstallerContext.StartFailure(
                    getTitle("server.installer.start.failed.title", installerDescriptor),
                    "The check before the start of <code>" + name + "</code>" + (start.getName() != null ?
                            ", <i>" + StringUtil.escapeXmlEntities(start.getName()) + "</i>," : "")
                            + " failed. The console of its installer and the IDE's log have its output.",
                    List.of()));
        }
        context.log(Level.INFO, started ? "the check before the start passed" : "the check before the start failed");
        return started;
    }

    /**
     * Runs the {@code start} task of the given installer before a start of its server, as
     * {@link #start(ServerInstallerDescriptor, String, String, InstallerContext)} does, with a context of its own, which
     * prints to the given consoles, and returns why the server can't start, or null if it can.
     *
     * @param installerDescriptor the installer, or null if there is none.
     * @param project             the project of the start.
     * @param commandLine         the command of the server, or null if it is unknown.
     * @param startDirectory      the directory where the server starts, or null if it starts in the IDE's working
     *                            directory, as a process without a directory of its own.
     * @param environment         the environment of the process of the server, which the commands of the check run in,
     *                            or null for the IDE's.
     * @param startAgain          what starts the server again, once an action fixed what made the check fail, or null.
     * @param runtimePath         gets the PATH which the server has to start with, when it needs the runtime which
     *                            LSP4IJ installed (#3017).
     * @param consoleProviders    the consoles which the check prints to.
     * @return why the server can't start, or null if it can.
     */
    public static @Nullable InstallerContext.StartFailure checkStart(@Nullable ServerInstallerDescriptor installerDescriptor,
                                                                     @Nullable Project project,
                                                                     @Nullable String commandLine,
                                                                     @Nullable String startDirectory,
                                                                     @Nullable Map<String, String> environment,
                                                                     @Nullable Runnable startAgain,
                                                                     @NotNull Consumer<String> runtimePath,
                                                                     @NotNull Supplier<List<ConsoleProvider>> consoleProviders) {
        if (installerDescriptor == null || installerDescriptor.getStart() == null) {
            return null;
        }
        var context = new InstallerContext(project, InstallerContext.InstallerAction.START);
        context.setConsoleProviders(consoleProviders);
        context.setStartAgain(startAgain);
        context.setEnvironment(environment);
        if (!getInstance().start(installerDescriptor, commandLine, startDirectory, context)) {
            return context.getStartFailure();
        }
        if (context.getRuntimePath() != null) {
            runtimePath.accept(context.getRuntimePath());
        }
        return null;
    }

    /**
     * Gives the context the properties of the {@code start} of the given installer, and returns the directory where the
     * server starts, or null if it is unknown.
     */
    private static @Nullable String putStartProperties(@NotNull ServerInstallerDescriptor installerDescriptor,
                                                       @Nullable String commandLine,
                                                       @Nullable String startDirectory,
                                                       @NotNull InstallerContext context) {
        // First, so that a property of the installer can't replace those of the server
        installerDescriptor.getProperties().forEach(context::putProperty);
        if (commandLine != null) {
            putCommand(commandLine, context);
        }
        // A server without a directory of its own starts in the IDE's working directory, and not in the one of the
        // project, where a version manager can choose another version of its runtime
        String directory = startDirectory != null ? startDirectory : System.getProperty("user.dir");
        if (directory != null) {
            context.putProperty(InstallerContext.SERVER_WORKING_DIR_PROPERTY, directory);
        }
        return directory;
    }

    /**
     * Returns a context as the one of {@link #checkStart}, with which the list of the runtimes looks up those that the
     * {@code start} of the given installer checks, without running it (#3007).
     *
     * @param installerDescriptor the installer.
     * @param project             the project.
     * @param commandLine         the command of the server, or null if it is unknown.
     * @param startDirectory      the directory where the server starts, or null for the IDE's working directory.
     * @param environment         the environment of the process of the server.
     * @return the context.
     */
    @ApiStatus.Internal
    public static @NotNull InstallerContext createLookupContext(@NotNull ServerInstallerDescriptor installerDescriptor,
                                                                @NotNull Project project,
                                                                @Nullable String commandLine,
                                                                @Nullable String startDirectory,
                                                                @NotNull Map<String, String> environment) {
        var context = new InstallerContext(project, InstallerContext.InstallerAction.START);
        context.setInstallerName(installerDescriptor.getName());
        context.setShowNotification(false);
        context.setEnvironment(environment);
        putStartProperties(installerDescriptor, commandLine, startDirectory, context);
        return context;
    }

    private static boolean isDirectory(@NotNull String path) {
        try {
            return Files.isDirectory(Path.of(path));
        } catch (InvalidPathException e) {
            return false;
        }
    }

    /**
     * Gives the context the given command of the server as {@code ${server.command}}, and its program, its first
     * argument without its quotes, as {@code ${server.command.program}}.
     */
    private static void putCommand(@NotNull String commandLine, @NotNull InstallerContext context) {
        context.putProperty(InstallerContext.SERVER_COMMAND_PROPERTY, commandLine);
        var commands = CommandUtils.createCommands(commandLine);
        if (!commands.isEmpty()) {
            context.putProperty(InstallerContext.SERVER_COMMAND_PROGRAM_PROPERTY, commands.get(0));
        }
    }

    private void runPreInstallActions(InstallerContext context) {
        for (Runnable action : context.getOnPreInstall()) {
            action.run();
        }
    }

    private void runPostInstallActions(InstallerContext context) {
        for (Runnable action : context.getOnPostInstall()) {
            action.run();
        }
    }
}
