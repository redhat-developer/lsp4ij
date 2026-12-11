/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.client;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.ColoredTextContainer;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.xdebugger.XDebuggerBundle;
import com.intellij.xdebugger.XDebuggerUtil;
import com.intellij.xdebugger.XSourcePosition;
import com.intellij.xdebugger.evaluation.XDebuggerEvaluator;
import com.intellij.xdebugger.frame.XCompositeNode;
import com.intellij.xdebugger.frame.XStackFrame;
import com.intellij.xdebugger.frame.XValueChildrenList;
import com.redhat.devtools.lsp4ij.dap.client.files.DAPFileRegistry;
import com.redhat.devtools.lsp4ij.dap.client.files.DAPSourceReferencePosition;
import com.redhat.devtools.lsp4ij.dap.client.files.DeferredLocalFileSourcePosition;
import com.redhat.devtools.lsp4ij.dap.client.files.LocalSourceFiles;
import com.redhat.devtools.lsp4ij.dap.client.variables.DAPValue;
import com.redhat.devtools.lsp4ij.dap.client.variables.DAPValueGroup;
import com.redhat.devtools.lsp4ij.dap.client.variables.providers.DebugVariableContext;
import com.redhat.devtools.lsp4ij.dap.disassembly.DisassemblyDeferredSourcePosition;
import com.redhat.devtools.lsp4ij.dap.evaluation.DAPDebuggerEvaluator;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import org.eclipse.lsp4j.debug.*;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;

import static com.redhat.devtools.lsp4ij.dap.DAPIJUtils.getValidFilePath;

/**
 * Debug Adapter Protocol (DAP) stack frame.
 */
public class DAPStackFrame extends XStackFrame {

    private final @NotNull StackFrame stackFrame;
    private final @NotNull DAPClient client;
    private final int executionEpoch;
    private final @Nullable Integer threadId;
    // The version of the run states of the threads at the stop: once the thread of the frame leaves the stop, as when it
    // continues alone, its references are out of date although the execution epoch goes on for the other threads
    private final int threadRunStatesVersion;
    private volatile @Nullable XSourcePosition sourcePosition;
    private @Nullable DisassemblyDeferredSourcePosition disassemblyInstructionSourcePosition;
    private XDebuggerEvaluator evaluator;
    private volatile @Nullable CompletableFuture<DebugVariableContext> variablesContext;
    // The lazy variables whose value the user asked for in this stop, which show their value again when the variables
    // are listed again, as IntelliJ does after "Set Value...": the value of a lazy variable is asked for only once the
    // user asked for it, and a frame belongs to one stop
    private final Set<DAPValue.LazyVariableKey> shownLazyVariables = ConcurrentHashMap.newKeySet();

    public DAPStackFrame(@NotNull DAPClient client,
                         @NotNull StackFrame stackFrame) {
        this(client, stackFrame, client.getExecutionEpoch());
    }

    /**
     * @param client         the client of the debug adapter.
     * @param stackFrame     the stack frame which the debug adapter sent.
     * @param executionEpoch the execution epoch of the stop of the program at which the debug adapter sent the frame.
     */
    public DAPStackFrame(@NotNull DAPClient client,
                         @NotNull StackFrame stackFrame,
                         int executionEpoch) {
        this(client, stackFrame, executionEpoch, null);
    }

    /**
     * @param client         the client of the debug adapter.
     * @param stackFrame     the stack frame which the debug adapter sent.
     * @param executionEpoch the execution epoch of the stop of the program at which the debug adapter sent the frame.
     * @param threadId       the ID of the DAP thread whose stack trace the frame is part of, or null if it isn't known.
     */
    public DAPStackFrame(@NotNull DAPClient client,
                         @NotNull StackFrame stackFrame,
                         int executionEpoch,
                         @Nullable Integer threadId) {
        this(client, stackFrame, executionEpoch, threadId, client.getThreadRunStates().getVersion());
    }

    /**
     * @param client                 the client of the debug adapter.
     * @param stackFrame             the stack frame which the debug adapter sent.
     * @param executionEpoch         the execution epoch of the stop of the program at which the debug adapter sent the
     *                               frame.
     * @param threadId               the ID of the DAP thread whose stack trace the frame is part of, or null if it isn't
     *                               known.
     * @param threadRunStatesVersion the version of the run states of the threads at that stop
     *                               ({@link DAPSuspendContext#getThreadRunStatesVersion()}).
     */
    DAPStackFrame(@NotNull DAPClient client,
                  @NotNull StackFrame stackFrame,
                  int executionEpoch,
                  @Nullable Integer threadId,
                  int threadRunStatesVersion) {
        this.client = client;
        this.stackFrame = stackFrame;
        this.executionEpoch = executionEpoch;
        this.threadId = threadId;
        this.threadRunStatesVersion = threadRunStatesVersion;
    }

    @Override
    public void customizePresentation(@NotNull ColoredTextContainer component) {
        component.append(stackFrame.getName(), SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES);
        int line = stackFrame.getLine();
        if (line > 0) {
            component.append(":" + line, SimpleTextAttributes.REGULAR_ATTRIBUTES);
        }
        component.append(", ", SimpleTextAttributes.REGULAR_ATTRIBUTES);
        Source source = stackFrame.getSource();
        String sourceName = getSourceNameFromNameOrPath(source);
        if (sourceName != null) {
            component.append(sourceName, SimpleTextAttributes.REGULAR_ATTRIBUTES);
        } else {
            component.append(XDebuggerBundle.message("invalid.frame"), SimpleTextAttributes.ERROR_ATTRIBUTES);
        }
        component.setIcon(AllIcons.Debugger.Frame);
    }

    @Override
    public @Nullable XSourcePosition getSourcePosition() {
        if (sourcePosition != null) {
            return sourcePosition;
        }

        var source = stackFrame.getSource();
        if (source == null) {
            return null;
        }

        sourcePosition = doGetSourcePosition(source, stackFrame.getLine() - 1);
        return sourcePosition;
    }

    private @Nullable XSourcePosition doGetSourcePosition(@NotNull Source source, int line) {
        int sourceReference = source.getSourceReference() != null ? source.getSourceReference() : 0;
        if (sourceReference > 0) {
            // If the value > 0 the contents of the source must be retrieved through
            // the SourceRequest (even if a path is specified).
            // Each source reference has its own file, also when sources share a name. The file outlives the session,
            // and a later one may give another text for the same source reference: the text is loaded once per client
            var file = DAPFileRegistry.getInstance().getOrCreateDAPFile(client.getConfigName(), sourceReference,
                    getValidSourceName(source), client.getProject());
            if (!file.isLoadedSource(client, sourceReference)) {
                return DAPSourceReferencePosition.ofStackFrame(file, sourceReference, line, client);
            }
            return XDebuggerUtil.getInstance().createPosition(file, line);
        }

        Path filePath = getValidFilePath(source);
        if (filePath == null) {
            return null;
        }
        if (ApplicationManager.getApplication().isDispatchThread()) {
            // getSourcePosition() is queried from UI code on the EDT (e.g. stack frames list rendering).
            // LocalFileSystem.findFileByPath() can hit PersistentFS and triggers SlowOperations on the EDT,
            // so we defer VFS resolution and notify the debugger UI once the position is ready.
            return new DeferredLocalFileSourcePosition(filePath, line);
        }

        VirtualFile file = LocalSourceFiles.findFile(filePath);
        if (file == null) {
            return null;
        }
        return XDebuggerUtil.getInstance().createPosition(file, line);
    }

    public CompletableFuture<XSourcePosition> getSourcePositionFor(@NotNull Variable variable) {
        var sourcePosition = getSourcePosition();
        if (sourcePosition == null) {
            return CompletableFuture.completedFuture(null);
        }
        return getVariablesContext()
                .thenApply(context -> context.getSourcePositionFor(variable));
    }

    /**
     * Drops the variables context of this stack frame, with the inline values which the language servers answered,
     * so that they are asked again the next time the variables of this frame are computed.
     */
    public synchronized void clearVariablesContext() {
        variablesContext = null;
    }

    private CompletableFuture<DebugVariableContext> getVariablesContext() {
        // read once: clearVariablesContext() can drop it at any time
        var context = variablesContext;
        return context != null ? context : getVariablesContextSync();
    }

    private synchronized CompletableFuture<DebugVariableContext> getVariablesContextSync() {
        if (variablesContext != null) {
            return variablesContext;
        }

        var context = new DebugVariableContext(this);
        Executor executor = AppExecutorUtil.getAppExecutorService();
        // The providers first load, without a read action, what may take time, such as the inline values that a
        // language server answers, then configure the context in a read action, which waits for nothing
        variablesContext = CompletableFuture.supplyAsync(context::loadContext, executor)
                .thenCompose(loaded -> loaded)
                .thenApplyAsync(unused -> {
                    ApplicationManager.getApplication().runReadAction(context::configureContext);
                    return context;
                }, executor);
        return variablesContext;
    }

    @Override
    public void computeChildren(@NotNull XCompositeNode node) {
        // if result of computation won't be used so computation may be interrupted.
        if (node.isObsolete()) {
            return;
        }
        var server = client.getDebugProtocolServer();
        if (server == null) {
            return;
        }
        ScopesArguments scopeArgs = new ScopesArguments();
        scopeArgs.setFrameId(stackFrame.getId());
        server.scopes(scopeArgs)
                .thenAcceptAsync(scopes -> {
                    Scope[] scopeArray = scopes.getScopes();
                    if (scopeArray == null || scopeArray.length == 0) {
                        node.addChildren(new XValueChildrenList(), true);
                        return;
                    }
                    AtomicInteger remaining = new AtomicInteger(scopeArray.length);
                    Scope expanded = getAutoExpandedScope(scopeArray);
                    for (Scope scope : scopeArray) {
                        int parentVariablesReference = scope.getVariablesReference();
                        XValueChildrenList children = new XValueChildrenList();
                        VariablesArguments variablesArgs = new VariablesArguments();
                        variablesArgs.setVariablesReference(parentVariablesReference);
                        variablesArgs.setFormat(client.getValueFormat());
                        server.variables(variablesArgs)
                                .thenAccept(variablesResponse -> {
                                    children.addBottomGroup(new DAPValueGroup(this, scope.getName(),
                                            Arrays.asList(variablesResponse.getVariables()),
                                            parentVariablesReference,
                                            scope == expanded));
                                    node.addChildren(children, remaining.decrementAndGet() == 0);
                                });
                    }
                });
    }

    /**
     * Returns the scope whose group is expanded when the frame's variables are shown: the one which the DAP server
     * presents as the frame's local variables ('locals'), or else the first one. The debugger computes the values of
     * an expanded group's variables, and their inline values in the editor.
     *
     * @param scopes the scopes of the frame, in the order of the DAP server.
     * @return the scope whose group is expanded, or null if there is none.
     */
    static @Nullable Scope getAutoExpandedScope(@NotNull Scope[] scopes) {
        return Arrays.stream(scopes)
                .filter(scope -> ScopePresentationHint.LOCALS.equals(scope.getPresentationHint()))
                .findFirst()
                .orElse(scopes.length > 0 ? scopes[0] : null);
    }

    /**
     * Returns the object by which the Variables view recognizes this frame after it is rebuilt, for instance after
     * "Set Value..." or a step. When it equals the one of the frame shown before, the expanded nodes and the selection
     * are restored.
     */
    @Override
    public @Nullable Object getEqualityObject() {
        return getEqualityObject(stackFrame);
    }

    /**
     * Returns the function name and the source of the given DAP stack frame. The frame id and the line aren't part of
     * it: the id changes on each stop and the line on each step, while the user stays in the same function.
     *
     * @param stackFrame the DAP stack frame.
     * @return the function name and the source of the DAP stack frame.
     */
    public static @NotNull Object getEqualityObject(@NotNull StackFrame stackFrame) {
        Source source = stackFrame.getSource();
        String sourceKey = null;
        if (source != null) {
            if (StringUtils.isNotBlank(source.getPath())) {
                sourceKey = source.getPath();
            } else if (source.getSourceReference() != null && source.getSourceReference() > 0) {
                sourceKey = "ref:" + source.getSourceReference();
            } else {
                sourceKey = source.getName();
            }
        }
        return List.of(Objects.toString(stackFrame.getName(), ""), Objects.toString(sourceKey, ""));
    }

    public @NotNull DAPClient getClient() {
        return client;
    }

    public int getFrameId() {
        return stackFrame.getId();
    }

    /**
     * Returns the execution epoch of the stop of the program at which the debug adapter sent this frame: its id, and
     * the references of its values, are valid only until the epoch ends, when the program resumes or stops again.
     * A debug adapter may give them to something else at a later stop, as GDB numbers the frames of each stop from 0.
     *
     * @return the execution epoch of the stop of the program at which the debug adapter sent this frame.
     */
    public int getExecutionEpoch() {
        return executionEpoch;
    }

    /**
     * Remembers that the user asked for the value of the given lazy variable in this stop, so that it is shown when the
     * variables are listed again.
     *
     * @param lazyVariable what tells the lazy variable when it is listed again.
     */
    public void setShownLazyVariable(@NotNull DAPValue.LazyVariableKey lazyVariable) {
        shownLazyVariables.add(lazyVariable);
    }

    /**
     * Returns true if the user asked for the value of the given lazy variable in this stop, and false otherwise.
     *
     * @param lazyVariable what tells the lazy variable when it is listed again.
     * @return true if the user asked for the value of the given lazy variable in this stop, and false otherwise.
     */
    public boolean isShownLazyVariable(@NotNull DAPValue.LazyVariableKey lazyVariable) {
        return shownLazyVariables.contains(lazyVariable);
    }

    /**
     * Returns the ID of the DAP thread whose stack trace this frame is part of, as the 'stackTrace' request which
     * returned it asked for. It is null when the frame was created without it, by a constructor which doesn't take it.
     *
     * @return the ID of the DAP thread of this frame, or null if it isn't known.
     */
    public @Nullable Integer getThreadId() {
        return threadId;
    }

    /**
     * Returns the version of the run states of the threads at the stop of the program at which the debug adapter sent
     * this frame: once its thread left that stop since ({@link DAPThreadRunStates#leftStopSince(int, int)}), as when it
     * continued alone, its id and the references of its values are out of date.
     *
     * @return the version of the run states of the threads at the stop of this frame.
     */
    int getThreadRunStatesVersion() {
        return threadRunStatesVersion;
    }

    /**
     * Returns the stack frame which the DAP server sent.
     *
     * @return the stack frame which the DAP server sent.
     */
    public @NotNull StackFrame getStackFrame() {
        return stackFrame;
    }

    public @Nullable String getInstructionPointerReference() {
        return stackFrame.getInstructionPointerReference();
    }

    /**
     * Returns true if the debug adapter can restart this frame with the 'restartFrame' request and false otherwise.
     *
     * @return true if the debug adapter can restart this frame and false otherwise.
     */
    public boolean canRestart() {
        return canRestart(client.getCapabilities(), stackFrame);
    }

    /**
     * Returns true if the debug adapter supports the 'restartFrame' request (supportsRestartFrame) and the frame
     * doesn't say that it can't be restarted (canRestart), and false otherwise.
     *
     * @param capabilities the debug adapter capabilities.
     * @param stackFrame   the DAP stack frame.
     * @return true if the debug adapter can restart the frame and false otherwise.
     */
    static boolean canRestart(@NotNull Capabilities capabilities, @NotNull StackFrame stackFrame) {
        // A frame which doesn't say whether it can be restarted can be, when the debug adapter supports 'restartFrame'
        return Boolean.TRUE.equals(capabilities.getSupportsRestartFrame())
                && !Boolean.FALSE.equals(stackFrame.getCanRestart());
    }

    @Override
    public @Nullable XDebuggerEvaluator getEvaluator() {
        if (evaluator == null) {
            evaluator = new DAPDebuggerEvaluator(this);
        }
        return evaluator;
    }

    public @Nullable XSourcePosition getAlternativePosition() {
        String instructionPointerReference = getInstructionPointerReference();
        if (StringUtils.isEmpty(instructionPointerReference)) {
            return null;
        }
        var disassemblyFile = getClient().getDisassemblyFile();
        if (disassemblyFile == null || !FileEditorManager.getInstance(client.getProject()).isFileOpen(disassemblyFile)) {
            // Don't load the disassembly instruction source position when:
            // - the DAP server doesn't support Disassembly
            // - the disassembly view is not opened
            return null;
        }
        if (disassemblyInstructionSourcePosition != null && disassemblyInstructionSourcePosition.getModificationCount() == disassemblyFile.getModificationCount()) {
            return disassemblyInstructionSourcePosition;
        }
        disassemblyInstructionSourcePosition = new DisassemblyDeferredSourcePosition(instructionPointerReference, disassemblyFile, client);
        return disassemblyInstructionSourcePosition;
    }


    /**
     * Returns the name of the file which shows the text of a source with a source reference: the source's name, or
     * else the name of its path's file, or else its source reference.
     *
     * @param source the DAP source.
     * @return the name of the file which shows the text of the source.
     */
    public static @NotNull String getValidSourceName(@NotNull Source source) {
        String sourceName = getSourceNameFromNameOrPath(source);
        if (sourceName != null) {
            return sourceName;
        }
        return source.getSourceReference() + "";
    }

    private static @Nullable String getSourceNameFromNameOrPath(@Nullable Source source) {
        if (source == null) {
            return null;
        }
        if (StringUtils.isNotBlank(source.getName())) {
            return source.getName();
        }
        if (StringUtils.isNotBlank(source.getPath())) {
            // Get the file source name from the path
            String path = source.getPath();
            int slashIndex = path.lastIndexOf('/');
            if (slashIndex == -1) {
                slashIndex = path.lastIndexOf('\\');
            }
            return slashIndex != -1 ? path.substring(slashIndex + 1) : path;
        }
        return null;
    }

}
