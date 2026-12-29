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

import com.google.gson.JsonElement;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.ReadOnlyModificationException;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.ReadonlyStatusHandler;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.LSPNotificationConstants;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.templates.JsonFileTexts;
import com.redhat.devtools.lsp4ij.templates.ServerFolderNames;
import com.redhat.devtools.lsp4ij.templates.ServerTemplate;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Writes the folder of a language server or of a debug adapter which a project shares in {@code .lsp4ij/} (#2588), as
 * {@link ProjectLanguageServers} and {@link ProjectDebugAdapters} do it.
 */
@ApiStatus.Internal
final class ProjectServerFolders {

    // The write of a folder which runs now, in the write action of its command, or null: the documents which it saves
    // send events of the VFS whose requestor is the manager of the documents, which the watcher of .lsp4ij tells by
    // this one. Not of its thread: since 2026.3, the VFS tells the asynchronous listeners of the events of a write
    // action on a pooled thread, to which it hands the write action while it waits. As no other write action runs
    // meanwhile, the events of the files and the directories which it changes which are told while it is set are those
    // of the write; a listener of the write may save another document meanwhile, as another file of its folder, or one
    // of the folder of another server, whose events aren't
    private static volatile @Nullable Writing writing;

    // The asynchronous refreshes of folders which refreshThen started in tests and which haven't ended, which a test
    // waits for before its next write ({@link #isRefreshing})
    private static final AtomicInteger refreshes = new AtomicInteger();

    private ProjectServerFolders() {
    }

    /**
     * The write of a folder which runs now.
     *
     * @param requestor the requestor of the write, as the store of the language servers of a project.
     * @param paths     the files and the directories which it changes, with {@code /} as separator, as the VFS gives
     *                  the paths of its events.
     */
    private record Writing(@NotNull Object requestor, @NotNull List<String> paths) {

        /**
         * Returns this write, which changes the files or the directories of the given paths in the given folder too.
         *
         * @param folder the folder.
         * @param paths  the paths in the folder, with {@code /} as separator, or an empty one for the folder itself.
         */
        @NotNull Writing with(@NotNull Path folder, @NotNull Collection<String> paths) {
            List<String> all = new ArrayList<>(this.paths);
            paths.forEach(path -> all.add(FileUtil.toSystemIndependentName(
                    (path.isEmpty() ? folder : folder.resolve(path)).toString())));
            return new Writing(requestor, List.copyOf(all));
        }

        /**
         * Returns true if the file or the directory of the given path, as the VFS gives it, is one which this write
         * changes: a file which it writes, creates or deletes, or a directory which it creates, or deletes, also as it
         * puts back what it changed once it failed.
         */
        boolean changes(@NotNull String path) {
            return paths.stream().anyMatch(changed -> FileUtil.pathsEqual(changed, path));
        }
    }

    /**
     * Returns true if the write of a folder by the given requestor runs now, in the write action of its command, and
     * changes the file or the directory of the given path: the events of the VFS of that path which are told then, on
     * whichever thread the VFS tells them, also those of the documents which it saves, whose requestor is the manager of
     * the documents, are those of LSP4IJ, which {@link ProjectServersWatcher} doesn't load again. Those of another
     * file, as one whose document a listener of the save of one of the write saves meanwhile, aren't.
     *
     * @param requestor the requestor of the write, as the store of the language servers of a project.
     * @param path      the path of the file or the directory of an event, as the VFS gives it.
     * @return true if that requestor writes a folder now, which changes that path.
     */
    static boolean isWriting(@NotNull Object requestor, @NotNull String path) {
        var write = writing;
        return write != null && write.requestor() == requestor && write.changes(path);
    }

    /**
     * Returns true if a write of a folder runs now, of any requestor and any path, and marks the changes which it
     * makes, as a test tells of an event which isn't one of it ({@link ProjectServersWatcher}): it is set in the write
     * action of the write only, and not while the write refreshes the directories above a new folder, whose changes
     * aren't its own ({@link #outsideOfTheWrite}).
     */
    static boolean isAWriteRunning() {
        return writing != null;
    }

    /**
     * Returns true if an asynchronous refresh of a folder which {@link #refreshThen} started in a test hasn't ended,
     * with what runs after it: as the one which a write which failed as its folder changed starts. A test waits for it
     * before its next write: since 2026.3, the IDE writes the files of a write to disk in the background, once the VFS
     * has them, and the refresh could see them half written, as a change which isn't one of the write.
     */
    @TestOnly
    static boolean isRefreshing() {
        return refreshes.get() > 0;
    }

    /**
     * Adds the files or the directories of the given paths in the given folder to those which the write which runs now
     * changes, before it changes them, as the directories which it creates as it goes.
     *
     * @param folder the folder.
     * @param paths  the paths in the folder, with {@code /} as separator, or an empty one for the folder itself.
     */
    private static void markAsWritten(@NotNull Path folder, @NotNull Collection<String> paths) {
        var write = writing;
        if (write != null) {
            writing = write.with(folder, paths);
        }
    }

    /**
     * Runs the given refresh of the VFS in a write of a folder, as one which finds the directories above a new folder,
     * outside of the mark of the write: what it finds, which another process changed, isn't a change of LSP4IJ, and
     * the watcher of {@code .lsp4ij} loads it.
     */
    private static <T> T outsideOfTheWrite(@NotNull Supplier<T> refresh) {
        Writing outer = writing;
        writing = null;
        try {
            return refresh.get();
        } finally {
            writing = outer;
        }
    }

    /**
     * Makes the given folder have the given files, in one command, which the undo of the IDE and its local history
     * keep, through their document when an editor has one. A file which the VCS locks is checked out first; nothing
     * changes, the documents included, if it can't be, or if a file or a directory which would change is read-only. A
     * write which fails part way, as on a full disk, puts back what it changed before, the documents included, and
     * deletes the folder if it created it, and the directories above it which it created, unless another file is in
     * them by then. Nothing is written either if the folder no longer has the revision which the write was made
     * against, in the VFS and on disk, where a change made outside of the IDE may not have reached the VFS yet: a file
     * of the format which changed, or which was added or deleted, also one which the write leaves as it is, or the
     * folder, which was created or deleted since; the failure has the revision which the write found instead. Nor if a
     * file which would change, or be deleted, has a document with changes which the user typed and didn't save, which
     * the write would otherwise lose or save; also once the write began, as by a listener of a change which the write
     * made before, which changed the file, or typed in its document: what the write changed is put back, and that
     * change stays. Nor if the folder was moved, as by a listener, or a file which would change, or be deleted, was
     * moved out of it, also with a copy put in its place, which the write would otherwise not go to. Nor if the write
     * is no longer current by the time its command runs, as when its server was replaced while a dialog asked to check
     * out a file: it then writes nothing, without failing. Nor if the project was closed then.
     *
     * @param project     the project of the folder.
     * @param folderPath  the folder, which may not exist yet.
     * @param folder      the folder, or null if it doesn't exist.
     * @param baseline    the revision of the folder which {@code content} was made against: the one which the model
     *                    of the server was made from, or the one which the page of its settings writes against.
     * @param format      which files of the folder LSP4IJ reads and writes.
     * @param content     the files of the folder.
     * @param current     tells whether the write is still the one to make, in its command, before anything changes.
     * @param readInIde   reads the files of the folder again through the VFS, which exists, as the format has them.
     * @param commandName the name of the command, as the undo of the IDE shows it.
     * @param requestor   the requestor of the VFS events, which tells the writes of LSP4IJ from those of others.
     * @return true if the folder was written, false if nothing was, as the write was no longer current.
     * @throws IOException if nothing could be written, as a {@link FolderWriteException} for a cause which the user is
     *                     told in its own words ({@link FolderWriteFailure}); the files which a write that failed part
     *                     way couldn't put back are suppressed {@link LanguageServerFolderContent.NotPutBackException}s.
     */
    static boolean write(@NotNull Project project,
                         @NotNull Path folderPath,
                         @Nullable VirtualFile folder,
                         @NotNull FolderRevision baseline,
                         @NotNull FolderRevision.Format format,
                         @NotNull LanguageServerFolderContent content,
                         @NotNull BooleanSupplier current,
                         @NotNull ThrowableComputable<Map<String, String>, IOException> readInIde,
                         @NotNull String commandName,
                         @NotNull Object requestor) throws IOException {
        if (folder == null && baseline.exists()) {
            // Deleted since the revision was read, unless the VFS hasn't seen it yet, which then has none of its files
            throw changedDuringTheWrite(folderPath, format, baseline, Map.of());
        }
        // The files which would change, and those which would be deleted, by their paths in the folder
        Map<String, VirtualFile> changed = new LinkedHashMap<>();
        Map<String, VirtualFile> deleted = new LinkedHashMap<>();
        if (folder != null) {
            content.files().forEach((path, text) -> {
                // By its exact name, as the write finds it, not a file of the name in another case, which the VFS gives
                // where the file system ignores the case
                VirtualFile file = LanguageServerFolderContent.find(folder, path);
                // Against the file, as the write of the folder compares: a document which has the new text, unsaved, is
                // saved, rather than its file written beside it
                if (file != null && !text.equals(baseline.files().get(path))) {
                    changed.put(path, file);
                }
            });
            for (String path : content.deletions()) {
                VirtualFile file = content.files().containsKey(path)
                        ? null
                        : LanguageServerFolderContent.find(folder, path);
                if (file != null) {
                    deleted.put(path, file);
                }
            }
        }
        Map<String, VirtualFile> touched = new LinkedHashMap<>(changed);
        touched.putAll(deleted);
        List<VirtualFile> touchedFiles = List.copyOf(touched.values());
        // Before a file is checked out
        checkNoUnsavedChanges(touchedFiles);
        // A file which the VCS locks, as with Perforce, is checked out, or the user is told why it can't be
        var status = ReadonlyStatusHandler.getInstance(project).ensureFilesWritable(touchedFiles);
        if (status.hasReadonlyFiles()) {
            throw FolderWriteException.of(FolderWriteFailure.Kind.READ_ONLY, status.getReadonlyFilesMessage());
        }
        // The dialog which asks to check out a file lets other events run, which may have changed the folder: as a pull
        // which added a file of the format whose name differs from that of a new file of the write only by case, which
        // is a change of the folder, rather than a file which the check would ask the user to rename
        if (folder != null) {
            checkUnchanged(folderPath, folder, format, baseline, touched, readInIde);
        }
        // Then each change of the folder is checked, before a document changes: a new file needs a directory which can
        // be written, or created, and so does a deletion, which the VCS doesn't check out
        var folderWrite = folder != null ? content.check(folder) : null;
        if (folder == null) {
            checkCanCreate(folderPath);
        }
        // The dialog which asks to check out a file lets other events run, which may have closed the project: the
        // command wouldn't run, and the platform would report it as an error
        if (project.isDisposed()) {
            throw FolderWriteException.projectClosed(project);
        }
        Boolean written = WriteCommandAction.writeCommandAction(project)
                .withName(commandName)
                .compute(() -> {
                    // A dialog which asks to check out a file lets other events run, and so do the listeners of the
                    // command: the server may have been replaced by then, whose folder this write isn't, or an
                    // installer may have set another command than the one which the write has
                    if (!current.getAsBoolean()) {
                        return false;
                    }
                    // The folder may no longer have the revision which the write was made against, as the listeners of
                    // the command run before it: a change saved since would be lost, so nothing is written, and the
                    // write fails. So does a change on disk which the VFS hasn't seen, as one made outside of the IDE,
                    // whose file the VFS would give as it had it, a file of the format which was added, which the write
                    // wouldn't see, and a folder which was missing, and which exists now
                    if (folder != null) {
                        checkUnchanged(folderPath, folder, format, baseline, touched, readInIde);
                    } else if (LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath) != null) {
                        throw changedDuringTheWrite(folderPath, format, baseline, null);
                    }
                    // Nor has the user typed in an editor since, while a dialog asked to check out a file
                    checkNoUnsavedChanges(touchedFiles);
                    // If a write fails, what changed before it is undone, the last change first, as the write of the
                    // folder undoes its own: nothing changes, the documents included
                    List<LanguageServerFolderContent.Undo> undos = new ArrayList<>();
                    // The content of the files which their documents saved, as the saves left it
                    Map<String, byte[]> savedThroughDocuments = new HashMap<>();
                    // That of a write which runs this one, as from a listener of its events, which goes on once this
                    // one is done
                    Writing outer = writing;
                    // The files which it changes through their documents, and those of the write of the folder: a new
                    // folder adds its own as it creates them
                    Set<String> paths = new LinkedHashSet<>(changed.keySet());
                    if (folderWrite != null) {
                        paths.addAll(folderWrite.paths());
                    }
                    writing = new Writing(requestor, List.of()).with(folderPath, paths);
                    try {
                        var documents = FileDocumentManager.getInstance();
                        for (var change : changed.entrySet()) {
                            // An open file takes the text through its document, which would otherwise differ from it
                            String path = change.getKey();
                            VirtualFile file = change.getValue();
                            var document = documents.getCachedDocument(file);
                            if (document != null) {
                                // As the write found it, in its file and in its document: a listener of a change which
                                // the write made before may have changed either since, which the write would lose
                                if (!Objects.equals(baseline.files().get(path),
                                        LanguageServerFolderContent.text(file.contentsToByteArray()))) {
                                    throw new LanguageServerFolderContent.ChangedDuringTheWriteException(path, folder);
                                }
                                if (documents.isDocumentUnsaved(document)) {
                                    throw FolderWriteException.unsaved(file.getPresentableUrl());
                                }
                                byte[] previousContent = file.contentsToByteArray();
                                String previousText = document.getText();
                                String text = StringUtil.convertLineSeparators(content.files().get(path));
                                // The text and the content which this write gave the document and its file, once its
                                // save, if any, changed them further, as by removing trailing spaces
                                var ours = new AtomicReference<>(new Written(text, previousContent));
                                undos.add(new LanguageServerFolderContent.Undo(file.getPresentableUrl(), () -> {
                                    // Not a change which a listener made since, as while another document was saved,
                                    // which stays: the write can't put back its own then
                                    if (!ours.get().text().contentEquals(document.getImmutableCharSequence())
                                            || !Arrays.equals(ours.get().content(), file.contentsToByteArray())) {
                                        throw new IOException("Changed since the write changed it");
                                    }
                                    // The document, which is saved, takes the content of the file back, and then the
                                    // text which it had. A file which still has its content, as when a plugin vetoed
                                    // the save of its document, isn't written: a write under an unsaved document is a
                                    // conflict, which keeps the document from being saved and asks the user whether
                                    // to reload it
                                    if (!Arrays.equals(previousContent, file.contentsToByteArray())) {
                                        file.setBinaryContent(previousContent, -1, -1, requestor);
                                    }
                                    if (!previousText.contentEquals(document.getImmutableCharSequence())) {
                                        document.setText(previousText);
                                    }
                                    // Which was saved, as its file has its text: not a change of the user's, which the
                                    // next write would refuse, as when a plugin vetoed the save of the new text
                                    if (documents.isDocumentUnsaved(document)) {
                                        documents.reloadFromDisk(document);
                                    }
                                }));
                                document.setText(text);
                                documents.saveDocument(document);
                                if (documents.isDocumentUnsaved(document)) {
                                    // A plugin can keep a document from being saved (FileDocumentSynchronizationVetoer),
                                    // and the write of the folder would then write the file beside it
                                    throw new IOException("Couldn't save " + file.getPresentableUrl());
                                }
                                byte[] saved = file.contentsToByteArray();
                                ours.set(new Written(document.getText(), saved));
                                savedThroughDocuments.put(path, saved);
                            }
                        }
                        if (folderWrite != null) {
                            // A save may have changed the files of the documents further, as by removing trailing
                            // spaces: they take the content of the write, if they still have the one of their save
                            folderWrite.apply(requestor, savedThroughDocuments);
                        } else {
                            var newFolderWrite = content.check(createFolder(folderPath, format, baseline, requestor,
                                    undos));
                            markAsWritten(folderPath, newFolderWrite.paths());
                            newFolderWrite.apply(requestor);
                        }
                    } catch (IOException | RuntimeException e) {
                        // A runtime failure, as of a document which a plugin made read-only, leaves the folder half
                        // written just as well
                        LanguageServerFolderContent.undo(undos, e);
                        if (e instanceof LanguageServerFolderContent.ChangedDuringTheWriteException) {
                            // With the revision which the folder has once the write is undone, which keeps the change
                            var changedDuring = changedDuringTheWrite(folderPath, format, baseline, null);
                            // The files which the undo couldn't put back, which the failure tells, as it reads them
                            // from its own suppressed errors
                            for (Throwable notPutBack : e.getSuppressed()) {
                                if (notPutBack instanceof LanguageServerFolderContent.NotPutBackException) {
                                    changedDuring.addSuppressed(notPutBack);
                                }
                            }
                            changedDuring.addSuppressed(e);
                            throw changedDuring;
                        }
                        throw e;
                    } finally {
                        writing = outer;
                    }
                    return true;
                });
        if (written == null) {
            // The command didn't run, which it doesn't once the project is closed
            throw FolderWriteException.projectClosed(project);
        }
        return written;
    }

    /**
     * Returns the keys of the names of the folders in the given folder, as the disk has them
     * ({@link ServerFolderNames#folderNameKey}), which a new folder doesn't take: none if it doesn't exist.
     *
     * @param folders the folder of the servers of a kind, as {@code .lsp4ij/lsp}.
     * @return the keys of the names of its folders.
     * @throws IOException if it can't be listed.
     */
    static @NotNull Set<String> usedFolderNames(@NotNull Path folders) throws IOException {
        if (!Files.isDirectory(folders)) {
            return Set.of();
        }
        Set<String> used = new HashSet<>();
        try (var children = Files.list(folders)) {
            children.forEach(child -> used.add(ServerFolderNames.folderNameKey(child.getFileName().toString())));
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
        return used;
    }

    /**
     * Returns the folder which a new server of the given name gets in the given folder: one of the name, without the
     * characters which a file system refuses, which none of the given folders has, or with a suffix such as
     * {@code " (2)"}.
     *
     * @param folders the folder of the servers of a kind, as {@code .lsp4ij/lsp}.
     * @param used    the keys of the names of its folders ({@link #usedFolderNames}), which this doesn't change.
     * @param name    the name of the server.
     * @return the new folder.
     */
    static @NotNull Path newFolder(@NotNull Path folders, @NotNull Set<String> used, @Nullable String name) {
        return folders.resolve(ServerFolderNames.allocateUniqueFolderName(name, new HashSet<>(used)));
    }

    /**
     * Returns the folder which a new server of the given name gets in the given folder, as it is on disk now
     * ({@link #newFolder(Path, Set, String)}).
     *
     * @throws IOException if the folder can't be listed.
     */
    static @NotNull Path newFolder(@NotNull Path folders, @Nullable String name) throws IOException {
        return newFolder(folders, usedFolderNames(folders), name);
    }

    /**
     * Deletes the given folder of a server, with its files, in one command, through the VFS, so that the local history
     * of the IDE keeps them, as the user removes a server from the settings. A file of the folder which the VCS locks
     * is checked out first; nothing is deleted if it can't be, nor if a file of the folder has a document with changes
     * which the user typed and didn't save, which the deletion would lose, nor if the folder got a file which wasn't
     * checked so, as by an event while a dialog asked to check out a file: it changed. Nor if the folder was moved
     * since, as renamed by a listener, which keeps the folder of the VFS, while another one, or none, takes its path:
     * it changed too, and the folder which moved isn't the one to delete. A folder which is gone already is deleted.
     * The events of the VFS which the deletion sends are those of LSP4IJ, which {@link ProjectServersWatcher} doesn't
     * load again ({@link #isWriting}).
     *
     * @param project     the project of the folder.
     * @param folderPath  the folder.
     * @param commandName the name of the command, as the local history of the IDE shows it.
     * @param requestor   the requestor of the VFS events, which tells the writes of LSP4IJ from those of others.
     * @throws IOException if the folder couldn't be deleted, as a {@link FolderWriteException} for a cause which the
     *                     user is told in its own words ({@link FolderWriteFailure}), with the files which a deletion
     *                     that stopped part of the way deleted already, as those which a failed write couldn't put back
     *                     ({@link FolderWriteFailure#notPutBack()}).
     */
    static void delete(@NotNull Project project,
                       @NotNull Path folderPath,
                       @NotNull String commandName,
                       @NotNull Object requestor) throws IOException {
        // Without a revision, no file is read: any format does
        delete(project, folderPath, null, FolderRevision.Format.LANGUAGE_SERVER, () -> true, commandName, requestor);
    }

    /**
     * Deletes the given folder of a server, as {@link #delete(Project, Path, String, Object)} does, only if it still
     * has the given revision, in the VFS and on disk, as Move to IDE, which gives the IDE the values of the model
     * which was made from that revision: nothing is deleted if the folder no longer has it, as once a pull changed it,
     * which loads once the modal Settings dialog closes, and the deletion fails as
     * {@link FolderWriteFailure.Kind#CHANGED}, or {@link FolderWriteFailure.Kind#DELETED} for a folder which is gone,
     * rather than delete a change which the model doesn't have.
     *
     * @param revision the revision which the folder must have, or null to delete it as it is.
     * @param format   which files of the folder LSP4IJ reads, those which the revision has.
     * @param owned    true while the server which the folder is deleted for is still the one of its id, asked again in
     *                 the command: one which a listener, or a dialog which asked to check out a file, unregistered and
     *                 replaced with another one of the same folder meanwhile no longer owns it, and the folder of the
     *                 other one isn't deleted, which fails as {@link FolderWriteFailure.Kind#CHANGED}.
     * @return true if the folder was deleted, and false if it was gone from its path already, which only a deletion
     * without a revision completes with: a pull may have renamed it.
     * @throws IOException as {@link #delete(Project, Path, String, Object)} does, if the folder no longer has the
     *                     revision, and if a file of the revision isn't in UTF-8, whose characters the caller, which
     *                     keeps the values of its model, doesn't have.
     */
    static boolean delete(@NotNull Project project,
                       @NotNull Path folderPath,
                       @Nullable FolderRevision revision,
                       @NotNull FolderRevision.Format format,
                       @NotNull BooleanSupplier owned,
                       @NotNull String commandName,
                       @NotNull Object requestor) throws IOException {
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath);
        if (folder == null) {
            if (revision != null && revision.exists()) {
                // Deleted since the revision was read, unless the VFS hasn't seen it yet, which then has none of its
                // files
                throw changedDuringTheWrite(folderPath, format, revision, Map.of());
            }
            return false;
        }
        List<VirtualFile> files = filesOf(folder);
        // First, as the change which the user made, which the revision doesn't have either
        checkNoUnsavedChanges(files);
        if (revision != null) {
            // Before a file is checked out
            checkUnchanged(folderPath, folder, format, revision, Map.of(), () -> readInIde(folder, format));
            LanguageServerFolderContent.checkUtf8(folder, revision.files().keySet());
        }
        var status = ReadonlyStatusHandler.getInstance(project).ensureFilesWritable(files);
        if (status.hasReadonlyFiles()) {
            throw FolderWriteException.of(FolderWriteFailure.Kind.READ_ONLY, status.getReadonlyFilesMessage());
        }
        // The dialog which asks to check out a file lets other events run, which may have closed the project
        if (project.isDisposed()) {
            throw FolderWriteException.projectClosed(project);
        }
        Boolean deleted = WriteCommandAction.writeCommandAction(project)
                .withName(commandName)
                .compute(() -> {
                    if (!owned.getAsBoolean()) {
                        // Unregistered meanwhile, as by a listener of the command, or while a dialog asked to check
                        // out a file, and maybe replaced with another server of the folder, which keeps it
                        throw FolderWriteException.of(FolderWriteFailure.Kind.CHANGED,
                                "The server of the folder " + folderPath + " changed before its deletion");
                    }
                    if (folder.isValid()) {
                        // Nor has the user typed in an editor since, while a dialog asked to check out a file
                        checkNoUnsavedChanges(filesOf(folder));
                    }
                    if (revision != null) {
                        // As the listeners of the command, or a dialog which asked to check out a file, may have
                        // changed it, moved it, or deleted it
                        checkUnchanged(folderPath, folder, format, revision, Map.of(),
                                () -> readInIde(folder, format));
                    } else if (!folder.isValid()) {
                        if (Files.exists(folderPath, LinkOption.NOFOLLOW_LINKS)) {
                            // Deleted, and another folder put at its path, which isn't the one to delete
                            throw FolderWriteException.of(FolderWriteFailure.Kind.CHANGED,
                                    "The folder " + folderPath + " was replaced before its deletion");
                        }
                        // Gone, as the user wanted it, or renamed
                        return false;
                    } else if (!folder.equals(LocalFileSystem.getInstance().findFileByNioFile(folderPath))) {
                        // Moved, as renamed by a listener, which the folder of the VFS follows: the folder which moved
                        // isn't the one to delete, and the path has another one, or none
                        throw FolderWriteException.of(FolderWriteFailure.Kind.CHANGED,
                                "The folder " + folderPath + " was moved before its deletion");
                    } else if (!Files.exists(folderPath, LinkOption.NOFOLLOW_LINKS)) {
                        // Gone, or renamed, on disk, which the VFS hasn't seen yet: it reads the folder again, and the
                        // change loads, which a deletion of LSP4IJ wouldn't
                        folder.refresh(true, true);
                        return false;
                    }
                    // Nor has the folder a file which wasn't checked, as one which another event added meanwhile
                    var current = filesOf(folder);
                    if (!files.containsAll(current)) {
                        throw FolderWriteException.of(FolderWriteFailure.Kind.CHANGED,
                                "The folder " + folderPath + " has files which it didn't have before its deletion");
                    }
                    Writing outer = writing;
                    // The deletion of the folder sends one event, of the folder
                    writing = new Writing(requestor, List.of()).with(folderPath, List.of(""));
                    try {
                        folder.delete(requestor);
                    } catch (IOException e) {
                        // A deletion which stops at a file which can't be deleted, as one which another process holds
                        // open on Windows, has deleted others before it, which the user is told of, as they aren't put
                        // back
                        for (var file : current) {
                            if (!Files.exists(file.toNioPath(), LinkOption.NOFOLLOW_LINKS)) {
                                e.addSuppressed(new LanguageServerFolderContent.NotPutBackException(
                                        file.getPresentableUrl(), e));
                            }
                        }
                        throw e;
                    } finally {
                        writing = outer;
                    }
                    return true;
                });
        // The command doesn't run once the project is closed
        return Boolean.TRUE.equals(deleted);
    }

    /**
     * Returns the files of the given folder which LSP4IJ reads, by their paths in the folder, as the VFS has them, as
     * a revision of the given format has them.
     */
    private static @NotNull Map<String, String> readInIde(@NotNull VirtualFile folder,
                                                          @NotNull FolderRevision.Format format) throws IOException {
        return switch (format) {
            case LANGUAGE_SERVER -> LanguageServerFolderContent.read(folder).files();
            case DEBUG_ADAPTER -> DebugAdapterFolderContent.read(folder).files();
        };
    }

    /**
     * Returns the files of the given folder, in its folders too, as the VFS has them.
     */
    private static @NotNull List<VirtualFile> filesOf(@NotNull VirtualFile folder) {
        List<VirtualFile> files = new ArrayList<>();
        VfsUtilCore.iterateChildrenRecursively(folder, null, file -> {
            if (!file.isDirectory()) {
                files.add(file);
            }
            return true;
        });
        return files;
    }

    /**
     * Checks that the given folder still has the given revision, which the write was made against, in the VFS and on
     * disk, and that it is still the folder of its path, with the files which the write changes or deletes, by their
     * paths: a folder which a listener renamed, and whose copy it put in its place, isn't the one which the write
     * would go to, nor is a file which it moved out of the folder one of the folder.
     *
     * @param touched the files which the write changes or deletes, by their paths in the folder, as the write found
     *                them.
     * @throws FolderWriteException if the folder changed, or can't be read again.
     */
    private static void checkUnchanged(@NotNull Path folderPath,
                                       @NotNull VirtualFile folder,
                                       @NotNull FolderRevision.Format format,
                                       @NotNull FolderRevision baseline,
                                       @NotNull Map<String, VirtualFile> touched,
                                       @NotNull ThrowableComputable<Map<String, String>, IOException> readInIde)
            throws IOException {
        // A file which would change, or be deleted, and which was replaced since, as by a listener, is another one: its
        // document isn't the one which was checked for unsaved changes
        boolean replaced = !folder.isValid()
                || !folder.equals(LocalFileSystem.getInstance().findFileByNioFile(folderPath))
                || touched.entrySet().stream().anyMatch(file -> !file.getValue().isValid()
                || !file.getValue().equals(LanguageServerFolderContent.find(folder, file.getKey())));
        Map<String, String> inIde = replaced ? null : readInIde.compute();
        if (inIde == null || !inIde.equals(baseline.files())
                || !baseline.equals(FolderRevision.readFromDisk(folderPath, format))) {
            throw changedDuringTheWrite(folderPath, format, baseline, inIde);
        }
    }

    /**
     * Returns why the write of the given folder failed, which the given error, which isn't a cancellation, tells, once
     * it is logged: unsaved changes, which the user saves or discards, without a stack trace; a document which a plugin
     * made read-only, as a file which can't be written, as a warning; any other runtime error as an error, as it is a
     * bug. The write put back what it changed, but the files which its suppressed errors name.
     *
     * @param error  the error of the write.
     * @param logger the logger of the caller.
     * @param server the server of the folder, as the log names it.
     * @param folder the folder.
     * @return why the folder wasn't written, which the user is told.
     */
    static @NotNull FolderWriteFailure failureOf(@NotNull Exception error,
                                                 @NotNull Logger logger,
                                                 @NotNull String server,
                                                 @NotNull Path folder) {
        var failure = FolderWriteFailure.of(error);
        if (failure.kind() == FolderWriteFailure.Kind.UNSAVED) {
            // As common as a file which the user is editing
            logger.info("The folder '{}' of {} isn't written: {}", folder, server, error.getMessage());
        } else if (error instanceof RuntimeException && !(error instanceof ReadOnlyModificationException)) {
            logger.error("Couldn't write the folder '{}' of {}", folder, server, error);
        } else {
            logger.warn("Couldn't write the folder '{}' of {}", folder, server, error);
        }
        return failure;
    }

    /**
     * Returns why the removal of the given folder of the server of the given id failed, which the given error of its
     * deletion against a revision tells, as {@link #failureOf} does, or null if nothing is left to delete: the folder
     * is gone already, as a pull deleted it while the modal Settings dialog held its load, which unregisters the server
     * once the dialog closes, and the removal completes now. Unless another folder of the servers of its kind has the
     * id of the server, as the one which the pull renamed the folder to, which the server takes once the pull loads:
     * the removal fails then as {@link FolderWriteFailure.Kind#RENAMED}, with that folder, rather than leave the
     * server to come back from it.
     *
     * @param error    the error of the deletion, which isn't a cancellation.
     * @param logger   the logger of the caller.
     * @param server   the server of the folder, as the log names it.
     * @param folder   the folder.
     * @param serverId the id of the server.
     * @param format   the kind of the server, as its revision has it.
     * @return why the folder wasn't removed, or null if it is gone.
     */
    static @Nullable FolderWriteFailure failureOfRemoval(@NotNull Project project,
                                                         @NotNull Exception error,
                                                         @NotNull Logger logger,
                                                         @NotNull String server,
                                                         @NotNull Path folder,
                                                         @NotNull String serverId,
                                                         @NotNull FolderRevision.Format format) {
        var failure = FolderWriteFailure.of(error);
        if (failure.kind() != FolderWriteFailure.Kind.DELETED || !failure.notPutBack().isEmpty()) {
            return failureOf(error, logger, server, folder);
        }
        return failureOfMissing(project, logger, server, folder, serverId, format);
    }

    /**
     * Returns why the removal of the given folder of the server of the given id, which is gone from its path, can't
     * complete, or null if it can, as {@link #failureOfRemoval} says: the folder was deleted, or it was renamed, and
     * the server would come back from the folder which has its id now. A folder without an id in its
     * {@code template.json}, whose name gives it, has another id once it is renamed, and is taken for a deleted one.
     */
    static @Nullable FolderWriteFailure failureOfMissing(@NotNull Project project,
                                                         @NotNull Logger logger,
                                                         @NotNull String server,
                                                         @NotNull Path folder,
                                                         @NotNull String serverId,
                                                         @NotNull FolderRevision.Format format) {
        Path renamed;
        try {
            renamed = folderOfTheId(folder, serverId, format);
        } catch (IOException | UncheckedIOException e) {
            // Without the others, a folder which a pull renamed would be taken for one which it deleted
            return failureOf(e instanceof UncheckedIOException unchecked ? unchecked.getCause() : e, logger, server,
                    folder);
        }
        if (renamed == null) {
            logger.info("The folder '{}' of {} is gone already: it is removed", folder, server);
            return null;
        }
        logger.info("The folder '{}' of {} was renamed to '{}': it isn't removed", folder, server, renamed);
        return new FolderWriteFailure(FolderWriteFailure.Kind.RENAMED, StoredInRow.folderText(project, renamed),
                List.of());
    }

    /**
     * Returns the folder of the servers of the kind of the given folder, on disk, other than the given one, whose
     * {@code template.json} gives a server the given id, as a load reads it: its {@code id}, or the id which the name
     * of a folder without one gives. Null if none has.
     *
     * @throws IOException if the folders can't be listed, or a {@code template.json} can't be read.
     */
    private static @Nullable Path folderOfTheId(@NotNull Path folder,
                                                @NotNull String serverId,
                                                @NotNull FolderRevision.Format format) throws IOException {
        Path folders = folder.getParent();
        if (folders == null || !Files.isDirectory(folders)) {
            return null;
        }
        String kind = format == FolderRevision.Format.LANGUAGE_SERVER
                ? ProjectServersLoader.LANGUAGE_SERVERS_FOLDER
                : ProjectServersLoader.DEBUG_ADAPTERS_FOLDER;
        try (var children = Files.list(folders)) {
            for (var child : children.toList()) {
                Path template = child.resolve(ServerTemplate.TEMPLATE_FILE_NAME);
                if (child.equals(folder) || !Files.isRegularFile(template)) {
                    continue;
                }
                // As a load of the folder reads it, also when it isn't in UTF-8
                JsonElement json = JsonFileTexts.parse(
                        LanguageServerFolderContent.text(Files.readAllBytes(template)));
                String id = json != null && json.isJsonObject()
                        ? LanguageServerFolderReader.string(json.getAsJsonObject().get(ServerTemplate.ID_JSON_PROPERTY))
                        : null;
                String idOfTheFolder = LanguageServerFolderReader.isServerId(id)
                        ? id
                        : LanguageServerFolderReader.folderId(kind, String.valueOf(child.getFileName()));
                if (serverId.equals(idOfTheFolder)) {
                    return child;
                }
            }
        }
        return null;
    }

    /**
     * Tells the user that the given folder couldn't be written, and why, with what to do, for a write which no dialog
     * tells of, as one in the background. The command of an installer which isn't written is used on this machine
     * still, and written the next time the installer runs, which the user is told. Unsaved changes, which are the
     * user's own to save or discard, are a warning; anything else is an error.
     *
     * @param project     the project of the folder.
     * @param title       the name of the server of the folder.
     * @param folder      the folder.
     * @param failure     why it couldn't be written.
     * @param ofInstaller true for the write of the command which an installer set.
     */
    static void notifyWriteFailed(@NotNull Project project,
                                  @NotNull String title,
                                  @NotNull Path folder,
                                  @NotNull FolderWriteFailure failure,
                                  boolean ofInstaller) {
        String name = StringUtil.escapeXmlEntities(title);
        String folderText = StringUtil.escapeXmlEntities(folder.toString());
        String detail = StringUtil.escapeXmlEntities(failure.detail());
        String message;
        if (ofInstaller) {
            message = switch (failure.kind()) {
                case READ_ONLY -> LanguageServerBundle.message("language.server.project.installer.write.readOnly",
                        name, folderText, detail);
                // A rename, which only a removal tells apart, changed the folder for a write
                case CHANGED, RENAMED -> LanguageServerBundle.message(
                        "language.server.project.installer.write.changed", name, folderText);
                case DELETED -> LanguageServerBundle.message("language.server.project.installer.write.deleted",
                        name, folderText);
                case REFRESHING -> LanguageServerBundle.message(
                        "language.server.project.installer.write.refreshing", name, folderText, detail);
                case UNSAVED -> LanguageServerBundle.message("language.server.project.installer.write.unsaved",
                        name, folderText, detail);
                case OTHER -> LanguageServerBundle.message("language.server.project.installer.write.failed",
                        name, folderText, detail);
            };
        } else {
            message = switch (failure.kind()) {
                case READ_ONLY -> LanguageServerBundle.message("language.server.project.write.failed.readOnly",
                        folderText, detail);
                case CHANGED, RENAMED -> LanguageServerBundle.message("language.server.project.write.failed.changed",
                        folderText);
                case DELETED -> LanguageServerBundle.message("language.server.project.write.failed.deleted",
                        folderText);
                case REFRESHING -> LanguageServerBundle.message("language.server.project.write.failed.refreshing",
                        folderText, detail);
                case UNSAVED -> LanguageServerBundle.message("language.server.project.write.failed.unsaved",
                        folderText, detail);
                case OTHER -> LanguageServerBundle.message("language.server.project.write.failed", folderText,
                        detail);
            };
        }
        message = FolderWriteFailure.asSentence(message);
        if (!failure.notPutBack().isEmpty()) {
            message += " " + LanguageServerBundle.message("language.server.project.write.notPutBack",
                    StringUtil.escapeXmlEntities(String.join(", ", failure.notPutBack())), folderText);
        }
        if (ofInstaller) {
            message += " " + LanguageServerBundle.message("language.server.project.installer.write.next", name);
        }
        var type = failure.kind() == FolderWriteFailure.Kind.UNSAVED
                ? NotificationType.WARNING
                : NotificationType.ERROR;
        Notifications.Bus.notify(new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID, title,
                message, type), project);
    }

    /**
     * Returns the failure of a write whose folder no longer has the given revision, which the write was made against,
     * with the revision which it has on disk instead: one which is no longer on disk was deleted. A folder which can't
     * be read again fails the write with the cause, rather than as changed, which an Apply again wouldn't mend; and so
     * does one which has the revision on disk, which the VFS hasn't read yet, unless it, or a file which the write
     * changes or deletes, was replaced by one of the same files, which an Apply again writes. The VFS reads the folder
     * again in any case, so that the next write reads it as the disk has it, rather than as the VFS had it.
     *
     * @param inIde the files of the folder as the VFS has them, which the failure names if the VFS hasn't read those of
     *              the disk yet, or null if the folder, or a file which the write changes or deletes, was replaced, or
     *              changed during the write.
     */
    private static @NotNull FolderWriteException changedDuringTheWrite(@NotNull Path folderPath,
                                                                       @NotNull FolderRevision.Format format,
                                                                       @NotNull FolderRevision baseline,
                                                                       @Nullable Map<String, String> inIde) {
        refreshThen(folderPath, null);
        FolderRevision found;
        try {
            found = FolderRevision.readFromDisk(folderPath, format);
        } catch (IOException e) {
            return FolderWriteException.unreadable(folderPath, e);
        }
        if (!found.equals(baseline) || inIde == null) {
            return FolderWriteException.changed(folderPath, found);
        }
        // The files which the VFS has otherwise
        Set<String> paths = new TreeSet<>(baseline.files().keySet());
        paths.addAll(inIde.keySet());
        paths.removeIf(path -> Objects.equals(baseline.files().get(path), inIde.get(path)));
        return FolderWriteException.refreshing(folderPath,
                paths.isEmpty() ? String.valueOf(folderPath.getFileName()) : String.join(", ", paths));
    }

    /**
     * Asks the VFS to read the given folder again, asynchronously, as inside the command of a write, and then runs the
     * given task.
     *
     * @param folderPath the folder.
     * @param then       what runs once the VFS read the folder again, or null.
     */
    static void refreshThen(@NotNull Path folderPath, @Nullable Runnable then) {
        VirtualFile folder = LocalFileSystem.getInstance().findFileByNioFile(folderPath);
        boolean inVfs = folder != null && folder.isValid();
        // Counted in tests only, which wait for the refresh (isRefreshing), and only that of a folder which the VFS or
        // the disk has, which the refresh reads. Given something to run after it, the VFS does more for a refresh,
        // which LSP4IJ doesn't ask for: a write action also if it finds no change, and a warning if it has no file
        boolean counted = ApplicationManager.getApplication().isUnitTestMode()
                && (inVfs || Files.exists(folderPath));
        Runnable finish = then;
        if (counted) {
            refreshes.incrementAndGet();
            finish = () -> {
                try {
                    if (then != null) {
                        then.run();
                    }
                } finally {
                    refreshes.decrementAndGet();
                }
            };
        }
        try {
            if (inVfs) {
                folder.refresh(true, true, finish);
            } else {
                LocalFileSystem.getInstance().refreshNioFiles(List.of(folderPath), true, true, finish);
            }
        } catch (RuntimeException | Error e) {
            if (counted) {
                // No refresh which would end
                refreshes.decrementAndGet();
            }
            throw e;
        }
    }

    /**
     * Checks that none of the given files has a document with changes which the user typed and didn't save: a write
     * which changed the file would lose them, or save them with its own, and so would one which deleted it.
     *
     * @throws FolderWriteException for the first file which has unsaved changes.
     */
    private static void checkNoUnsavedChanges(@NotNull List<VirtualFile> files) throws FolderWriteException {
        var documents = FileDocumentManager.getInstance();
        for (VirtualFile file : files) {
            var document = documents.getCachedDocument(file);
            if (document != null && documents.isDocumentUnsaved(document)) {
                throw FolderWriteException.unsaved(file.getPresentableUrl());
            }
        }
    }

    /**
     * Checks that the given folder, which doesn't exist, can be created: the deepest directory above it which exists
     * must be writable.
     */
    private static void checkCanCreate(@NotNull Path folderPath) throws IOException {
        Path existingPath = folderPath.getParent();
        VirtualFile existing = null;
        while (existingPath != null && (existing = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(existingPath)) == null) {
            existingPath = existingPath.getParent();
        }
        if (existing == null || !existing.isWritable()) {
            throw FolderWriteException.of(FolderWriteFailure.Kind.READ_ONLY, "Can't create " + folderPath);
        }
    }

    private static @Nullable VirtualFile findOutsideOfTheWrite(@NotNull Path path) {
        return outsideOfTheWrite(() -> LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path));
    }

    /**
     * Creates the given folder, and the directories above it which don't exist, with the given requestor of the events,
     * as for the files of the folder.
     *
     * @param folderPath the path of the folder.
     * @param format     which files of the folder LSP4IJ reads and writes.
     * @param baseline   the revision which the write was made against, of a missing folder.
     * @param requestor  the requestor of the VFS events.
     * @param undos      what undoes each change of the write, which the deletion of each directory created is added
     *                   to.
     * @return the folder.
     * @throws IOException as a {@link FolderWriteException} of {@link FolderWriteFailure.Kind#CHANGED} if the folder
     *                     exists, which another process created since the write found it missing.
     */
    private static @NotNull VirtualFile createFolder(@NotNull Path folderPath,
                                                     @NotNull FolderRevision.Format format,
                                                     @NotNull FolderRevision baseline,
                                                     @NotNull Object requestor,
                                                     @NotNull List<LanguageServerFolderContent.Undo> undos) throws IOException {
        Path existingPath = folderPath;
        VirtualFile existing = null;
        List<String> names = new ArrayList<>();
        while (existingPath != null && (existing = findOutsideOfTheWrite(existingPath)) == null) {
            Path name = existingPath.getFileName();
            if (name != null) {
                names.add(0, name.toString());
            }
            existingPath = existingPath.getParent();
        }
        if (existing == null) {
            throw new IOException("Can't create " + folderPath);
        }
        if (names.isEmpty()) {
            // Created since the write found it missing: its files aren't the ones which the write was made from
            throw changedDuringTheWrite(folderPath, format, baseline, null);
        }
        VirtualFile folder = existing;
        Path created = existingPath;
        for (int i = 0; i < names.size(); i++) {
            boolean last = i == names.size() - 1;
            if (last && Files.exists(folderPath, LinkOption.NOFOLLOW_LINKS)) {
                // Created on disk as the directories above it were, as by a listener of their creation, where the VFS
                // hasn't seen it yet: the VFS would take it as the new folder, and the write would go over its files
                throw changedDuringTheWrite(folderPath, format, baseline, null);
            }
            // Its events are the write's, and those of its deletion if the write fails
            created = created.resolve(names.get(i));
            markAsWritten(created, List.of(""));
            folder = folder.createChildDirectory(requestor, names.get(i));
            // Once the files which the write created in it are deleted, and only if it is empty then: the folder which
            // got a file of another process or of a listener meanwhile keeps it, and isn't put back; a directory above
            // it which got another folder, or has the folder, keeps it without a word, as other folders share it
            undos.add(last
                    ? LanguageServerFolderContent.Undo.deletionOfDirectory(folder)
                    : LanguageServerFolderContent.Undo.deletionIfEmptyOf(folder));
        }
        return folder;
    }

    /**
     * The text and the content which a write gave a document and its file.
     *
     * @param text    the text of the document.
     * @param content the content of the file.
     */
    private record Written(@NotNull String text, byte @NotNull [] content) {
    }
}
