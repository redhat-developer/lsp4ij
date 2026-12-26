/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.project;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.AsyncFileListener;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent;
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent;
import com.intellij.util.Alarm;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.ui.update.MergingUpdateQueue;
import com.intellij.util.ui.update.Update;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Watches the folder {@code .lsp4ij} of a trusted project, and has {@link ProjectServersLoader} load it again once
 * something in it changed (G16 of #2588): a pull, a checkout, a folder added or removed, an edit of one of its files
 * saved in the IDE, the undo of a write, and {@code .lsp4ij} itself, created after the project opened. The changes
 * which LSP4IJ writes itself, as the store of the language servers or of the debug adapters of the project, with the
 * documents which it saves, aren't loaded again ({@link ProjectServerFolders#isWriting}), nor are those of the files
 * which no server reads, as a {@code .DS_Store}, a log or a {@code node_modules} of a folder
 * ({@link ProjectServersLoader#isRead}).
 * <p>
 * The changes are loaded once none came for {@value #MERGING_TIME_SPAN_MS} ms, as the several refreshes of one pull,
 * with one load, which reads each folder once, but no later than {@value #MAX_POSTPONEMENT_MS} ms after the first one,
 * as changes which never stop coming would otherwise never load. One which comes during that load is loaded after it,
 * with the others which come meanwhile, in one load. A load which fails, or is cancelled, puts its changes back, and
 * loads them again, {@value #MAX_RETRIES} times in a row, and then with the next change. An event outside of
 * {@code .lsp4ij} costs one comparison of its path. {@code .lsp4ij} is watched in the file system of the IDE too, also
 * if it isn't in a content root of the project.
 */
@ApiStatus.Internal
final class ProjectServersWatcher implements AsyncFileListener, Disposable {

    /**
     * How long, in milliseconds, no change of {@code .lsp4ij} must come before those which came are loaded, in one
     * load.
     */
    static final int MERGING_TIME_SPAN_MS = 300;

    /**
     * How long, in milliseconds, changes which keep coming may postpone their load, from the first one.
     */
    static final long MAX_POSTPONEMENT_MS = 2_000;

    /**
     * How many times in a row changes whose load failed, or was cancelled, are loaded again before the next change.
     */
    static final int MAX_RETRIES = 3;

    /**
     * How many of the events of the changes which wait to be loaded, and of those which the last load took, a test can
     * read ({@link #describePending()}, {@link #describeTaken()}).
     */
    private static final int MAX_DESCRIBED_EVENTS = 20;

    private static final Logger LOGGER = LoggerFactory.getLogger(ProjectServersWatcher.class);

    private static final Object RELOAD = new Object();

    private final @NotNull Project project;
    private final @NotNull ProjectServersLoader loader;
    // The folder .lsp4ij, as the VFS gives the paths of its events
    private final @NotNull String rootPath;
    private final @NotNull MergingUpdateQueue queue;
    // The watch of .lsp4ij in the file system of the IDE, or null if it gave none
    private final @Nullable LocalFileSystem.WatchRequest watchRequest;
    // The changes which no load took yet; guarded by this watcher
    private @NotNull ProjectServersLoader.Changes pending = ProjectServersLoader.Changes.NONE;
    // When the first of the pending changes came, by System.nanoTime(), while there are some; guarded by this watcher
    private long firstPendingNanos;
    // How many times in a row changes were loaded again, since the last change; guarded by this watcher
    private int retries;
    // How long changes may postpone their load, which a test shortens; guarded by this watcher
    private long maxPostponementNanos = TimeUnit.MILLISECONDS.toNanos(MAX_POSTPONEMENT_MS);
    // Loads the pending changes once the first of them was postponed for longest, as no change may come then to load
    // them, or null while none is armed; guarded by this watcher
    private @Nullable ScheduledFuture<?> deadline;
    // True in tests, which describe a change which a test didn't expect, as one which the IDE tells after a write of
    // LSP4IJ, with its events: those of the pending changes, how many more there were, and the changes which the last
    // load took with theirs; guarded by this watcher, but this flag
    private final boolean describesEvents = ApplicationManager.getApplication().isUnitTestMode();
    private final List<String> pendingEvents = new ArrayList<>();
    private int morePendingEvents;
    private @NotNull ProjectServersLoader.Changes taken = ProjectServersLoader.Changes.NONE;
    private @NotNull List<String> takenEvents = List.of();
    private int moreTakenEvents;

    /**
     * Creates the watcher of the given folder {@code .lsp4ij} of the project of the given loader, which loads it again.
     * In tests, the changes are loaded once a test flushes them ({@link #flush()}), rather than at a time which the test
     * can't tell, in the middle of what it checks. It watches until the given parent is disposed, or not at all if the
     * parent is disposed already, as by the project closing meanwhile.
     */
    ProjectServersWatcher(@NotNull Project project,
                          @NotNull ProjectServersLoader loader,
                          @NotNull Path root,
                          @NotNull Disposable parent) {
        this.project = project;
        this.loader = loader;
        this.rootPath = FileUtil.toSystemIndependentName(root.toString());
        // Its children first, which go with it
        this.queue = new MergingUpdateQueue("LSP4IJ " + ProjectServersLoader.FOLDER_NAME + " of " + project.getName(),
                MERGING_TIME_SPAN_MS, !ApplicationManager.getApplication().isUnitTestMode(), null, this, null,
                Alarm.ThreadToUse.POOLED_THREAD);
        // A pull's refreshes come one after the other: its load waits for the last of them
        queue.setRestartTimerOnAdd(true);
        // Deprecated from IntelliJ 2027.1 for addAsyncFileListenerBackgroundable, which is experimental in 2025.3 and
        // stable in 2026.2 (#2799)
        VirtualFileManager.getInstance().addAsyncFileListener(this, this);
        // As a project whose base isn't one of its content roots, which the IDE doesn't watch then; released with it
        watchRequest = LocalFileSystem.getInstance().addRootToWatch(rootPath, true);
        // Last, once the watch which its disposal releases is there: a parent disposed meanwhile, on another thread,
        // would otherwise dispose it before it has one, which would stay
        if (!Disposer.tryRegister(parent, this)) {
            Disposer.dispose(this);
        }
    }

    @Override
    public @Nullable ChangeApplier prepareChange(@NotNull List<? extends @NotNull VFileEvent> events) {
        // The folders of the changes, in one set for all the events, as a checkout of many folders has one per file
        Set<String> paths = new HashSet<>();
        List<String> described = describesEvents ? new ArrayList<>() : List.of();
        for (VFileEvent event : events) {
            String path;
            String newPath;
            if (event instanceof VFileMoveEvent move) {
                path = move.getOldPath();
                newPath = move.getNewPath();
            } else if (event instanceof VFilePropertyChangeEvent property) {
                // A rename, whose old and new paths differ, or another property, whose paths are the same
                path = property.getOldPath();
                newPath = property.getNewPath();
            } else {
                path = event.getPath();
                newPath = path;
            }
            // The path first: the other events, which are nearly all of them, cost nothing more
            boolean inFolder = isInFolder(path);
            boolean newInFolder = !newPath.equals(path) && isInFolder(newPath);
            if (!inFolder && !newInFolder) {
                continue;
            }
            boolean directory = isDirectory(event);
            inFolder = inFolder && ProjectServersLoader.isRead(relativePathOf(path), directory) && !isOwn(path);
            newInFolder = newInFolder && ProjectServersLoader.isRead(relativePathOf(newPath), directory)
                    && !isOwn(newPath);
            if (inFolder) {
                paths.add(folderKeyOf(path));
            }
            if (newInFolder) {
                paths.add(folderKeyOf(newPath));
            }
            if (describesEvents && (inFolder || newInFolder)) {
                described.add(describe(event, path, newPath));
            }
        }
        if (paths.isEmpty()) {
            return null;
        }
        var changed = new ProjectServersLoader.Changes(paths);
        return new ChangeApplier() {
            @Override
            public void afterVfsChange() {
                queue(changed, described);
            }
        };
    }

    private boolean isInFolder(@NotNull String path) {
        // Of the case of the paths of the file system, as the VFS has them
        return FileUtil.startsWith(path, rootPath);
    }

    /**
     * Returns true if the file of the given event is a directory, which the event of its creation tells, as it has no
     * file yet.
     */
    private static boolean isDirectory(@NotNull VFileEvent event) {
        if (event instanceof VFileCreateEvent create) {
            return create.isDirectory();
        }
        VirtualFile file = event.getFile();
        return file != null && file.isDirectory();
    }

    /**
     * Returns the given path of {@code .lsp4ij} or of a file in it, relative to {@code .lsp4ij}, as {@code lsp/foo}, or
     * an empty one for {@code .lsp4ij} itself.
     */
    private @NotNull String relativePathOf(@NotNull String path) {
        return path.substring(Math.min(rootPath.length() + 1, path.length()));
    }

    /**
     * Returns true if the change of the given path which is told now is one of a write of LSP4IJ, which it doesn't load
     * again: the store of the language servers or of the debug adapters of the project writes a folder, and changes the
     * file or the directory of that path, in the write action in which the VFS tells the events of its changes, on its
     * thread, or, since 2026.3, on a pooled one. Their requestor can't tell: it is the manager of the documents for the
     * documents which the write saves. The save of another document during the write, as by a listener of the save of
     * one of its own, isn't one of the write, also of a file of the same folder.
     */
    private boolean isOwn(@NotNull String path) {
        var servers = ProjectLanguageServers.getInstanceIfCreated(project);
        if (servers != null && ProjectServerFolders.isWriting(servers.getStore(), path)) {
            return true;
        }
        var adapters = ProjectDebugAdapters.getInstanceIfCreated(project);
        return adapters != null && ProjectServerFolders.isWriting(adapters.getStore(), path);
    }

    /**
     * Returns the path in {@code .lsp4ij} of the folder of a server which has the given path, as {@code lsp/foo}, or
     * that of the folder of its kind, as {@code lsp}, or an empty one, for {@code .lsp4ij} itself.
     */
    private @NotNull String folderKeyOf(@NotNull String path) {
        String relative = relativePathOf(path);
        int kindEnd = relative.indexOf('/');
        if (kindEnd < 0) {
            return relative;
        }
        int folderEnd = relative.indexOf('/', kindEnd + 1);
        return folderEnd < 0 ? relative : relative.substring(0, folderEnd);
    }

    /**
     * Returns the given event of the given path, and new path, in tests: what it is, with the new path of a move or a
     * rename, and the property of another change of a property, with its values before and after; of a change of the
     * content of a file, its length and its time, before and after, as a time which the IDE sets once it wrote the file
     * changes only that; whether a refresh of the VFS found it, and if not its requestor, as all those of a refresh are
     * the same; the thread which tells it to this watcher, rather than the one which made it; and whether a write of a
     * folder by LSP4IJ, which marks its changes, runs then, as {@link ProjectServerFolders#isAWriteRunning()} says.
     */
    private @NotNull String describe(@NotNull VFileEvent event, @NotNull String path, @NotNull String newPath) {
        // A move into .lsp4ij from outside of it has the whole path which it came from
        StringBuilder description = new StringBuilder(event.getClass().getSimpleName()).append(' ')
                .append(isInFolder(path) ? relativePathOf(path) : path);
        if (!newPath.equals(path)) {
            description.append(" -> ").append(isInFolder(newPath) ? relativePathOf(newPath) : newPath);
        } else if (event instanceof VFilePropertyChangeEvent property) {
            description.append(" (").append(property.getPropertyName()).append(' ')
                    .append(property.getOldValue()).append(" -> ").append(property.getNewValue()).append(')');
        }
        if (event instanceof VFileContentChangeEvent content) {
            description.append(" (length ").append(content.getOldLength()).append(" -> ")
                    .append(content.getNewLength()).append(", time ").append(content.getOldTimestamp()).append(" -> ")
                    .append(content.getNewTimestamp()).append(')');
        }
        if (event.isFromRefresh()) {
            description.append(", from a refresh");
        } else {
            Object requestor = event.getRequestor();
            description.append(", not from a refresh, requestor ")
                    .append(requestor instanceof String text ? '"' + text + '"'
                            : requestor != null ? requestor.getClass().getName() : null);
        }
        return description.append(", told on ").append(Thread.currentThread().getName())
                .append(ProjectServerFolders.isAWriteRunning() ? ", during a write of LSP4IJ" : "")
                .toString();
    }

    /**
     * Adds the given changes to those which the next load takes, which runs once no change came for
     * {@value #MERGING_TIME_SPAN_MS} ms, or {@value #MAX_POSTPONEMENT_MS} ms after the first of them.
     *
     * @param changes the changes.
     * @param events  the events of the changes, in tests, as {@link #describe} gives them, or none.
     */
    void queue(@NotNull ProjectServersLoader.Changes changes, @NotNull List<String> events) {
        boolean overdue;
        synchronized (this) {
            addPending(changes);
            describePending(events);
            // A change of its own: those whose load failed are loaded again, as many times as before
            retries = 0;
            overdue = armDeadline();
        }
        queue.queue(Update.create(RELOAD, this::reload));
        if (overdue) {
            // The timer, which each change restarts, would postpone them again
            queue.sendFlush();
        }
    }

    /**
     * Loads the pending changes once the first of them was postponed for longest, unless that is armed already: the
     * timer of the queue, which each change restarts, would otherwise postpone them until none came for
     * {@value #MERGING_TIME_SPAN_MS} ms after it, and no change may come then to load them. Under the lock of this
     * watcher.
     *
     * @return true if the first of them was postponed for longest already.
     */
    private boolean armDeadline() {
        long delay = firstPendingNanos + maxPostponementNanos - System.nanoTime();
        if (delay <= 0) {
            return true;
        }
        if (deadline == null) {
            // The queue does nothing once it is disposed, nor in tests, until a test lets it load on its own
            deadline = AppExecutorUtil.getAppScheduledExecutorService().schedule(queue::sendFlush, delay,
                    TimeUnit.NANOSECONDS);
        }
        return false;
    }

    /**
     * Puts back the given changes, whose load failed, or was cancelled, and loads them again, with those which came
     * meanwhile, once their time passed, {@value #MAX_RETRIES} times in a row: then they wait for the next change,
     * which loads them with its own.
     */
    void retry(@NotNull ProjectServersLoader.Changes changes) {
        boolean again;
        synchronized (this) {
            addPending(changes);
            if (describesEvents) {
                describePending(List.of(changes + ", put back by a load which failed or was cancelled"));
            }
            again = ++retries <= MAX_RETRIES;
        }
        if (again) {
            queue.queue(Update.create(RELOAD, this::reload));
        } else {
            LOGGER.warn("The changes of {} of the project '{}' didn't load {} times in a row: the next change loads "
                    + "them: {}", ProjectServersLoader.FOLDER_NAME, project.getName(), MAX_RETRIES + 1, changes);
        }
    }

    /**
     * Adds the given descriptions of events to those of the pending changes, at most {@value #MAX_DESCRIBED_EVENTS},
     * and counts the others, under the lock of this watcher.
     */
    private void describePending(@NotNull List<String> events) {
        for (String event : events) {
            if (pendingEvents.size() < MAX_DESCRIBED_EVENTS) {
                pendingEvents.add(event);
            } else {
                morePendingEvents++;
            }
        }
    }

    /**
     * Adds the given changes to those which wait to be loaded, under the lock of this watcher.
     */
    private void addPending(@NotNull ProjectServersLoader.Changes changes) {
        if (pending.isEmpty()) {
            firstPendingNanos = System.nanoTime();
        }
        pending = pending.merge(changes);
    }

    private void reload() {
        var changes = takePending();
        if (changes.isEmpty()) {
            return;
        }
        try {
            loader.reload(changes);
        } catch (RuntimeException e) {
            // The loader loads them again if their load fails once it began: these failed before
            retry(changes);
            if (ProjectServersLoader.isCancellation(e)) {
                throw e;
            }
            LOGGER.error("Couldn't load the changes of {} of the project '{}': {}", ProjectServersLoader.FOLDER_NAME,
                    project.getName(), changes, e);
        }
    }

    /**
     * Returns true if changes wait to be loaded.
     */
    @TestOnly
    boolean hasPendingChanges() {
        synchronized (this) {
            return !pending.isEmpty();
        }
    }

    /**
     * Returns the changes which wait to be loaded, with their events, as {@link #describe} gives them, and those which
     * a load which failed, or was cancelled, put back, at most {@value #MAX_DESCRIBED_EVENTS}, with how many more there
     * were.
     */
    @TestOnly
    @NotNull
    String describePending() {
        synchronized (this) {
            return describeChanges(pending, pendingEvents, morePendingEvents);
        }
    }

    /**
     * Returns the changes which the last load took, with their events, as {@link #describePending()} gives them.
     */
    @TestOnly
    @NotNull
    String describeTaken() {
        synchronized (this) {
            return describeChanges(taken, takenEvents, moreTakenEvents);
        }
    }

    private static @NotNull String describeChanges(@NotNull ProjectServersLoader.Changes changes,
                                                   @NotNull List<String> events,
                                                   int more) {
        if (changes.isEmpty()) {
            return "none";
        }
        return changes + (events.isEmpty() ? ", of no event which this watcher told" : ", of the events "
                + String.join("; ", events)) + (more > 0 ? ", and " + more + " more" : "");
    }

    /**
     * Returns the changes which no load took yet, which the caller loads: a load which reads the VFS once they are in
     * it has them all.
     *
     * @return the changes, maybe none.
     */
    @NotNull
    ProjectServersLoader.Changes takePending() {
        synchronized (this) {
            var changes = pending;
            pending = ProjectServersLoader.Changes.NONE;
            if (describesEvents && !changes.isEmpty()) {
                taken = changes;
                takenEvents = List.copyOf(pendingEvents);
                moreTakenEvents = morePendingEvents;
                pendingEvents.clear();
                morePendingEvents = 0;
            }
            // The deadline of those changes, which the next change arms again for its own
            cancelDeadline();
            return changes;
        }
    }

    /**
     * Cancels the deadline of the pending changes, if one is armed, under the lock of this watcher.
     */
    private void cancelDeadline() {
        if (deadline != null) {
            deadline.cancel(false);
            deadline = null;
        }
    }

    /**
     * Loads the changes which wait to be loaded at once, on this thread, as their time would: their load reads the
     * folders in the background, which {@link ProjectServersLoader#whenLoaded()} waits for.
     */
    @TestOnly
    void flush() {
        queue.flush();
    }

    /**
     * Loads the changes once their time passed, as outside of the tests.
     */
    @TestOnly
    void loadChangesOnTheirOwn() {
        queue.activate();
    }

    /**
     * Sets how long no change must come before those which came load, and how long they may postpone their load, from
     * the first one, as a test which can't wait for them shortens it.
     */
    @TestOnly
    void setTimes(int mergingTimeSpanMs, long maxPostponementMs) {
        queue.setMergingTimeSpan(mergingTimeSpanMs);
        synchronized (this) {
            maxPostponementNanos = TimeUnit.MILLISECONDS.toNanos(maxPostponementMs);
        }
    }

    @Override
    public void dispose() {
        synchronized (this) {
            cancelDeadline();
        }
        // The queue and the listener go with it, as its children
        if (watchRequest != null) {
            LocalFileSystem.getInstance().removeWatchedRoot(watchRequest);
        }
    }
}
