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

import com.intellij.execution.ui.ConsoleViewContentType;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.project.Project;
import com.intellij.util.EnvironmentUtil;
import com.intellij.util.ExceptionUtil;
import com.intellij.util.containers.ContainerUtil;
import com.redhat.devtools.lsp4ij.ServerMessageHandler;
import com.redhat.devtools.lsp4ij.installation.CommandLineUpdater;
import com.redhat.devtools.lsp4ij.installation.ConsoleProvider;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.ShowMessageTask;
import com.redhat.devtools.lsp4ij.installation.download.Reporter;
import com.redhat.devtools.lsp4ij.internal.NotificationLinks;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Represents the execution context during a Language Server installation or verification process.
 * This context holds the associated {@link Project}, the type of {@link InstallerAction} to perform,
 * an optional {@link CommandLineUpdater} for modifying configuration, and runtime status/reporting capabilities.
 *
 * <p>This class provides utilities for:</p>
 * <ul>
 *   <li>Logging messages to the IntelliJ console and progress indicator, and to the IDE's log, whatever consoles are
 *   registered</li>
 *   <li>Reporting errors and installation status</li>
 *   <li>Storing key-value properties during execution</li>
 *   <li>Updating command lines if required</li>
 * </ul>
 *
 * @see Reporter
 * @see InstallerAction
 * @see CommandLineUpdater
 */
public class InstallerContext implements Reporter {

    // A property, or the start of one without its closing brace, up to the end of its folder name
    private static final Pattern ANY_PROPERTY = Pattern.compile("\\$\\{[^{}]*}|\\$\\{[^{}/\\\\]*");
    private static final Pattern PROPERTY_NAME = Pattern.compile("\\$\\{([^{}]*)}");
    private static final Pattern LSP4IJ_PROPERTY =
            Pattern.compile("\\$\\{(?:serverDist|(?:server|runtime|output)\\.[^}]*)}");

    /**
     * Represents a structured status message with an associated severity level.
     *
     * @param message The message to log or report.
     * @param level   The log level, such as {@link java.util.logging.Level#INFO} or {@link java.util.logging.Level#SEVERE}.
     */
    public static record InstallationStatus(String message, Level level) {}

    /**
     * Says why a task of the {@code start} of an installer failed, which runs before a start of the server, as a
     * runtime that the server needs which doesn't run where the server starts (#2502). The start reports it rather
     * than the task: a language server in the notification which says that it can't start, which a failed start
     * again doesn't show anew, and a debug session in a notification of its own.
     *
     * @param title   the title of the message, in HTML, whose text from the installer is escaped.
     * @param content the message, in HTML.
     * @param actions the actions which can fix it, as one which sets a version of the runtime for the project.
     */
    @ApiStatus.Internal
    public record StartFailure(@NotNull String title, @NotNull String content, @NotNull List<AnAction> actions) {

        public StartFailure {
            actions = List.copyOf(actions);
        }

        /**
         * Returns the title as text.
         *
         * @return the title as text.
         */
        public @NotNull String getPlainTitle() {
            return ShowMessageTask.toPlainText(title);
        }

        /**
         * Returns the title and the message as text, for the console and the log.
         *
         * @return the title and the message as text.
         */
        public @NotNull String getPlainText() {
            return getPlainTitle() + "\n" + ShowMessageTask.toPlainText(content);
        }

        /**
         * Returns the title, in bold, and the message, in HTML, as one notification which has other content shows
         * them, as the one which says that a language server can't start.
         *
         * @return the title and the message, in HTML.
         */
        public @NotNull String toHtml() {
            // A message which isn't a paragraph starts on a line of its own
            return "<b>" + title + "</b>" + (content.startsWith("<p>") ? "" : "<br>") + content;
        }

        /**
         * Returns an error notification with the title, the message, and the actions, followed by those which open the
         * links of the message, whose text stays in it (#2655).
         *
         * @return the notification, which isn't shown yet.
         */
        public @NotNull Notification createNotification() {
            var message = NotificationLinks.extract(content);
            var notification = new Notification(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID, title,
                    message.html(), NotificationType.ERROR);
            actions.forEach(notification::addAction);
            notification.addActions(message.actions());
            return notification;
        }
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(InstallerContext.class);

    /**
     * The property of the command of the server, {@code ${server.command}}.
     */
    public static final String SERVER_COMMAND_PROPERTY = "server.command";

    /**
     * The property of the program of the command of the server, {@code ${server.command.program}}: its first argument, as
     * {@code node} or the path of a {@code node}, without its quotes (#2502).
     */
    public static final String SERVER_COMMAND_PROGRAM_PROPERTY = "server.command.program";

    /**
     * The property of the directory where the server starts, {@code ${server.workingDir}}, which the tasks of the
     * {@code start} of an installer have (#2502).
     */
    public static final String SERVER_WORKING_DIR_PROPERTY = "server.workingDir";

    private final @Nullable Project project;
    private final @NotNull InstallerAction action;
    private @Nullable CommandLineUpdater commandLineUpdater;
    private final @NotNull Map<String, Object> properties;
    private @Nullable Supplier<List<ConsoleProvider>> consoleProviders;

    private @Nullable ProgressIndicator progressIndicator;
    private final @NotNull List<InstallationStatus> status;

    private @Nullable Set<Runnable> onPreInstall;
    private @Nullable Set<Runnable> onPostInstall;

    private boolean showNotification;
    // Whether a showMessage task without actions failed, as when a tool that the server needs is missing
    private volatile boolean messageShown;
    private boolean checkAgainAfterWaiting;
    // The directories in which another installation installed the server while this one waited for it
    private final @NotNull Set<Path> installedMeanwhileDirs = new HashSet<>();
    // The name of the installer, which the log puts before each line
    private @Nullable String installerName;
    // The actions of the notification which says that the installation failed, before the one which shows the log
    private final @NotNull List<AnAction> failureNotificationActions = new ArrayList<>();
    private final @NotNull List<AnAction> notificationActions = new ArrayList<>();
    private boolean userInitiated;
    // What the installation printed, for the notification which says how it ended to show it (#2772)
    private final @NotNull InstallerOutput output = new InstallerOutput();
    // Why a task of the start of the server failed, for the start to report it
    private volatile @Nullable StartFailure startFailure;
    private volatile boolean installerError;
    // Starts the server again, as once an action of the message of a failed start fixed what made it fail
    private @Nullable Runnable startAgain;
    // The environment of the server, which the commands of a start run in, or null for the IDE's
    private @Nullable Map<String, String> environment;
    // The PATH of that environment with the runtime which LSP4IJ installed first, or null when it isn't used
    private @Nullable String runtimePath;
    private @Nullable Consumer<@NotNull Notification> notificationListener;
    private @Nullable Consumer<@NotNull Notification> notificationPreparer;

    /**
     * Constructs a new {@code InstallerContext}.
     *
     * @param project             the IntelliJ {@link Project} in which the installation is taking place.
     * @param action              the {@link InstallerAction} to be performed (e.g., CHECK, RUN).
     */
    public InstallerContext(@Nullable Project project,
                            @NotNull InstallerAction action) {
        this.project = project;
        this.action = action;
        this.properties = new HashMap<>();
        this.status = new ArrayList<>();
        setShowNotification(true);
    }

    public @Nullable Project getProject() {
        return project;
    }

    public @NotNull InstallerAction getAction() {
        return action;
    }

    /**
     * Sets the name of the installer which runs with this context, which the IDE's log puts before each line.
     *
     * @param installerName the name of the installer.
     */
    void setInstallerName(@Nullable String installerName) {
        this.installerName = installerName;
    }

    public void setConsoleProviders(@Nullable Supplier<List<ConsoleProvider>> consoleProviders) {
        this.consoleProviders = consoleProviders;
    }

    public @Nullable ProgressIndicator getProgressIndicator() {
        return progressIndicator;
    }

    /**
     * Assigns a {@link ProgressIndicator} for visual feedback.
     *
     * @param progressIndicator the progress indicator to use.
     * @return the current {@code InstallerContext} for chaining.
     */
    public @NotNull InstallerContext setProgressIndicator(@NotNull ProgressIndicator progressIndicator) {
        this.progressIndicator = progressIndicator;
        return this;
    }

    public @Nullable CommandLineUpdater getCommandLineUpdater() {
        return commandLineUpdater;
    }

    public void setCommandLineUpdater(@Nullable CommandLineUpdater commandLineUpdater) {
        this.commandLineUpdater = commandLineUpdater;
    }

    public void setOnPreInstall(@Nullable Set<Runnable> onPreInstall) {
        this.onPreInstall = onPreInstall;
    }

    public @NotNull Set<Runnable> getOnPreInstall() {
        return onPreInstall != null ? onPreInstall : Collections.emptySet();
    }

    public void setOnPostInstall(@Nullable Set<Runnable> onPostInstall) {
        this.onPostInstall = onPostInstall;
    }

    public @NotNull Set<Runnable> getOnPostInstall() {
        return onPostInstall != null ? onPostInstall : Collections.emptySet();
    }

    /**
     * Stores a key-value property in this context and logs it to the console.
     *
     * @param key   the property name.
     * @param value the property value.
     */
    public void putProperty(@NotNull String key, @Nullable Object value) {
        properties.put(key, value);
        print("${" + key + "}=" + value);
    }

    /**
     * Removes a property from this context, if it is there, and logs it to the console.
     *
     * @param key the property name.
     */
    public void removeProperty(@NotNull String key) {
        if (properties.remove(key) != null) {
            print("${" + key + "} removed");
        }
    }

    /**
     * Retrieves a property value by key.
     *
     * @param key the property name.
     * @return the corresponding value, or {@code null} if not present.
     */
    public @Nullable Object getProperty(@NotNull String key) {
        return properties.get(key);
    }

    /**
     * Returns all property keys currently stored in this context.
     *
     * @return a set of property names.
     */
    public Set<String> getPropertyKeys() {
        return properties.keySet();
    }

    /**
     * Clears the console output if available, and what {@link #getPrinted()} kept.
     */
    public void clear() {
        output.clear();
        if (consoleProviders != null) {
            consoleProviders
                    .get()
                            .forEach(ConsoleProvider::clear);
        }
    }

    /**
     * Prints a message to the console with {@link ConsoleViewContentType#NORMAL_OUTPUT}.
     *
     * @param message the message to print.
     */
    public void print(@Nullable String message) {
        print(message, ConsoleViewContentType.NORMAL_OUTPUT);
    }

    public void printError(@Nullable String message, @NotNull Exception e) {
        printError(message, e, false);
    }
    /**
     * Prints an error message and stack trace to the console.
     *
     * @param message the contextual error message.
     * @param e       the exception to display.
     */
    public void printError(@Nullable String message, @NotNull Exception e, boolean add) {
        Writer s = new StringWriter();
        e.printStackTrace(new PrintWriter(s));
        printError((message != null ? message : "") + s.toString(), add);
    }

    public void printError(@Nullable String message) {
        printError(message, false);
    }

    /**
     * Prints an error message to the console with {@link ConsoleViewContentType#ERROR_OUTPUT}.
     *
     * @param message the error message.
     */
    public void printError(@Nullable String message, boolean add) {
        print(message, ConsoleViewContentType.ERROR_OUTPUT);
        if (add && message != null) {
            addErrorMessage(message);
        }
    }

    /**
     * Prints a message to the console with a specified content type, and writes it to the IDE's log at the level of
     * its content type: an error as a warning, a step at INFO, and the rest at DEBUG.
     *
     * @param message     the message to print.
     * @param contentType the output content type.
     */
    public void print(@Nullable String message,
                      @NotNull ConsoleViewContentType contentType) {
        print(message, contentType, getLogLevel(contentType));
    }

    /**
     * Prints a message to the consoles with the given content type, and writes it to the IDE's log at the given level,
     * whatever consoles are registered, as when none is. Each line that an installer prints goes through this method.
     * <p>
     * {@link Level#WARNING} and above are logged as warnings, {@link Level#INFO} at INFO, the levels below at DEBUG,
     * which {@code #com.redhat.devtools.lsp4ij.installation} in Debug Log Settings turns on, and {@link Level#OFF} not
     * at all. The log gets the message without its values which can be secrets, as a token.
     *
     * @param message     the message to print.
     * @param contentType the output content type.
     * @param logLevel    the level at which the IDE's log gets the message.
     */
    public void print(@Nullable String message,
                      @NotNull ConsoleViewContentType contentType,
                      @NotNull Level logLevel) {
        if (message == null) {
            return;
        }
        // As a console shows it, which a ConsoleProvider prints on its own line
        output.keep(message + "\n", contentType);
        if (consoleProviders != null) {
            consoleProviders
                    .get()
                    .forEach(provider -> provider.print(message, contentType));
        }
        if (progressIndicator != null) {
            progressIndicator.setText2(message);
        }
        log(logLevel, message);
    }

    /**
     * Returns the given text without its values which can be secrets, as {@link #log(Level, String)} writes it: those
     * which {@link SecretRedactor} recognises, among them the values of the IDE's environment variables whose name
     * says that they hold a secret, and those of the environment of the commands, as the one of the server before a
     * start (#2502). A text which the log gets cut is redacted whole first, since a secret which the cut splits can't
     * be recognised any more.
     *
     * @param text a text that the IDE's log gets, as the output of a command.
     * @return the text without its values which can be secrets.
     */
    @ApiStatus.Internal
    public @NotNull String redact(@NotNull String text) {
        Map<String, String> ideEnvironment = EnvironmentUtil.getEnvironmentMap();
        Map<String, String> commandEnvironment = ContainerUtil.notNullize(environment);
        // The environment of the server, which the commands of a start run in, can have secrets of its own (#2502).
        // Both are redacted in one pass: a secret of the IDE which is a part of one of the server would otherwise
        // leave the rest of that one in the log
        return SecretRedactor.redact(text, ideEnvironment, commandEnvironment);
    }

    /**
     * Writes the given message to the IDE's log at the given level, after the name of the installer, without its
     * values which can be secrets, as {@link #print(String, ConsoleViewContentType, Level)} says, but not to the
     * consoles, as a line for the log only, which says how a task ended.
     *
     * @param level   the level at which the IDE's log gets the message.
     * @param message the message.
     */
    public void log(@NotNull Level level, @NotNull String message) {
        if (level.equals(Level.OFF)) {
            return;
        }
        // SEVERE too is logged as a warning: the IDE reports an error of the log as an error of LSP4IJ
        boolean warning = level.intValue() >= Level.WARNING.intValue();
        boolean info = !warning && level.intValue() >= Level.INFO.intValue();
        if (!warning && !info && !LOGGER.isDebugEnabled()) {
            return;
        }
        String line = message.strip();
        if (line.isEmpty()) {
            return;
        }
        String logged = (installerName != null ? "Installer '" + installerName + "': " : "Installer: ") + redact(line);
        if (warning) {
            LOGGER.warn("{}", logged);
        } else if (info) {
            LOGGER.info("{}", logged);
        } else {
            LOGGER.debug("{}", logged);
        }
    }

    /**
     * Returns the level at which the IDE's log gets a message of the given content type: a warning for an error, INFO
     * for a step, as {@code - Step: <name>}, and DEBUG for the rest.
     */
    private static @NotNull Level getLogLevel(@NotNull ConsoleViewContentType contentType) {
        if (contentType == ConsoleViewContentType.ERROR_OUTPUT
                || contentType == ConsoleViewContentType.LOG_ERROR_OUTPUT
                || contentType == ConsoleViewContentType.LOG_WARNING_OUTPUT) {
            return Level.WARNING;
        }
        return contentType == ConsoleViewContentType.LOG_INFO_OUTPUT ? Level.INFO : Level.FINE;
    }

    /**
     * Replaces the last printed line in the console with the specified message (used for progress updates).
     *
     * @param message the message to replace the last line with.
     */
    public void printProgress(@Nullable String message) {
        if (message == null) {
            return;
        }
        if (consoleProviders != null) {
            consoleProviders
                    .get()
                    .forEach(provider -> provider.printProgress(message));
        }
    }

    @Override
    public void setText(@NotNull String text) {
        print(text);
    }

    /**
     * Prints the given error of an asset fetcher, as {@link #printError(String, Exception)} does. The IDE's log gets it
     * at DEBUG only, since the fetcher logs its errors itself, with what it fetched.
     */
    @Override
    public void setText(@NotNull String text, @NotNull Exception e) {
        print(text + ExceptionUtil.getThrowableText(e), ConsoleViewContentType.ERROR_OUTPUT, Level.FINE);
    }

    @Override
    public void checkCanceled() {
        // Not implemented
    }

    /**
     * Appends an informational message to the internal status list.
     *
     * @param message the message to record.
     */
    public void addInfoMessage(@NotNull String message) {
        status.add(new InstallationStatus(message, Level.INFO));
    }

    /**
     * Appends a warning to the internal status list: the installation goes on, and its notification is a warning.
     *
     * @param message the warning to record.
     */
    public void addWarningMessage(@NotNull String message) {
        status.add(new InstallationStatus(message, Level.WARNING));
    }

    /**
     * Appends an error message to the internal status list.
     *
     * @param message the error message to record.
     */
    public void addErrorMessage(@NotNull String message) {
        status.add(new InstallationStatus(message, Level.SEVERE));
    }

    /**
     * Returns a list of status messages accumulated during execution.
     *
     * @return a list of {@link InstallationStatus} records.
     */
    public @NotNull List<InstallationStatus> getStatus() {
        return status;
    }


    /**
     * Replaces the properties of this context in the given text, and those in their values, as {@code ${serverDist}} in
     * the value of a property of the installer. A property whose value leads back to a property which is being
     * replaced, as of two which have each other, stays as it is.
     *
     * @param unresolved the text.
     * @return the text with its properties replaced.
     */
    public @NotNull String resolveValues(@NotNull String unresolved){
        return Objects.requireNonNull(replaceProperties(unresolved, Set.of(), new HashMap<>(), true));
    }

    /**
     * Replaces each property of the given text once: a value isn't searched again, as the text of properties which have
     * each other would grow until the memory is full.
     *
     * @param resolving         the properties whose value the given text is part of.
     * @param replaced          the values of the properties which were replaced already, each with its own properties
     *                          replaced: a property which several values have is replaced only once, as properties
     *                          which each have the next one twice would otherwise take twice as long each.
     * @param withServerCommand false to leave out the command of the server, which isn't text of the installer.
     * @return the text with its properties replaced, or null if it leads back to one of {@code resolving}.
     */
    private @Nullable String replaceProperties(@NotNull String text, @NotNull Set<String> resolving,
                                               @NotNull Map<String, String> replaced, boolean withServerCommand) {
        Matcher matcher = PROPERTY_NAME.matcher(text);
        StringBuilder resolved = new StringBuilder();
        while (matcher.find()) {
            String key = matcher.group(1);
            if (resolving.contains(key)) {
                return null;
            }
            Object value = getProperty(key);
            String replacement = null;
            if (value != null) {
                if (!withServerCommand
                        && (key.equals(SERVER_COMMAND_PROPERTY) || key.equals(SERVER_COMMAND_PROGRAM_PROPERTY))) {
                    replacement = "";
                } else if (replaced.containsKey(key)) {
                    replacement = replaced.get(key);
                } else {
                    Set<String> nested = new HashSet<>(resolving);
                    nested.add(key);
                    replacement = replaceProperties(value.toString(), nested, replaced, withServerCommand);
                    if (replacement == null && !resolving.isEmpty()) {
                        // The property of the text which the caller gave stays, rather than a part of its value
                        return null;
                    }
                    if (replacement != null) {
                        replaced.put(key, replacement);
                    }
                }
            }
            matcher.appendReplacement(resolved,
                    Matcher.quoteReplacement(replacement != null ? replacement : matcher.group()));
        }
        return matcher.appendTail(resolved).toString();
    }

    /**
     * Returns the first {@code ${...}} of the given path which this context doesn't have, as a mistyped
     * {@code ${serverDst}}, or {@code ${serverDist}} of an installer without an {@code id}: a task which used the path
     * would create a folder with that name, or look into it (#2868). An environment variable, as {@code ${HOME}}, is
     * one too, as nothing replaces it in a path, and so is a property without its closing brace.
     *
     * @param path a path of a task, as the installer gives it.
     * @return the first {@code ${...}} which stays in the path, with its closing brace if it has one, or null if none
     * does. {@link #describeUnresolvedProperty(String)} says why it stays.
     */
    @ApiStatus.Internal
    public @Nullable String getUnresolvedPropertyOfPath(@NotNull String path) {
        return findFirst(ANY_PROPERTY, resolveValues(path));
    }

    /**
     * Returns the first property of LSP4IJ in the given command which this context doesn't have, as
     * {@code ${output.dir}} without a download, or {@code ${serverDist}} of an installer without an {@code id} (#2869).
     * Other text in {@code ${}} is the command's, as an environment variable, or is replaced later, as {@code ${port}}
     * and {@code ${input:id}} of the command of a server: a mistyped property isn't told from it. Neither is
     * {@code ${check.file}} one, which a {@code configureServer} checks itself, nor what the value of
     * {@code ${server.command}} has, which isn't from the installer.
     *
     * @param command a command of a task, or an argument of it, as the installer gives it.
     * @return the first property of LSP4IJ which stays in the command, or null if none does.
     * {@link #describeUnresolvedProperty(String)} says why it stays.
     */
    @ApiStatus.Internal
    public @Nullable String getUnresolvedPropertyOfCommand(@NotNull String command) {
        return findFirst(LSP4IJ_PROPERTY,
                Objects.requireNonNull(replaceProperties(command, Set.of(), new HashMap<>(), false)));
    }

    /**
     * Returns the given property, which stayed in a path or in a command, with why it did, for the message of an error:
     * {@code ${serverDst}, which the installer doesn't have}.
     *
     * @param property a property which {@link #getUnresolvedPropertyOfPath(String)} or
     *                 {@link #getUnresolvedPropertyOfCommand(String)} found.
     * @return the property, and why it isn't replaced.
     */
    @ApiStatus.Internal
    public @NotNull String describeUnresolvedProperty(@NotNull String property) {
        if (!property.endsWith("}")) {
            return property + ", which has no closing }";
        }
        String key = property.substring("${".length(), property.length() - 1);
        if (getProperty(key) != null) {
            // It has a value, which leads back to a property which is being replaced
            return property + ", whose value has a property that refers back to itself";
        }
        if (ServerInstallerDescriptor.SERVER_DIST_PROPERTY.equals(key)) {
            return property + ", which the installer doesn't have: it needs an id which can be the name of a folder";
        }
        return property + ", which the installer doesn't have";
    }

    private static @Nullable String findFirst(@NotNull Pattern pattern, @NotNull String text) {
        Matcher matcher = pattern.matcher(text);
        return matcher.find() ? matcher.group() : null;
    }

    public void setShowNotification(boolean showNotification) {
        this.showNotification = showNotification;
    }

    public boolean isShowNotification() {
        return showNotification;
    }

    /**
     * Records that a task showed the user a message which says why the installation can't go on, as a tool that the
     * server needs which is missing: a {@code showMessage} task without actions, or a {@code checkRuntime} whose runtime
     * doesn't run.
     */
    @ApiStatus.Internal
    public void setMessageShown() {
        this.messageShown = true;
    }

    /**
     * Returns true if a task showed the user a message during this installation which says why it can't go on, as a
     * tool that the server needs which is missing: a {@code showMessage} task without actions, or a
     * {@code checkRuntime} whose runtime doesn't run.
     *
     * @return true if a task showed such a message, and false otherwise.
     */
    @ApiStatus.Internal
    public boolean isMessageShown() {
        return messageShown;
    }

    /**
     * Returns true if an exec task which waited for another one to leave its working directory runs the check of the
     * installer again, and, if the check then passes, as when the other one installed the server, runs neither its
     * command nor those of the later exec tasks in that directory, see {@link #isInstalledMeanwhile(Path)}; and false
     * otherwise, as when the installation is forced.
     *
     * @return true if an exec task which waited runs the check of the installer again, and false otherwise.
     */
    public boolean isCheckAgainAfterWaiting() {
        return checkAgainAfterWaiting;
    }

    /**
     * Sets whether an exec task which waited for another one to leave its working directory runs the check of the
     * installer again, and, if the check then passes, runs neither its command nor those of the later exec tasks in
     * that directory.
     *
     * @param checkAgainAfterWaiting true if an exec task which waited runs the check of the installer again.
     */
    public void setCheckAgainAfterWaiting(boolean checkAgainAfterWaiting) {
        this.checkAgainAfterWaiting = checkAgainAfterWaiting;
    }

    /**
     * Returns true if another installation installed the server in the given locked directory while an exec task of
     * this one waited for it: the exec tasks after that one don't run their commands there either, as npm install after
     * npm init.
     *
     * @param dir the directory, which for a {@code node_modules} folder is the one above it.
     * @return true if another installation installed the server there meanwhile, and false otherwise.
     */
    @ApiStatus.Internal
    public boolean isInstalledMeanwhile(@NotNull Path dir) {
        return installedMeanwhileDirs.contains(dir);
    }

    /**
     * Adds a locked directory in which another installation installed the server while an exec task of this one waited
     * for it.
     *
     * @param dir the directory, which for a {@code node_modules} folder is the one above it.
     */
    @ApiStatus.Internal
    public void addInstalledMeanwhileDir(@NotNull Path dir) {
        installedMeanwhileDirs.add(dir);
    }

    /**
     * Returns what the installation printed, as its consoles show it, whatever consoles are registered (#2772).
     *
     * @return what the installation printed.
     */
    @ApiStatus.Internal
    public @NotNull InstallerOutput getOutput() {
        return output;
    }

    /**
     * Adds an action to the notification which says how the installation ended, whether it failed or not, as one which
     * shows what it printed. The notification has it before the actions of a failure
     * ({@link #addFailureNotificationAction(AnAction)}).
     *
     * @param action the action of the notification.
     */
    @ApiStatus.Internal
    public void addNotificationAction(@NotNull AnAction action) {
        notificationActions.add(action);
    }

    /**
     * Sets whether the user started the installation, and so can be asked in a dialog, as whether to download the
     * runtime which it needs (#3017). A server which installs itself at its start would open it while the user types.
     *
     * @param userInitiated true if the user started it.
     */
    @ApiStatus.Internal
    public void setUserInitiated(boolean userInitiated) {
        this.userInitiated = userInitiated;
    }

    /**
     * Returns true if the user started the installation.
     *
     * @return true if the user started the installation.
     */
    @ApiStatus.Internal
    public boolean isUserInitiated() {
        return userInitiated;
    }

    /**
     * Returns the actions which {@link #addNotificationAction(AnAction)} added, in that order.
     *
     * @return the actions of the notification which says how the installation ended.
     */
    @ApiStatus.Internal
    public @NotNull List<AnAction> getNotificationActions() {
        return Collections.unmodifiableList(notificationActions);
    }

    /**
     * Adds an action to the notification which says that the installation failed, as one which shows the console that
     * has the output of the installation. The notification also has an action which shows the IDE's log, which has
     * each step of the installation.
     *
     * @param action the action of the notification.
     */
    public void addFailureNotificationAction(@NotNull AnAction action) {
        failureNotificationActions.add(action);
    }

    /**
     * Returns the actions which {@link #addFailureNotificationAction(AnAction)} added, in that order.
     *
     * @return the actions of the notification which says that the installation failed.
     */
    public @NotNull List<AnAction> getFailureNotificationActions() {
        return Collections.unmodifiableList(failureNotificationActions);
    }

    /**
     * Records why a task of the {@code start} of the installer failed, for the start of the server to report it
     * (#2502). When {@link #getAction()} is {@link InstallerAction#START}, a task which says why it failed, as a
     * {@code checkRuntime} or a {@code showMessage}, records it instead of showing a notification. An error of the
     * installer, which {@link #setInstallerError(StartFailure)} recorded, stays.
     *
     * @param startFailure why the task failed.
     */
    @ApiStatus.Internal
    public void setStartFailure(@NotNull StartFailure startFailure) {
        if (!installerError) {
            this.startFailure = startFailure;
        }
    }

    /**
     * Records that the {@code start} of the installer failed as the installer has an error, which has to be fixed
     * first: the {@code showMessage} of an {@code onFail}, as one which says that the runtime is missing, doesn't
     * replace it.
     *
     * @param startFailure the error of the installer.
     */
    @ApiStatus.Internal
    public void setInstallerError(@NotNull StartFailure startFailure) {
        this.startFailure = startFailure;
        this.installerError = true;
    }

    /**
     * Returns why a task of the {@code start} of the installer failed, or null if none recorded it.
     *
     * @return why a task of the {@code start} failed, or null.
     */
    @ApiStatus.Internal
    public @Nullable StartFailure getStartFailure() {
        return startFailure;
    }

    /**
     * Sets what starts the server again, as the debug session or the language server whose start the {@code start} of
     * the installer checks, once an action of the message of a failed start fixed what made it fail.
     *
     * @param startAgain what starts the server again, or null.
     */
    @ApiStatus.Internal
    public void setStartAgain(@Nullable Runnable startAgain) {
        this.startAgain = startAgain;
    }

    /**
     * Returns what starts the server again, or null if nothing does, as in an installation.
     *
     * @return what starts the server again, or null.
     */
    @ApiStatus.Internal
    public @Nullable Runnable getStartAgain() {
        return startAgain;
    }

    /**
     * Sets the environment in which the commands of the tasks run, as the environment of the process of the server,
     * which the {@code start} of an installer checks: the environment variables of the run configuration of a debug
     * adapter, or of a language server, over those of the IDE (#2502).
     *
     * @param environment the environment, or null for the IDE's.
     */
    @ApiStatus.Internal
    public void setEnvironment(@Nullable Map<String, String> environment) {
        this.environment = environment != null ? Map.copyOf(environment) : null;
    }

    /**
     * Returns the environment in which the commands of the tasks run: the one which {@link #setEnvironment(Map)} set,
     * or else the IDE's.
     *
     * @return the environment of the commands.
     */
    @ApiStatus.Internal
    public @NotNull Map<String, String> getEnvironment() {
        Map<String, String> environment = this.environment;
        return environment != null ? environment : EnvironmentUtil.getEnvironmentMap();
    }

    /**
     * Sets the PATH with which the commands of the tasks, and the server after its check before a start, find the
     * runtime which LSP4IJ installed, as the one of the user is missing or not supported (#3017).
     *
     * @param runtimePath the PATH, or null for the one of the environment.
     */
    @ApiStatus.Internal
    public void setRuntimePath(@Nullable String runtimePath) {
        this.runtimePath = runtimePath;
    }

    /**
     * Returns the PATH which {@link #setRuntimePath(String)} set, or null when the runtime of the user is used.
     */
    @ApiStatus.Internal
    public @Nullable String getRuntimePath() {
        return runtimePath;
    }

    /**
     * Returns an optional listener notified alongside IDE notifications produced with this context.
     */
    @ApiStatus.Internal
    public @Nullable Consumer<@NotNull Notification> getNotificationListener() {
        return notificationListener;
    }

    /**
     * Sets an optional listener notified alongside IDE notifications produced with this context.
     */
    @ApiStatus.Internal
    public void setNotificationListener(@Nullable Consumer<@NotNull Notification> notificationListener) {
        this.notificationListener = notificationListener;
    }

    /**
     * Returns an optional preparer notified immediately before IDE notifications are published with this context.
     */
    @ApiStatus.Internal
    public @Nullable Consumer<@NotNull Notification> getNotificationPreparer() {
        return notificationPreparer;
    }

    /**
     * Sets an optional preparer notified immediately before IDE notifications are published with this context.
     */
    @ApiStatus.Internal
    public void setNotificationPreparer(@Nullable Consumer<@NotNull Notification> notificationPreparer) {
        this.notificationPreparer = notificationPreparer;
    }

    /**
     * Represents the type of action to perform during installation.
     */
    public static enum InstallerAction {
        /** Only checks for prerequisites or conditions. */
        CHECK,

        /** Only performs the actual installation or execution. */
        RUN,

        /** Performs both a check and the installation. */
        CHECK_AND_RUN,

        /**
         * Runs the {@code start} task of the installer, before a start of the server, in the directory where the
         * server starts (#2502).
         */
        START
    }

    // The releases which the downloads of the run installed, and the server they are kept for, for the check of a
    // newer release (#2835)
    private final @NotNull List<DownloadedRelease> downloadedReleases = new ArrayList<>(); // guarded by itself
    private volatile @Nullable String installedServerKey;

    /**
     * The release which a download installed, which the check for a newer release compares with the latest (#2835).
     *
     * @param lookup  what the download looked up, as {@code github:owner/repo} or {@code maven:groupId:artifactId}, or
     *                null for a download of its {@code url} only.
     * @param release the release which it installed, as the tag of a GitHub release or the version of a Maven artifact,
     *                or null if it isn't known, as when the download fell back to its {@code url}.
     */
    @ApiStatus.Internal
    public record DownloadedRelease(@Nullable String lookup, @Nullable String release) {
    }

    /**
     * Adds the release which a download of the run installed.
     *
     * @param release the release which a download installed.
     */
    @ApiStatus.Internal
    public void addDownloadedRelease(@NotNull DownloadedRelease release) {
        synchronized (downloadedReleases) {
            downloadedReleases.add(release);
        }
    }

    /**
     * Returns the releases which the downloads of the run installed, in the order they were downloaded.
     *
     * @return the releases which the downloads of the run installed.
     */
    @ApiStatus.Internal
    public @NotNull List<DownloadedRelease> getDownloadedReleases() {
        synchronized (downloadedReleases) {
            return List.copyOf(downloadedReleases);
        }
    }

    /**
     * Forgets the releases of an earlier run, as the start of an installation does.
     */
    @ApiStatus.Internal
    public void clearDownloadedReleases() {
        synchronized (downloadedReleases) {
            downloadedReleases.clear();
        }
    }

    /**
     * Returns the key of the server which a successful run keeps the downloaded releases for, as
     * {@code lsp:<id of the language server>}, or null if the installation isn't one of a server, as a run of the
     * Installer tab of a new language server.
     *
     * @return the key of the installed server, or null.
     */
    @ApiStatus.Internal
    public @Nullable String getInstalledServerKey() {
        return installedServerKey;
    }

    /**
     * Sets the key of the server which a successful run keeps the downloaded releases for.
     *
     * @param installedServerKey the key of the installed server, or null for none.
     */
    @ApiStatus.Internal
    public void setInstalledServerKey(@Nullable String installedServerKey) {
        this.installedServerKey = installedServerKey;
    }
}
