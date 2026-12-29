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
package com.redhat.devtools.lsp4ij.dap.memory;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.diff.DiffColors;
import com.intellij.openapi.editor.colors.EditorColors;
import com.intellij.openapi.editor.colors.EditorColorsManager;
import com.intellij.openapi.editor.colors.EditorFontType;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.FileEditorState;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.UserDataHolderBase;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.DocumentAdapter;
import com.intellij.ui.PopupHandler;
import com.intellij.ui.ScrollPaneFactory;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBTextField;
import com.intellij.ui.table.JBTable;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import com.intellij.xdebugger.XDebugSessionListener;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.breakpoints.DAPDataBreakpointHandler;
import com.redhat.devtools.lsp4ij.dap.client.DAPClient;
import com.redhat.devtools.lsp4ij.dap.client.DAPStackFrame;
import com.redhat.devtools.lsp4ij.dap.client.DAPSuspendContext;
import org.eclipse.lsp4j.debug.EvaluateArgumentsContext;
import org.eclipse.lsp4j.debug.EvaluateResponse;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.eclipse.lsp4j.debug.InvalidatedAreas;
import org.eclipse.lsp4j.debug.StackFrame;
import org.eclipse.lsp4j.debug.StackTraceArguments;
import org.eclipse.lsp4j.debug.WriteMemoryResponse;
import org.jetbrains.annotations.TestOnly;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.DefaultCellEditor;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.JViewport;
import javax.swing.event.DocumentEvent;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Font;
import java.awt.Point;
import java.awt.Rectangle;
import java.beans.PropertyChangeListener;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import static com.redhat.devtools.lsp4ij.dap.memory.MemoryTableModel.ADDRESS_COLUMN;
import static com.redhat.devtools.lsp4ij.dap.memory.MemoryTableModel.BYTES_PER_ROW;
import static com.redhat.devtools.lsp4ij.dap.memory.MemoryTableModel.FIRST_ASCII_COLUMN;
import static com.redhat.devtools.lsp4ij.dap.memory.MemoryTableModel.FIRST_HEX_COLUMN;

/**
 * The editor of a Memory view (#2112): a table of the memory around a memory reference, a row of 16 bytes at a time,
 * in hexadecimal and in ASCII, which reads its pages with 'readMemory' as it shows them. It opens on the row of the
 * memory reference.
 * <p>
 * While the program runs, the view greys out and reads nothing; at the next stop, it reads again the pages that it
 * shows, and marks the bytes that changed. A 'memory' event of its memory reference reads again the pages that it
 * names, and an 'invalidated' event of all the areas all the pages. A read whose page is scrolled out of view is
 * cancelled.
 * </p>
 */
public class DAPMemoryFileEditor extends UserDataHolderBase implements FileEditor {

    private static final Logger LOGGER = LoggerFactory.getLogger(DAPMemoryFileEditor.class);

    private final @NotNull DAPMemoryFile file;
    private final @NotNull MemoryPageCache cache;
    private final @NotNull MemoryTableModel model;
    private final @NotNull JBTable table;
    private final @NotNull AnAction breakOnChange = new BreakOnChangeAction();
    private final @NotNull Project project;
    private final @NotNull JBTextField address = new JBTextField();
    private final @NotNull JBLabel status = new JBLabel();
    private final @NotNull JBLabel readOnly = new JBLabel();
    // The offsets of the bytes whose writes are done, for the tests
    private final @NotNull List<Integer> written = new CopyOnWriteArrayList<>();
    private final @NotNull JPanel component = new JPanel(new BorderLayout());
    private final @NotNull CompletableFuture<Void> referenceShown = new CompletableFuture<>();
    private volatile boolean disposed;
    // The parent of the listeners of the debug session, which are removed once it ends: a view left open doesn't keep a
    // debug session which ended
    private final @NotNull Disposable sessionListeners;
    // The memory reference which asking for the expression again gave, for the tests
    private final @NotNull CompletableFuture<String> referenceAskedAgain = new CompletableFuture<>();
    // The number of answers to asking for the expression again, also those of an earlier stop, for the tests
    private int referenceAnswers;
    // The stop of the program which the view shows, or null while the program runs and once the session ended
    private @Nullable Stop stop;
    // The last stop at which the rows got the address of the memory reference: at another one, they may still have the
    // address of the stop before
    private @Nullable Stop alignedStop;
    // Whether the memory reference read at a stop, or replaces one which did: once it doesn't read, as one of
    // vscode-js-debug once the program continued, the expression of the view is asked for again, at each stop until it
    // gives a memory reference which reads. A memory reference which never read, as one of an unmapped address, isn't
    private boolean referenceRead;
    // Whether the debug adapter writes memory
    private final boolean writable;
    // The last write: a write is sent once the debug adapter answered the one before, in the order of the edits
    private @NotNull CompletableFuture<?> lastWrite = CompletableFuture.completedFuture(null);

    /**
     * A stop of the program of the view, which the view shows until the program runs again or the session ends. What
     * the view asks for at a stop is dropped when it is answered once another stop, a run or the end of the session
     * replaced it: the stops are told apart by identity.
     */
    private static final class Stop {

        // The execution epoch of the debug adapter of the view at the stop: a byte typed at the stop is written in it
        // only, and refused once the program ran
        private final int epoch;

        private Stop(int epoch) {
            this.epoch = epoch;
        }
    }

    public DAPMemoryFileEditor(@NotNull Project project, @NotNull DAPMemoryFile file) {
        this.project = project;
        this.file = file;
        this.cache = new MemoryPageCache(file::getClient, file::getMemoryReference, this::pageRead);
        this.model = new MemoryTableModel(cache);
        this.table = createTable(model);
        var refresh = new RefreshAction();
        var actions = new DefaultActionGroup(new GoToAddressAction(), refresh, breakOnChange);
        var toolbar = ActionManager.getInstance().createActionToolbar("DAPMemoryView", actions, true);
        toolbar.setTargetComponent(table);
        address.getEmptyText().setText(DAPBundle.message("dap.memory.go.to.address.placeholder"));
        address.setColumns(24);
        address.addActionListener(e -> goToAddress(address.getText()));
        var addressAndToolbar = new JPanel(new BorderLayout());
        addressAndToolbar.add(address, BorderLayout.CENTER);
        addressAndToolbar.add(toolbar.getComponent(), BorderLayout.EAST);
        status.setBorder(JBUI.Borders.empty(0, 8));
        readOnly.setBorder(JBUI.Borders.empty(0, 8));
        readOnly.setForeground(UIUtil.getContextHelpForeground());
        var north = new JPanel(new BorderLayout());
        north.add(addressAndToolbar, BorderLayout.WEST);
        north.add(status, BorderLayout.CENTER);
        north.add(readOnly, BorderLayout.EAST);
        component.add(north, BorderLayout.NORTH);
        table.addMouseListener(new PopupHandler() {
            @Override
            public void invokePopup(Component comp, int x, int y) {
                selectForPopup(new Point(x, y));
                ActionManager.getInstance()
                        .createActionPopupMenu("DAPMemoryViewPopup", new DefaultActionGroup(breakOnChange, refresh))
                        .getComponent()
                        .show(comp, x, y);
            }
        });
        var scrollPane = ScrollPaneFactory.createScrollPane(table);
        // A read whose page is scrolled out of view is cancelled
        scrollPane.getViewport().addChangeListener(e -> retainShownPages(table.getVisibleRect()));
        component.add(scrollPane, BorderLayout.CENTER);
        sessionListeners = Disposer.newDisposable(this, "Memory view of a debug session");
        writable = file.getClient() != null && file.getClient().isSupportsWriteMemoryRequest();
        if (!writable) {
            readOnly.setText(DAPBundle.message("dap.memory.read.only"));
        }
        followTheSession();
        // The view opens while the program of its debug adapter runs, as a Go to Address answered after a resume, or
        // while the session shows the stop of another debug adapter: it then reads nothing until the next stop. Once
        // the session ended, it reads nothing at all
        var client = file.getClient();
        if (client != null && client.getSession().isStopped()) {
            ended();
        } else if (client != null) {
            var context = stopOf(client);
            if (context != null) {
                stopped(context);
                status.setText(DAPBundle.message("dap.memory.reading"));
            } else {
                running();
            }
        }
    }

    /**
     * Writes the given byte, typed at the given stop, with 'writeMemory', all of it or nothing
     * ({@code allowPartial: false}): a byte which the debug adapter can't write is refused, and its error shows. Then
     * the page of the byte is read again, and the Variables view asks for its values again, since the debug adapter is
     * not to send an event for its own write.
     */
    private void write(@NotNull Stop stop, int offset, byte value) {
        var client = file.getClient();
        if (client == null) {
            return;
        }
        // The memory reference of the byte which the user typed, also if a later stop changes it before the write, which
        // is sent at the stop where the byte was typed only, also when the program resumed before the view knows it:
        // the resumed program may have freed or reused the memory
        String memoryReference = file.getMemoryReference();
        int epoch = stop.epoch;
        CompletableFuture<WriteMemoryResponse> sent = lastWrite.handle((response, error) -> null)
                .thenCompose(ignored -> send(() -> client.sendInExecutionEpoch(epoch,
                        () -> client.writeMemory(memoryReference, offset, new byte[]{value}, false),
                        DAPBundle.message("dap.memory.write.stale"))));
        lastWrite = sent;
        sent.whenComplete((response, error) -> onEdt(() -> {
            // A write answered once the program ran, or at another stop, leaves the view as it is, but for its error:
            // the next stop reads the memory again
            boolean atItsStop = stop == this.stop;
            if (error != null) {
                status.setText(DAPBundle.message("dap.memory.write.failed", MemoryPageCache.messageOf(error)));
            } else if (atItsStop) {
                status.setText("");
            }
            if (atItsStop) {
                cache.invalidate(offset, offset + 1);
                table.repaint();
            }
            client.getSession().rebuildViews();
            written.add(offset);
        }));
    }

    /**
     * Follows the debug session: its stops, its runs and its end, and the 'memory' and 'invalidated' events of its
     * debug adapter.
     */
    private void followTheSession() {
        var client = file.getClient();
        if (client == null) {
            ended();
            return;
        }
        client.getSession().addSessionListener(new XDebugSessionListener() {
            @Override
            public void sessionPaused() {
                onEdt(() -> {
                    // A child debug adapter shares the session: a stop of another one isn't one of the view
                    var context = stopOf(client);
                    if (context != null) {
                        stopped(context);
                    }
                });
            }

            @Override
            public void beforeSessionResume() {
                // While the session still has the stop which it resumes, before the program may run: Run to Cursor
                // continues it only once the debug adapter set its breakpoint. Another debug adapter which shares the
                // session may resume while the program of the view stays stopped
                if (stopOf(client) != null) {
                    onEdt(DAPMemoryFileEditor.this::running);
                }
            }

            @Override
            public void sessionStopped() {
                onEdt(DAPMemoryFileEditor.this::ended);
            }
        }, sessionListeners);
        client.addMemoryListener(event -> {
            // As VS Code, which compares the memory references only
            if (file.getMemoryReference().equals(event.getMemoryReference())) {
                int from = event.getOffset();
                int to = from + event.getCount();
                onEdt(() -> {
                    cache.invalidate(from, to);
                    table.repaint();
                });
            }
        }, sessionListeners);
        client.addInvalidatedListener(event -> {
            // The areas don't name memory: all of them, or none, read the memory again
            var areas = event.getAreas();
            if (areas == null || areas.length == 0 || Arrays.asList(areas).contains(InvalidatedAreas.ALL)) {
                onEdt(() -> {
                    if (!model.isRunning()) {
                        cache.invalidateAll();
                        table.repaint();
                    }
                });
            }
        }, sessionListeners);
    }

    /**
     * Shows the given stop of the program of the view: the view reads again the pages that it shows, the page of the
     * memory reference first, whose address labels the rows, and the bytes can be typed once it does.
     */
    private void stopped(@NotNull DAPSuspendContext context) {
        // The execution epoch of the stop, which the debug adapter may have ended already
        var stop = new Stop(context.getExecutionEpoch());
        this.stop = stop;
        cache.stop();
        model.setRunning(false);
        model.setWriter(null);
        cancelTyping();
        status.setText("");
        table.repaint();
        readReference(stop);
    }

    /**
     * Reads the page of the memory reference at the given stop. Its address labels and aligns the rows, as a memory
     * reference is opaque and its address may change, and shows the memory reference if the view didn't yet, as when
     * the program ran before the view showed it. A memory reference which read, and no longer does, is asked for
     * again. A read which a memory event or Refresh cancelled is read again.
     */
    private void readReference(@NotNull Stop stop) {
        cache.page(0).whenComplete((page, error) -> onEdt(() -> {
            if (stop != this.stop) {
                // The program ran since
                return;
            }
            if (error != null) {
                readReference(stop);
                return;
            }
            boolean reads = page.byteAt(0) != MemoryPage.UNREADABLE;
            if (!reads && referenceRead) {
                askForTheMemoryReferenceAgain(stop);
                return;
            }
            referenceRead |= reads;
            align(stop, page);
        }));
    }

    /**
     * Asks the debug adapter for the expression of the view again at the given stop, when its memory reference no
     * longer reads, as one of vscode-js-debug, which is valid only until the program continues: its value gives the
     * memory reference that the view shows from now on, whose address then labels and aligns the rows. The expression
     * is evaluated in the frame of the function where it was evaluated first ({@link #frameOf}), or without a frame
     * when it was evaluated without one. The view says that its memory is lost when it has no expression, when the
     * stack of the stop has no frame of that function, or when the value of its expression has no other memory
     * reference, and asks again at the next stops, until it is given a memory reference, or the memory reference
     * reads again: an answer for an earlier stop is dropped. Nothing can be typed while the memory is lost.
     */
    private void askForTheMemoryReferenceAgain(@NotNull Stop stop) {
        var client = file.getClient();
        String expression = file.getExpression();
        if (client == null || expression == null) {
            status.setText(DAPBundle.message("dap.memory.reference.lost"));
            return;
        }
        Object function = file.getFunction();
        Integer threadId = file.getThreadId();
        CompletableFuture<EvaluateResponse> evaluated;
        if (function == null) {
            // Evaluated first without a frame, as by Go to Address while the session shows none: again without a frame,
            // and not in the frame which the session shows now, which may have a local of that name
            evaluated = send(() -> client.evaluate(expression, null, EvaluateArgumentsContext.WATCH));
        } else if (threadId == null) {
            // The frame where it was evaluated can't be found again: the memory is lost, rather than taken elsewhere
            evaluated = CompletableFuture.completedFuture(null);
        } else {
            evaluated = frameOf(client, function, threadId).thenCompose(frameId -> frameId != null
                    ? send(() -> client.evaluate(expression, frameId, EvaluateArgumentsContext.WATCH))
                    : CompletableFuture.completedFuture(null));
        }
        evaluated.whenComplete((response, error) -> onEdt(() -> {
            referenceAnswers++;
            if (stop != this.stop) {
                // An answer for an earlier stop, whose memory reference may no longer read
                return;
            }
            String memoryReference = error == null && response != null ? response.getMemoryReference() : null;
            if (memoryReference == null || memoryReference.equals(file.getMemoryReference())) {
                status.setText(DAPBundle.message("dap.memory.reference.lost"));
                return;
            }
            // Asked for again if it doesn't read either, as when its first read fails: referenceRead stays
            file.setMemoryReference(memoryReference);
            // Until the page of the new memory reference gives its address, the rows show the offsets from it: the
            // pages read meanwhile aren't labelled with the address of the memory reference before
            if (model.getReferenceAddress() != null) {
                model.setReferenceAddress(null);
                model.fireTableDataChanged();
                selectReference();
            }
            cache.forgetReads();
            table.repaint();
            readReference(stop);
            referenceAskedAgain.complete(memoryReference);
        }));
    }

    /**
     * Returns the id of the frame of this stop in which the expression of the view is evaluated again, as frame ids
     * change on each stop: the frame of the stack of the given thread of the function where it was evaluated first, by
     * {@link DAPStackFrame#getEqualityObject()}. Another function may have a variable of the same name, whose memory
     * isn't the one of the view, and so may another call of the same function, as in a recursion, which the function
     * doesn't tell apart: it completes with null when the stack of the thread has no frame of the function, or several.
     *
     * @param client   the client of the debug adapter of the view.
     * @param function the function where the expression was evaluated first.
     * @param threadId the thread where the expression was evaluated first.
     */
    private static @NotNull CompletableFuture<@Nullable Integer> frameOf(@NotNull DAPClient client,
                                                                        @NotNull Object function,
                                                                        int threadId) {
        var server = client.getDebugProtocolServer();
        if (server == null) {
            return CompletableFuture.completedFuture(null);
        }
        var args = new StackTraceArguments();
        args.setThreadId(threadId);
        return send(() -> server.stackTrace(args))
                .thenApply(response -> {
                    StackFrame[] frames = response != null ? response.getStackFrames() : null;
                    List<Integer> ids = frames == null ? List.of() : Arrays.stream(frames)
                            .filter(frame -> function.equals(DAPStackFrame.getEqualityObject(frame)))
                            .map(StackFrame::getId)
                            .toList();
                    return ids.size() == 1 ? ids.get(0) : (Integer) null;
                })
                .exceptionally(error -> null);
    }

    /**
     * Returns the current frame of the debug session when it is one of the debug adapter of the given client, and null
     * otherwise: a child debug adapter shares the debug session, and a frame id is valid only for the debug adapter
     * which gave it.
     */
    private static @Nullable DAPStackFrame currentFrameOf(@NotNull DAPClient client) {
        return client.getSession().getCurrentStackFrame() instanceof DAPStackFrame frame && frame.getClient() == client
                ? frame : null;
    }

    /**
     * Returns the stop of the debug adapter of the given client at which the debug session is suspended, and null when
     * it runs, or is suspended at a stop of another debug adapter which shares the session.
     */
    private static @Nullable DAPSuspendContext stopOf(@NotNull DAPClient client) {
        return client.getSession().getSuspendContext() instanceof DAPSuspendContext context && context.getClient() == client
                ? context : null;
    }

    /**
     * Sends the request that the given supplier sends from a pooled thread: writing a request to a debug adapter which
     * doesn't read would block the EDT (#2416).
     */
    private static <T> @NotNull CompletableFuture<T> send(@NotNull Supplier<CompletableFuture<T>> request) {
        return CompletableFuture.supplyAsync(request, AppExecutorUtil.getAppExecutorService())
                .thenCompose(Function.identity());
    }

    /**
     * Cancels the typing of a byte, which its cell editor would otherwise write at another stop, maybe at another
     * offset, or not at all while the program runs.
     */
    private void cancelTyping() {
        if (table.isEditing()) {
            table.getCellEditor().cancelCellEditing();
        }
    }

    private void running() {
        leaveTheStop(DAPBundle.message("dap.memory.running"));
    }

    private void ended() {
        leaveTheStop(DAPBundle.message("dap.memory.ended"));
        Disposer.dispose(sessionListeners);
    }

    /**
     * Shows that the program runs, or that the session ended, with the given status: the view greys out, reads
     * nothing, and nothing can be typed.
     */
    private void leaveTheStop(@NotNull String statusText) {
        stop = null;
        cache.run();
        model.setRunning(true);
        model.setWriter(null);
        cancelTyping();
        status.setText(statusText);
        table.repaint();
    }

    /**
     * Cancels the reads of the pages which the given rectangle of the table doesn't show, but the one of the page of
     * the memory reference, whose read at a stop gives its address, which labels the rows.
     */
    private void retainShownPages(@NotNull Rectangle shown) {
        // Until the view shows the memory reference, it shows the first rows, whose pages it doesn't read: the read of
        // the page of the memory reference, which it waits for, is kept
        if (shown.height <= 0 || !referenceShown.isDone()) {
            return;
        }
        int first = Math.max(0, table.rowAtPoint(new Point(0, shown.y)));
        int last = table.rowAtPoint(new Point(0, shown.y + shown.height - 1));
        retainPages(first, last >= 0 ? last : model.getRowCount() - 1);
    }

    private void retainPages(int firstRow, int lastRow) {
        int firstPage = Math.floorDiv(model.getRowOffset(firstRow), MemoryPage.SIZE);
        int lastPage = Math.floorDiv(model.getRowOffset(lastRow) + BYTES_PER_ROW - 1, MemoryPage.SIZE);
        cache.retain(IntStream.concat(IntStream.of(0), IntStream.rangeClosed(firstPage, lastPage)).boxed().toList());
    }

    private void onEdt(@NotNull Runnable runnable) {
        ApplicationManager.getApplication().invokeLater(() -> {
            if (!disposed) {
                runnable.run();
            }
        }, ModalityState.any());
    }

    /**
     * Opens the Memory view of the memory of the given expression or address, in a tab of its own: the debug adapter
     * evaluates it in the current frame, and its value gives the memory reference. When the debug adapter gives no
     * memory reference for an address, the address is the memory reference, as debug adapters such as lldb-dap and GDB
     * take it. Otherwise, the view says why.
     *
     * @param text the expression or the address.
     * @return the file of the Memory view which it opens, or null when it opens none.
     */
    private @NotNull CompletableFuture<@Nullable DAPMemoryFile> goToAddress(@NotNull String text) {
        var client = file.getClient();
        String expression = text.trim();
        if (client == null || expression.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        var stop = this.stop;
        if (stop == null) {
            // As the toolbar action, which the program running disables, Enter in the field
            return CompletableFuture.completedFuture(null);
        }
        var current = currentFrameOf(client);
        Integer frameId = current != null ? current.getFrameId() : null;
        var opened = new CompletableFuture<@Nullable DAPMemoryFile>();
        send(() -> client.evaluate(expression, frameId, EvaluateArgumentsContext.WATCH))
                .whenComplete((response, error) -> onEdt(() -> {
                    if (stop != this.stop) {
                        // The program ran since: the memory reference of the answer may no longer be valid
                        opened.complete(null);
                        return;
                    }
                    String memoryReference = error == null && response != null ? response.getMemoryReference() : null;
                    if (memoryReference == null && MemoryAddress.parse(expression) != null) {
                        memoryReference = expression;
                    }
                    if (memoryReference == null) {
                        status.setText(DAPBundle.message("dap.memory.go.to.address.failed", expression,
                                error != null ? MemoryPageCache.messageOf(error) : DAPBundle.message("dap.memory.go.to.address.no.memory")));
                        opened.complete(null);
                        return;
                    }
                    status.setText("");
                    // The expression is asked for again, in the same function, if its memory reference no longer
                    // reads at a stop
                    opened.complete(DAPMemoryFile.open(project, client, expression, memoryReference, expression, current));
                }));
        return opened;
    }

    /**
     * Opens the Memory view of the expression or the address typed beside the toolbar.
     */
    private final class GoToAddressAction extends DumbAwareAction {

        GoToAddressAction() {
            super(DAPBundle.message("dap.memory.go.to.address"), DAPBundle.message("dap.memory.go.to.address.description"),
                    AllIcons.Actions.Forward);
        }

        @Override
        public @NotNull ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.EDT;
        }

        @Override
        public void update(@NotNull AnActionEvent e) {
            e.getPresentation().setEnabled(!model.isRunning() && !address.getText().isBlank());
        }

        @Override
        public void actionPerformed(@NotNull AnActionEvent e) {
            goToAddress(address.getText());
        }
    }

    /**
     * Shows the memory reference, once, with the given page of it: its address aligns the rows, the byte of the memory
     * reference is selected, and its row is in the middle of the view.
     */
    private void show(@NotNull MemoryPage page) {
        model.setReferenceAddress(page.address());
        model.fireTableDataChanged();
        status.setText(page.error() != null ? page.error() : "");
        int row = selectReference();
        // The row of the memory reference in the middle of the view, which starts at a row
        if (table.getParent() instanceof JViewport viewport) {
            int rowHeight = table.getRowHeight();
            int visibleRows = Math.max(1, viewport.getExtentSize().height / rowHeight);
            viewport.setViewPosition(new Point(0, Math.max(0, row - visibleRows / 2) * rowHeight));
        }
        referenceShown.complete(null);
    }

    /**
     * Labels and aligns the rows with the address of the given page of the memory reference at the given stop, or
     * shows the memory reference if the view didn't yet: the rows show the offsets from the memory reference when the
     * page has no address. The bytes can be typed from then on, until the program runs, and are written at this stop
     * only: before, the rows may have the address of the memory reference at the stop before.
     */
    private void align(@NotNull Stop stop, @NotNull MemoryPage page) {
        if (!referenceShown.isDone()) {
            show(page);
        } else if (!Objects.equals(page.address(), model.getReferenceAddress())) {
            model.setReferenceAddress(page.address());
            model.fireTableDataChanged();
            selectReference();
        }
        alignedStop = stop;
        if (writable) {
            model.setWriter((offset, value) -> write(stop, offset, value));
        }
    }

    /**
     * Selects the byte of the memory reference, and returns its row.
     */
    private int selectReference() {
        int row = model.getReferenceRow();
        table.changeSelection(row, FIRST_HEX_COLUMN - model.getRowOffset(row), false, false);
        return row;
    }

    private void pageRead(int index) {
        onEdt(() -> model.pageRead(index));
    }

    private @NotNull JBTable createTable(@NotNull MemoryTableModel model) {
        var table = new JBTable(model);
        Font font = EditorColorsManager.getInstance().getGlobalScheme().getFont(EditorFontType.PLAIN);
        table.setFont(font);
        table.getTableHeader().setFont(font);
        table.getTableHeader().setReorderingAllowed(false);
        table.getTableHeader().setDefaultRenderer(new HeaderRenderer());
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        table.setCellSelectionEnabled(true);
        table.setShowGrid(false);
        table.setStriped(false);
        var metrics = table.getFontMetrics(font);
        table.setRowHeight(metrics.getHeight() + JBUI.scale(4));
        int gap = JBUI.scale(8);
        for (int column = 0; column < model.getColumnCount(); column++) {
            int width;
            // A cell is as wide as its text, with the gap before it which the renderer leaves (gapBefore)
            if (column == ADDRESS_COLUMN) {
                width = metrics.stringWidth("0000000000000000") + 2 * gap;
            } else if (column < FIRST_ASCII_COLUMN) {
                width = metrics.stringWidth("00") + gap + gapBefore(column);
            } else {
                width = metrics.charWidth('W') + JBUI.scale(2) + gapBefore(column);
            }
            var tableColumn = table.getColumnModel().getColumn(column);
            tableColumn.setMinWidth(width);
            tableColumn.setPreferredWidth(width);
            tableColumn.setMaxWidth(width);
        }
        table.setDefaultRenderer(Object.class, new MemoryCellRenderer());
        table.setDefaultEditor(Object.class, new ByteCellEditor(font));
        return table;
    }

    /**
     * Returns the gap before the text of the cells of the given column: before the addresses, between the halves of
     * a row, and before the ASCII characters.
     */
    private static int gapBefore(int column) {
        return column == ADDRESS_COLUMN || column == FIRST_HEX_COLUMN + BYTES_PER_ROW / 2 || column == FIRST_ASCII_COLUMN ?
                JBUI.scale(8) : 0;
    }

    /**
     * Draws the bytes in the editor font: the hexadecimal and the ASCII ones centred, the addresses, the
     * non-printable characters and the unreadable bytes quiet, and the row of the memory reference highlighted.
     */
    private final class MemoryCellRenderer extends DefaultTableCellRenderer {

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected, boolean hasFocus,
                                                       int row, int column) {
            super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
            setFont(table.getFont());
            setHorizontalAlignment(column == ADDRESS_COLUMN ? LEFT : CENTER);
            if (!isSelected) {
                // While the program runs, all the bytes are those of its last stop
                boolean quiet = model.isRunning() || column == ADDRESS_COLUMN
                        || ".".equals(value) || "?".equals(value) || "??".equals(value);
                setForeground(quiet ? UIUtil.getContextHelpForeground() : table.getForeground());
                var scheme = EditorColorsManager.getInstance().getGlobalScheme();
                Color reference = scheme.getColor(EditorColors.CARET_ROW_COLOR);
                Color changed = scheme.getAttributes(DiffColors.DIFF_MODIFIED).getBackgroundColor();
                if (model.isChanged(row, column) && changed != null) {
                    setBackground(changed);
                } else {
                    setBackground(row == model.getReferenceRow() && reference != null ? reference : table.getBackground());
                }
            }
            setBorder(JBUI.Borders.emptyLeft(gapBefore(column)));
            setToolTipText(model.getError(row));
            return this;
        }
    }

    /**
     * Edits a byte: two hexadecimal digits at most in a hexadecimal cell, or one ASCII character in an ASCII one. Other
     * text is refused, with the error outline, and the cell stays in edition. Nothing is written unless the user typed:
     * an ASCII cell shows a byte which isn't a printable character as '.', which isn't the byte.
     */
    private static final class ByteCellEditor extends DefaultCellEditor {

        private boolean hex;
        // Whether the user changed the text since the cell editor opened
        private boolean typed;

        ByteCellEditor(@NotNull Font font) {
            super(new JBTextField());
            var field = (JBTextField) getComponent();
            field.setFont(font);
            field.setHorizontalAlignment(JTextField.CENTER);
            // The outline of the cell being typed in
            field.setBorder(JBUI.Borders.customLine(JBUI.CurrentTheme.Focus.focusColor(), 1));
            field.getDocument().addDocumentListener(new DocumentAdapter() {
                @Override
                protected void textChanged(@NotNull DocumentEvent e) {
                    typed = true;
                }
            });
        }

        @Override
        public Component getTableCellEditorComponent(JTable table, Object value, boolean isSelected, int row, int column) {
            hex = column < FIRST_ASCII_COLUMN;
            var field = (JBTextField) super.getTableCellEditorComponent(table, value, isSelected, row, column);
            // The text of the cell, which the user didn't type
            typed = false;
            field.putClientProperty("JComponent.outline", null);
            field.selectAll();
            return field;
        }

        @Override
        public boolean stopCellEditing() {
            if (!typed) {
                cancelCellEditing();
                return true;
            }
            var field = (JBTextField) getComponent();
            if (MemoryTableModel.parse(field.getText(), hex) == null) {
                field.putClientProperty("JComponent.outline", "error");
                return false;
            }
            return super.stopCellEditing();
        }
    }

    /**
     * Draws the header as the cells, without the padding of the default header, which the narrow columns of the bytes
     * have no room for.
     */
    private static final class HeaderRenderer extends DefaultTableCellRenderer {

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected, boolean hasFocus,
                                                       int row, int column) {
            super.getTableCellRendererComponent(table, value, false, false, row, column);
            setFont(table.getFont());
            setHorizontalAlignment(column == ADDRESS_COLUMN ? LEFT : CENTER);
            setForeground(UIUtil.getContextHelpForeground());
            setBackground(table.getTableHeader().getBackground());
            setBorder(JBUI.Borders.emptyLeft(gapBefore(column)));
            return this;
        }
    }

    /**
     * Selects the cell at the given point, for the context menu there, unless it is selected.
     */
    private void selectForPopup(@NotNull Point point) {
        int row = table.rowAtPoint(point);
        int column = table.columnAtPoint(point);
        if (row >= 0 && column >= 0 && !table.isCellSelected(row, column)) {
            table.changeSelection(row, column, false, false);
        }
    }

    /**
     * Adds a data breakpoint on the selected bytes, which stops the program when they change, if the debug adapter
     * supports it (#2952).
     */
    private final class BreakOnChangeAction extends DumbAwareAction {

        BreakOnChangeAction() {
            super(DAPBundle.message("dap.memory.break.on.change"),
                    DAPBundle.message("dap.memory.break.on.change.description"),
                    AllIcons.Debugger.Db_field_breakpoint);
        }

        @Override
        public @NotNull ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.EDT;
        }

        @Override
        public void update(@NotNull AnActionEvent e) {
            var client = file.getClient();
            var range = getSelectedRange();
            var presentation = e.getPresentation();
            presentation.setVisible(client != null && client.isSupportsDataBreakpointBytes());
            presentation.setEnabled(range != null && isAligned());
            presentation.setText(range != null
                    ? DAPBundle.message("dap.memory.break.on.change.of", range.length())
                    : DAPBundle.message("dap.memory.break.on.change"));
        }

        @Override
        public void actionPerformed(@NotNull AnActionEvent e) {
            var client = file.getClient();
            var server = client != null ? client.getDebugProtocolServer() : null;
            var range = getSelectedRange();
            var address = range != null ? model.getAddress(range.offset()) : null;
            if (server == null || address == null || !isAligned()) {
                return;
            }
            var arguments = DAPDataBreakpointHandler.createDataBreakpointInfoArguments(address, range.length());
            send(() -> client.getDataBreakpointHandler().addDataBreakpoint(server, arguments))
                    .exceptionally(error -> {
                        LOGGER.warn("Cannot add a data breakpoint on {} bytes at {}", range.length(),
                                arguments.getName(), error);
                        return null;
                    });
        }

        /**
         * Returns true while the program is stopped, once the rows have the address of the memory reference at the
         * stop: before, an address would be the one of other bytes than those which the row shows.
         */
        private boolean isAligned() {
            return stop != null && stop == alignedStop;
        }

        /**
         * Returns the selected bytes, or null if they aren't one range, or have no address.
         */
        private @Nullable MemoryTableModel.ByteRange getSelectedRange() {
            var range = model.getByteRange(table.getSelectedRows(), table.getSelectedColumns());
            return range != null && model.getAddress(range.offset()) != null ? range : null;
        }
    }

    /**
     * Reads the memory again, as it is now.
     */
    private final class RefreshAction extends DumbAwareAction {

        RefreshAction() {
            super(DAPBundle.message("dap.memory.refresh"), DAPBundle.message("dap.memory.refresh.description"),
                    AllIcons.Actions.Refresh);
        }

        @Override
        public @NotNull ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.EDT;
        }

        @Override
        public void update(@NotNull AnActionEvent e) {
            e.getPresentation().setEnabled(!model.isRunning());
        }

        @Override
        public void actionPerformed(@NotNull AnActionEvent e) {
            cache.invalidateAll();
            table.repaint();
        }
    }

    /**
     * Returns the action which breaks on a change of the selected bytes.
     *
     * @return the action which breaks on a change of the selected bytes.
     */
    @TestOnly
    public @NotNull AnAction getBreakOnChangeAction() {
        return breakOnChange;
    }

    /**
     * Returns the rows of the view.
     *
     * @return the rows of the view.
     */
    @TestOnly
    public @NotNull MemoryTableModel getModel() {
        return model;
    }

    /**
     * Returns a future which completes once the view shows the memory reference.
     *
     * @return a future which completes once the view shows the memory reference.
     */
    @TestOnly
    public @NotNull CompletableFuture<Void> getReferenceShown() {
        return referenceShown;
    }

    /**
     * Returns a future which completes with the memory reference that asking for the expression of the view again
     * gave, once it did.
     *
     * @return a future which completes with the memory reference that asking for the expression again gave.
     */
    @TestOnly
    public @NotNull CompletableFuture<String> getReferenceAskedAgain() {
        return referenceAskedAgain;
    }

    /**
     * Returns the number of answers to asking for the expression of the view again, those for an earlier stop too.
     */
    @TestOnly
    public int getReferenceAnswers() {
        return referenceAnswers;
    }

    /**
     * Returns the table of the bytes.
     *
     * @return the table of the bytes.
     */
    @TestOnly
    public @NotNull JBTable getTable() {
        return table;
    }

    /**
     * Shows the given rows, as the user's scroll to them does: the view is laid out as in a window as tall as the rows,
     * and its viewport scrolled to them, which tells the view. The reads of the pages that they don't show are
     * cancelled.
     *
     * @param firstRow the first row shown.
     * @param lastRow  the last row shown.
     */
    @TestOnly
    public void showRows(int firstRow, int lastRow) {
        var viewport = (JViewport) table.getParent();
        component.setSize(1000, 1000);
        layOut(component);
        // What the toolbar, the header of the table and the borders take
        int around = component.getHeight() - viewport.getHeight();
        component.setSize(1000, around + (lastRow - firstRow + 1) * table.getRowHeight());
        layOut(component);
        viewport.setViewPosition(new Point(0, firstRow * table.getRowHeight()));
    }

    private static void layOut(@NotNull Component component) {
        if (component instanceof Container container) {
            container.doLayout();
            for (var child : container.getComponents()) {
                layOut(child);
            }
        }
    }

    /**
     * Returns what the view says beside its toolbar, as that the program runs.
     *
     * @return the status of the view.
     */
    @TestOnly
    public @NotNull String getStatusText() {
        return status.getText();
    }

    /**
     * Opens the Memory view of the given expression or address, as Go to Address does.
     *
     * @param text the expression or the address.
     * @return the file of the Memory view which it opens, or null when it opens none.
     */
    @TestOnly
    public @NotNull CompletableFuture<@Nullable DAPMemoryFile> goToAddressForTest(@NotNull String text) {
        return goToAddress(text);
    }

    /**
     * Returns the offsets of the bytes whose writes are done, failed or not.
     *
     * @return the offsets of the bytes whose writes are done.
     */
    @TestOnly
    public @NotNull List<Integer> getWritten() {
        return written;
    }

    /**
     * Returns what the view says when it is read-only.
     *
     * @return what the view says when it is read-only, or an empty text.
     */
    @TestOnly
    public @NotNull String getReadOnlyText() {
        return readOnly.getText();
    }

    @Override
    public @NotNull JComponent getComponent() {
        return component;
    }

    @Override
    public @Nullable JComponent getPreferredFocusedComponent() {
        return table;
    }

    @Override
    public @NotNull String getName() {
        return DAPBundle.message("dap.memory.editor.name");
    }

    @Override
    public @NotNull VirtualFile getFile() {
        return file;
    }

    @Override
    public void setState(@NotNull FileEditorState state) {
    }

    @Override
    public boolean isModified() {
        return false;
    }

    @Override
    public boolean isValid() {
        return !disposed;
    }

    @Override
    public void addPropertyChangeListener(@NotNull PropertyChangeListener listener) {
    }

    @Override
    public void removePropertyChangeListener(@NotNull PropertyChangeListener listener) {
    }

    @Override
    public void dispose() {
        disposed = true;
        // And the reads which run are cancelled
        cache.run();
    }
}
