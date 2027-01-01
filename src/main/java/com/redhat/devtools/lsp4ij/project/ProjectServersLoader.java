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
import com.intellij.openapi.progress.EmptyProgressIndicator;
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
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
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
 * again. A project trusted in the banner of its editors, or in another dialog of the IDE, loads them then too
 * ({@link ProjectTrustListener}). One trusted in the trusted locations of the settings, which name no project to it,
 * loads them the next time it opens, or once the user clicks the action of that notification, which then loads them
 * without the dialog.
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
 * Once a trusted project loaded them, {@code .lsp4ij} is watched ({@link ProjectServersWatcher}), also before it exists,
 * and its changes, as by a pull, load again with the same scan and the same rules ({@link #reload}): a server whose
 * folder changed is updated in place, a new folder registers, and a server whose folder is gone is unregistered. A
 * folder which loaded keeps its id while the project is open, and its server, with what it loaded last, while it
 * can't be read.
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
    // The step of a load, for the hook of a test, as a load of the changes of .lsp4ij begins, in place of LOAD_STEP
    static final String RELOAD_STEP = "reload";
    // The step of the load of a project, for the hook of a test, once it found no .lsp4ij, which may be created then
    static final String ABSENT_STEP = "absent";
    // The step of a load, for the hook of a test, before its read is submitted, outside of the read action, which finds
    // .lsp4ij by its path
    static final String SUBMIT_STEP = "submit";
    // The step of a load, for the hook of a test, as the read of .lsp4ij begins, in its read action
    static final String SCAN_STEP = "scan";
    // The step of a load, for the hook of a test, after the path of a folder in .lsp4ij, as lsp/foo/read, before the
    // folder is read
    static final String READ_STEP = "/read";
    // The step of a load, for the hook of a test, after the path of a folder in .lsp4ij, as lsp/foo/duplicate, before
    // the notification that the folder loaded with the id of its name, as another folder has its id
    static final String DUPLICATE_STEP = "/duplicate";
    // The step of a load, for the hook of a test, after the path of a folder in .lsp4ij, as lsp/foo/unregister, before
    // its server is unregistered, as the folder is gone
    static final String UNREGISTER_STEP = "/unregister";
    // The step of a load, for the hook of a test, which found the project untrusted, before the load is done
    static final String UNTRUSTED_STEP = "untrusted";
    // The step after a load which found the project untrusted, for the hook of a test, once the servers which aren't
    // loaded are counted, before the user is told
    static final String COUNTED_STEP = "counted";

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
    // True once a load found the project untrusted and without .lsp4ij, which isn't watched then until it is trusted
    private boolean unwatched;
    // True while the dialog which trusts the project shows, whose caller loads the servers in its modality
    private volatile boolean askingTrust;
    // Watches .lsp4ij once a load found the project trusted, also before .lsp4ij exists, until the project closes
    private @Nullable ProjectServersWatcher watcher;
    // The changes of .lsp4ij which came during a load, which one load after it loads
    private @NotNull Changes deferred = Changes.NONE;
    // The notification which tells why the last load failed, which the next load which succeeds expires
    private @Nullable Notification failedNotification;
    // The notification which tells that the project isn't trusted, once per open, and again when a load which the user
    // started from a notification finds it untrusted, as one whose trust was revoked since
    private final AtomicBoolean toldNotTrusted = new AtomicBoolean();
    // The notification whose action loads the servers: the one which tells that the project isn't trusted, or that the
    // last load failed
    private volatile @Nullable Notification loadNotification;
    // The problem of each folder which was told, by its path in .lsp4ij, as lsp/foo; on the event dispatch thread
    private final Map<String, ToldProblem> toldProblems = new HashMap<>();
    // The folders which loaded with the id of their name, as another folder has their id, which were told, by their
    // paths in .lsp4ij, as lsp/foo; on the event dispatch thread
    private final Map<String, ToldDuplicate> toldDuplicates = new HashMap<>();
    // Runs at each step of a load which a test makes fail, or stops at: LOAD_STEP, or RELOAD_STEP, ABSENT_STEP,
    // SUBMIT_STEP, SCAN_STEP, UNTRUSTED_STEP, the path of a folder in .lsp4ij with READ_STEP, as lsp/foo/read, before
    // it is read, that path, as lsp/foo, before it is registered or updated, that path with DUPLICATE_STEP, and that
    // path with UNREGISTER_STEP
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
     * Returns the folder of the language servers, or of the debug adapters, of the given project, as
     * {@code .lsp4ij/lsp}, which may not exist, or null if the project can share none ({@link #getFolder}).
     *
     * @param project         the project.
     * @param languageServers true for the folder of the language servers, false for that of the debug adapters.
     * @return the folder, or null.
     */
    public static @Nullable Path getServersFolder(@NotNull Project project, boolean languageServers) {
        Path folder = getFolder(project);
        return folder != null
                ? folder.resolve(languageServers ? LANGUAGE_SERVERS_FOLDER : DEBUG_ADAPTERS_FOLDER)
                : null;
    }

    /**
     * Returns the names of the folders of the language servers, or of the debug adapters, of the given project, as the
     * disk has them, which the settings list for a project which isn't trusted, whose servers wait for its trust: by
     * their names, sorted, none if the project has no such folder, or null if it can't be listed, which is logged.
     *
     * @param project         the project.
     * @param languageServers true for the language servers, false for the debug adapters.
     * @return the names of their folders, or null.
     */
    public static @Nullable List<String> getServerFolderNames(@NotNull Project project, boolean languageServers) {
        Path folder = getServersFolder(project, languageServers);
        if (folder == null || !Files.isDirectory(folder)) {
            return List.of();
        }
        try (var children = Files.list(folder)) {
            return children.filter(Files::isDirectory)
                    .map(child -> child.getFileName().toString())
                    .sorted()
                    .toList();
        } catch (IOException | UncheckedIOException e) {
            LOGGER.warn("Couldn't list the folders of '{}'", folder, e);
            return null;
        }
    }

    /**
     * Asks the user to trust the project, as the action of the notification which tells that it isn't trusted does,
     * and loads its language servers and debug adapters once the user trusted it; at once if the user trusted it in
     * another way since it opened. For the banner of the settings of a project which isn't trusted, which shows the
     * servers once they are loaded: they are registered in the modality of the settings, as the dialog which asks the
     * trust closes, rather than once the settings close, as a load does otherwise.
     */
    public void trust() {
        showTrustDialog(ModalityState.current());
    }

    /**
     * Returns true if the last load found the project untrusted, and loaded nothing of {@code .lsp4ij}: its servers
     * wait until the user trusts the project, from its notification, from the settings ({@link #trust()}), or in
     * another way, as from the banner of the IDE ({@link ProjectTrustListener}).
     *
     * @return true if the servers of the project wait for its trust.
     */
    public boolean isWaitingForTrust() {
        synchronized (lock) {
            return state == LoadState.NOT_TRUSTED;
        }
    }

    /**
     * Returns what the current load of the language servers and the debug adapters of the project did, once it is done:
     * that of the project as it opened, until the user trusts the project, whose load is then the current one. A
     * test waits for it, and so may a reader which needs them.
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
        load(loadGeneration, false, null);
    }

    /**
     * Loads the folder {@code .lsp4ij} of the project, unless the project closed, or another load started. A load
     * which fails before its read is submitted completes with its error, rather than never. Once the project is
     * trusted, {@code .lsp4ij} is watched, also if it doesn't exist yet, and its changes are loaded again
     * ({@link #reload}).
     *
     * @param afterTrust true for the load which the user started from a notification, as by trusting the project, which
     *                   expired that notification: one which finds the project untrusted tells it again, with the trust
     *                   dialog, as the servers wait until the user trusts the project.
     * @param reload     for a load of the changes of {@code .lsp4ij}, which the VFS has already, what the load before
     *                   it did, which the project keeps if it is no longer trusted: nothing is refreshed, whose events
     *                   would start another one, and {@code .lsp4ij} may be gone. Null for the load as the project
     *                   opens, and for one which the user started from a notification.
     */
    private void load(int loadGeneration, boolean afterTrust, @Nullable Reload reload) {
        load(loadGeneration, afterTrust, reload, ModalityState.nonModal());
    }

    /**
     * Loads the folder {@code .lsp4ij} of the project, as {@link #load(int, boolean, Reload)} does, and registers what
     * it read in the given modality.
     */
    private void load(int loadGeneration, boolean afterTrust, @Nullable Reload reload, @NotNull ModalityState modality) {
        try {
            runTestHook(reload != null ? RELOAD_STEP : LOAD_STEP);
            if (!isCurrent(loadGeneration) || project.isDisposed()) {
                // Closed, which ended the load, or another load started
                return;
            }
            Path folder = getFolder(project);
            if (folder == null) {
                complete(loadGeneration, LoadState.NONE);
                return;
            }
            if (reload == null) {
                boolean found = Files.isDirectory(folder);
                if (!found) {
                    runTestHook(ABSENT_STEP);
                    boolean trusted = TrustedProjects.isProjectTrusted(project);
                    if (trusted) {
                        // Once it is created, as by a pull, it loads
                        watch(folder);
                        // A refresh tells the files which a directory has since only if the VFS lists its files
                        VirtualFile base = LocalFileSystem.getInstance().findFileByNioFile(folder.getParent());
                        if (base != null && base.isDirectory()) {
                            base.getChildren();
                        }
                    } else {
                        LOGGER.info("The project '{}' isn't trusted: its {} isn't watched", project.getName(),
                                FOLDER_NAME);
                        synchronized (lock) {
                            unwatched = true;
                        }
                    }
                    // Unless it was created since, as by a pull, which the listing found, and no event will tell
                    found = trusted && Files.isDirectory(folder);
                    // A load which the user started from a notification, as Try Again once a load failed, reads it all
                    // the same: what loaded before is unregistered then, as by a load of the changes
                    if (!found && !(trusted && afterTrust)) {
                        complete(loadGeneration, LoadState.NONE);
                        if (!trusted) {
                            loadIfTrustedMeanwhile(loadGeneration, modality);
                        }
                        return;
                    }
                }
                if (found) {
                    // The language servers and the debug adapters of the IDE first, which those of the project may
                    // shadow
                    LanguageServersRegistry.getInstance();
                    DebugAdapterManager.getInstance();
                    if (!TrustedProjects.isProjectTrusted(project)) {
                        LOGGER.info("The project '{}' isn't trusted: its {} isn't watched", project.getName(),
                                FOLDER_NAME);
                        runTestHook(UNTRUSTED_STEP);
                        complete(loadGeneration, LoadState.NOT_TRUSTED);
                        if (loadIfTrustedMeanwhile(loadGeneration, modality)) {
                            return;
                        }
                        // Once the state is NOT_TRUSTED, which the action of the notification loads from
                        notifyNotTrusted(folder, afterTrust);
                        return;
                    }
                    // Before the refresh: a change after it is loaded again
                    watch(folder);
                    VirtualFile root = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folder);
                    // Without it, as a folder deleted, or replaced by a file, since it was checked on disk, the read
                    // finds none, which unregisters what loaded, as the load of the changes does, which the watcher
                    // starts once the VFS tells it
                    if (root != null && root.isDirectory()) {
                        // Its files are loaded in the VFS, so that a later change of one of them, as a pull, sends an
                        // event of the VFS
                        VfsUtil.markDirtyAndRefresh(false, true, true, root);
                    }
                }
            }
            runTestHook(SUBMIT_STEP);
            // .lsp4ij is found by its path in the read, which runs again after a write: it may be another directory by
            // then, as once a checkout deleted it and created it again, or be gone, which unregisters what loaded
            ReadAction.nonBlocking(() -> scan(folder))
                    .expireWith(this)
                    .finishOnUiThread(modality, scan -> register(loadGeneration, scan, afterTrust, reload, modality))
                    .submit(AppExecutorUtil.getAppExecutorService())
                    .onError(error -> failed(loadGeneration, error, reload));
        } catch (Throwable e) {
            failed(loadGeneration, e, reload);
            // Not that of a load of changes, which failed() loads again: the watcher would load it twice
            if (isCancellation(e) && reload == null) {
                throw e;
            }
        }
    }

    /**
     * Loads the language servers and the debug adapters of the project, or watches its {@code .lsp4ij} if it has none
     * yet, once the user trusted it in the IDE, as in the banner of its editors
     * ({@link ProjectTrustListener}), if the last load found it untrusted: in the background, from any thread.
     */
    void projectTrusted() {
        if (askingTrust || project.isDisposed() || !TrustedProjects.isProjectTrusted(project)) {
            // The last one as a directory outside of the project is trusted, as that of a build which is linked to it
            return;
        }
        synchronized (lock) {
            if (state != LoadState.NOT_TRUSTED && !unwatched) {
                // Loaded already, loading, or not opened yet
                return;
            }
        }
        LOGGER.info("The project '{}' is trusted now: its {} is loaded", project.getName(), FOLDER_NAME);
        loadTrusted(ModalityState.nonModal());
    }

    /**
     * Loads the project if the user trusted it since the given load, which is done, found it untrusted: the listener of
     * the trust was told before the load was done, which it left alone.
     *
     * @return true if another load started, or starts now, which tells the user what is to tell.
     */
    private boolean loadIfTrustedMeanwhile(int loadGeneration, @NotNull ModalityState modality) {
        if (!isCurrent(loadGeneration)) {
            // As the listener was told once the load was done
            return true;
        }
        if (!TrustedProjects.isProjectTrusted(project)) {
            return false;
        }
        loadTrusted(modality);
        return true;
    }

    /**
     * Loads the language servers and the debug adapters of the project, which the user just trusted from its
     * notification, if the load as it opened found it untrusted, or tries again a load which failed, as a load of the
     * changes of {@code .lsp4ij}: the notification whose action started it expires. It loads all of {@code .lsp4ij},
     * with the same rules as a load of its changes, so that a folder which registered before the load failed, and
     * which changed since, is updated in place.
     */
    private void loadTrusted(@NotNull ModalityState modality) {
        var notification = loadNotification;
        if (notification != null) {
            notification.expire();
        }
        int loadGeneration;
        synchronized (lock) {
            if (disposed || state != LoadState.NOT_TRUSTED && !failed && !(unwatched && state == LoadState.NONE)) {
                // Loaded already, or loading
                return;
            }
            unwatched = false;
            loadGeneration = nextGeneration();
        }
        // Or the one which came meanwhile: one which comes later finds that the project no longer waits (notifyLoad)
        var latest = loadNotification;
        if (latest != null) {
            latest.expire();
        }
        try {
            // The folders are refreshed in the VFS first, which a synchronous refresh does outside of a read action, and
            // better not on the event dispatch thread, where the trust dialog closed. The refresh applies its events in
            // the modality of its progress, which is that of the load: in that of the Settings dialog, whose banner
            // trusted the project, rather than once it closed
            ApplicationManager.getApplication().executeOnPooledThread(() -> ProgressManager.getInstance().runProcess(
                    () -> load(loadGeneration, true, null, modality), new EmptyProgressIndicator(modality)));
        } catch (RuntimeException e) {
            failed(loadGeneration, e, null);
            if (isCancellation(e)) {
                throw e;
            }
        }
    }

    /**
     * Watches the given folder {@code .lsp4ij} of the project, which is trusted, once.
     */
    private void watch(@NotNull Path folder) {
        synchronized (lock) {
            if (watcher == null && !disposed) {
                watcher = new ProjectServersWatcher(project, this, folder, this);
            }
        }
    }

    /**
     * Loads {@code .lsp4ij} again, as the given changes of it, which {@link ProjectServersWatcher} merged, are in the
     * VFS (G16 of #2588): each folder is read again, with the scan and the rules of the load as the project opens, and
     * so are the ids of all of them, which a folder that is added, removed or renamed may change. A server whose folder
     * is gone is unregistered, one whose folder is new is registered, and one which is there still is updated in place,
     * so that it keeps its identity, the values of its inputs and its installed flag on this machine, and the run
     * configurations which use it. A folder which loaded keeps its id while the project is open, and one which can't be
     * read, as one which a merge left with its conflict markers, keeps what it loaded last: its problem is told as at
     * the load of the project, once for each distinct text, until it reads again (G17). Once the folder whose id a copy
     * has too is gone, the copy takes that id: the server of the id is updated in place with the copy, and the one
     * which the copy loaded with the id of its name is unregistered. The changes which come during a load are loaded
     * once that load is done, all of them in one load. A project which isn't trusted anymore loads nothing, and keeps
     * what it loaded. A load which fails tells why, once for each reason, with an action which loads all of
     * {@code .lsp4ij} again, as does the next change.
     *
     * @param changes the changes, for the log.
     */
    void reload(@NotNull Changes changes) {
        if (project.isDisposed()) {
            LOGGER.debug("The project '{}' is closed: the changes of {} aren't loaded: {}", project.getName(),
                    FOLDER_NAME, changes);
            return;
        }
        if (!TrustedProjects.isProjectTrusted(project)) {
            // What loaded stays, as it does once the user no longer trusts the project
            LOGGER.info("The project '{}' is no longer trusted: the changes of {} aren't loaded: {}",
                    project.getName(), FOLDER_NAME, changes);
            return;
        }
        int loadGeneration;
        LoadState kept;
        CompletableFuture<LoadState> inProgress = null;
        synchronized (lock) {
            if (!started || disposed) {
                LOGGER.info("The project '{}' {}: the changes of {} aren't loaded: {}", project.getName(),
                        disposed ? "is closed" : "hasn't loaded its servers yet", FOLDER_NAME, changes);
                return;
            }
            if (state == LoadState.NOT_TRUSTED) {
                LOGGER.info("The servers of {} of the project '{}' aren't loaded, as the project wasn't trusted at "
                                + "their last load: the changes of {} aren't loaded: {}", FOLDER_NAME, project.getName(),
                        FOLDER_NAME, changes);
                return;
            }
            if (!loaded.isDone()) {
                // Its read may come before the changes: one load after it has them, with all those which come meanwhile
                boolean waiting = !deferred.isEmpty();
                deferred = deferred.merge(changes);
                if (waiting) {
                    return;
                }
                inProgress = loaded;
                loadGeneration = -1;
                kept = null;
            } else {
                kept = state;
                loadGeneration = nextGeneration();
            }
        }
        if (inProgress != null) {
            inProgress.whenComplete((loadedState, error) -> reloadDeferred());
            return;
        }
        LOGGER.info("Loading the changes of {} of the project '{}': {}", FOLDER_NAME, project.getName(), changes);
        load(loadGeneration, false, new Reload(kept, changes));
    }

    /**
     * Loads the changes of {@code .lsp4ij} which came during the load which is done now, in one load. A failure is
     * logged, an error as one, as the future of that load, which runs this, would drop it, and the changes are loaded
     * again, as by the watcher.
     */
    private void reloadDeferred() {
        Changes changes;
        synchronized (lock) {
            changes = deferred;
            deferred = Changes.NONE;
        }
        if (changes.isEmpty()) {
            return;
        }
        try {
            reload(changes);
        } catch (RuntimeException e) {
            if (isCancellation(e)) {
                LOGGER.info("The load of the changes of {} of the project '{}' was cancelled: {}", FOLDER_NAME,
                        project.getName(), e.toString());
            } else {
                LOGGER.error("Couldn't load the changes of {} of the project '{}': {}", FOLDER_NAME,
                        project.getName(), changes, e);
            }
            loadAgain(changes);
        }
    }

    /**
     * Loads the given changes of {@code .lsp4ij} again, whose load failed or was cancelled, as the watcher does with
     * the changes which it puts back: a few times in a row, and then with the next change.
     */
    private void loadAgain(@NotNull Changes changes) {
        ProjectServersWatcher current;
        synchronized (lock) {
            current = disposed ? null : watcher;
        }
        if (current != null) {
            current.retry(changes);
        }
    }

    /**
     * Returns the folders in the given folder {@code .lsp4ij} of the servers which are registered, by their paths in it,
     * as {@code lsp/foo}, with their ids: a folder which loaded keeps its id, and so does one which can't be read now,
     * whose server stays.
     */
    private @NotNull Map<String, String> loadedFolders(@NotNull Path root) {
        Map<String, String> folders = new HashMap<>();
        var servers = ProjectLanguageServers.getInstanceIfCreated(project);
        if (servers != null) {
            for (var definition : servers.getServerDefinitions()) {
                folders.put(keyOrNameOf(root, LANGUAGE_SERVERS_FOLDER, definition.getFolder()), definition.getId());
            }
        }
        var adapters = ProjectDebugAdapters.getInstanceIfCreated(project);
        if (adapters != null) {
            for (var definition : adapters.getDebugAdapterServers()) {
                folders.put(keyOrNameOf(root, DEBUG_ADAPTERS_FOLDER, definition.getFolder()), definition.getId());
            }
        }
        return folders;
    }

    /**
     * Returns the path in the given folder {@code .lsp4ij} of the given folder of a server of the given kind, as
     * {@code lsp/foo}, or null if it isn't one of its folders: in the case of the file system, as a base of the project
     * whose path has another case than the VFS gives the folder.
     */
    static @Nullable String keyOf(@NotNull Path root, @NotNull String kind, @NotNull Path folder) {
        Path parent = folder.getParent();
        Path name = folder.getFileName();
        return parent != null && name != null && FileUtil.pathsEqual(parent.toString(), root.resolve(kind).toString())
                ? kind + "/" + name
                : null;
    }

    /**
     * Returns true if a change of the file or the directory of the given path in {@code .lsp4ij} may change what a load
     * of it reads, which the watcher then loads: {@code .lsp4ij} itself, the folder of a kind, also in another case,
     * which is told, the folder of a server, and the files of its format, those of its {@code base/} too, in any case,
     * as a file named as {@code template.json} in another case is told. A file which no server reads, as a
     * {@code .DS_Store}, a log, or what a {@code node_modules} has, isn't, nor is a file which is no folder of a server,
     * in the folder of a kind.
     *
     * @param path      the path in {@code .lsp4ij}, as {@code lsp/foo/template.json}, or an empty one for
     *                  {@code .lsp4ij} itself.
     * @param directory true if it is the path of a directory.
     * @return true if a change of it may change what a load reads.
     */
    static boolean isRead(@NotNull String path, boolean directory) {
        if (path.isEmpty()) {
            return true;
        }
        String[] names = path.split("/");
        Predicate<String> isOfAFolder;
        if (LANGUAGE_SERVERS_FOLDER.equalsIgnoreCase(names[0])) {
            isOfAFolder = ProjectServersLoader::isOfALanguageServer;
        } else if (DEBUG_ADAPTERS_FOLDER.equalsIgnoreCase(names[0])) {
            isOfAFolder = ProjectServersLoader::isOfADebugAdapter;
        } else {
            return false;
        }
        return switch (names.length) {
            case 1 -> true;
            case 2 -> directory;
            case 3 -> isOfAFolder.test(names[2]);
            case 4 -> LanguageServerFolderContent.BASE_FOLDER.equalsIgnoreCase(names[2]) && isOfAFolder.test(names[3]);
            default -> false;
        };
    }

    /**
     * Returns the path in the given folder {@code .lsp4ij} of the given folder of a server of the given kind, as
     * {@link #keyOf} does, or, for a folder which isn't one of its folders, the one of its name in that kind.
     */
    private static @NotNull String keyOrNameOf(@NotNull Path root, @NotNull String kind, @NotNull Path folder) {
        return Objects.requireNonNullElse(keyOf(root, kind, folder), kind + "/" + folder.getFileName());
    }

    /**
     * Loads the changes of {@code .lsp4ij} which wait to be loaded, at once: their load reads the folders in the
     * background, which {@link #whenLoaded()} waits for, and registers them on the event dispatch thread. In tests, the
     * changes wait until they are flushed.
     *
     * @return true if {@code .lsp4ij} is watched.
     */
    @TestOnly
    boolean flushChanges() {
        ProjectServersWatcher current;
        synchronized (lock) {
            current = watcher;
        }
        if (current == null) {
            return false;
        }
        current.flush();
        return true;
    }

    /**
     * Loads the changes of {@code .lsp4ij} once {@value ProjectServersWatcher#MERGING_TIME_SPAN_MS} ms passed without
     * another one, as outside of the tests, rather than once a test flushes them.
     */
    @TestOnly
    void loadChangesOnTheirOwn() {
        ProjectServersWatcher current;
        synchronized (lock) {
            current = watcher;
        }
        Objects.requireNonNull(current, "the folder .lsp4ij isn't watched").loadChangesOnTheirOwn();
    }

    /**
     * Loads the changes of {@code .lsp4ij} on their own, as {@link #loadChangesOnTheirOwn()} does, once no change came
     * for the given time, or the given time after the first one, as a test which can't wait for them sets them.
     */
    @TestOnly
    void loadChangesOnTheirOwn(int mergingTimeSpanMs, long maxPostponementMs) {
        ProjectServersWatcher current;
        synchronized (lock) {
            current = watcher;
        }
        Objects.requireNonNull(current, "the folder .lsp4ij isn't watched").setTimes(mergingTimeSpanMs,
                maxPostponementMs);
        current.loadChangesOnTheirOwn();
    }

    /**
     * Returns true if {@code .lsp4ij} is watched, and changes of it wait to be loaded.
     */
    @TestOnly
    boolean hasPendingChanges() {
        ProjectServersWatcher current;
        synchronized (lock) {
            current = watcher;
        }
        return current != null && current.hasPendingChanges();
    }

    /**
     * Returns the changes of {@code .lsp4ij} which wait to be loaded, with the events of the VFS which they came from,
     * as a test which didn't expect them tells them, or none if it isn't watched.
     */
    @TestOnly
    @NotNull
    String describePendingChanges() {
        ProjectServersWatcher current;
        synchronized (lock) {
            current = watcher;
        }
        return current != null ? current.describePending() : "none: " + FOLDER_NAME + " isn't watched";
    }

    /**
     * Returns the changes of {@code .lsp4ij} which the last load took, with the events of the VFS which they came
     * from, as {@link #describePendingChanges()} gives them.
     */
    @TestOnly
    @NotNull
    String describeTakenChanges() {
        ProjectServersWatcher current;
        synchronized (lock) {
            current = watcher;
        }
        return current != null ? current.describeTaken() : "none: " + FOLDER_NAME + " isn't watched";
    }

    /**
     * Returns the generation of the current load, which each load, and each load of changes, increases.
     */
    @TestOnly
    int getLoadGeneration() {
        synchronized (lock) {
            return generation;
        }
    }

    /**
     * Loads all of {@code .lsp4ij} again, as the project opened, as for a project which opened before a test distrusted
     * it: the load finds it untrusted, as one which opened untrusted, and loads nothing, until the user trusts it.
     *
     * @return the task of the load, which is done after {@link #whenLoaded()} for an untrusted project: it loads the
     * project if it finds it trusted by then.
     */
    @TestOnly
    @NotNull Future<?> loadAsOpened() {
        int loadGeneration;
        synchronized (lock) {
            if (disposed) {
                return CompletableFuture.completedFuture(null);
            }
            loadGeneration = nextGeneration();
        }
        return ApplicationManager.getApplication()
                .executeOnPooledThread(() -> load(loadGeneration, false, null));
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

    /**
     * Ends the given load of changes, which registered nothing, with what the load before it did, which the project
     * keeps: after a load which failed, which has no state, it ends as cancelled, and the action of the notification
     * which told that failure still tries again.
     */
    private void keep(int loadGeneration, @Nullable LoadState kept) {
        if (kept != null) {
            complete(loadGeneration, kept);
            return;
        }
        synchronized (lock) {
            if (loadGeneration != generation || disposed) {
                return;
            }
            failed = true;
        }
        completeExceptionally(loadGeneration, new CancellationException("The changes of " + FOLDER_NAME
                + " of the project '" + project.getName() + "' weren't registered"));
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
     * the only one before the project opens again. A load of changes which fails is told so, once for each reason,
     * unless it was cancelled, which isn't told: its changes are loaded again, as the watcher loads those which it
     * puts back. The notification is kept before the load ends, as what waits for it, as the load of the changes which
     * came meanwhile, starts another load, whose success expires it, also before the user saw it.
     */
    private void failed(int loadGeneration, @NotNull Throwable error, @Nullable Reload reload) {
        CompletableFuture<LoadState> future;
        synchronized (lock) {
            if (loadGeneration != generation || disposed) {
                return;
            }
            failed = true;
            future = loaded;
        }
        boolean cancelled = isCancellation(error);
        try {
            if (!project.isDisposed()) {
                if (cancelled) {
                    // Without its stack: the logger refuses a cancellation
                    LOGGER.info("The load of the language servers and the debug adapters of {} of the project '{}' "
                            + "was cancelled: {}", FOLDER_NAME, project.getName(), error.toString());
                } else {
                    LOGGER.error("Couldn't load the language servers and the debug adapters of {} of the project '{}'",
                            FOLDER_NAME, project.getName(), error);
                }
            }
            if (reload == null) {
                notifyLoadFailed("language.server.project.load.failed", error);
            } else if (!cancelled) {
                notifyLoadFailed("language.server.project.reload.failed", error);
            } else {
                loadAgain(reload.changes());
            }
        } finally {
            future.completeExceptionally(cancelled ? asCancellation(error) : error);
        }
    }

    /**
     * Returns true if the given error cancels what threw it, as a {@link CancellationException}, which a
     * {@code ProcessCanceledException} is, or another {@link ControlFlowException}, which must be rethrown.
     */
    static boolean isCancellation(@NotNull Throwable error) {
        return error instanceof CancellationException || error instanceof ControlFlowException;
    }

    /**
     * Returns the first failure of the steps of a load so far, with the given one, which is suppressed in it, or which
     * it is suppressed in: an error, as a bug of LSP4IJ, goes first, rather than a cancellation, which would hide it,
     * as a cancellation is logged without its stack.
     *
     * @param failure the first failure so far, or null.
     * @param next    the failure of the next step.
     * @return the first failure.
     */
    @ApiStatus.Internal
    public static @NotNull RuntimeException withFailure(@Nullable RuntimeException failure,
                                                        @NotNull RuntimeException next) {
        if (failure == null) {
            return next;
        }
        if (isCancellation(failure) && !isCancellation(next)) {
            suppress(next, failure);
            return next;
        }
        suppress(failure, next);
        return failure;
    }

    /**
     * Runs each of the given actions, also after one which fails, as the notifications of a change which is made, which
     * each listener hears of also once one of them cancelled what it does: the first failure goes on up once they all
     * ran, as {@link #withFailure} orders them, with the others suppressed in it.
     *
     * @param actions the actions.
     */
    static void runEach(@NotNull Runnable... actions) {
        RuntimeException failure = null;
        for (var action : actions) {
            try {
                action.run();
            } catch (RuntimeException e) {
                failure = withFailure(failure, e);
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    /**
     * Suppresses the given failure in the given one, unless it is the same, as a failure which two steps threw, which
     * can't suppress itself.
     *
     * @param failure    the failure which goes on up.
     * @param suppressed the failure which it hides.
     */
    static void suppress(@NotNull Throwable failure, @NotNull Throwable suppressed) {
        if (failure != suppressed) {
            failure.addSuppressed(suppressed);
        }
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
     * Reads the folders of the given folder {@code .lsp4ij}, in a read action, which finds it by its path, as what the
     * VFS has then: without it, the scan is empty, and NONE, which unregisters what loaded. One which can't be listed,
     * or whose {@code lsp} or {@code dap} can't, keeps what loaded in it, as its folders can't be read then.
     */
    private @NotNull Scan scan(@NotNull Path folder) {
        runTestHook(SCAN_STEP);
        VirtualFile root = LocalFileSystem.getInstance().findFileByNioFile(folder);
        if (root == null || !root.isValid() || !root.isDirectory()) {
            return Scan.EMPTY;
        }
        // The folders whose servers are registered, by their paths in .lsp4ij, with their ids, which they keep, also
        // while they can't be read
        var loadedIds = loadedFolders(folder);
        List<Problem> problems = new ArrayList<>();
        Set<String> unread = new HashSet<>();
        if (isUnlisted(root, folder, "", loadedIds.keySet(), problems, unread)) {
            return new Scan(List.of(), List.of(), problems, unread, LoadState.LOADED);
        }
        var languageServerReader = new LanguageServerFolderReader();
        // Each folder is read once, and its model made from that reading, which is its revision: a change in between
        // would be in the one and not in the other
        var languageServers = scan(root, LANGUAGE_SERVERS_FOLDER, serverFolder -> {
                    var content = LanguageServerFolderContent.read(serverFolder);
                    List<String> templateProblems = new ArrayList<>();
                    return new Read<>(languageServerReader.read(serverFolder, content, templateProblems::add),
                            FolderRevision.of(content), templateProblems);
                }, ProjectServersLoader::isOfALanguageServer, ProjectLanguageServerModel::id,
                LanguageServerFolderReader::folderId, ProjectLanguageServerModel::withId, loadedIds, problems, unread);
        var debugAdapterReader = new DebugAdapterFolderReader();
        var debugAdapters = scan(root, DEBUG_ADAPTERS_FOLDER, adapterFolder -> {
                    var content = DebugAdapterFolderContent.read(adapterFolder);
                    List<String> templateProblems = new ArrayList<>();
                    return new Read<>(debugAdapterReader.read(adapterFolder, content, templateProblems::add),
                            FolderRevision.of(content), templateProblems);
                }, ProjectServersLoader::isOfADebugAdapter, ProjectDebugAdapterModel::id,
                DebugAdapterFolderReader::folderId, ProjectDebugAdapterModel::withId, loadedIds, problems, unread);
        return new Scan(languageServers, debugAdapters, problems, unread, LoadState.LOADED);
    }

    /**
     * Reads the folders of the given kind of {@code .lsp4ij}, in the order of their names ({@link #FOLDER_NAME_ORDER}).
     * Of two folders with the same id, one which is loaded with it keeps it while the project is open, then one whose
     * id is the one which its name gives, as one which a notification wrote it to, and otherwise the first one: the
     * other one takes the id of its own name once every folder which can keep its id has it, or, if another folder has
     * that one, isn't loaded. A copy which is loaded with the id of its name keeps that one too, while another folder
     * has its id; once none does, as once the folder which had it is gone, the first of the copies with that id takes
     * it, as a copy alone does. A folder which is loaded, and can't be read now, keeps its id. A folder of the kind
     * named in another case, as {@code LSP}, isn't read, and is told, as is a folder which has files of a server, but
     * no {@code template.json}.
     *
     * @param root        the folder {@code .lsp4ij}.
     * @param kind        {@code lsp} or {@code dap}.
     * @param reader      reads a folder.
     * @param isOfAFolder true for the name of a file or a folder which the folder of a server of the kind has, in any
     *                    case.
     * @param idOf        the id of what a folder stores.
     * @param idOfFolder  the id of a folder of the given name which has none.
     * @param withId      what a folder stores, with another id.
     * @param loadedIds   the folders whose servers are registered, by their paths in {@code .lsp4ij}, with their ids:
     *                    one which can't be read keeps its id, which no other folder takes.
     * @param problems    where the problems of the folders are added, as those which can't be loaded.
     * @param unread      where the paths in {@code .lsp4ij} of the folders which can't be read are added, as
     *                    {@code lsp/foo}.
     * @return the folders which load, in the order of their names.
     */
    private <M> @NotNull List<ReadFolder<M>> scan(@NotNull VirtualFile root,
                                                  @NotNull String kind,
                                                  @NotNull FolderReader<M> reader,
                                                  @NotNull Predicate<String> isOfAFolder,
                                                  @NotNull Function<M, String> idOf,
                                                  @NotNull Function<String, String> idOfFolder,
                                                  @NotNull BiFunction<M, String, M> withId,
                                                  @NotNull Map<String, String> loadedIds,
                                                  @NotNull List<Problem> problems,
                                                  @NotNull Set<String> unread) {
        for (VirtualFile child : root.getChildren()) {
            if (child.isDirectory() && !kind.equals(child.getName()) && kind.equalsIgnoreCase(child.getName())) {
                // Not read, also where the file system ignores the case, so that every clone loads the same folders
                problems.add(Problem.kindInAnotherCase(child.getName(), child.toNioPath(), kind));
            }
        }
        VirtualFile kindFolder = LanguageServerFolderContent.child(root, kind);
        if (kindFolder == null || !kindFolder.isDirectory()
                || isUnlisted(kindFolder, kindFolder.toNioPath(), kind, loadedIds.keySet(), problems, unread)) {
            return List.of();
        }
        Map<VirtualFile, Read<M>> read = new LinkedHashMap<>();
        // The folder which has each id, by its name
        Map<String, String> folderOfId = new HashMap<>();
        Set<String> unreadOfKind = new HashSet<>();
        for (VirtualFile folder : candidates(kindFolder, kind, isOfAFolder, loadedIds.keySet(), problems,
                unreadOfKind)) {
            ProgressManager.checkCanceled();
            Read<M> folderRead = read(kind, folder, reader, loadedIds.containsKey(kind + "/" + folder.getName()),
                    problems);
            if (folderRead != null) {
                read.put(folder, folderRead);
            } else {
                unreadOfKind.add(kind + "/" + folder.getName());
            }
        }
        unread.addAll(unreadOfKind);
        for (String key : unreadOfKind) {
            // Its server, if it has one, stays registered with what it loaded last, as when a pull left a conflict
            String loadedId = loadedIds.get(key);
            if (loadedId != null) {
                folderOfId.putIfAbsent(loadedId, key.substring(kind.length() + 1));
            }
        }
        Map<VirtualFile, ReadFolder<M>> loaded = new HashMap<>();
        // The ids which several folders have, as a folder and its copies, also one which can't be read now
        Set<String> shared = new HashSet<>(folderOfId.keySet());
        Set<String> ids = new HashSet<>();
        read.values().forEach(folderRead -> {
            String id = idOf.apply(folderRead.model());
            if (!ids.add(id)) {
                shared.add(id);
            }
        });
        // The copies which are loaded with the id of their name, which they keep while another folder has their id
        Set<VirtualFile> loadedCopies = new HashSet<>();
        // Those which are loaded with their id first, which they keep while the project is open: a copy which a pull
        // adds under a name which comes first doesn't take it, nor does a folder which a pull adds with the id which a
        // copy is loaded with
        read.forEach((folder, folderRead) -> {
            String id = idOf.apply(folderRead.model());
            String loadedId = loadedIds.get(kind + "/" + folder.getName());
            if (id.equals(loadedId) && folderOfId.putIfAbsent(id, folder.getName()) == null) {
                loaded.put(folder, new ReadFolder<>(folder.getName(), folder.toNioPath(), folderRead.model(),
                        folderRead.revision(), null, null, folderRead.templateProblems()));
            } else if (loadedId != null && shared.contains(id) && loadedId.equals(idOfFolder.apply(folder.getName()))
                    && folderOfId.putIfAbsent(loadedId, folder.getName()) == null) {
                loadedCopies.add(folder);
            }
        });
        // Then those whose id is the one of their name, whatever their names: a copy of one, as one whose id was
        // written, and copied again under a name which comes first, is then the one which takes the id of its name
        read.forEach((folder, folderRead) -> {
            String id = idOf.apply(folderRead.model());
            if (!loaded.containsKey(folder) && id.equals(idOfFolder.apply(folder.getName()))
                    && folderOfId.putIfAbsent(id, folder.getName()) == null) {
                loaded.put(folder, new ReadFolder<>(folder.getName(), folder.toNioPath(), folderRead.model(),
                        folderRead.revision(), null, null, folderRead.templateProblems()));
            }
        });
        // The ids which a folder which isn't a copy loaded with the id of its name keeps below, as the first of the
        // others with the id
        Set<String> keptBelow = new HashSet<>();
        read.forEach((folder, folderRead) -> {
            if (!loaded.containsKey(folder) && !loadedCopies.contains(folder)) {
                keptBelow.add(idOf.apply(folderRead.model()));
            }
        });
        // A copy loaded with the id of its name whose id no other folder keeps, as once the folder which had it is gone
        // and several copies are left, which all keep the ids of their names above: the first of them takes it, as a
        // copy alone does, rather than none, which would unregister the server of the id, and the others are copies of
        // that one
        read.forEach((folder, folderRead) -> {
            String id = idOf.apply(folderRead.model());
            if (loadedCopies.contains(folder) && !folderOfId.containsKey(id) && keptBelow.add(id)) {
                loadedCopies.remove(folder);
                folderOfId.remove(idOfFolder.apply(folder.getName()), folder.getName());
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
            if (!loadedCopies.contains(folder) && folderOfId.putIfAbsent(id, folder.getName()) == null) {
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
            if (ownIdKeptBy != null && !ownIdKeptBy.equals(name)) {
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
     * @param kept true if a server of the folder is registered, which stays, with what it loaded last, while the folder
     *             can't be read, which its problem says.
     * @return what the folder stores, with the revision it was read from, or null if it can't be read.
     */
    private <M> @Nullable Read<M> read(@NotNull String kind,
                                       @NotNull VirtualFile folder,
                                       @NotNull FolderReader<M> reader,
                                       boolean kept,
                                       @NotNull List<Problem> problems) {
        String key = kind + "/" + folder.getName();
        Path path = folder.toNioPath();
        try {
            runTestHook(key + READ_STEP);
            return reader.read(folder);
        } catch (NewerLsp4ijNeededException e) {
            problems.add(Problem.newerLsp4ijNeeded(key, path, reasonOf(e), kept));
        } catch (InvalidJsonFileException e) {
            problems.add(Problem.unreadable(key, path, e.getFile(), e.getReason(), kept));
        } catch (IOException e) {
            if (e.getCause() != null) {
                // As the error of a deserializer, which the template managers wrap: its stack is kept
                LOGGER.warn("Couldn't read the folder '{}' of {} of the project", key, FOLDER_NAME, e);
            }
            problems.add(Problem.unreadable(key, path, null, reasonOf(e), kept));
        } catch (RuntimeException e) {
            if (isCancellation(e)) {
                throw e;
            }
            if (e instanceof JsonParseException) {
                // What Gson can't read in the files of the folder, not a bug
                LOGGER.warn("Couldn't read the folder '{}' of {} of the project", key, FOLDER_NAME, e);
                problems.add(Problem.unreadable(key, path, null, reasonOf(e), kept));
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
     * problems, as the user meant it as a server, and so is one whose files can't be listed, as it may be one, which is
     * added to the given folders which can't be read too; one which has nothing of a server, as notes, is only logged.
     *
     * @param isOfAFolder true for the name of a file or a folder which the folder of a server of the kind has, in any
     *                    case.
     * @param loaded      the paths in {@code .lsp4ij} of the folders whose servers are registered, as {@code lsp/foo},
     *                    which stay while their files can't be listed.
     * @param unread      where the paths in {@code .lsp4ij} of the folders whose files can't be listed are added, as
     *                    {@code lsp/foo}.
     */
    private static @NotNull List<VirtualFile> candidates(@NotNull VirtualFile kindFolder,
                                                         @NotNull String kind,
                                                         @NotNull Predicate<String> isOfAFolder,
                                                         @NotNull Set<String> loaded,
                                                         @NotNull List<Problem> problems,
                                                         @NotNull Set<String> unread) {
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
                    String unlisted = children.length == 0
                            ? LanguageServerFolderContent.whyNotListed(folder.toNioPath())
                            : null;
                    if (unlisted != null) {
                        problems.add(Problem.unreadable(key, folder.toNioPath(), null, unlisted, loaded.contains(key)));
                        unread.add(key);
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
     * Returns true if the given folder, {@code .lsp4ij} or the folder of a kind in it, can't be listed, which the VFS
     * gives no files for, as for an empty one: the folders in it which are loaded, which can't be read then, stay
     * registered with what they loaded last, as a folder of a server which can't be listed does, rather than be taken
     * for deleted, and the problem is added.
     *
     * @param folder   the folder, which the VFS has.
     * @param path     its path.
     * @param key      its path in {@code .lsp4ij}, as {@code lsp}, or an empty one for {@code .lsp4ij} itself.
     * @param loaded   the paths in {@code .lsp4ij} of the folders whose servers are registered.
     * @param problems where its problem is added.
     * @param unread   where the paths in {@code .lsp4ij} of the folders in it which are loaded are added.
     * @return true if it can't be listed.
     */
    private static boolean isUnlisted(@NotNull VirtualFile folder,
                                      @NotNull Path path,
                                      @NotNull String key,
                                      @NotNull Set<String> loaded,
                                      @NotNull List<Problem> problems,
                                      @NotNull Set<String> unread) {
        String unlisted = folder.getChildren().length == 0 ? LanguageServerFolderContent.whyNotListed(path) : null;
        if (unlisted == null) {
            return false;
        }
        var kept = loaded.stream()
                .filter(loadedKey -> key.isEmpty() || loadedKey.startsWith(key + "/"))
                .toList();
        problems.add(Problem.unreadable(key, path, null, unlisted, !kept.isEmpty()));
        unread.addAll(kept);
        return true;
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
     * project is no longer trusted, and tells what it couldn't load. A server which an earlier load registered is
     * updated in place with what its folder has now, as by the load of changes, or by a load which the user started
     * from a notification once one failed, and unregistered once its folder is gone, or is no longer one, or has
     * another id; one whose folder can't be read now stays as it is. A folder whose registration fails is told as one
     * which LSP4IJ couldn't load, and the others load all the same; the load completes in any case, as one which failed
     * if an error ends it. A step which is cancelled, as the update of the languages of the language servers, doesn't
     * end it either: the other folders and the debug adapters load, their problems are told, and the load then ends as
     * cancelled, which the next one makes again, as a load of changes loads them again then ({@link #failed}).
     *
     * @param afterTrust true for the load which the user started from a notification, which tells it again if the
     *                   project is no longer trusted.
     * @param reload     for a load of changes, what the load before it did, which a project no longer trusted keeps,
     *                   or null.
     * @param modality   the modality of the load, for the one after it if the user trusts the project again meanwhile.
     */
    private void register(int loadGeneration, @NotNull Scan scan, boolean afterTrust, @Nullable Reload reload,
                          @NotNull ModalityState modality) {
        ThreadingAssertions.assertEventDispatchThread();
        if (!isCurrent(loadGeneration) || project.isDisposed()) {
            return;
        }
        if (!TrustedProjects.isProjectTrusted(project) && reload != null) {
            // No longer trusted since the load of the changes began: what loaded stays, and the next change, once the
            // user trusts it again, loads
            LOGGER.info("The project '{}' is no longer trusted: the changes of {} which it read aren't registered",
                    project.getName(), FOLDER_NAME);
            keep(loadGeneration, reload.kept());
            return;
        }
        if (!TrustedProjects.isProjectTrusted(project)) {
            // No longer trusted since the load began: nothing of it starts
            LOGGER.info("The project '{}' is no longer trusted: the servers of {} which it read aren't registered",
                    project.getName(), FOLDER_NAME);
            complete(loadGeneration, LoadState.NOT_TRUSTED);
            if (loadIfTrustedMeanwhile(loadGeneration, modality)) {
                return;
            }
            Path folder = afterTrust ? getFolder(project) : null;
            if (folder != null) {
                // A load which the user started from a notification expired it: it is told again, as they wait
                // until the user trusts the project. As the project opens, the user who just revoked the trust which it
                // opened with isn't told. The folders are counted off the event dispatch thread
                ApplicationManager.getApplication().executeOnPooledThread(() -> notifyNotTrusted(folder, true));
            }
            return;
        }
        List<Problem> problems = new ArrayList<>(scan.problems());
        // The steps which were cancelled, after which the load went on
        List<RuntimeException> cancellations = new ArrayList<>();
        try {
            Path root = Objects.requireNonNull(getFolder(project));
            Set<String> duplicates = new HashSet<>();
            var servers = ProjectLanguageServers.getInstance(project);
            try {
                // Their languages are updated once, as they are registered together, before the listeners of each are
                // told, and again if the update of a load before didn't complete, as one which was cancelled
                servers.registerTogether(() -> register(new LanguageServerFolders(servers), root,
                        scan.languageServers(), scan.unread(), problems, duplicates, cancellations));
            } catch (RuntimeException e) {
                if (!isCancellation(e)) {
                    throw e;
                }
                // The update of the languages, once the language servers registered, which the next load makes, as
                // they are outdated until one completes
                cancellations.add(e);
            }
            register(new DebugAdapterFolders(ProjectDebugAdapters.getInstance(project)), root, scan.debugAdapters(),
                    scan.unread(), problems, duplicates, cancellations);
            // Those which are no longer told, as their folder has another id now, or is gone
            toldDuplicates.entrySet().removeIf(told -> {
                if (duplicates.contains(told.getKey())) {
                    return false;
                }
                told.getValue().notification().expire();
                return true;
            });
            tellProblems(problems, true);
        } catch (Throwable e) {
            if (!isCancellation(e)) {
                // Those which it found so far, as the problems of the folders which it read, without expiring those of
                // the folders which it didn't reach
                try {
                    tellProblems(problems, false);
                } catch (RuntimeException tellError) {
                    e.addSuppressed(tellError);
                }
            }
            cancellations.forEach(cancellation -> suppress(e, cancellation));
            // Rather than a load which never ends, or one which the user can't try again
            failed(loadGeneration, e, reload);
            if (isCancellation(e)) {
                throw e;
            }
            return;
        }
        if (!cancellations.isEmpty()) {
            var cancellation = cancellations.get(0);
            cancellations.stream().skip(1).forEach(other -> suppress(cancellation, other));
            failed(loadGeneration, cancellation, reload);
            throw cancellation;
        }
        expireLoadFailed();
        // Once after each load, which may have brought a server whose template a later LSP4IJ improved, or the update
        // of a teammate, which a pull brought (G23 of #2588); before the load completes, which the check is then one of
        ProjectLanguageServers.getInstance(project).checkTemplateUpdates();
        ProjectDebugAdapters.getInstance(project).checkTemplateUpdates();
        complete(loadGeneration, scan.state());
    }

    /**
     * Registers the given folders of one kind, which a scan read, in place of the servers of that kind which are
     * registered: a server whose id a folder has is updated in place, one whose id no folder has is unregistered, unless
     * its folder can't be read now, and a folder of a new id is registered. Each failure is added to the given problems,
     * and the others load all the same, as they do after a step which is cancelled, which is added to the given
     * cancellations. The values of the {@code template.json} of a folder which LSP4IJ reads otherwise than they are
     * written, if any, are added to the problems once its server has what it has. A folder which loaded with the id of
     * its name, as another folder has its id, is told so; a failure of that notification is logged: the folder loaded.
     *
     * @param unread        the paths in {@code .lsp4ij} of the folders which can't be read, as {@code lsp/foo}.
     * @param duplicates    where the paths in {@code .lsp4ij} of the folders which loaded with the id of their name, as
     *                      another folder has their id, are added.
     * @param cancellations where the cancellations of the steps are added.
     */
    private <M, D> void register(@NotNull ServerFolders<M, D> servers,
                                 @NotNull Path root,
                                 @NotNull List<ReadFolder<M>> folders,
                                 @NotNull Set<String> unread,
                                 @NotNull List<Problem> problems,
                                 @NotNull Set<String> duplicates,
                                 @NotNull List<RuntimeException> cancellations) {
        String kind = servers.kind();
        Set<String> ids = folders.stream()
                .map(folder -> servers.modelIdOf(folder.model()))
                .collect(Collectors.toSet());
        for (D definition : servers.registered()) {
            Path folder = servers.folderOf(definition);
            String key = keyOrNameOf(root, kind, folder);
            if (ids.contains(servers.idOf(definition)) || unread.contains(key)) {
                // Updated below, or kept as it is while its folder can't be read, as with the conflict markers of a merge
                continue;
            }
            try {
                runTestHook(key + UNREGISTER_STEP);
                servers.unregister(definition);
            } catch (RuntimeException e) {
                if (isCancellation(e)) {
                    // As the update of the languages once it is unregistered, which the next load makes
                    cancellations.add(e);
                    continue;
                }
                LOGGER.error("Couldn't unregister the folder '{}' of {} of the project '{}'", key, FOLDER_NAME,
                        project.getName(), e);
                // A bug of LSP4IJ, as its folder, which is gone, isn't at fault
                problems.add(Problem.notUnregistered(key, reasonOf(e)));
            }
        }
        for (var folder : folders) {
            String key = kind + "/" + folder.name();
            D registered = servers.get(servers.modelIdOf(folder.model()));
            boolean loaded;
            if (registered != null) {
                loaded = update(servers, registered, folder, problems, cancellations);
            } else {
                String refusal = servers.refusalOf(folder);
                if (refusal != null) {
                    // The id of a server of a plugin, which a project can't replace: told as the problem of the folder,
                    // once, until it has another id, or the plugin is gone
                    problems.add(Problem.refused(key, folder.path(), refusal));
                    continue;
                }
                registered = register(kind, folder, problems, cancellations, () -> servers.register(folder));
                loaded = registered != null;
            }
            if (loaded && !folder.templateProblems().isEmpty()) {
                problems.add(Problem.ofTheTemplate(key, folder.path(), folder.templateProblems()));
            }
            if (registered == null || folder.sharedId() == null) {
                continue;
            }
            duplicates.add(key);
            try {
                runTestHook(key + DUPLICATE_STEP);
                servers.notifyDuplicate(folder, registered);
            } catch (RuntimeException e) {
                if (isCancellation(e)) {
                    // Told by the next load, as it isn't yet
                    cancellations.add(e);
                    continue;
                }
                LOGGER.error("Couldn't tell that the folder '{}' of {} of the project '{}' loaded with the id of its name",
                        key, FOLDER_NAME, project.getName(), e);
            }
        }
    }

    /**
     * Updates the given server in place with what the given folder of its id has now, or adds why it failed to the
     * given problems, or its cancellation to the given cancellations. A step of the update before which failed, or was
     * cancelled, runs again, also when the folder didn't change since: its problem stays until it succeeds.
     *
     * @return true if the server has what the folder has now, and every step of its update succeeded.
     */
    private <M, D> boolean update(@NotNull ServerFolders<M, D> servers,
                                  @NotNull D definition,
                                  @NotNull ReadFolder<M> folder,
                                  @NotNull List<Problem> problems,
                                  @NotNull List<RuntimeException> cancellations) {
        String key = servers.kind() + "/" + folder.name();
        try {
            runTestHook(key);
            servers.update(definition, folder);
            return true;
        } catch (PartlyLoadedException e) {
            LOGGER.error("The folder '{}' of {} of the project '{}' is loaded again, but a step of its load failed",
                    key, FOLDER_NAME, project.getName(), e);
            problems.add(Problem.partlyLoaded(key, folder.path(), reasonOf(e.getCause())));
        } catch (RuntimeException e) {
            if (isCancellation(e)) {
                cancellations.add(e);
                return false;
            }
            LOGGER.error("Couldn't load the folder '{}' of {} of the project '{}' again", key, FOLDER_NAME,
                    project.getName(), e);
            // A bug of LSP4IJ, as its files were read
            problems.add(Problem.failedByABug(key, folder.path(), reasonOf(e)));
        }
        return false;
    }

    /**
     * Registers the given folder with the given registration, or adds why it failed to the given problems, or its
     * cancellation to the given cancellations.
     *
     * @param registration registers the folder, and returns what it registered, or null if nothing was, as the project
     *                     has a server of its id.
     * @return what was registered, or null.
     */
    private <D> @Nullable D register(@NotNull String kind,
                                     @NotNull ReadFolder<?> folder,
                                     @NotNull List<Problem> problems,
                                     @NotNull List<RuntimeException> cancellations,
                                     @NotNull Supplier<@Nullable D> registration) {
        String key = kind + "/" + folder.name();
        try {
            runTestHook(key);
            return registration.get();
        } catch (RuntimeException e) {
            if (isCancellation(e)) {
                cancellations.add(e);
                return null;
            }
            LOGGER.error("Couldn't register the folder '{}' of {} of the project '{}'", key, FOLDER_NAME,
                    project.getName(), e);
            // A bug of LSP4IJ, as its files were read
            problems.add(Problem.failedByABug(key, folder.path(), reasonOf(e)));
            return null;
        }
    }

    private void runTestHook(@NotNull String step) {
        var hook = testHook;
        if (hook != null) {
            hook.accept(step);
        }
    }

    /**
     * Sets what runs at each step of a load, which a test makes fail, or stops at: {@link #LOAD_STEP}, or
     * {@link #RELOAD_STEP} for a load of changes, {@link #ABSENT_STEP} once the load of a project found no
     * {@code .lsp4ij}, {@link #SUBMIT_STEP} before the read is submitted, {@link #SCAN_STEP} as it begins,
     * {@link #UNTRUSTED_STEP} before the load of an untrusted project is done, {@link #COUNTED_STEP} before the user is
     * told so, the path of each folder in {@code .lsp4ij} with {@link #READ_STEP}, as {@code lsp/foo/read}, before it
     * is read, that path, as {@code lsp/foo}, before it is registered or updated, that path with
     * {@link #DUPLICATE_STEP} before the notification that it loaded with the id of its name, and that path with
     * {@link #UNREGISTER_STEP} before its server is unregistered, as the folder is gone.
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
     * or after it read the folders. It stays until the user closes it, or trusts the project, and isn't told if
     * the user trusted the project while the servers were counted.
     *
     * @param again true to tell it again, for a load which the user started from a notification.
     */
    private void notifyNotTrusted(@NotNull Path folder, boolean again) {
        if (project.isDisposed()) {
            return;
        }
        // Those of a kind which couldn't be listed, which the count logged, may be some: they are told without a count,
        // as they wait until the user trusts the project
        OptionalInt languageServers = countCandidates(folder, LANGUAGE_SERVERS_FOLDER);
        OptionalInt debugAdapters = countCandidates(folder, DEBUG_ADAPTERS_FOLDER);
        LOGGER.info("The project '{}' isn't trusted: {} language servers and {} debug adapters of {} aren't loaded",
                project.getName(), countText(languageServers), countText(debugAdapters), FOLDER_NAME);
        runTestHook(COUNTED_STEP);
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
        notifyLoad(notification, this::isWaitingForTrust);
    }

    /**
     * Returns the given count of servers as a text for the log, {@code an unknown number of} if it isn't known.
     */
    private static @NotNull String countText(@NotNull OptionalInt count) {
        return count.isPresent() ? String.valueOf(count.getAsInt()) : "an unknown number of";
    }

    /**
     * Tells that a load failed with the given error, with an action which tries again, which loads all of
     * {@code .lsp4ij}: the load as the project opened, one which the user started from a notification, as by trusting
     * the project, or one of the changes of {@code .lsp4ij}, whose failure the same text tells once, while its
     * notification shows. It stays until the user closes it, as the one which tells that the project isn't trusted,
     * which it replaces, or until a load succeeds ({@link #expireLoadFailed()}).
     *
     * @param messageKey the key of its text, which takes the reason.
     */
    private void notifyLoadFailed(@NotNull String messageKey, @NotNull Throwable error) {
        if (project.isDisposed()) {
            return;
        }
        String text = LanguageServerBundle.message(messageKey, StringUtil.escapeXmlEntities(reasonOf(error)));
        var notification = new Notification(LSPNotificationConstants.LSP4IJ_PROJECT_NOT_TRUSTED_NOTIFICATIONS_ID,
                FOLDER_NAME, text, NotificationType.ERROR);
        notification.addAction(NotificationAction.createSimple(
                LanguageServerBundle.message("language.server.project.load.failed.retry"),
                () -> loadTrusted(ModalityState.nonModal())));
        synchronized (lock) {
            var told = failedNotification;
            if (told != null && !told.isExpired() && text.equals(told.getContent())) {
                return;
            }
            failedNotification = notification;
        }
        notifyLoad(notification, () -> true);
    }

    /**
     * Expires the notification of a load which failed, as the load after it succeeded.
     */
    private void expireLoadFailed() {
        Notification notification;
        synchronized (lock) {
            notification = failedNotification;
            failedNotification = null;
        }
        if (notification != null) {
            notification.expire();
        }
    }

    /**
     * Shows the given notification, whose action loads the servers, in place of the one before it, unless it expired
     * or no longer applies.
     * <p>
     * On the event dispatch thread, so that it is one step for the other notifications: from another thread, the IDE
     * would add it to its Notifications tool window later, also when it expired meanwhile, where it would stay.
     *
     * @param applies whether what it tells is still true.
     */
    private void notifyLoad(@NotNull Notification notification, @NotNull BooleanSupplier applies) {
        var application = ApplicationManager.getApplication();
        if (!application.isDispatchThread()) {
            application.invokeLater(() -> notifyLoad(notification, applies), ModalityState.defaultModalityState(),
                    project.getDisposed());
            return;
        }
        // Before the one which it would replace expires, as that of a later load which failed
        if (notification.isExpired() || !applies.getAsBoolean()) {
            return;
        }
        var previous = loadNotification;
        if (previous != null) {
            previous.expire();
        }
        loadNotification = notification;
        notification.notify(project);
        if (!applies.getAsBoolean()) {
            // As another thread started a load since, before it could find this one
            notification.expire();
        }
    }

    /**
     * Shows the settings of the language servers, or those of the debug adapters.
     */
    private void showSettings(boolean languageServers) {
        if (project.isDisposed()) {
            return;
        }
        // With the group of the servers of the project selected, which lists those which wait for its trust
        if (languageServers) {
            ShowSettingsUtil.getInstance().showSettingsDialog(project, LanguageServerListConfigurable.class,
                    LanguageServerListConfigurable::selectProjectGroup);
        } else {
            ShowSettingsUtil.getInstance().showSettingsDialog(project, DebugAdapterServerListConfigurable.class,
                    DebugAdapterServerListConfigurable::selectProjectGroup);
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
        showTrustDialog(ModalityState.nonModal());
    }

    /**
     * Asks the user to trust the project, as {@link #showTrustDialog()} does, and registers what the load reads in the
     * given modality, as that of the settings, whose banner asks.
     */
    private void showTrustDialog(@NotNull ModalityState modality) {
        if (project.isDisposed()) {
            return;
        }
        if (TrustedProjects.isProjectTrusted(project)) {
            loadTrusted(modality);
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
        askingTrust = true;
        try {
            ActionUtil.performAction(action, event);
        } finally {
            askingTrust = false;
        }
        if (!project.isDisposed() && TrustedProjects.isProjectTrusted(project)) {
            loadTrusted(modality);
        }
    }

    /**
     * Tells, once, that the given folder loaded with the id of its name, as another folder has its id, with an action
     * which writes it to the folder: again only once the notification says something else, or the folder has another
     * server, as one registered again, whose server the action of the one before no longer writes, or once the id which
     * the action wrote is gone again, as after its undo. The notification expires once the folder no longer loads with
     * the id of its name ({@link #register(int, Scan, boolean, Reload)}). The action writes the id of what the server
     * has when it is clicked, against the revision of its folder which a load of the changes of the folder gave it
     * since, if any. A write which fails tells why in a notification of its own, as for any write of the folder in the
     * background, and this one stays, for another try, which a write that failed as the folder changed since it loaded
     * can succeed once that change is loaded. Once the server is no longer loaded, as its folder was removed, nothing is
     * written, which a notification tells.
     *
     * @param kind             {@code lsp} or {@code dap}.
     * @param definition       the server which the folder loaded.
     * @param write            writes the id.
     * @param unregisteredText the text which tells that the server is no longer loaded, in HTML.
     */
    private void notifyDuplicate(@NotNull String kind,
                                 @NotNull ReadFolder<?> folder,
                                 @NotNull Object definition,
                                 @NotNull String title,
                                 @NotNull String message,
                                 @NotNull String writeText,
                                 @NotNull WriteAction write,
                                 @NotNull String unregisteredText) {
        String key = kind + "/" + folder.name();
        var told = toldDuplicates.get(key);
        if (told != null && told.text().equals(message) && told.definition() == definition) {
            return;
        }
        if (told != null) {
            told.notification().expire();
        }
        var notification = new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID, title, message,
                NotificationType.WARNING);
        var toldDuplicate = new ToldDuplicate(message, definition, notification);
        notification.addAction(NotificationAction.createSimple(writeText, () -> {
            switch (write.write()) {
                case WRITTEN -> {
                    notification.expire();
                    // The folder has the id of its name now: a load which finds the id of the other folder in it again,
                    // as after the undo of this write, tells it again
                    toldDuplicates.remove(key, toldDuplicate);
                }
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
        toldDuplicates.put(key, toldDuplicate);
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
     * loaded, or loaded only in part, and a warning for one which loads with values of its template which LSP4IJ reads
     * otherwise than they are written, which isn't a server of the name which LSP4IJ reads, as one which has a
     * {@code Template.json}, or which has the id of a server of a plugin, as the registration of such a server tells.
     * Each load tells them all, the load of the changes of {@code .lsp4ij} too: a problem which is the same as the one
     * told before isn't told again.
     *
     * @param complete false for a load which an error ended before it reached every folder: the problems of the
     *                 others, which it may not have reached, stay told.
     */
    private void tellProblems(@NotNull List<Problem> problems, boolean complete) {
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
            LOGGER.warn("{} of the project '{}': {}", pathOf(problem.key()), project.getName(),
                    StringUtil.unescapeXmlEntities(StringUtil.removeHtmlTags(problem.text())));
            var notification = new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                    pathOf(problem.key()), problem.text(), problem.type());
            Path target = problem.target();
            if (target != null) {
                notification.addAction(NotificationAction.createSimple(
                        LanguageServerBundle.message(problem.isFile()
                                ? "language.server.project.folder.read.failed.open"
                                : "language.server.project.folder.read.failed.show"),
                        () -> navigate(target)));
            }
            toldProblems.put(problem.key(), new ToldProblem(problem.text(), notification));
            notification.notify(project);
        }
        if (!complete) {
            return;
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
     * Returns the given path in {@code .lsp4ij}, as {@code lsp/foo}, with {@code .lsp4ij} before it, as the user is told
     * of it: {@code .lsp4ij} itself for an empty one.
     */
    private static @NotNull String pathOf(@NotNull String key) {
        return key.isEmpty() ? FOLDER_NAME : FOLDER_NAME + "/" + key;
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
     *               isn't known, or null for nothing, as for a folder which is gone.
     * @param isFile true if the target is the file at fault, and false if it is the folder.
     * @param text   the text of the notification, in HTML.
     * @param type   an error for a folder which isn't loaded, or whose changes aren't, and a warning for one which the
     *               user may not have meant as a server, or one which loads.
     */
    private record Problem(@NotNull String key,
                           @Nullable Path target,
                           boolean isFile,
                           @NotNull String text,
                           @NotNull NotificationType type) {

        /**
         * Returns the problem of a folder which couldn't be read, because of the file of the given path in it, if
         * known.
         *
         * @param kept true if its server stays registered, with what it loaded last.
         */
        static @NotNull Problem unreadable(@NotNull String key,
                                           @NotNull Path folder,
                                           @Nullable String file,
                                           @NotNull String reason,
                                           boolean kept) {
            if (file != null) {
                return new Problem(key, folder.resolve(file), true,
                        LanguageServerBundle.message(kept
                                        ? "language.server.project.folder.read.failed.kept"
                                        : "language.server.project.folder.read.failed",
                                StringUtil.escapeXmlEntities(FOLDER_NAME + "/" + key + "/" + file),
                                StringUtil.escapeXmlEntities(reason)), NotificationType.ERROR);
            }
            return new Problem(key, folder, false,
                    LanguageServerBundle.message(kept
                                    ? "language.server.project.folder.unloadable.kept"
                                    : "language.server.project.folder.unloadable",
                            StringUtil.escapeXmlEntities(pathOf(key)), StringUtil.escapeXmlEntities(reason)),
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
         *
         * @param kept true if its server stays registered, with what it loaded last.
         */
        static @NotNull Problem newerLsp4ijNeeded(@NotNull String key,
                                                  @NotNull Path folder,
                                                  @NotNull String refusal,
                                                  boolean kept) {
            return new Problem(key, folder, false,
                    LanguageServerBundle.message(kept
                                    ? "language.server.project.folder.newer.lsp4ij.kept"
                                    : "language.server.project.folder.newer.lsp4ij",
                            StringUtil.escapeXmlEntities(FOLDER_NAME + "/" + key),
                            StringUtil.escapeXmlEntities(refusal)), NotificationType.ERROR);
        }

        /**
         * Returns the problem of a folder which is gone, whose server couldn't be unregistered in full because of a bug
         * of LSP4IJ, with the given error: the notification has nothing to show.
         */
        static @NotNull Problem notUnregistered(@NotNull String key, @NotNull String error) {
            return new Problem(key, null, false,
                    LanguageServerBundle.message("language.server.project.folder.unregister.error",
                            StringUtil.escapeXmlEntities(FOLDER_NAME + "/" + key), StringUtil.escapeXmlEntities(error)),
                    NotificationType.ERROR);
        }

        /**
         * Returns the problem of a folder whose server took what it has now, but a step after that failed for the given
         * reason, as the update of the languages of the language servers: a bug of LSP4IJ, which the notification tells
         * as an error, and which shows the folder.
         */
        static @NotNull Problem partlyLoaded(@NotNull String key, @NotNull Path folder, @NotNull String reason) {
            return new Problem(key, folder, false,
                    LanguageServerBundle.message("language.server.project.folder.partly.loaded",
                            StringUtil.escapeXmlEntities(FOLDER_NAME + "/" + key),
                            StringUtil.escapeXmlEntities(reason)), NotificationType.ERROR);
        }

        /**
         * Returns the problem of a folder which has the id of a server of a plugin, which a project can't replace, as
         * the given text says: the notification opens its {@code template.json}, which has the id, as a warning, as the
         * registration of such a server tells it.
         */
        static @NotNull Problem refused(@NotNull String key, @NotNull Path folder, @NotNull String text) {
            return new Problem(key, folder.resolve(TEMPLATE_FILE_NAME), true, text, NotificationType.WARNING);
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
                        @NotNull List<Problem> problems,
                        @NotNull Set<String> unread,
                        @NotNull LoadState state) {

        /**
         * The scan of a project without {@code .lsp4ij}, as once it is deleted, which unregisters what loaded.
         */
        static final Scan EMPTY = new Scan(List.of(), List.of(), List.of(), Set.of(), LoadState.NONE);
    }

    /**
     * Thrown by the update of a server which a load found registered, as a load of the changes of {@code .lsp4ij}, once
     * the server took what its folder has now, and its listeners heard of it, as a step after that failed, which is its
     * cause: the problem of the folder says that it is loaded, rather than that it isn't.
     */
    static final class PartlyLoadedException extends RuntimeException {

        PartlyLoadedException(@NotNull RuntimeException cause) {
            super(cause.getMessage(), cause);
        }
    }

    /**
     * A load of the changes of {@code .lsp4ij}.
     *
     * @param kept    what the load before it did, which the project keeps if it is no longer trusted, or null if that one
     *                failed, whose notification then still tries again.
     * @param changes the changes which it loads, which are loaded again if it is cancelled.
     */
    private record Reload(@Nullable LoadState kept, @NotNull Changes changes) {
    }

    /**
     * The problem of a folder which a notification told.
     */
    private record ToldProblem(@NotNull String text, @NotNull Notification notification) {
    }

    /**
     * The notification that a folder loaded with the id of its name, as another folder has its id.
     *
     * @param text       its text, in HTML.
     * @param definition the server which the folder loaded.
     */
    private record ToldDuplicate(@NotNull String text, @NotNull Object definition, @NotNull Notification notification) {
    }

    /**
     * The changes of {@code .lsp4ij} which {@link ProjectServersWatcher} merges into one load.
     *
     * @param paths the paths in {@code .lsp4ij} of the folders which changed, as {@code lsp/foo}, or {@code lsp} for
     *              the folder of a kind, or an empty one for {@code .lsp4ij} itself.
     */
    record Changes(@NotNull Set<String> paths) {

        /**
         * No change.
         */
        static final Changes NONE = new Changes(Set.of());

        Changes {
            paths = Set.copyOf(paths);
        }

        boolean isEmpty() {
            return paths.isEmpty();
        }

        /**
         * Returns these changes and the given ones.
         */
        @NotNull
        Changes merge(@NotNull Changes other) {
            if (other.isEmpty() || paths.containsAll(other.paths)) {
                return this;
            }
            Set<String> merged = new HashSet<>(paths);
            merged.addAll(other.paths);
            return new Changes(merged);
        }

        @Override
        public String toString() {
            return paths.stream()
                    .sorted()
                    .map(path -> path.isEmpty() ? FOLDER_NAME : FOLDER_NAME + "/" + path)
                    .collect(Collectors.joining(", "));
        }
    }

    /**
     * The servers of one kind of a project, as {@link #register(int, Scan, boolean, Reload)} registers the folders of
     * that kind.
     *
     * @param <M> what a folder stores.
     * @param <D> a server.
     */
    private interface ServerFolders<M, D> {

        /**
         * Returns {@code lsp} or {@code dap}.
         */
        @NotNull String kind();

        @NotNull List<D> registered();

        @Nullable D get(@NotNull String id);

        @NotNull String idOf(@NotNull D definition);

        @NotNull String modelIdOf(@NotNull M model);

        @NotNull Path folderOf(@NotNull D definition);

        void unregister(@NotNull D definition);

        /**
         * Updates the given server in place with what the given folder of its id has now.
         */
        void update(@NotNull D definition, @NotNull ReadFolder<M> folder);

        /**
         * Registers the given folder, and returns what it registered, or null if nothing was.
         */
        @Nullable D register(@NotNull ReadFolder<M> folder);

        /**
         * Returns the text which tells that the given folder has the id of a server of a plugin, which a project can't
         * replace, or null if it hasn't.
         */
        @Nullable String refusalOf(@NotNull ReadFolder<M> folder);

        /**
         * Tells that the given folder loaded the given server with the id of its name, as another folder has its id.
         */
        void notifyDuplicate(@NotNull ReadFolder<M> folder, @NotNull D definition);
    }

    /**
     * The language servers of the project.
     */
    private final class LanguageServerFolders
            implements ServerFolders<ProjectLanguageServerModel, ProjectUserDefinedLanguageServerDefinition> {

        private final @NotNull ProjectLanguageServers servers;

        LanguageServerFolders(@NotNull ProjectLanguageServers servers) {
            this.servers = servers;
        }

        @Override
        public @NotNull String kind() {
            return LANGUAGE_SERVERS_FOLDER;
        }

        @Override
        public @NotNull List<ProjectUserDefinedLanguageServerDefinition> registered() {
            return List.copyOf(servers.getServerDefinitions());
        }

        @Override
        public @Nullable ProjectUserDefinedLanguageServerDefinition get(@NotNull String id) {
            return servers.getServerDefinition(id);
        }

        @Override
        public @NotNull String idOf(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
            return definition.getId();
        }

        @Override
        public @NotNull String modelIdOf(@NotNull ProjectLanguageServerModel model) {
            return model.id();
        }

        @Override
        public @NotNull Path folderOf(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
            return definition.getFolder();
        }

        @Override
        public void unregister(@NotNull ProjectUserDefinedLanguageServerDefinition definition) {
            // Its values of this machine come back with its folder, as once a branch which has it is checked out again
            servers.unregisterGone(definition);
        }

        @Override
        public void update(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                           @NotNull ReadFolder<ProjectLanguageServerModel> folder) {
            servers.reload(definition, folder.model(), folder.revision(), folder.path());
        }

        @Override
        public @Nullable ProjectUserDefinedLanguageServerDefinition register(
                @NotNull ReadFolder<ProjectLanguageServerModel> folder) {
            return servers.register(folder.model(), folder.path(), folder.revision());
        }

        @Override
        public @Nullable String refusalOf(@NotNull ReadFolder<ProjectLanguageServerModel> folder) {
            return servers.refusalOf(folder.model(), folder.path());
        }

        @Override
        public void notifyDuplicate(@NotNull ReadFolder<ProjectLanguageServerModel> folder,
                                    @NotNull ProjectUserDefinedLanguageServerDefinition definition) {
            ProjectServersLoader.this.notifyDuplicate(LANGUAGE_SERVERS_FOLDER, folder, definition,
                    definition.getDisplayName(),
                    LanguageServerBundle.message("language.server.project.duplicate.id",
                            StringUtil.escapeXmlEntities(folder.name()),
                            StringUtil.escapeXmlEntities(Objects.requireNonNull(folder.keptBy())),
                            StringUtil.escapeXmlEntities(definition.getDisplayName())),
                    LanguageServerBundle.message("language.server.project.duplicate.id.write"),
                    () -> outcomeOf(servers.writeId(definition)),
                    LanguageServerBundle.message("language.server.project.duplicate.id.unregistered",
                            StringUtil.escapeXmlEntities(definition.getDisplayName())));
        }
    }

    /**
     * The debug adapters of the project.
     */
    private final class DebugAdapterFolders
            implements ServerFolders<ProjectDebugAdapterModel, ProjectUserDefinedDebugAdapterServerDefinition> {

        private final @NotNull ProjectDebugAdapters adapters;

        DebugAdapterFolders(@NotNull ProjectDebugAdapters adapters) {
            this.adapters = adapters;
        }

        @Override
        public @NotNull String kind() {
            return DEBUG_ADAPTERS_FOLDER;
        }

        @Override
        public @NotNull List<ProjectUserDefinedDebugAdapterServerDefinition> registered() {
            return List.copyOf(adapters.getDebugAdapterServers());
        }

        @Override
        public @Nullable ProjectUserDefinedDebugAdapterServerDefinition get(@NotNull String id) {
            return adapters.getDebugAdapterServer(id);
        }

        @Override
        public @NotNull String idOf(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition) {
            return definition.getId();
        }

        @Override
        public @NotNull String modelIdOf(@NotNull ProjectDebugAdapterModel model) {
            return model.id();
        }

        @Override
        public @NotNull Path folderOf(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition) {
            return definition.getFolder();
        }

        @Override
        public void unregister(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition) {
            // Its environment on this machine comes back with its folder, as once a branch which has it is checked out
            // again
            adapters.unregisterGone(definition);
        }

        @Override
        public void update(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                           @NotNull ReadFolder<ProjectDebugAdapterModel> folder) {
            adapters.reload(definition, folder.model(), folder.revision(), folder.path());
        }

        @Override
        public @Nullable ProjectUserDefinedDebugAdapterServerDefinition register(
                @NotNull ReadFolder<ProjectDebugAdapterModel> folder) {
            return adapters.register(folder.model(), folder.path(), folder.revision());
        }

        @Override
        public @Nullable String refusalOf(@NotNull ReadFolder<ProjectDebugAdapterModel> folder) {
            return adapters.refusalOf(folder.model(), folder.path());
        }

        @Override
        public void notifyDuplicate(@NotNull ReadFolder<ProjectDebugAdapterModel> folder,
                                    @NotNull ProjectUserDefinedDebugAdapterServerDefinition definition) {
            ProjectServersLoader.this.notifyDuplicate(DEBUG_ADAPTERS_FOLDER, folder, definition,
                    definition.getDisplayName(),
                    DAPBundle.message("dap.project.duplicate.id",
                            StringUtil.escapeXmlEntities(folder.name()),
                            StringUtil.escapeXmlEntities(Objects.requireNonNull(folder.keptBy())),
                            StringUtil.escapeXmlEntities(definition.getDisplayName())),
                    DAPBundle.message("dap.project.duplicate.id.write"),
                    () -> outcomeOf(adapters.writeId(definition)),
                    DAPBundle.message("dap.project.duplicate.id.unregistered",
                            StringUtil.escapeXmlEntities(definition.getDisplayName())));
        }
    }
}

