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
package com.redhat.devtools.lsp4ij.installation;

import com.intellij.notification.Notification;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.popup.JBPopupListener;
import com.intellij.openapi.ui.popup.LightweightWindowEvent;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.text.HtmlChunk;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.wm.IdeFocusManager;
import com.intellij.openapi.wm.IdeFrame;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.ServerMessageHandler;
import com.redhat.devtools.lsp4ij.dap.settings.DebugAdapterServerListConfigurable;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTask;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.ExecTask;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.RuntimeVersionOffer;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import com.redhat.devtools.lsp4ij.settings.LanguageServerListConfigurable;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.annotations.VisibleForTesting;

import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/**
 * The question which LSP4IJ asks before an installer which installs its server into the user's environment outside
 * LSP4IJ, one with {@code "scope": "global"}, as those which run {@code go install}, {@code gem install} or
 * {@code pip install}, runs by itself, as at the first start of the server (#1958): a notification names the server
 * and the commands of the installer, with the actions Install, Not now and Edit Settings, which opens the settings of
 * the server and leaves the question open (#2924).
 *
 * @param serverName the name of the server.
 * @param commands   the commands of the {@code exec} tasks of the {@code run} of the installer, with their macros, such
 *                   as {@code $USER_HOME$}, and {@code ${server.command.program}} expanded.
 * @param settings   the settings of the server, which Edit Settings opens, or null for a question without that action.
 * @param versionOffer the offer to set the version of the runtime for the project, if that is what is missing, or null.
 */
@ApiStatus.Internal
public record InstallQuestion(@NotNull String serverName,
                              @NotNull List<String> commands,
                              @Nullable ServerSettingsPage settings,
                              @Nullable RuntimeVersionOffer versionOffer) {

    /**
     * The page of a language server or of a debug adapter in the settings.
     *
     * @param kind     whether the server is a language server or a debug adapter.
     * @param serverId the id of the server.
     */
    public record ServerSettingsPage(@NotNull ServerInstallerDescriptor.ServerKind kind, @NotNull String serverId) {

        /**
         * Opens the settings, with the server selected.
         *
         * @param project the project whose settings open.
         */
        public void open(@NotNull Project project) {
            switch (kind) {
                case LANGUAGE_SERVER -> LanguageServerListConfigurable.showServer(project, serverId);
                case DEBUG_ADAPTER -> DebugAdapterServerListConfigurable.showServer(project, serverId);
            }
        }
    }

    /**
     * Asks the user an {@link InstallQuestion}.
     */
    @FunctionalInterface
    public interface Asker {

        /**
         * Asks the given question.
         *
         * @param question the question.
         * @param project  the project to ask it in, or null to ask it in the IDE.
         * @return a future which completes with true when the user chooses Install, and with false when the user
         * chooses Not now or dismisses the question. Cancelling it withdraws the question.
         */
        @NotNull CompletableFuture<Boolean> ask(@NotNull InstallQuestion question, @Nullable Project project);
    }

    private static volatile @NotNull Asker asker = InstallQuestion::notify;

    public InstallQuestion {
        commands = List.copyOf(commands);
    }

    public InstallQuestion(@NotNull String serverName,
                           @NotNull List<String> commands,
                           @Nullable ServerSettingsPage settings) {
        this(serverName, commands, settings, null);
    }

    /**
     * Returns this question with the given offer to set the version of the runtime, which comes first (#2865).
     *
     * @param offer the offer, or null for none.
     * @return the question with the offer.
     */
    public @NotNull InstallQuestion withVersionOffer(@Nullable RuntimeVersionOffer offer) {
        return new InstallQuestion(serverName, commands, settings, offer);
    }

    /**
     * Returns the question to ask before the given installer installs its server by itself, if it installs it into the
     * user's environment outside LSP4IJ, as its {@code "scope": "global"} says, and null otherwise.
     *
     * @param descriptor the installer, or null for none.
     * @param serverName the name of the server, or an empty string to name it as the installer is named.
     * @param project    the project whose macros, as {@code $PROJECT_DIR$}, the commands take, or null.
     * @param server     the server, whose command gives {@code ${server.command.program}}, or null if it is unknown.
     * @param settings   the settings of the server, or null if it has none.
     * @return the question to ask before the installer installs its server by itself, or null to install it without
     * asking.
     */
    public static @Nullable InstallQuestion of(@Nullable ServerInstallerDescriptor descriptor,
                                               @NotNull String serverName,
                                               @Nullable Project project,
                                               @Nullable CommandLineUpdater server,
                                               @Nullable ServerSettingsPage settings) {
        if (descriptor == null || descriptor.getScope() != ServerInstallerDescriptor.Scope.GLOBAL) {
            return null;
        }
        String commandLine = server != null ? server.getCommandLine() : null;
        List<String> serverCommand = commandLine != null ? CommandUtils.createCommands(commandLine) : List.of();
        List<String> commands = new ArrayList<>();
        collectCommands(descriptor.getRun(), project, serverCommand.isEmpty() ? null : serverCommand.get(0), commands);
        return new InstallQuestion(serverName.isBlank() ? descriptor.getName() : serverName, commands, settings);
    }

    /**
     * Returns the program of the command of the given server, with its macros expanded, or null if it has none.
     */
    public static @Nullable String getProgram(@NotNull CommandLineUpdater server, @Nullable Project project) {
        String commandLine = server.getCommandLine();
        if (commandLine == null) {
            return null;
        }
        var command = CommandUtils.createCommands(CommandUtils.resolveCommandLine(commandLine, project));
        return command.isEmpty() ? null : command.get(0);
    }

    /**
     * Collects the commands of the {@code exec} tasks of the given task and of the tasks after it, in the order of the
     * installer, those of {@code onSuccess} before those of {@code onFail}, of which only one branch runs: with their
     * macros and the given program of the server's command expanded, but not {@code ${server.command}}.
     */
    private static void collectCommands(@Nullable InstallerTask task,
                                        @Nullable Project project,
                                        @Nullable String program,
                                        @NotNull List<String> commands) {
        if (task == null) {
            return;
        }
        if (task instanceof ExecTask exec) {
            String command = exec.getCommand()
                    .stream()
                    .map(argument -> CommandUtils.resolveCommandLine(withProgram(argument, program), project))
                    .collect(Collectors.joining(" "));
            if (!command.isBlank() && !commands.contains(command)) {
                commands.add(command);
            }
        }
        collectCommands(task.getOnSuccess(), project, program, commands);
        collectCommands(task.getOnFail(), project, program, commands);
    }

    /**
     * Replaces {@code ${server.command.program}} in the given argument, with quotes around a program which needs them,
     * as the user would type it.
     */
    private static @NotNull String withProgram(@NotNull String argument, @Nullable String program) {
        return program == null ? argument
                : argument.replace("${" + InstallerContext.SERVER_COMMAND_PROGRAM_PROPERTY + "}",
                program.indexOf(' ') < 0 ? program : "\"" + program + "\"");
    }

    /**
     * Asks this question.
     *
     * @param project the project to ask it in, or null to ask it in the IDE.
     * @return a future which completes with true when the user chooses Install, and with false when the user chooses
     * Not now or dismisses the question. Cancelling it withdraws the question.
     */
    public @NotNull CompletableFuture<Boolean> ask(@Nullable Project project) {
        return asker.ask(this, project);
    }

    /**
     * Returns the title of the notification which asks this question, which says whether it is about a language server
     * or a debug adapter (#2974).
     *
     * @return the title of the notification which asks this question.
     */
    public @NotNull String getTitle() {
        String name = settings != null ? settings.kind().describe(serverName, null) : serverName;
        return versionOffer != null && !versionOffer.isBeforeInstall()
                ? LanguageServerBundle.message("server.installer.version.not.set.title", name,
                versionOffer.getProjectName())
                : LanguageServerBundle.message("server.installer.global.question.title", name);
    }

    /**
     * Returns the content of the notification which asks this question, in HTML: the commands of the installer, and
     * that they install outside LSP4IJ.
     *
     * @return the content of the notification which asks this question.
     */
    public @NotNull String getContent() {
        if (versionOffer == null) {
            return getInstallContent();
        }
        return versionOffer.isBeforeInstall()
                // The reason for the first action, at the start: a balloon shows only two lines until it is expanded
                ? versionOffer.getContent() + "<br>" + getInstallContent()
                : versionOffer.getContent() + "<br>"
                + LanguageServerBundle.message("server.installer.version.not.set.install", getInstallContent());
    }

    private @NotNull String getInstallContent() {
        if (commands.isEmpty()) {
            return LanguageServerBundle.message("server.installer.global.question.content.without.command");
        }
        String commandsHtml = commands.stream()
                .map(command -> LanguageServerBundle.messageHtmlBody("server.installer.global.question.command", command))
                .collect(Collectors.joining(", "));
        return LanguageServerBundle.messageHtmlBody("server.installer.global.question.content", HtmlChunk.raw(commandsHtml));
    }

    /**
     * Replaces the notification which asks the question with the given asker until the given disposable is disposed,
     * so that a test answers it without UI.
     *
     * @param testAsker        the asker.
     * @param parentDisposable the disposable.
     */
    @TestOnly
    public static void setAsker(@NotNull Asker testAsker, @NotNull Disposable parentDisposable) {
        var previous = asker;
        asker = testAsker;
        Disposer.register(parentDisposable, () -> asker = previous);
    }

    /**
     * Asks the given question with a notification which stays until the user answers it: Install completes the answer
     * with true; Not now, and a dismissal, as when the user closes the balloon, with false. A project which closes
     * meanwhile withdraws the question, as a debug adapter, whose installer the projects share, may still ask it for
     * another project.
     */
    @VisibleForTesting
    static @NotNull CompletableFuture<Boolean> notify(@NotNull InstallQuestion question, @Nullable Project project) {
        CompletableFuture<Boolean> answer = new CompletableFuture<>();
        ApplicationManager.getApplication().invokeLater(() -> {
            try {
                if (answer.isDone()) {
                    // Withdrawn before it was shown
                    return;
                }
                if (project != null && project.isDisposed()) {
                    answer.cancel(true);
                    return;
                }
                var notification = new Notification(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_REQUEST_GROUP_ID,
                        StringUtil.escapeXmlEntities(question.getTitle()),
                        question.getContent(),
                        NotificationType.INFORMATION);
                // Not expiring actions: an expiring one expires the notification before it runs, and its expiry would
                // answer Not now first. The answer expires the notification
                if (question.versionOffer() != null) {
                    // The question stays until the version is set, and the check, which runs again then, takes it back
                    notification.addAction(NotificationAction.createSimple(question.versionOffer().getActionText(),
                            question.versionOffer()::setVersion));
                }
                notification.addAction(NotificationAction.createSimple(
                        LanguageServerBundle.message("server.installer.global.question.install"),
                        () -> answer.complete(true)));
                notification.addAction(NotificationAction.createSimple(
                        LanguageServerBundle.message("server.installer.global.question.not.now"),
                        () -> answer.complete(false)));
                // Whether Edit Settings opens the settings right now
                var editing = new AtomicBoolean();
                if (question.settings() != null) {
                    notification.addAction(NotificationAction.create(
                            LanguageServerBundle.message("action.lsp.console.explorer.edit.server.text"),
                            (event, source) -> {
                                // The question of an installer which the projects share is in the frame of any of them
                                var settingsProject = project != null ? project : event.getProject();
                                if (settingsProject == null || settingsProject.isDisposed()) {
                                    return;
                                }
                                editing.set(true);
                                try {
                                    question.settings().open(settingsProject);
                                } finally {
                                    editing.set(false);
                                }
                            }));
                }
                // Dismissed without an answer, as when the notification is cleared: as Not now
                notification.whenExpired(() -> answer.complete(false));
                // Answered or withdrawn, as when the user installs the server meanwhile
                answer.whenComplete((install, error) -> notification.expire());
                Notifications.Bus.notify(notification, project != null ? project : getProjectBehind(
                        KeyboardFocusManager.getCurrentKeyboardFocusManager().getActiveWindow(),
                        IdeFocusManager.getGlobalInstance().getLastFocusedFrame()));
                var balloon = notification.getBalloon();
                if (balloon != null) {
                    balloon.addListener(new JBPopupListener() {
                        @Override
                        public void onClosed(@NotNull LightweightWindowEvent event) {
                            if (editing.get()) {
                                // The settings closed the balloon, not the user: the question stays in the
                                // Notifications tool window
                                return;
                            }
                            // The user closed the balloon without an answer: as Not now, unless the project closes.
                            // Later, so that an action which closes the balloon as it runs answers first
                            ApplicationManager.getApplication().invokeLater(() -> {
                                if (project != null && project.isDisposed()) {
                                    answer.cancel(true);
                                } else {
                                    answer.complete(false);
                                }
                            });
                        }
                    });
                }
            } catch (Throwable e) {
                // The question couldn't be asked: the installation ends with the error, rather than wait for an answer
                // forever
                answer.completeExceptionally(e);
            }
        });
        return answer;
    }

    /**
     * Returns the project of the given frame, which the user used last, if another window is active, as the settings,
     * in which the user changed the server (#2924), or null if a frame is active: IntelliJ shows the balloon of a
     * notification of no project in the active window, and only if it is a frame.
     */
    static @Nullable Project getProjectBehind(@Nullable Window activeWindow, @Nullable IdeFrame lastFrame) {
        var project = activeWindow instanceof IdeFrame || lastFrame == null ? null : lastFrame.getProject();
        return project != null && !project.isDisposed() ? project : null;
    }
}
