/*******************************************************************************
 * Copyright (c) 2024 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.commands;

import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.JSONUtils;
import com.redhat.devtools.lsp4ij.LSPNotificationConstants;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.internal.NotificationLinks;
import org.eclipse.lsp4j.Command;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Assertions;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Tests for LSP {@link CommandExecutor}.
 */
public class CommandExecutorTest extends BasePlatformTestCase {

    public void testExecuteCommandWithInvalidTextEdit() throws IOException {
        String command = """
                {
                    "title": "2 implementations",
                    "command": "rust-analyzer.showReferences",
                    "arguments": [
                        "file:///c:/Users/azerr/git/pingora/pingora-limits/src/estimator.rs",
                        {
                            "line": 25,
                            "character": 11
                        },
                        [
                            {
                                "uri": "file:///c:/Users/azerr/git/pingora/pingora-limits/src/estimator.rs",
                                "range": {
                                    "start": {
                                        "line": 29,
                                        "character": 0
                                    },
                                    "end": {
                                        "line": 84,
                                        "character": 1
                                    }
                                }
                            },
                            {
                                "uri": "file:///c:/Users/azerr/git/pingora/pingora-limits/benches/benchmark.rs",
                                "range": {
                                    "start": {
                                        "line": 68,
                                        "character": 0
                                    },
                                    "end": {
                                        "line": 76,
                                        "character": 1
                                    }
                                }
                            }
                        ]
                    ]
                }
                """;
        assertExecuteCommand(command, false);
    }

    public void testExecuteCommandWithValidTextEdit() throws IOException {
        String command = """
                {
                    "title": "2 implementations",
                    "command": "rust-analyzer.showReferences",
                    "arguments": [
                        "file:///c:/Users/azerr/git/pingora/pingora-limits/src/estimator.ts",
                        {
                            "line": 25,
                            "character": 11
                        },
                        [
                            {
                                "uri": "file:///c:/Users/azerr/git/pingora/pingora-limits/src/estimator.ts",
                                "range": {
                                    "start": {
                                        "line": 29,
                                        "character": 0
                                    },
                                    "end": {
                                        "line": 84,
                                        "character": 1
                                    }
                                },
                                "newText": "foo"
                            },
                            {
                                "uri": "file:///c:/Users/azerr/git/pingora/pingora-limits/benches/benchmark.ts",
                                "range": {
                                    "start": {
                                        "line": 68,
                                        "character": 0
                                    },
                                    "end": {
                                        "line": 76,
                                        "character": 1
                                    }
                                }
                            }
                        ]
                    ]
                }
                """;
        assertExecuteCommand(command, true);
    }


    /**
     * A command which no language server executes runs the IntelliJ action of its id, with the command, the file and
     * the editor in the data context of the action.
     */
    public void testACommandRunsTheActionOfItsId() {
        var file = myFixture.configureByText("command.txt", "text").getVirtualFile();
        var performed = new CopyOnWriteArrayList<AnActionEvent>();
        // Dumb aware, as IntelliJ doesn't run an action that isn't while it indexes
        var action = DumbAwareAction.create(performed::add);
        String id = "lsp4ij.test.commandAction";
        ActionManager.getInstance().registerAction(id, action);
        Disposer.register(getTestRootDisposable(), () -> ActionManager.getInstance().unregisterAction(id));
        var context = new LSPCommandContext(new Command("Run the action", id), getProject())
                .setFile(file)
                .setEditor(myFixture.getEditor())
                .setShowNotificationError(false);

        var result = CommandExecutor.executeCommand(context);

        assertTrue("the command runs the action", result.exists());
        assertEquals("the times the action ran", 1, performed.size());
        var dataContext = performed.get(0).getDataContext();
        assertEquals(id, dataContext.getData(CommandExecutor.LSP_COMMAND).getCommand());
        assertEquals(file, dataContext.getData(CommonDataKeys.VIRTUAL_FILE));
        assertSame(myFixture.getEditor(), dataContext.getData(CommonDataKeys.EDITOR));
    }

    /**
     * The notification of a command which nothing executes says that a plugin must contribute it, and an action under
     * it opens the guide which says how, rather than a link in its text, which a balloon doesn't make clickable without
     * the deprecated listener (#2655).
     */
    public void testTheNotificationOfAMissingCommandOpensTheGuideWithAnAction() {
        var notifications = new CopyOnWriteArrayList<Notification>();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                notifications.add(notification);
            }
        });
        String id = "lsp4ij.test.missingCommand";
        var context = new LSPCommandContext(new Command("Missing", id), getProject())
                .setShowNotificationError(true);

        var result = CommandExecutor.executeCommand(context);

        assertFalse("nothing executes the command", result.exists());
        PlatformTestUtil.waitWithEventsDispatching("a notification says that the command is missing",
                () -> !notifications.isEmpty(), 10);
        var notification = notifications.get(0);
        assertEquals(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID, notification.getGroupId());
        assertEquals(LanguageServerBundle.message("lsp.command.error.title", id), notification.getTitle());
        assertEquals(NotificationType.ERROR, notification.getType());
        assertEquals("<p>Missing <code>" + id + "</code> command! It needs to be contributed by an IntelliJ plugin.</p>\n",
                notification.getContent());
        assertSize(1, notification.getActions());
        var guide = assertInstanceOf(notification.getActions().get(0), NotificationLinks.LinkAction.class);
        assertEquals("How to contribute a command", guide.getTemplateText());
        assertEquals("https://github.com/redhat-developer/lsp4ij/blob/main/docs/DeveloperGuide.md#lsp-commands",
                guide.getUrl());
    }

    private void assertExecuteCommand(String command, boolean expected) throws IOException {
        Command cmd =  JSONUtils.getLsp4jGson().fromJson(new StringReader(command), Command.class);
        LSPCommandContext context = new LSPCommandContext(cmd, getProject());
        context.setShowNotificationError(false);

        Path filePath = Files.createTempFile(Path.of(FileUtil.getTempDirectory()), null, ".ts");
        VirtualFile file = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(filePath);
        context.setFile(file);
        CommandExecutor.LSPCommandResponse result = CommandExecutor.executeCommand(context);
        Assertions.assertEquals(expected, result.exists());
    }
}
