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

import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.xdebugger.frame.XExecutionStack;
import com.intellij.xdebugger.frame.XStackFrame;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DAPErrors;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import org.eclipse.lsp4j.debug.StackFrame;
import org.eclipse.lsp4j.debug.StackTraceArguments;
import org.eclipse.lsp4j.debug.Thread;
import org.eclipse.lsp4j.debug.services.IDebugProtocolServer;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Debug Adapter Protocol (DAP) execution stack.
 */
public class DAPExecutionStack extends XExecutionStack {

    /**
     * The number of frames which a 'stackTrace' request asks for when the debug adapter supports delayed stack trace
     * loading: the first page at a stop, and the next ones while the Frames view shows the thread (#2837).
     */
    static final int PAGE_SIZE = 20;

    private static final int STOP_DESCRIPTION_MAX_LENGTH = 150;

    private final @NotNull DAPClient client;
    private final @NotNull DAPSuspendContext suspendContext;
    private final int threadId;
    // This stack without why its thread stopped, for once the thread left the stop, as the name of a stack is final, or
    // null if the name of this stack doesn't say why
    private final @Nullable DAPExecutionStack withoutStopDescription;
    // The first frames of this stack, or null if none are loaded
    private @Nullable List<DAPStackFrame> stackFrames;
    // Whether the frames are all the frames of the stack, rather than its first pages
    private boolean allFramesLoaded;
    // The page which is loaded after the frames of this stack, or was last, which every container that needs it waits for
    private @Nullable NextPage nextPage;
    // How many times the debug adapter said the frames are out of date: frames asked for before are not kept
    private int invalidations;
    // The latest request of each container which is given frames, a computeStackFrames call: an earlier one gives it no
    // more, as the Frames view asks again, with the same container, from the frames it has, when it shows the thread again
    private final Map<XStackFrameContainer, Object> requests = new IdentityHashMap<>();

    public DAPExecutionStack(@NotNull DAPClient client,
                             @NotNull DAPSuspendContext suspendContext,
                             @NotNull Thread thread,
                             @Nullable StackFrame[] stackFrames) {
        this(client, suspendContext, thread, stackFrames != null ? new StackFramesPage(stackFrames, true) : null,
                null);
    }

    /**
     * @param client         the client of the debug adapter.
     * @param suspendContext the suspend context of the stop.
     * @param thread         the DAP thread.
     * @param stackFrames    the first frames of the thread, or null if none are known, as for a thread which didn't
     *                       stop, or when the debug adapter failed to give them: they are then loaded when shown.
     * @param stopDescription why the thread stopped, as the debug adapter says, which the Frames view shows after its
     *                        name, or null (#2978).
     */
    DAPExecutionStack(@NotNull DAPClient client,
                      @NotNull DAPSuspendContext suspendContext,
                      @NotNull Thread thread,
                      @Nullable StackFramesPage stackFrames,
                      @Nullable String stopDescription) {
        super(getDisplayName(thread, stopDescription));
        this.threadId = thread.getId();
        this.client = client;
        this.suspendContext = suspendContext;
        this.withoutStopDescription = stopDescription != null ?
                new DAPExecutionStack(client, suspendContext, thread, null, null) : null;
        this.stackFrames = stackFrames != null ? toDAPStackFrames(stackFrames.frames()) : null;
        this.allFramesLoaded = stackFrames != null && stackFrames.last();
    }

    /**
     * Returns the stack which the Frames view shows for the thread: this one, or one with only the name of the thread
     * once the thread left the stop, as when it continued alone. Neither has frames to show then.
     */
    @NotNull DAPExecutionStack getShownStack() {
        return withoutStopDescription != null && getLeftStopMessage() != null ? withoutStopDescription : this;
    }

    private static @NlsContexts.ListItem String getDisplayName(@NotNull Thread thread,
                                                               @Nullable String stopDescription) {
        String name = getThreadName(thread);
        // Shortened, as the list of the threads is as wide as its longest name. The Threads tab shows all of it
        return stopDescription == null ? name : DAPBundle.message("dap.frames.thread.stopped", name,
                StringUtil.shortenTextWithEllipsis(stopDescription, STOP_DESCRIPTION_MAX_LENGTH, 0));
    }

    private static @NlsContexts.ListItem String getThreadName(@NotNull Thread thread) {
        String name = thread.getName();
        return !StringUtils.isEmpty(name) ? name : "Thread #" + thread.getId();
    }

    @Nullable
    @Override
    public XStackFrame getTopFrame() {
        return ContainerUtil.getFirstItem(stackFrames);
    }

    @Override
    public void computeStackFrames(int firstFrameIndex,
                                   @NotNull XStackFrameContainer container) {
        String leftStop = getLeftStopMessage();
        if (leftStop != null) {
            synchronized (this) {
                requests.remove(container);
            }
            // The frames of the stop are out of date, and the debug adapter has none for a thread which runs
            container.errorOccurred(leftStop);
            return;
        }
        var request = new Object();
        List<DAPStackFrame> loaded;
        boolean allLoaded;
        int invalidations;
        synchronized (this) {
            requests.put(container, request);
            loaded = stackFrames;
            allLoaded = allFramesLoaded;
            invalidations = this.invalidations;
        }
        if (firstFrameIndex == 0 && loaded != null) {
            // The DAP stack frames was previously loaded
            suspendContext.setActiveExecutionStack(this);
        }
        addStackFrames(firstFrameIndex, container, request, loaded != null ? loaded : List.of(),
                allLoaded && loaded != null, invalidations);
    }

    /**
     * Gives the given container the frames of this stack from the given index which are loaded, and loads the others,
     * page by page when the debug adapter supports delayed stack trace loading, while the container needs them (#2837).
     * When the debug adapter fails to give them, the container shows its error (#2836).
     *
     * @param firstFrameIndex the index of the first frame which the container needs.
     * @param container       the container, as the Frames view gives it.
     * @param request         the request of the container, which gives it frames as long as it is its latest one: the
     *                        Frames view asks again when it shows the thread again, from the frames it has.
     * @param loaded          the frames of this stack which are loaded, the first ones.
     * @param allLoaded       true if the given frames are all the frames of this stack.
     * @param invalidations   the invalidations of this stack when the container asked for the frames: frames which a
     *                        request asked for before the debug adapter said that they are out of date are not kept.
     */
    private void addStackFrames(int firstFrameIndex,
                                @NotNull XStackFrameContainer container,
                                @NotNull Object request,
                                @NotNull List<DAPStackFrame> loaded,
                                boolean allLoaded,
                                int invalidations) {
        if (!isLatestRequest(container, request)) {
            // The container asked again: its latest request gives it the frames, which it would otherwise show twice.
            // It may ask again while this request gives it frames: the Frames view then shows them twice, unless it
            // drops them, as it does when it asks after it showed another thread
            return;
        }
        var current = getLoadedFramesSince(invalidations);
        if (current != null) {
            // The frames were loaded again since they were asked for, as after an 'invalidated' event: the container
            // gets the next ones from the frames which the stack has now, and so an end, rather than frames which the
            // stack no longer keeps. The session rebuilds its views once the frames are loaded again
            loaded = current.frames();
            allLoaded = current.allLoaded();
            invalidations = current.invalidations();
        }
        if (firstFrameIndex < loaded.size() || allLoaded) {
            container.addStackFrames(firstFrameIndex < loaded.size() ?
                    loaded.subList(firstFrameIndex, loaded.size()) : List.of(), allLoaded);
            if (allLoaded || container.isObsolete()) {
                endRequest(container, request);
                return;
            }
        }
        var server = client.getDebugProtocolServer();
        if (server == null) {
            if (endRequest(container, request)) {
                container.errorOccurred(DAPBundle.message("dap.frames.not.connected"));
            }
            return;
        }
        int next = Math.max(firstFrameIndex, loaded.size());
        int asked = invalidations;
        loadNextPage(server, loaded, invalidations)
                .whenCompleteAsync((frames, error) -> {
                    if (error != null) {
                        if (endRequest(container, request)) {
                            container.errorOccurred(DAPBundle.message("dap.frames.failed",
                                    DAPErrors.getMessage(error)));
                        }
                        return;
                    }
                    addStackFrames(next, container, request, frames.frames(), frames.allLoaded(), asked);
                });
    }

    /**
     * Returns the frames of this stack, if they were loaded again since the given invalidations, and null otherwise.
     */
    private synchronized @Nullable CurrentFrames getLoadedFramesSince(int invalidations) {
        if (this.invalidations == invalidations) {
            return null;
        }
        return new CurrentFrames(stackFrames != null ? stackFrames : List.of(), stackFrames != null && allFramesLoaded,
                this.invalidations);
    }

    /**
     * The frames of this stack, as a container goes on from them once they were loaded again.
     *
     * @param frames        the first frames of this stack, empty if none are loaded.
     * @param allLoaded     true if they are all the frames of this stack.
     * @param invalidations the invalidations of this stack.
     */
    private record CurrentFrames(@NotNull List<DAPStackFrame> frames, boolean allLoaded, int invalidations) {
    }

    private synchronized boolean isLatestRequest(@NotNull XStackFrameContainer container, @NotNull Object request) {
        return requests.get(container) == request;
    }

    /**
     * Forgets the given request of the given container, which gives it no more frames.
     *
     * @return true if it was the latest request of the container.
     */
    private synchronized boolean endRequest(@NotNull XStackFrameContainer container, @NotNull Object request) {
        return requests.remove(container, request);
    }

    /**
     * Returns the frames of this stack once the frames after the given ones are loaded: the next page when the debug
     * adapter supports delayed stack trace loading, or else all the frames. Containers which need the same page, as the
     * Frames view and another, wait for the same request, so that each frame is loaded once, and the frames that they
     * are given are those which this stack has (#2837).
     *
     * @param server        the debug adapter.
     * @param loaded        the frames of this stack which are loaded.
     * @param invalidations the invalidations of this stack when the given frames were loaded.
     * @return the given frames and the next ones, and whether they are all the frames of this stack.
     */
    private synchronized @NotNull CompletableFuture<LoadedFrames> loadNextPage(@NotNull IDebugProtocolServer server,
                                                                              @NotNull List<DAPStackFrame> loaded,
                                                                              int invalidations) {
        if (extendsFrames(loaded, invalidations)) {
            // A container which is behind another: the frames after the given ones are loaded
            return CompletableFuture.completedFuture(new LoadedFrames(stackFrames, allFramesLoaded));
        }
        var pending = nextPage;
        if (pending != null && pending.after() == loaded && pending.invalidations() == invalidations
                && !pending.frames().isCompletedExceptionally()) {
            return pending.frames();
        }
        // Written on the client's thread for requests, not under the lock of this stack nor on the calling thread, as
        // the EDT for the Frames view: a debug adapter which doesn't read its input blocks the write (#2642)
        int startFrame = loaded.size();
        boolean paged = client.supportsDelayedStackTraceLoading();
        var frames = client.sendInOrder(() -> requestStackFrames(server, threadId, startFrame, paged))
                .thenApply(page -> {
                    var all = new ArrayList<DAPStackFrame>(loaded.size() + page.frames().length);
                    all.addAll(loaded);
                    all.addAll(toDAPStackFrames(page.frames()));
                    var next = new LoadedFrames(Collections.unmodifiableList(all), page.last());
                    extendStackFrames(loaded, next, invalidations);
                    return next;
                });
        nextPage = new NextPage(loaded, invalidations, frames);
        return frames;
    }

    /**
     * Returns whether the frames of this stack are the given ones and more: within the same invalidations, the frames
     * of this stack only grow, a page after another, so that they extend the given ones if they have more frames and the
     * same last frame of the given ones. Called with the lock of this stack held.
     */
    private boolean extendsFrames(@NotNull List<DAPStackFrame> loaded, int invalidations) {
        var frames = stackFrames;
        return this.invalidations == invalidations && frames != null && frames.size() > loaded.size()
                && (loaded.isEmpty() || frames.get(loaded.size() - 1) == loaded.get(loaded.size() - 1));
    }

    /**
     * Sets the frames of this stack to the given ones, which extend the given loaded frames, unless the debug adapter
     * said that the frames are out of date since they were asked for.
     */
    private synchronized void extendStackFrames(@NotNull List<DAPStackFrame> loaded,
                                                @NotNull LoadedFrames next,
                                                int invalidations) {
        if (this.invalidations == invalidations && (stackFrames == loaded || stackFrames == null && loaded.isEmpty())) {
            stackFrames = next.frames();
            allFramesLoaded = next.allLoaded();
        }
    }

    /**
     * The frames of this stack once a page is loaded.
     *
     * @param frames    the first frames of this stack.
     * @param allLoaded true if they are all the frames of this stack.
     */
    private record LoadedFrames(@NotNull List<DAPStackFrame> frames, boolean allLoaded) {
    }

    /**
     * The page which is loaded after the given frames, or was last.
     *
     * @param after         the frames of this stack which the page comes after.
     * @param invalidations the invalidations of this stack when the page was asked for.
     * @param frames        the frames of this stack once the page is loaded.
     */
    private record NextPage(@NotNull List<DAPStackFrame> after,
                            int invalidations,
                            @NotNull CompletableFuture<LoadedFrames> frames) {
    }

    public int getThreadId() {
        return threadId;
    }

    /**
     * Returns whether the given frame is one of the frames of this stack, as the Frames view was given them.
     *
     * @param frame the stack frame.
     * @return true if the given frame is one of the frames of this stack, and false otherwise.
     */
    synchronized boolean hasStackFrame(@NotNull XStackFrame frame) {
        return stackFrames != null && stackFrames.stream().anyMatch(stackFrame -> stackFrame == frame);
    }

    /**
     * Returns why this stack shows no frames once its thread left the stop of its suspend context, as when the debug
     * adapter said that the thread continued alone ('allThreadsContinued: false') while the session stays suspended
     * where another thread stopped, or that it exited: IntelliJ's suspend context keeps the stacks of the threads which
     * it was created with.
     *
     * @return the message which the Frames view shows instead of the frames, or null while the thread is stopped.
     */
    private @Nullable @Nls String getLeftStopMessage() {
        var states = client.getThreadRunStates();
        if (!states.leftStopSince(suspendContext.getThreadRunStatesVersion(), threadId)) {
            return null;
        }
        return states.getState(threadId) == DAPThreadRunState.EXITED ?
                DAPBundle.message("dap.frames.thread.exited") :
                DAPBundle.message("dap.frames.thread.running");
    }

    /**
     * Loads this stack's frames again, as when the debug adapter says that they are out of date: all of them, or the
     * first page when the debug adapter supports delayed stack trace loading, the next pages being loaded when they are
     * shown (#2837). Frames not loaded yet, still loading, or that fail to load again, are loaded when they are shown.
     *
     * @return a future that completes once the frames are loaded
     */
    CompletableFuture<Void> reloadStackFrames() {
        var server = client.getDebugProtocolServer();
        int invalidations;
        synchronized (this) {
            invalidations = ++this.invalidations;
            if (stackFrames == null || server == null) {
                return CompletableFuture.completedFuture(null);
            }
        }
        return requestStackFrames(server, threadId, 0, client.supportsDelayedStackTraceLoading())
                .thenAccept(page -> setStackFrames(toDAPStackFrames(page.frames()), page.last(), invalidations))
                .whenComplete((result, error) -> {
                    if (error != null) {
                        // the frames are out of date: drop them rather than show them again
                        setStackFrames(null, false, invalidations);
                    }
                });
    }

    /**
     * Asks the debug adapter for the stack frames of the given thread: from the given frame, a page of
     * {@link #PAGE_SIZE} frames when the debug adapter supports delayed stack trace loading (#2837), or else all of
     * them.
     *
     * @param server     the debug adapter.
     * @param threadId   the DAP thread.
     * @param startFrame the index of the first frame to give, 0 for the innermost; only a page starts at another.
     * @param paged      true to ask for a page, as the debug adapter supports delayed stack trace loading.
     * @return the frames, innermost first, and whether they are the last frames of the stack.
     */
    static @NotNull CompletableFuture<StackFramesPage> requestStackFrames(@NotNull IDebugProtocolServer server,
                                                                          int threadId,
                                                                          int startFrame,
                                                                          boolean paged) {
        var args = new StackTraceArguments();
        args.setThreadId(threadId);
        if (paged) {
            args.setStartFrame(startFrame);
            args.setLevels(PAGE_SIZE);
        }
        return server.stackTrace(args)
                .thenApply(response -> {
                    StackFrame[] frames = response != null && response.getStackFrames() != null ?
                            response.getStackFrames() : new StackFrame[0];
                    Integer totalFrames = response != null ? response.getTotalFrames() : null;
                    // A page shorter than asked for ends the stack, and so does 'totalFrames', which a debug adapter
                    // may increase from page to page
                    boolean last = !paged || frames.length < PAGE_SIZE
                            || totalFrames != null && startFrame + frames.length >= totalFrames;
                    return new StackFramesPage(frames, last);
                });
    }

    /**
     * Stack frames of a thread, as a 'stackTrace' request gave them.
     *
     * @param frames the frames, innermost first.
     * @param last   true if they are the last frames of the stack, as when the request asked for all of them.
     */
    record StackFramesPage(@NotNull StackFrame @NotNull [] frames, boolean last) {
    }

    /**
     * Sets the frames, or none for them to be loaded when they are shown, unless the debug adapter said that the frames
     * are out of date since they were asked for.
     *
     * @param frames        the first frames of this stack, or null for none.
     * @param allLoaded     true if the given frames are all the frames of this stack.
     * @param invalidations the invalidations of this stack when the frames were asked for.
     */
    private synchronized void setStackFrames(@Nullable List<DAPStackFrame> frames, boolean allLoaded, int invalidations) {
        if (this.invalidations == invalidations) {
            this.stackFrames = frames;
            this.allFramesLoaded = frames != null && allLoaded;
        }
    }

    private @NotNull List<DAPStackFrame> toDAPStackFrames(@NotNull StackFrame[] stackFrames) {
        return Arrays.stream(stackFrames)
                .map(stackFrame -> new DAPStackFrame(client, stackFrame, suspendContext.getExecutionEpoch(), threadId,
                        suspendContext.getThreadRunStatesVersion()))
                .toList();
    }
}
