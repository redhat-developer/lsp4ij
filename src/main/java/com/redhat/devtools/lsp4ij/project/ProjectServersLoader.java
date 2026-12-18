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

import com.google.gson.JsonParseException;
import com.intellij.ide.lightEdit.LightEdit;
import com.intellij.ide.trustedProjects.TrustedProjects;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.openapi.actionSystem.ActionUiKind;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.ex.ActionUtil;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.ControlFlowException;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.SystemProperties;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.concurrency.ThreadingAssertions;
import com.redhat.devtools.lsp4ij.LSPNotificationConstants;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.settings.DebugAdapterServerListConfigurable;
import com.redhat.devtools.lsp4ij.project.LanguageServerFolderReader.InvalidJsonFileException;
import com.redhat.devtools.lsp4ij.project.LanguageServerFolderReader.NewerLsp4ijNeededException;
import com.redhat.devtools.lsp4ij.settings.LanguageServerListConfigurable;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.redhat.devtools.lsp4ij.templates.ServerTemplate.INSTALLER_FILE_NAME;
import static com.redhat.devtools.lsp4ij.templates.ServerTemplate.TEMPLATE_FILE_NAME;

/**
 * Loads the language servers and the debug adapters which a project shares in its folder {@code .lsp4ij/}, one in each
 * folder {@code lsp/<name>/} and {@code dap/<name>/} with a {@code template.json} (#2588), once the project opens
 * ({@link ProjectServersStartupActivity}): they are registered in {@link ProjectLanguageServers} and
 * {@link ProjectDebugAdapters}, and the open files of the project which a language server serves connect to it.
 * <p>
 * They run programs, which a project that isn't trusted mustn't start (G18 of #2588): in a project which isn't
 * trusted, nothing of {@code .lsp4ij} is read, registered or started, and a notification, which stays until the user
 * closes it, tells so once the project opens, with the trust dialog of the IDE, after which they load if the user
 * trusted the project; if that load fails, a notification which stays as well tells why, with an action which tries
 * again. A project trusted in another way, as in the trusted locations of the settings or in the banner of its editors,
 * loads them the next time it opens, or once the user clicks the action of that notification, which then loads them
 * without the dialog: LSP4IJ listens to no change of the trust, whose listener is experimental in IntelliJ 2025.3.
 * Those which loaded stay until the project closes, also if the user no longer trusts it.
 * <p>
 * A folder which can't be loaded, as one with a file which a merge left with its conflict markers, or one which needs a
 * newer LSP4IJ, isn't registered, and a notification names the file at fault, or the folder when the file isn't known,
 * once for each distinct reason (G17). So does a folder whose registration fails, and the other folders load all the
 * same. Of two folders with the same id, the one whose id is the one which its name gives keeps it, as one which a
 * notification wrote it to, and otherwise the first one in the order of their names, as when a folder was copied by
 * hand: the other one loads with the id of its own name, which a notification offers to write (G7), once every folder
 * which can keep its id has it. One which can't take that id either, as another folder has it, isn't loaded, and a
 * notification tells so.
 * <p>
 * A project without {@code .lsp4ij}, the default project, one of LightEdit, one without a base, and one whose base is
 * the user's home, where the installers of LSP4IJ install the language servers and the debug adapters in
 * {@code .lsp4ij/lsp/} and {@code .lsp4ij/dap/}, share none (G8): for them, nothing is done but the check that
 * {@code .lsp4ij} is a directory.
 */
@Service(Service.Level.PROJECT)
@ApiStatus.Internal
public final class ProjectServersLoader implements Disposable {

    private static final Logger LOGGER = LoggerFactory.getLogger(ProjectServersLoader.class);

    /**
     * The folder of a project which shares its language servers and debug adapters, in the base of the project, the
     * directory which has {@code .idea}.
     */
    public static final String FOLDER_NAME = ".lsp4ij";
    /**
     * The folder of {@code .lsp4ij} which has a folder for each language server.
     */
    public static final String LANGUAGE_SERVERS_FOLDER = "lsp";
    /**
     * The folder of {@code .lsp4ij} which has a folder for each debug adapter.
     */
    public static final String DEBUG_ADAPTERS_FOLDER = "dap";

    // The action of the IDE which shows the dialog which trusts the project, and which tells the listeners of the trust
    private static final String SHOW_TRUST_PROJECT_DIALOG_ACTION_ID = "ShowTrustProjectDialog";

    /**
     * The order of the names of the folders of a kind, which decides which of two folders with the same id keeps it: by
     * their names in NFC, which their ids are made from, so that every clone of the project orders them alike, also on a
     * file system which gives the names decomposed, as macOS may; then by their names as they are, for two which differ
     * only in their Unicode form.
     */
    private static final Comparator<String> FOLDER_NAME_ORDER = Comparator
            .comparing((String name) -> Normalizer.normalize(name, Normalizer.Form.NFC))
            .thenComparing(Comparator.naturalOrder());

    // The step of a load, for the hook of a test, as a load begins, before it checks that the project is open
    static final String LOAD_STEP = "load";
    // The step of a load, for the hook of a test, as the read of .lsp4ij begins, in its read action
    static final String SCAN_STEP = "scan";
    // The step of a load, for the hook of a test, after the path of a folder in .lsp4ij, as lsp/foo/read, before the
    // folder is read
    static final String READ_STEP = "/read";
    // The step of a load, for the hook of a test, after the path of a folder in .lsp4ij, as lsp/foo/duplicate, before
    // the notification that the folder loaded with the id of its name, as another folder has its id
    static final String DUPLICATE_STEP = "/duplicate";

    /**
     * What a load of the language servers and debug adapters of a project did.
     */
    public enum LoadState {
        /**
         * The project shares none: it has no folder {@code .lsp4ij}, or it is the default project, one of LightEdit,
         * one without a base, or one whose base is the user's home.
         */
        NONE,
        /**
         * The project has a folder {@code .lsp4ij}, but isn't trusted: nothing of it was read, registered or started.
         */
        NOT_TRUSTED,
        /**
         * The folders of {@code .lsp4ij} were read, and those which could be are registered.
         */
        LOADED
    }

    private final @NotNull Project project;
    // Guards the fields below it
    private final Object lock = new Object();
    // The load which is in progress, or the last one: replaced once it is done by the next one, as once the project is
    // trusted
    private @NotNull CompletableFuture<LoadState> loaded = new CompletableFuture<>();
    // What the last load did, or null while one is in progress, or before the first, or after one which failed
    private @Nullable LoadState state;
    // True once the last load failed, which the action of the notification which tells it tries again
    private boolean failed;
    // Increased by each load: a load whose generation is no longer the current one registers nothing
    private int generation;
    private boolean started;
    private boolean disposed;
    // The notification which tells that the project isn't trusted, once per open, and again when a load which the user
    // started from a notification finds it untrusted, as one whose trust was revoked since
    private final AtomicBoolean toldNotTrusted = new AtomicBoolean();
    // The notification whose action loads the servers: the one which tells that the project isn't trusted, or that the
    // last load failed
    private volatile @Nullable Notification loadNotification;
    // The problem of each folder which was told, by its path in .lsp4ij, as lsp/foo; on the event dispatch thread
    private final Map<String, ToldProblem> toldProblems = new HashMap<>();
    // The folders whose id the folder of another one has, which were told, with that id; on the event dispatch thread
    private final Set<String> toldDuplicates = new HashSet<>();
    // Runs at each step of a load which a test makes fail, or stops at: LOAD_STEP, SCAN_STEP, the path of a folder in
    // .lsp4ij with READ_STEP, as lsp/foo/read, before it is read, that path, as lsp/foo, before it is registered, and
    // that path with DUPLICATE_STEP
    private volatile @Nullable Consumer<String> testHook;

    public ProjectServersLoader(@NotNull Project project) {
        this.project = project;
    }

    public static @NotNull ProjectServersLoader getInstance(@NotNull Project project) {
        return project.getService(ProjectServersLoader.class);
    }

    /**
     * Returns the folder {@code .lsp4ij} of the given project, which may not exist, or null if the project can share
     * no language server nor debug adapter: the default project, one of LightEdit, one without a base, and one whose
     * base is the user's home, whose {@code .lsp4ij} has the language servers and the debug adapters which the
     * installers of LSP4IJ install (G8 of #2588).
     *
     * @param project the project.
     * @return the folder {@code .lsp4ij} of the project, or null.
     */
    public static @Nullable Path getFolder(@NotNull Project project) {
        if (project.isDefault() || LightEdit.owns(project)) {
            return null;
        }
        String basePath = project.getBasePath();
        if (basePath == null) {
            return null;
        }
        if (FileUtil.pathsEqual(basePath, SystemProperties.getUserHome())) {
            LOGGER.info("The project '{}' is the user's home, whose {} has the language servers and the debug adapters "
                    + "which LSP4IJ installs: it shares none", project.getName(), FOLDER_NAME);
            return null;
        }
        return Path.of(basePath, FOLDER_NAME);
    }

    /**
     * Returns what the current load of the language servers and the debug adapters of the project did, once it is done:
     * that of the project as it opened, until the user trusts the project from its notification, whose load is then the
     * current one. A test waits for it, and so may a reader which needs them.
     *
     * @return the current load, as a copy, which a caller can't complete: once the project is closed, or the load is
     * cancelled, it completes exceptionally, with a {@link CompletionException} whose cause is a
     * {@link CancellationException}, as a copy of a cancelled future does, and so it does with the error of a load
     * which failed. For a project which can share none ({@link #getFolder} is null), as the default project, whose
     * activities don't run, it is NONE, also before a load.
     */
    public @NotNull CompletableFuture<LoadState> whenLoaded() {
        CompletableFuture<LoadState> future;
        int loadGeneration = -1;
        synchronized (lock) {
            if (!started && !disposed && getFolder(project) == null) {
                // Done, without a load, which may never run
                started = true;
                loadGeneration = nextGeneration();
            }
            future = loaded;
        }
        if (loadGeneration >= 0) {
            complete(loadGeneration, LoadState.NONE);
        }
        return future.copy();
    }

    /**
     * Loads the language servers and the debug adapters of the project, once, as it opens: off the event dispatch
     * thread, outside of a read action, as the folders are refreshed in the VFS first. They are read in a read action
     * which doesn't block a write, and registered on the event dispatch thread, once no modal dialog shows.
     */
    public void load() {
        int loadGeneration;
        synchronized (lock) {
            if (started || disposed) {
                return;
            }
            started = true;
            loadGeneration = nextGeneration();
        }
        load(loadGeneration, false);
    }

    /**
     * Loads the folder {@code .lsp4ij} of the project, unless the project closed, or another load started. A load
     * which fails before its read is submitted completes with its error, rather than never.
     *
     * @param afterTrust true for the load which the user started from a notification, as by trusting the project, which
     *                   expired that notification: one which finds the project untrusted tells it again, with the trust
     *                   dialog, as nothing else would load the servers before the project opens again.
     */
    private void load(int loadGeneration, boolean afterTrust) {
        try {
            runTestHook(LOAD_STEP);
            if (!isCurrent(loadGeneration) || project.isDisposed()) {
                // Closed, which ended the load, or another load started
                return;
            }
            Path folder = getFolder(project);
            if (folder == null || !Files.isDirectory(folder)) {
                complete(loadGeneration, LoadState.NONE);
                return;
            }
            // The language servers and the debug adapters of the IDE first, which those of the project may shadow
            LanguageServersRegistry.getInstance();
            DebugAdapterManager.getInstance();
            if (!TrustedProjects.isProjectTrusted(project)) {
                complete(loadGeneration, LoadState.NOT_TRUSTED);
                // Once the state is NOT_TRUSTED, which the action of the notification loads from
                notifyNotTrusted(folder, afterTrust);
                return;
            }
            VirtualFile root = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folder);
            if (root == null || !root.isDirectory()) {
                // As a folder deleted, or replaced by a file, since it was checked on disk
                LOGGER.warn("The VFS has no directory '{}' of the project '{}', which the disk had: none of its servers "
                        + "load", folder, project.getName());
                complete(loadGeneration, LoadState.NONE);
                return;
            }
            // Its files are loaded in the VFS, so that a later change of one of them, as a pull, sends an event of the
            // VFS
            VfsUtil.markDirtyAndRefresh(false, true, true, root);
            ReadAction.nonBlocking(() -> scan(root))
                    .expireWith(this)
                    .finishOnUiThread(ModalityState.nonModal(), scan -> register(loadGeneration, scan, afterTrust))
                    .submit(AppExecutorUtil.getAppExecutorService())
                    .onError(error -> failed(loadGeneration, error));
        } catch (Throwable e) {
            failed(loadGeneration, e);
            if (isCancellation(e)) {
                throw e;
            }
        }
    }

    /**
     * Loads the language servers and the debug adapters of the project, which the user just trusted from its
     * notification, if the load as it opened found it untrusted, or tries again a load which failed: the notification
     * whose action started it expires.
     */
    private void loadTrusted() {
        var notification = loadNotification;
        if (notification != null) {
            notification.expire();
        }
        int loadGeneration;
        synchronized (lock) {
            if (disposed || state != LoadState.NOT_TRUSTED && !failed) {
                // Loaded already, or loading
                return;
            }
            loadGeneration = nextGeneration();
        }
        try {
            // The folders are refreshed in the VFS first, which a synchronous refresh does outside of a read action, and
            // better not on the event dispatch thread, where the trust dialog closed
            ApplicationManager.getApplication().executeOnPooledThread(() -> load(loadGeneration, true));
        } catch (RuntimeException e) {
            failed(loadGeneration, e);
            if (isCancellation(e)) {
                throw e;
            }
        }
    }

    /**
     * Starts the next load, under the lock: the current one is then a new one, unless the last one isn't done, whose
     * readers wait for the next one.
     *
     * @return the generation of the next load.
     */
    private int nextGeneration() {
        generation++;
        state = null;
        failed = false;
        if (loaded.isDone()) {
            loaded = new CompletableFuture<>();
        }
        return generation;
    }

    private boolean isCurrent(int loadGeneration) {
        synchronized (lock) {
            return loadGeneration == generation && !disposed;
        }
    }

    private void complete(int loadGeneration, @NotNull LoadState newState) {
        CompletableFuture<LoadState> future;
        synchronized (lock) {
            if (loadGeneration != generation || disposed) {
                return;
            }
            state = newState;
            future = loaded;
        }
        // Outside of the lock, as the future runs what waits for it
        future.complete(newState);
    }

    private void completeExceptionally(int loadGeneration, @NotNull Throwable error) {
        CompletableFuture<LoadState> future;
        synchronized (lock) {
            if (loadGeneration != generation || disposed) {
                return;
            }
            future = loaded;
        }
        future.completeExceptionally(error);
    }

    /**
     * Ends the given load, which failed with the given error, unless it is no longer the current one, as once the
     * project closed: the error is logged as one, and a cancellation as information, unless the project closed. A
     * cancellation ends it with a {@link CancellationException}, as {@link #whenLoaded()} says. A notification, which
     * stays until the user closes it, tells why it failed, with an action which tries again: the load as the project
     * opens, as the one which the user started from a notification, as by trusting the project, which expired it, is
     * the only one before the project opens again.
     */
    private void failed(int loadGeneration, @NotNull Throwable error) {
        CompletableFuture<LoadState> future;
        synchronized (lock) {
            if (loadGeneration != generation || disposed) {
                return;
            }
            failed = true;
            future = loaded;
        }
        boolean cancelled = isCancellation(error);
        if (!project.isDisposed()) {
            if (cancelled) {
                // Without its stack: the logger refuses a cancellation
                LOGGER.info("The load of the language servers and the debug adapters of {} of the project '{}' was "
                        + "cancelled: {}", FOLDER_NAME, project.getName(), error.toString());
            } else {
                LOGGER.error("Couldn't load the language servers and the debug adapters of {} of the project '{}'",
                        FOLDER_NAME, project.getName(), error);
            }
        }
        future.completeExceptionally(cancelled ? asCancellation(error) : error);
        notifyLoadFailed(error);
    }

    /**
     * Returns true if the given error cancels what threw it, as a {@link CancellationException}, which a
     * {@code ProcessCanceledException} is, or another {@link ControlFlowException}, which must be rethrown.
     */
    static boolean isCancellation(@NotNull Throwable error) {
        return error instanceof CancellationException || error instanceof ControlFlowException;
    }

    private static @NotNull CancellationException asCancellation(@NotNull Throwable error) {
        if (error instanceof CancellationException cancellation) {
            return cancellation;
        }
        var cancellation = new CancellationException(reasonOf(error));
        cancellation.initCause(error);
        return cancellation;
    }

    /**
     * Reads the folders of {@code .lsp4ij}, in a read action.
     */
    private @NotNull Scan scan(@NotNull VirtualFile root) {
        runTestHook(SCAN_STEP);
        if (!root.isValid()) {
            return new Scan(List.of(), List.of(), List.of());
        }
        List<Problem> problems = new ArrayList<>();
        var languageServerReader = new LanguageServerFolderReader();
        // Each folder is read once, and its model made from that reading, which is its revision: a change in between
        // would be in the one and not in the other
        var languageServers = scan(root, LANGUAGE_SERVERS_FOLDER, folder -> {
                    var content = LanguageServerFolderContent.read(folder);
                    List<String> templateProblems = new ArrayList<>();
                    return new Read<>(languageServerReader.read(folder, content, templateProblems::add),
                            FolderRevision.of(content), templateProblems);
                }, ProjectServersLoader::isOfALanguageServer, ProjectLanguageServerModel::id,
                LanguageServerFolderReader::folderId, ProjectLanguageServerModel::withId, problems);
        var debugAdapterReader = new DebugAdapterFolderReader();
        var debugAdapters = scan(root, DEBUG_ADAPTERS_FOLDER, folder -> {
                    var content = DebugAdapterFolderContent.read(folder);
                    List<String> templateProblems = new ArrayList<>();
                    return new Read<>(debugAdapterReader.read(folder, content, templateProblems::add),
                            FolderRevision.of(content), templateProblems);
                }, ProjectServersLoader::isOfADebugAdapter, ProjectDebugAdapterModel::id,
                DebugAdapterFolderReader::folderId, ProjectDebugAdapterModel::withId, problems);
        return new Scan(languageServers, debugAdapters, problems);
    }

    /**
     * Reads the folders of the given kind of {@code .lsp4ij}, in the order of their names ({@link #FOLDER_NAME_ORDER}).
     * Of two folders with the same id, one whose id is the one which its name gives keeps it, as one which a
     * notification wrote it to, and otherwise the first one: the other one takes the id of its own name once every
     * folder which can keep its id has it, or, if another folder has that one, isn't loaded. A folder of the kind named
     * in another case, as {@code LSP}, isn't read, and is told, as is a folder which has files of a server, but no
     * {@code template.json}.
     *
     * @param root        the folder {@code .lsp4ij}.
     * @param kind        {@code lsp} or {@code dap}.
     * @param reader      reads a folder.
     * @param isOfAFolder true for the name of a file or a folder which the folder of a server of the kind has, in any
     *                    case.
     * @param idOf        the id of what a folder stores.
     * @param idOfFolder  the id of a folder of the given name which has none.
     * @param withId      what a folder stores, with another id.
     * @param problems    where the problems of the folders are added, as those which can't be loaded.
     * @return the folders which load, in the order of their names.
     */
    private <M> @NotNull List<ReadFolder<M>> scan(@NotNull VirtualFile root,
                                                  @NotNull String kind,
                                                  @NotNull FolderReader<M> reader,
                                                  @NotNull Predicate<String> isOfAFolder,
                                                  @NotNull Function<M, String> idOf,
                                                  @NotNull Function<String, String> idOfFolder,
                                                  @NotNull BiFunction<M, String, M> withId,
                                                  @NotNull List<Problem> problems) {
        for (VirtualFile child : root.getChildren()) {
            if (child.isDirectory() && !kind.equals(child.getName()) && kind.equalsIgnoreCase(child.getName())) {
                // Not read, also where the file system ignores the case, so that every clone loads the same folders
                problems.add(Problem.kindInAnotherCase(child.getName(), child.toNioPath(), kind));
            }
        }
        VirtualFile kindFolder = LanguageServerFolderContent.child(root, kind);
        if (kindFolder == null || !kindFolder.isDirectory()) {
            return List.of();
        }
        Map<VirtualFile, Read<M>> read = new LinkedHashMap<>();
        for (VirtualFile folder : candidates(kindFolder, kind, isOfAFolder, problems)) {
            ProgressManager.checkCanceled();
            Read<M> folderRead = read(kind, folder, reader, problems);
            if (folderRead != null) {
                read.put(folder, folderRead);
            }
        }
        // The folder which has each id, by its name
        Map<String, String> folderOfId = new HashMap<>();
        Map<VirtualFile, ReadFolder<M>> loaded = new HashMap<>();
        // Those whose id is the one of their name first, whatever their names: a copy of one, as one whose id was
        // written, and copied again under a name which comes first, is then the one which takes the id of its name
        read.forEach((folder, folderRead) -> {
            String id = idOf.apply(folderRead.model());
            if (id.equals(idOfFolder.apply(folder.getName())) && folderOfId.putIfAbsent(id, folder.getName()) == null) {
                loaded.put(folder, new ReadFolder<>(folder.getName(), folder.toNioPath(), folderRead.model(),
                        folderRead.revision(), null, null, folderRead.templateProblems()));
            }
        });
        // Then the first of the others with each id keeps it, before any copy takes the id of its name, which may be
        // the id which another folder has, as one which was renamed once its id was written: that folder keeps it
        Map<VirtualFile, Read<M>> copies = new LinkedHashMap<>();
        read.forEach((folder, folderRead) -> {
            if (loaded.containsKey(folder)) {
                return;
            }
            String id = idOf.apply(folderRead.model());
            if (folderOfId.putIfAbsent(id, folder.getName()) == null) {
                loaded.put(folder, new ReadFolder<>(folder.getName(), folder.toNioPath(), folderRead.model(),
                        folderRead.revision(), null, null, folderRead.templateProblems()));
            } else {
                copies.put(folder, folderRead);
            }
        });
        copies.forEach((folder, folderRead) -> {
            String name = folder.getName();
            String key = kind + "/" + name;
            M model = folderRead.model();
            String id = idOf.apply(model);
            String keptBy = folderOfId.get(id);
            // A copy of the folder which has the id, as a copy made by hand: it takes the id of its name, which every
            // clone of the project gives it, until it is written
            String ownId = idOfFolder.apply(name);
            String ownIdKeptBy = folderOfId.get(ownId);
            if (ownIdKeptBy != null) {
                LOGGER.warn("The folder '{}' of {} has the id '{}' of the folder '{}', and the folder '{}' has the id of "
                        + "its name: it isn't loaded", key, FOLDER_NAME, id, keptBy, ownIdKeptBy);
                problems.add(Problem.idTaken(key, folder.toNioPath(), kind + "/" + keptBy, kind + "/" + ownIdKeptBy));
                return;
            }
            LOGGER.warn("The folder '{}' of {} has the id '{}' of the folder '{}': it loads with the id '{}' of its "
                    + "name", key, FOLDER_NAME, id, keptBy, ownId);
            // The revision of the folder as it is, without the id: a write of the id is made against it
            loaded.put(folder, new ReadFolder<>(name, folder.toNioPath(), withId.apply(model, ownId),
                    folderRead.revision(), id, keptBy, folderRead.templateProblems()));
            // As the copy has it now: another copy whose name gives the same id, as one which differs from it only in
            // its Unicode form, can't take it too
            folderOfId.put(ownId, name);
        });
        return read.keySet().stream()
                .map(loaded::get)
                .filter(Objects::nonNull)
                .toList();
    }

    /**
     * Reads the given folder, or adds why it can't be read to the given problems.
     *
     * @return what the folder stores, with the revision it was read from, or null if it can't be read.
     */
    private <M> @Nullable Read<M> read(@NotNull String kind,
                                       @NotNull VirtualFile folder,
                                       @NotNull FolderReader<M> reader,
                                       @NotNull List<Problem> problems) {
        String key = kind + "/" + folder.getName();
        Path path = folder.toNioPath();
        try {
            runTestHook(key + READ_STEP);
            return reader.read(folder);
        } catch (NewerLsp4ijNeededException e) {
            problems.add(Problem.newerLsp4ijNeeded(key, path, reasonOf(e)));
        } catch (InvalidJsonFileException e) {
            problems.add(Problem.unreadable(key, path, e.getFile(), e.getReason()));
        } catch (IOException e) {
            if (e.getCause() != null) {
                // As the error of a deserializer, which the template managers wrap: its stack is kept
                LOGGER.warn("Couldn't read the folder '{}' of {} of the project", key, FOLDER_NAME, e);
            }
            problems.add(Problem.unreadable(key, path, null, reasonOf(e)));
        } catch (RuntimeException e) {
            if (isCancellation(e)) {
                throw e;
            }
            if (e instanceof JsonParseException) {
                // What Gson can't read in the files of the folder, not a bug
                LOGGER.warn("Couldn't read the folder '{}' of {} of the project", key, FOLDER_NAME, e);
                problems.add(Problem.unreadable(key, path, null, reasonOf(e)));
            } else {
                // The template managers give a value which isn't the one of a template as an IOException, so any other
                // error is a bug of LSP4IJ, which the user is told without the files of the folder being blamed
                LOGGER.error("Couldn't read the folder '{}' of {} of the project", key, FOLDER_NAME, e);
                problems.add(Problem.failedByABug(key, path, reasonOf(e)));
            }
        }
        return null;
    }

    private static @NotNull String reasonOf(@NotNull Throwable error) {
        if (error instanceof JsonParseException json) {
            return LanguageServerFolderReader.reasonOf(json);
        }
        return Objects.requireNonNullElse(error.getMessage(), error.toString());
    }

    /**
     * Returns the folders of the given folder which have a {@code template.json}, of that exact name, in the order of
     * their names ({@link #FOLDER_NAME_ORDER}): the others aren't servers. Of those, one which has a file named as
     * {@code template.json} in another case, or files or a folder of a server of the kind, is added to the given
     * problems, as the user meant it as a server, and so is one whose files can't be listed, as it may be one; one which
     * has nothing of a server, as notes, is only logged.
     *
     * @param isOfAFolder true for the name of a file or a folder which the folder of a server of the kind has, in any
     *                    case.
     */
    private static @NotNull List<VirtualFile> candidates(@NotNull VirtualFile kindFolder,
                                                         @NotNull String kind,
                                                         @NotNull Predicate<String> isOfAFolder,
                                                         @NotNull List<Problem> problems) {
        List<VirtualFile> candidates = new ArrayList<>();
        Arrays.stream(kindFolder.getChildren())
                .filter(VirtualFile::isDirectory)
                .sorted(Comparator.comparing(VirtualFile::getName, FOLDER_NAME_ORDER))
                .forEach(folder -> {
                    var template = LanguageServerFolderContent.child(folder, TEMPLATE_FILE_NAME);
                    if (template != null && !template.isDirectory()) {
                        candidates.add(folder);
                        return;
                    }
                    String key = kind + "/" + folder.getName();
                    VirtualFile[] children = folder.getChildren();
                    // The VFS gives no files for a folder which can't be read, as for an empty one
                    String unlisted = children.length == 0 ? whyNotListed(folder.toNioPath()) : null;
                    if (unlisted != null) {
                        problems.add(Problem.unreadable(key, folder.toNioPath(), null, unlisted));
                        return;
                    }
                    var inAnotherCase = Arrays.stream(children)
                            .filter(child -> !child.isDirectory() && TEMPLATE_FILE_NAME.equalsIgnoreCase(child.getName()))
                            .findFirst();
                    if (inAnotherCase.isPresent()) {
                        problems.add(Problem.templateInAnotherCase(key, folder.toNioPath(),
                                inAnotherCase.get().getName()));
                    } else if (Arrays.stream(children).map(VirtualFile::getName).anyMatch(isOfAFolder)) {
                        problems.add(Problem.withoutTemplate(key, folder.toNioPath()));
                    } else {
                        LOGGER.info("The folder '{}' has no {}: it is no server", folder.getPath(), TEMPLATE_FILE_NAME);
                    }
                });
        return candidates;
    }

    /**
     * Returns why the files of the given folder can't be listed, or null if they can.
     */
    private static @Nullable String whyNotListed(@NotNull Path folder) {
        try (Stream<Path> ignored = Files.list(folder)) {
            return null;
        } catch (IOException | UncheckedIOException e) {
            return FolderWriteFailure.describe(e);
        }
    }

    /**
     * Returns true if a file or a folder of the given name, in any case, is one of the folder of a language server: one
     * of its JSON files, or {@code base}.
     */
    private static boolean isOfALanguageServer(@NotNull String name) {
        return LanguageServerFolderContent.BASE_FOLDER.equalsIgnoreCase(name)
                || LanguageServerFolderContent.FILE_NAMES.stream().anyMatch(name::equalsIgnoreCase);
    }

    /**
     * Returns true if a file or a folder of the given name, in any case, is one of the folder of a debug adapter: its
     * {@code template.json}, its {@code installer.json}, a debug configuration, or {@code base}.
     */
    private static boolean isOfADebugAdapter(@NotNull String name) {
        return LanguageServerFolderContent.BASE_FOLDER.equalsIgnoreCase(name)
                || TEMPLATE_FILE_NAME.equalsIgnoreCase(name)
                || INSTALLER_FILE_NAME.equalsIgnoreCase(name)
                || DebugAdapterFolderContent.configurationMode(name.toLowerCase(Locale.ROOT)) != null;
    }

    /**
     * Returns the number of folders of the given kind of the given folder {@code .lsp4ij} which have a
     * {@code template.json}, of those exact names, as the scan finds them, without the VFS, as the folders of a project
     * which isn't trusted aren't loaded: a folder whose files can't be listed counts, as it may be one.
     *
     * @param kind {@code lsp} or {@code dap}.
     * @return the number of folders, or none if they couldn't be listed.
     */
    private static @NotNull OptionalInt countCandidates(@NotNull Path root, @NotNull String kind) {
        try {
            Path kindFolder = childOf(root, kind);
            if (kindFolder == null || !Files.isDirectory(kindFolder)) {
                return OptionalInt.of(0);
            }
            try (Stream<Path> children = Files.list(kindFolder)) {
                Map<Boolean, List<Path>> folders = children
                        .filter(Files::isDirectory)
                        .collect(Collectors.partitioningBy(ProjectServersLoader::hasTemplate));
                folders.get(false).forEach(folder -> LOGGER.info("The folder '{}' has no {}: it is no server", folder,
                        TEMPLATE_FILE_NAME));
                return OptionalInt.of(folders.get(true).size());
            }
        } catch (IOException | UncheckedIOException e) {
            LOGGER.warn("Couldn't list the folders of {}", root.resolve(kind), e);
            return OptionalInt.empty();
        }
    }

    /**
     * Returns the child of the given name, that exact name, as the VFS finds it, also where the file system ignores the
     * case, or null.
     */
    private static @Nullable Path childOf(@NotNull Path folder, @NotNull String name) throws IOException {
        try (Stream<Path> children = Files.list(folder)) {
            return children.filter(child -> name.equals(String.valueOf(child.getFileName())))
                    .findFirst()
                    .orElse(null);
        }
    }

    /**
     * Returns true if the given folder has a {@code template.json} of that exact name, as the VFS finds it, also where
     * the file system ignores the case, or if its files can't be listed, as it may have one.
     */
    private static boolean hasTemplate(@NotNull Path folder) {
        try {
            Path template = childOf(folder, TEMPLATE_FILE_NAME);
            return template != null && Files.isRegularFile(template);
        } catch (IOException | UncheckedIOException e) {
            LOGGER.warn("Couldn't list the files of '{}': it counts as a server", folder, e);
            return true;
        }
    }

    /**
     * Registers what the given scan read, on the event dispatch thread, unless another load started since, or the
     * project is no longer trusted, and tells what it couldn't load. A folder whose registration fails is told as one
     * which can't be read, and the others load all the same; the load completes in any case, as one which failed if an
     * error ends it.
     *
     * @param afterTrust true for the load which the user started from a notification, which tells it again if the
     *                   project is no longer trusted.
     */
    private void register(int loadGeneration, @NotNull Scan scan, boolean afterTrust) {
        ThreadingAssertions.assertEventDispatchThread();
        if (!isCurrent(loadGeneration) || project.isDisposed()) {
            return;
        }
        if (!TrustedProjects.isProjectTrusted(project)) {
            // No longer trusted since the load began: nothing of it starts
            LOGGER.info("The project '{}' is no longer trusted: the servers of {} which it read aren't registered",
                    project.getName(), FOLDER_NAME);
            complete(loadGeneration, LoadState.NOT_TRUSTED);
            Path folder = afterTrust ? getFolder(project) : null;
            if (folder != null) {
                // A load which the user started from a notification expired it: it is told again, as nothing else
                // would load them before the project opens again. As the project opens, the user who just revoked the
                // trust which it opened with isn't told. The folders are counted off the event dispatch thread
                ApplicationManager.getApplication().executeOnPooledThread(() -> notifyNotTrusted(folder, true));
            }
            return;
        }
        List<Problem> problems = new ArrayList<>(scan.problems());
        try {
            var servers = ProjectLanguageServers.getInstance(project);
            // Their languages are updated once, as they are registered together, before the listeners of each are told
            servers.registerTogether(() -> {
                for (var folder : scan.languageServers()) {
                    register(LANGUAGE_SERVERS_FOLDER, folder, problems,
                            () -> servers.register(folder.model(), folder.path(), folder.revision()),
                            definition -> notifyDuplicate(LANGUAGE_SERVERS_FOLDER, folder,
                                    definition.getDisplayName(),
                                    LanguageServerBundle.message("language.server.project.duplicate.id",
                                            StringUtil.escapeXmlEntities(folder.name()),
                                            StringUtil.escapeXmlEntities(Objects.requireNonNull(folder.keptBy())),
                                            StringUtil.escapeXmlEntities(definition.getDisplayName())),
                                    LanguageServerBundle.message("language.server.project.duplicate.id.write"),
                                    () -> outcomeOf(servers.writeId(definition)),
                                    LanguageServerBundle.message("language.server.project.duplicate.id.unregistered",
                                            StringUtil.escapeXmlEntities(definition.getDisplayName()))));
                }
            });
            var adapters = ProjectDebugAdapters.getInstance(project);
            for (var folder : scan.debugAdapters()) {
                register(DEBUG_ADAPTERS_FOLDER, folder, problems,
                        () -> adapters.register(folder.model(), folder.path(), folder.revision()),
                        definition -> notifyDuplicate(DEBUG_ADAPTERS_FOLDER, folder, definition.getDisplayName(),
                                DAPBundle.message("dap.project.duplicate.id",
                                        StringUtil.escapeXmlEntities(folder.name()),
                                        StringUtil.escapeXmlEntities(Objects.requireNonNull(folder.keptBy())),
                                        StringUtil.escapeXmlEntities(definition.getDisplayName())),
                                DAPBundle.message("dap.project.duplicate.id.write"),
                                () -> outcomeOf(adapters.writeId(definition)),
                                DAPBundle.message("dap.project.duplicate.id.unregistered",
                                        StringUtil.escapeXmlEntities(definition.getDisplayName()))));
            }
            tellProblems(problems);
        } catch (Throwable e) {
            // Rather than a load which never ends, or one which the user can't try again
            failed(loadGeneration, e);
            if (isCancellation(e)) {
                throw e;
            }
            return;
        }
        complete(loadGeneration, LoadState.LOADED);
    }

    /**
     * Registers the given folder with the given registration, or adds why it failed to the given problems, and tells,
     * if it was registered with the id of its name, that another folder has its id. A failure of that notification is
     * logged: the folder loaded. The values of its {@code template.json} which LSP4IJ reads otherwise than they are
     * written, if any, are added to the problems, once it is registered.
     *
     * @param registration registers the folder, and returns what it registered, or null if nothing was, as the project
     *                     has a server of its id.
     */
    private <D> void register(@NotNull String kind,
                              @NotNull ReadFolder<?> folder,
                              @NotNull List<Problem> problems,
                              @NotNull Supplier<@Nullable D> registration,
                              @NotNull Consumer<@NotNull D> notifyDuplicate) {
        String key = kind + "/" + folder.name();
        D registered;
        try {
            runTestHook(key);
            registered = registration.get();
        } catch (RuntimeException e) {
            if (isCancellation(e)) {
                throw e;
            }
            LOGGER.error("Couldn't register the folder '{}' of {} of the project '{}'", key, FOLDER_NAME,
                    project.getName(), e);
            problems.add(Problem.unreadable(key, folder.path(), null, reasonOf(e)));
            return;
        }
        if (registered == null) {
            return;
        }
        if (!folder.templateProblems().isEmpty()) {
            problems.add(Problem.ofTheTemplate(key, folder.path(), folder.templateProblems()));
        }
        if (folder.sharedId() == null) {
            return;
        }
        try {
            runTestHook(key + DUPLICATE_STEP);
            notifyDuplicate.accept(registered);
        } catch (RuntimeException e) {
            if (isCancellation(e)) {
                throw e;
            }
            LOGGER.error("Couldn't tell that the folder '{}' of {} of the project '{}' loaded with the id of its name",
                    key, FOLDER_NAME, project.getName(), e);
        }
    }

    private void runTestHook(@NotNull String step) {
        var hook = testHook;
        if (hook != null) {
            hook.accept(step);
        }
    }

    /**
     * Sets what runs at each step of a load, which a test makes fail, or stops at: {@link #LOAD_STEP}, the path of each
     * folder in {@code .lsp4ij}, as {@code lsp/foo}, before it is registered, and that path with
     * {@link #DUPLICATE_STEP} before the notification that it loaded with the id of its name.
     *
     * @param testHook the hook, or null for none.
     */
    @TestOnly
    void setTestHook(@Nullable Consumer<String> testHook) {
        this.testHook = testHook;
    }

    /**
     * Tells that the language servers and the debug adapters of the given folder {@code .lsp4ij} aren't started, as
     * the project isn't trusted, if it has any, or may have, as a folder {@code lsp} or {@code dap} whose files can't be
     * listed, which is told without a count, with the trust dialog of the IDE: once per open, and again for a load
     * which the user started from a notification, which expired it, and which found the project untrusted, as before
     * or after it read the folders. It stays until the user closes it, as its action is the only one which loads them
     * before the project opens again.
     *
     * @param again true to tell it again, for a load which the user started from a notification.
     */
    private void notifyNotTrusted(@NotNull Path folder, boolean again) {
        if (project.isDisposed()) {
            return;
        }
        // Those of a kind which couldn't be listed, which the count logged, may be some: they are told without a count,
        // as the action of the notification is the only one which would load them before the project opens again
        OptionalInt languageServers = countCandidates(folder, LANGUAGE_SERVERS_FOLDER);
        OptionalInt debugAdapters = countCandidates(folder, DEBUG_ADAPTERS_FOLDER);
        LOGGER.info("The project '{}' isn't trusted: {} language servers and {} debug adapters of {} aren't loaded",
                project.getName(), countText(languageServers), countText(debugAdapters), FOLDER_NAME);
        boolean hasLanguageServers = languageServers.orElse(1) > 0;
        boolean hasDebugAdapters = debugAdapters.orElse(1) > 0;
        if (!(hasLanguageServers || hasDebugAdapters) || !(toldNotTrusted.compareAndSet(false, true) || again)) {
            return;
        }
        boolean counted = (languageServers.isPresent() || !hasLanguageServers)
                && (debugAdapters.isPresent() || !hasDebugAdapters);
        String title;
        String message;
        if (!hasDebugAdapters) {
            title = LanguageServerBundle.message("language.server.project.not.trusted.title.lsp");
            message = counted
                    ? LanguageServerBundle.message("language.server.project.not.trusted.lsp", languageServers.getAsInt())
                    : LanguageServerBundle.message("language.server.project.not.trusted.lsp.uncounted");
        } else if (!hasLanguageServers) {
            title = LanguageServerBundle.message("language.server.project.not.trusted.title.dap");
            message = counted
                    ? LanguageServerBundle.message("language.server.project.not.trusted.dap", debugAdapters.getAsInt())
                    : LanguageServerBundle.message("language.server.project.not.trusted.dap.uncounted");
        } else {
            title = LanguageServerBundle.message("language.server.project.not.trusted.title.both");
            message = counted
                    ? LanguageServerBundle.message("language.server.project.not.trusted.both", languageServers.getAsInt(),
                    debugAdapters.getAsInt())
                    : LanguageServerBundle.message("language.server.project.not.trusted.both.uncounted");
        }
        var notification = new Notification(LSPNotificationConstants.LSP4IJ_PROJECT_NOT_TRUSTED_NOTIFICATIONS_ID, title,
                message, NotificationType.WARNING);
        notification.addAction(NotificationAction.createSimple(
                LanguageServerBundle.message("language.server.project.not.trusted.trust"), this::showTrustDialog));
        notification.addAction(NotificationAction.createSimple(
                LanguageServerBundle.message("language.server.project.not.trusted.settings"),
                () -> showSettings(hasLanguageServers)));
        notifyLoad(notification);
    }

    /**
     * Returns the given count of servers as a text for the log, {@code an unknown number of} if it isn't known.
     */
    private static @NotNull String countText(@NotNull OptionalInt count) {
        return count.isPresent() ? String.valueOf(count.getAsInt()) : "an unknown number of";
    }

    /**
     * Tells that a load failed with the given error, with an action which tries again: the load as the project opened,
     * or one which the user started from a notification, as by trusting the project. It stays until the user closes it,
     * as the one which tells that the project isn't trusted, which it replaces.
     */
    private void notifyLoadFailed(@NotNull Throwable error) {
        if (project.isDisposed()) {
            return;
        }
        var notification = new Notification(LSPNotificationConstants.LSP4IJ_PROJECT_NOT_TRUSTED_NOTIFICATIONS_ID,
                FOLDER_NAME, LanguageServerBundle.message("language.server.project.load.failed",
                StringUtil.escapeXmlEntities(reasonOf(error))), NotificationType.ERROR);
        notification.addAction(NotificationAction.createSimple(
                LanguageServerBundle.message("language.server.project.load.failed.retry"), this::loadTrusted));
        notifyLoad(notification);
    }

    /**
     * Shows the given notification, whose action loads the servers, in place of the one before it.
     */
    private void notifyLoad(@NotNull Notification notification) {
        var previous = loadNotification;
        if (previous != null) {
            previous.expire();
        }
        loadNotification = notification;
        notification.notify(project);
    }

    /**
     * Shows the settings of the language servers, or those of the debug adapters.
     */
    private void showSettings(boolean languageServers) {
        if (project.isDisposed()) {
            return;
        }
        if (languageServers) {
            ShowSettingsUtil.getInstance().showSettingsDialog(project, LanguageServerListConfigurable.class);
        } else {
            ShowSettingsUtil.getInstance().showSettingsDialog(project, DebugAdapterServerListConfigurable.class);
        }
    }

    /**
     * Shows the dialog of the IDE which trusts the project, as the banner of the editor of a project which isn't trusted
     * does, and loads the language servers and the debug adapters of the project once the user trusted it there. The
     * dialog is modal: the action returns once the user answered it, and the IDE has stored the answer. A project which
     * the user trusted in another way since it opened, as in that banner, loads them at once, without the dialog, whose
     * action would tell the listeners of the trust again.
     */
    private void showTrustDialog() {
        if (project.isDisposed()) {
            return;
        }
        if (TrustedProjects.isProjectTrusted(project)) {
            loadTrusted();
            return;
        }
        var action = ActionManager.getInstance().getAction(SHOW_TRUST_PROJECT_DIALOG_ACTION_ID);
        if (action == null) {
            LOGGER.warn("The action '{}' of the IDE, which trusts a project, isn't there", SHOW_TRUST_PROJECT_DIALOG_ACTION_ID);
            new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                    LanguageServerBundle.message("language.server.project.not.trusted.trust"),
                    LanguageServerBundle.message("language.server.project.not.trusted.no.dialog"),
                    NotificationType.WARNING).notify(project);
            return;
        }
        var event = AnActionEvent.createEvent(action, SimpleDataContext.getProjectContext(project), null,
                ActionPlaces.NOTIFICATION, ActionUiKind.NONE, null);
        ActionUtil.performAction(action, event);
        if (!project.isDisposed() && TrustedProjects.isProjectTrusted(project)) {
            loadTrusted();
        }
    }

    /**
     * Tells, once, that the given folder loaded with the id of its name, as another folder has its id, with an action
     * which writes it to the folder. A write which fails tells why in a notification of its own, as for any write of
     * the folder in the background, and this one stays, for another try. Once the server is no longer loaded, as its
     * folder was removed, nothing is written, which a notification tells.
     *
     * @param kind             {@code lsp} or {@code dap}.
     * @param write            writes the id.
     * @param unregisteredText the text which tells that the server is no longer loaded, in HTML.
     */
    private void notifyDuplicate(@NotNull String kind,
                                 @NotNull ReadFolder<?> folder,
                                 @NotNull String title,
                                 @NotNull String message,
                                 @NotNull String writeText,
                                 @NotNull WriteAction write,
                                 @NotNull String unregisteredText) {
        if (!toldDuplicates.add(kind + "/" + folder.name() + "/" + folder.sharedId())) {
            return;
        }
        var notification = new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID, title, message,
                NotificationType.WARNING);
        notification.addAction(NotificationAction.createSimple(writeText, () -> {
            switch (write.write()) {
                case WRITTEN -> notification.expire();
                case UNREGISTERED -> {
                    notification.expire();
                    new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID, title, unregisteredText,
                            NotificationType.WARNING).notify(project);
                }
                case FAILED -> {
                    // The write told why
                }
            }
        }));
        notification.notify(project);
    }

    private static @NotNull WriteOutcome outcomeOf(@NotNull ProjectLanguageServers.WriteResult result) {
        return switch (result) {
            case WRITTEN, UNREGISTERED_AFTER_WRITE -> WriteOutcome.WRITTEN;
            case FAILED -> WriteOutcome.FAILED;
            case UNREGISTERED -> WriteOutcome.UNREGISTERED;
        };
    }

    private static @NotNull WriteOutcome outcomeOf(@NotNull ProjectDebugAdapters.WriteResult result) {
        return switch (result) {
            case WRITTEN, UNREGISTERED_AFTER_WRITE -> WriteOutcome.WRITTEN;
            case FAILED -> WriteOutcome.FAILED;
            case UNREGISTERED -> WriteOutcome.UNREGISTERED;
        };
    }

    /**
     * Tells each of the given problems of folders, unless it was told already, and expires the notification of a folder
     * which has no problem anymore, as it reads, or is gone: one notification per folder, an error for one which isn't
     * loaded, and a warning for one which loads with values of its template which LSP4IJ reads otherwise than they are
     * written, or which isn't a server of the name which LSP4IJ reads, as one which has a {@code Template.json}.
     */
    private void tellProblems(@NotNull List<Problem> problems) {
        Set<String> keys = new HashSet<>();
        for (var problem : problems) {
            keys.add(problem.key());
            var told = toldProblems.get(problem.key());
            if (told != null && told.text().equals(problem.text())) {
                continue;
            }
            if (told != null) {
                told.notification().expire();
            }
            // The text says whether it loads
            LOGGER.warn("{}/{} of the project '{}': {}", FOLDER_NAME, problem.key(), project.getName(),
                    StringUtil.unescapeXmlEntities(StringUtil.removeHtmlTags(problem.text())));
            var notification = new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                    FOLDER_NAME + "/" + problem.key(), problem.text(), problem.type());
            notification.addAction(NotificationAction.createSimple(
                    LanguageServerBundle.message(problem.isFile()
                            ? "language.server.project.folder.read.failed.open"
                            : "language.server.project.folder.read.failed.show"),
                    () -> navigate(problem.target())));
            toldProblems.put(problem.key(), new ToldProblem(problem.text(), notification));
            notification.notify(project);
        }
        toldProblems.entrySet().removeIf(told -> {
            if (keys.contains(told.getKey())) {
                return false;
            }
            told.getValue().notification().expire();
            return true;
        });
    }

    /**
     * Opens the given file in an editor, or selects the given folder in the Project view, or tells that it no longer
     * exists.
     */
    private void navigate(@NotNull Path path) {
        if (project.isDisposed()) {
            return;
        }
        // From the disk: the VFS may still have a file which was deleted since its last refresh
        VirtualFile file = Files.exists(path) ? LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path) : null;
        if (file != null && file.isValid()) {
            new OpenFileDescriptor(project, file).navigate(true);
            return;
        }
        new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID, FOLDER_NAME,
                LanguageServerBundle.message("language.server.project.folder.gone",
                        StringUtil.escapeXmlEntities(path.toString())), NotificationType.WARNING).notify(project);
    }

    @Override
    public void dispose() {
        CompletableFuture<LoadState> future;
        synchronized (lock) {
            disposed = true;
            future = loaded;
        }
        future.cancel(false);
    }

    /**
     * Reads the folder of a language server or of a debug adapter.
     */
    @FunctionalInterface
    private interface FolderReader<M> {
        @NotNull Read<M> read(@NotNull VirtualFile folder) throws IOException;
    }

    /**
     * What a folder stores, with the revision of the folder which it was read from.
     *
     * @param model            what the folder stores.
     * @param revision         the files of the folder which the model was made from.
     * @param templateProblems the values of its {@code template.json} which LSP4IJ reads otherwise than they are
     *                         written, as texts in HTML.
     */
    private record Read<M>(@NotNull M model, @NotNull FolderRevision revision, @NotNull List<String> templateProblems) {

        private Read {
            templateProblems = List.copyOf(templateProblems);
        }
    }

    /**
     * Writes the id with which a folder was loaded.
     */
    @FunctionalInterface
    private interface WriteAction {
        @NotNull WriteOutcome write();
    }

    /**
     * What a write of the id with which a folder was loaded did.
     */
    private enum WriteOutcome {
        /**
         * The id was written.
         */
        WRITTEN,
        /**
         * The id couldn't be written, which the write told.
         */
        FAILED,
        /**
         * The server is no longer loaded, as its folder was removed: nothing was written.
         */
        UNREGISTERED
    }

    /**
     * A folder of {@code .lsp4ij} which was read.
     *
     * @param name             the name of the folder.
     * @param path             the folder.
     * @param model            what the folder stores, with the id which it is registered with.
     * @param revision         the revision of the folder which the model was read from, with the id which the folder
     *                         has.
     * @param sharedId         the id which the folder has, which another one has too, and which it isn't registered
     *                         with, or null if it is registered with the id of its file.
     * @param keptBy           the name of the folder which keeps that id, or null.
     * @param templateProblems the values of its {@code template.json} which LSP4IJ reads otherwise than they are
     *                         written, as texts in HTML.
     */
    private record ReadFolder<M>(@NotNull String name,
                                 @NotNull Path path,
                                 @NotNull M model,
                                 @NotNull FolderRevision revision,
                                 @Nullable String sharedId,
                                 @Nullable String keptBy,
                                 @NotNull List<String> templateProblems) {
    }

    /**
     * A problem of a folder of {@code .lsp4ij}: one which isn't loaded, as one which couldn't be read, or one which loads
     * with values of its template which LSP4IJ reads otherwise than they are written.
     *
     * @param key    the path of the folder in {@code .lsp4ij}, as {@code lsp/foo}.
     * @param target what the notification opens: the file at fault, or the folder, which it selects, when that file
     *               isn't known.
     * @param isFile true if the target is the file at fault, and false if it is the folder.
     * @param text   the text of the notification, in HTML.
     * @param type   an error for a folder which isn't loaded, and a warning for one which the user may not have meant
     *               as a server, or one which loads.
     */
    private record Problem(@NotNull String key,
                           @NotNull Path target,
                           boolean isFile,
                           @NotNull String text,
                           @NotNull NotificationType type) {

        /**
         * Returns the problem of a folder which couldn't be read, because of the file of the given path in it, if
         * known.
         */
        static @NotNull Problem unreadable(@NotNull String key,
                                           @NotNull Path folder,
                                           @Nullable String file,
                                           @NotNull String reason) {
            if (file != null) {
                return new Problem(key, folder.resolve(file), true,
                        LanguageServerBundle.message("language.server.project.folder.read.failed",
                                StringUtil.escapeXmlEntities(FOLDER_NAME + "/" + key + "/" + file),
                                StringUtil.escapeXmlEntities(reason)), NotificationType.ERROR);
            }
            return new Problem(key, folder, false,
                    LanguageServerBundle.message("language.server.project.folder.unloadable",
                            StringUtil.escapeXmlEntities(FOLDER_NAME + "/" + key), StringUtil.escapeXmlEntities(reason)),
                    NotificationType.ERROR);
        }

        /**
         * Returns the problem of a folder which couldn't be read because of a bug of LSP4IJ, with the given error,
         * which says that its files aren't at fault.
         */
        static @NotNull Problem failedByABug(@NotNull String key, @NotNull Path folder, @NotNull String error) {
            return new Problem(key, folder, false,
                    LanguageServerBundle.message("language.server.project.folder.load.error",
                            StringUtil.escapeXmlEntities(FOLDER_NAME + "/" + key), StringUtil.escapeXmlEntities(error)),
                    NotificationType.ERROR);
        }

        /**
         * Returns the problem of a folder which needs a newer LSP4IJ, which would misread it, as the given refusal says.
         */
        static @NotNull Problem newerLsp4ijNeeded(@NotNull String key, @NotNull Path folder, @NotNull String refusal) {
            return new Problem(key, folder, false,
                    LanguageServerBundle.message("language.server.project.folder.newer.lsp4ij",
                            StringUtil.escapeXmlEntities(FOLDER_NAME + "/" + key),
                            StringUtil.escapeXmlEntities(refusal)), NotificationType.ERROR);
        }

        /**
         * Returns the problem of a folder which has the id of another one, as a copy of it, and can't take the id of its
         * name, which a third one has: the notification opens its {@code template.json}, which has the id.
         *
         * @param keptBy      the path in {@code .lsp4ij} of the folder which has its id.
         * @param ownIdKeptBy the path in {@code .lsp4ij} of the folder which has the id of its name.
         */
        static @NotNull Problem idTaken(@NotNull String key,
                                        @NotNull Path folder,
                                        @NotNull String keptBy,
                                        @NotNull String ownIdKeptBy) {
            return new Problem(key, folder.resolve(TEMPLATE_FILE_NAME), true,
                    LanguageServerBundle.message("language.server.project.folder.id.taken",
                            StringUtil.escapeXmlEntities(FOLDER_NAME + "/" + key),
                            StringUtil.escapeXmlEntities(FOLDER_NAME + "/" + keptBy),
                            StringUtil.escapeXmlEntities(FOLDER_NAME + "/" + ownIdKeptBy)), NotificationType.ERROR);
        }

        /**
         * Returns the problem of a folder which loads, with the given values of its {@code template.json}, which LSP4IJ
         * reads otherwise than they are written, as texts in HTML: the notification opens the file.
         */
        static @NotNull Problem ofTheTemplate(@NotNull String key,
                                              @NotNull Path folder,
                                              @NotNull List<String> problems) {
            return new Problem(key, folder.resolve(TEMPLATE_FILE_NAME), true,
                    LanguageServerBundle.message("language.server.project.folder.template.problems",
                            StringUtil.escapeXmlEntities(FOLDER_NAME + "/" + key + "/" + TEMPLATE_FILE_NAME),
                            String.join("<br>", problems)), NotificationType.WARNING);
        }

        /**
         * Returns the problem of the given folder of {@code .lsp4ij} whose name is that of the given kind in another
         * case, as {@code LSP}, whose folders aren't read.
         */
        static @NotNull Problem kindInAnotherCase(@NotNull String name, @NotNull Path folder, @NotNull String kind) {
            return new Problem(name, folder, false,
                    LanguageServerBundle.message("language.server.project.folder.kind.case",
                            StringUtil.escapeXmlEntities(FOLDER_NAME + "/" + name),
                            StringUtil.escapeXmlEntities(FOLDER_NAME + "/" + kind)), NotificationType.WARNING);
        }

        /**
         * Returns the problem of a folder which has no {@code template.json}, but a file of the given name, which is
         * that name in another case: the notification opens that file.
         */
        static @NotNull Problem templateInAnotherCase(@NotNull String key, @NotNull Path folder, @NotNull String file) {
            return new Problem(key, folder.resolve(file), true,
                    LanguageServerBundle.message("language.server.project.folder.template.case",
                            StringUtil.escapeXmlEntities(FOLDER_NAME + "/" + key),
                            StringUtil.escapeXmlEntities(file)), NotificationType.WARNING);
        }

        /**
         * Returns the problem of a folder which has files of a server, but no {@code template.json}.
         */
        static @NotNull Problem withoutTemplate(@NotNull String key, @NotNull Path folder) {
            return new Problem(key, folder, false,
                    LanguageServerBundle.message("language.server.project.folder.template.missing",
                            StringUtil.escapeXmlEntities(FOLDER_NAME + "/" + key)), NotificationType.WARNING);
        }
    }

    /**
     * What a scan of {@code .lsp4ij} read.
     */
    private record Scan(@NotNull List<ReadFolder<ProjectLanguageServerModel>> languageServers,
                        @NotNull List<ReadFolder<ProjectDebugAdapterModel>> debugAdapters,
                        @NotNull List<Problem> problems) {
    }

    /**
     * The problem of a folder which a notification told.
     */
    private record ToldProblem(@NotNull String text, @NotNull Notification notification) {
    }
}
