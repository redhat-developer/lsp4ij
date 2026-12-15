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
package com.redhat.devtools.lsp4ij.dap.stepping;

import com.intellij.execution.ui.ConsoleViewContentType;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.MessageType;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.ui.popup.JBPopupListener;
import com.intellij.openapi.ui.popup.LightweightWindowEvent;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.SimpleListCellRenderer;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.frame.XSuspendContext;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DAPDebugProcess;
import com.redhat.devtools.lsp4ij.dap.DAPIJUtils;
import com.redhat.devtools.lsp4ij.dap.client.DAPSuspendContext;
import org.eclipse.lsp4j.debug.GotoTarget;
import org.eclipse.lsp4j.debug.Source;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Function;

/**
 * Jump to Cursor: the thread of the stop goes on at the line of the caret, without running the code in between, with
 * the 'gotoTargets' and 'goto' requests of its debug adapter (supportsGotoTargetsRequest), as debugpy and CodeLLDB
 * support (#2111). IntelliJ has no action of its own for it: Run to Cursor runs the code in between, and only forward.
 * <p>
 * The action follows Run to Cursor in the context menu of the editor and in the Run | Debugging Actions menu. It is
 * shown when the debug adapter of the session supports it, which it may announce only once the program is launched,
 * and enabled while the session is suspended at a stop of such a debug adapter, in an editor of a file that the debug
 * adapter debugs. A line without a target is reported, and among several targets, as a line with two statements may
 * have, the user chooses one by its label.
 */
public class DAPJumpToCursorAction extends AnAction implements DumbAware {

    public static final @NotNull String ID = "DAP.JumpToCursor";

    public DAPJumpToCursorAction() {
        getTemplatePresentation().setDescription(DAPBundle.messagePlainPointer("action.DAP.JumpToCursor.description"));
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }

    @Override
    public void update(@NotNull AnActionEvent e) {
        XDebugSession session = getSession(e);
        boolean visible = session != null
                && session.getDebugProcess() instanceof DAPDebugProcess debugProcess
                && debugProcess.isSupportsGotoTargets();
        e.getPresentation().setVisible(visible);
        e.getPresentation().setEnabled(visible && canJump(session.getSuspendContext())
                && getDebuggableFile(e, session) != null);
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        XDebugSession session = getSession(e);
        Editor editor = e.getData(CommonDataKeys.EDITOR);
        VirtualFile file = session != null ? getDebuggableFile(e, session) : null;
        if (editor == null || file == null || !canJump(session.getSuspendContext())) {
            return;
        }
        var context = (DAPSuspendContext) session.getSuspendContext();
        var document = editor.getDocument();
        int offset = editor.getCaretModel().getOffset();
        int line = document.getLineNumber(offset);
        int column = offset - document.getLineStartOffset(line) + 1;
        Source source = new Source();
        source.setPath(DAPIJUtils.getFilePath(file));
        source.setName(DAPIJUtils.getFileName(file));
        jumpTo(session, context, source, line + 1, column, targets -> choose(editor, targets));
    }

    /**
     * Makes the thread of the given stop go on at the given location: it asks the debug adapter of the stop for the
     * targets of the location, reports that there is none, or makes the thread go on at the only one, or at the one
     * that the given function chooses among several. The requests are sent on a thread of the application's pool, not
     * on the calling thread, as the EDT: LSP4J writes a request on the thread which sends it, which a debug adapter
     * that doesn't read its input would block.
     *
     * @param session the debug session.
     * @param context the stop of the session.
     * @param source  the source of the location.
     * @param line    the line of the location, 1-based.
     * @param column  the column of the location, 1-based.
     * @param choose  chooses one of several targets, and completes with null when none is chosen.
     * @return the future, completed once the debug adapter has answered 'goto', or once there is no target to go on at.
     */
    static @NotNull CompletableFuture<@Nullable Void> jumpTo(@NotNull XDebugSession session,
                                                            @NotNull DAPSuspendContext context,
                                                            @NotNull Source source,
                                                            int line,
                                                            int column,
                                                            @NotNull Function<GotoTarget @NotNull [], CompletableFuture<@Nullable GotoTarget>> choose) {
        var client = context.getClient();
        Integer threadId = context.getThreadId();
        if (threadId == null) {
            return CompletableFuture.completedFuture(null);
        }
        var executor = AppExecutorUtil.getAppExecutorService();
        return CompletableFuture.supplyAsync(() -> client.getGotoTargets(source, line, column), executor)
                .thenCompose(Function.identity())
                .thenCompose(targets -> {
                    if (targets.length == 0) {
                        session.reportMessage(DAPBundle.message("dap.stepping.jumpToCursor.noTarget"), MessageType.WARNING);
                        return CompletableFuture.completedFuture(null);
                    }
                    return targets.length == 1 ? CompletableFuture.completedFuture(targets[0]) : choose.apply(targets);
                })
                // Off the EDT, which completes the choice of the popup
                .thenComposeAsync(target -> {
                    // Unless none was chosen, or the session left the stop meanwhile
                    if (target == null || session.getSuspendContext() != context) {
                        return CompletableFuture.completedFuture(null);
                    }
                    // A refusal of the debug adapter is reported by goTo, which leaves the session where it was
                    return client.goTo(threadId, target.getId());
                }, executor)
                .exceptionally(error -> {
                    // The debug adapter refused to give the targets
                    if (session.getDebugProcess() instanceof DAPDebugProcess debugProcess) {
                        Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
                        debugProcess.print(DAPBundle.message("dap.stepping.jumpToCursor.failed", cause.getMessage()),
                                ConsoleViewContentType.ERROR_OUTPUT);
                    }
                    return null;
                });
    }

    /**
     * Lets the user choose one of the given targets by its label, in a popup in the given editor.
     *
     * @return the future of the chosen target, completed with null when the popup is closed without one.
     */
    private static @NotNull CompletableFuture<@Nullable GotoTarget> choose(@NotNull Editor editor,
                                                                          GotoTarget @NotNull [] targets) {
        var chosen = new CompletableFuture<@Nullable GotoTarget>();
        ApplicationManager.getApplication().invokeLater(() -> {
            if (editor.isDisposed()) {
                chosen.complete(null);
                return;
            }
            JBPopupFactory.getInstance()
                    .createPopupChooserBuilder(List.of(targets))
                    .setTitle(DAPBundle.message("dap.stepping.jumpToCursor.choose"))
                    .setRenderer(SimpleListCellRenderer.create("", GotoTarget::getLabel))
                    .setItemChosenCallback(chosen::complete)
                    .addListener(new JBPopupListener() {
                        @Override
                        public void onClosed(@NotNull LightweightWindowEvent event) {
                            if (!event.isOk()) {
                                chosen.complete(null);
                            }
                        }
                    })
                    .createPopup()
                    .showInBestPositionFor(editor);
        });
        return chosen;
    }

    /**
     * Returns true if the thread of the given stop can go on elsewhere: the stop has a thread, and its debug adapter
     * supports Jump to Cursor.
     */
    private static boolean canJump(@Nullable XSuspendContext context) {
        return context instanceof DAPSuspendContext dapContext
                && dapContext.getThreadId() != null
                && dapContext.getClient().isSupportsGotoTargetsRequest();
    }

    /**
     * Returns the file of the event's editor when the debug adapter of the given session debugs it, and null otherwise.
     */
    private static @Nullable VirtualFile getDebuggableFile(@NotNull AnActionEvent e, @NotNull XDebugSession session) {
        Editor editor = e.getData(CommonDataKeys.EDITOR);
        if (editor == null || !(session.getDebugProcess() instanceof DAPDebugProcess debugProcess)) {
            return null;
        }
        VirtualFile file = FileDocumentManager.getInstance().getFile(editor.getDocument());
        return file != null && debugProcess.getServerDescriptor().isDebuggableFile(file, session.getProject()) ? file : null;
    }

    /**
     * Returns the event's debug session, or the project's current one, and null when there is none.
     */
    private static @Nullable XDebugSession getSession(@NotNull AnActionEvent e) {
        XDebugSession session = e.getDataContext().getData(XDebugSession.DATA_KEY);
        if (session != null) {
            return session;
        }
        Project project = e.getProject();
        return project != null ? XDebuggerManager.getInstance(project).getCurrentSession() : null;
    }
}
