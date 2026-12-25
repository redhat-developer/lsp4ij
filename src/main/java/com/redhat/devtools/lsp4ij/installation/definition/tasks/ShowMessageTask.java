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
package com.redhat.devtools.lsp4ij.installation.definition.tasks;


import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.text.StringUtil;
import com.redhat.devtools.lsp4ij.ServerMessageHandler;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTask;
import com.redhat.devtools.lsp4ij.internal.NotificationLinks;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * TODO: Revisit this task
 */
public class ShowMessageTask extends InstallerTask {

    // A link, whose URL and text the plain text of a message keeps
    private static final Pattern LINK = Pattern.compile("<a\\s[^>]*href\\s*=\\s*\"([^\"]*)\"[^>]*>(.*?)</a>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    // The end of a paragraph, or a line break, which starts a line of the plain text of a message
    private static final Pattern LINE_BREAK = Pattern.compile("</p>|<br\\s*/?>", Pattern.CASE_INSENSITIVE);

    private final @NotNull List<InstallerTask> actions;
    private final @NotNull String content;

    public ShowMessageTask(@Nullable String id,
                           @Nullable String name,
                           @NotNull String content,
                           @Nullable InstallerTask onFail,
                           @Nullable InstallerTask onSuccess,
                           @NotNull List<InstallerTask> actions,
                           @NotNull ServerInstallerDescriptor serverInstallerDeclaration) {
        super(id, name, onFail, onSuccess, serverInstallerDeclaration);
        this.content = content;
        this.actions = actions;
    }

    @Override
    public boolean run(@NotNull InstallerContext context) {
        Ref<InstallerTask> selectedAction = new Ref<>();
        String title =  getName() != null  ? getName() : "Error";
        if (context.getAction() == InstallerContext.InstallerAction.START) {
            // Before a start of the server, which reports it in place of the notification of this task (#2502). Without
            // its actions: the start of a language server can't wait for a click, and an action would need the
            // installation of the server
            if (!actions.isEmpty()) {
                context.printError("Before a start, the actions of '" + title + "' aren't offered");
            }
            context.printError(title + ": " + toPlainText(content));
            // The name comes from the installer, which the user can write
            context.setStartFailure(new InstallerContext.StartFailure(StringUtil.escapeXmlEntities(title), content,
                    List.of()));
            return false;
        }
        // The links of the message are actions too, after those of the task: opening one isn't a choice, for which the
        // task goes on waiting (#2655)
        var message = NotificationLinks.extract(content);
        Notification notification = !actions.isEmpty()
                ? new WaitingInstallerPromptNotification(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID,
                        title,
                        message.html(),
                        NotificationType.ERROR)
                : new Notification(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID,
                        title,
                        message.html(),
                        NotificationType.ERROR);

        for (var action : actions) {
            notification.addAction(new AnAction(action.getName()) {
                @Override
                public void actionPerformed(@NotNull AnActionEvent anActionEvent) {
                    synchronized (selectedAction) {
                        selectedAction.set(action);
                        selectedAction.notifyAll();
                    }
                }
            });
        }
        notification.addActions(message.actions());
        if (actions.isEmpty()) {
            // The installation ends with this notification, in place of the one of its end, so it has the actions of
            // that one, as Show Installer Output (#2772). Not a prompt, whose choice the installation waits for
            context.getNotificationActions().forEach(notification::addAction);
        }
        if (!actions.isEmpty()) {
            // Wake the waiting installer thread immediately when the notification is closed or expired.
            notification.whenExpired(() -> {
                synchronized (selectedAction) {
                    selectedAction.notifyAll();
                }
            });
        }
        var preparer = context.getNotificationPreparer();
        if (preparer != null) {
            preparer.accept(notification);
        }
        Notifications.Bus.notify(notification, context.getProject());
        var listener = context.getNotificationListener();
        if (listener != null) {
            listener.accept(notification);
        }

        if (actions.isEmpty()) {
            // Also in the console of the installation, and in the IDE's log: the balloon of the group of the messages
            // of the language servers can be turned off, or go unseen
            context.printError(title + ": " + toPlainText(content));
            context.setShowNotification(false);
            context.setMessageShown();
            return false;
        }

        // Waits until the user chooses an action, closes the notification, or cancels the installation
        try {
            while (selectedAction.isNull() && !notification.isExpired()) {
                ProgressManager.checkCanceled();
                try {
                    synchronized (selectedAction) {
                        if (selectedAction.isNull() && !notification.isExpired()) {
                            selectedAction.wait(1000);
                        }
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new ProcessCanceledException(e);
                }
            }
        } finally {
            if (selectedAction.isNull() && !notification.isExpired()) {
                notification.expire();
            }
        }
        if (!selectedAction.isNull()) {
            var stepAction = selectedAction.get();
            return stepAction.execute(context);
        }
        return false;
    }

    @ApiStatus.Internal
    public static boolean isWaitingInstallerPrompt(@NotNull Notification notification) {
        return notification instanceof WaitingInstallerPromptNotification;
    }

    private static final class WaitingInstallerPromptNotification extends Notification {
        private WaitingInstallerPromptNotification(@NotNull String groupId,
                                                   @NotNull String title,
                                                   @NotNull String content,
                                                   @NotNull NotificationType type) {
            super(groupId, title, content, type);
        }
    }

    /**
     * Returns the given message, in HTML, as plain text for a console: a paragraph or a line break starts a line, a
     * link is its text followed by its URL in parentheses, and the other tags are dropped.
     *
     * @param html the message in HTML, as the {@code content} of the task gives it.
     * @return the message as plain text.
     */
    @ApiStatus.Internal
    public static @NotNull String toPlainText(@NotNull String html) {
        String text = LINK.matcher(html).replaceAll(link -> {
            String label = StringUtil.removeHtmlTags(link.group(2)).trim();
            String url = link.group(1);
            return Matcher.quoteReplacement(label.equals(url) ? url : label + " (" + url + ")");
        });
        // Line by line, as removing the tags of a text makes its line ends spaces
        return LINE_BREAK.splitAsStream(text)
                .map(line -> StringUtil.unescapeXmlEntities(StringUtil.removeHtmlTags(line)).trim())
                .filter(line -> !line.isEmpty())
                .collect(Collectors.joining("\n"));
    }
}
