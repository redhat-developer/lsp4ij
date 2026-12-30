/*******************************************************************************
 * Copyright (c) 2019-2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 * FalsePattern - Order-independent doApplyEdits
 ******************************************************************************/
package com.redhat.devtools.lsp4ij;

import com.intellij.lang.Language;
import com.intellij.lang.LanguageUtil;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.application.ex.ApplicationInfoEx;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.command.undo.BasicUndoableAction;
import com.intellij.openapi.command.undo.UndoManager;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.RangeMarker;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.fileEditor.TextEditor;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.BaseProjectDirectories;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectUtil;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.Trinity;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.*;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiWhiteSpace;
import com.redhat.devtools.lsp4ij.client.features.FileUriSupport;
import com.redhat.devtools.lsp4ij.internal.SimpleLanguageUtils;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.internal.uri.UriConverterManager;

import static com.redhat.devtools.lsp4ij.internal.ApplicationUtils.runCancellableReadAction;
import com.redhat.devtools.lsp4ij.usages.LocationData;
import org.apache.commons.io.FileUtils;
import org.eclipse.lsp4j.*;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Utilities class for LSP.
 */
public class LSPIJUtils {

    private static final Logger LOGGER = LoggerFactory.getLogger(LSPIJUtils.class);

    public static final String HASH_SEPARATOR = "#";

    private static final String ENCODED_HASH_SEPARATOR = "%23";

    /**
     * Helper record to track original index of TextEdit for stable sorting.
     */
    private record IndexedTextEdit(int index, TextEdit edit) {}

    /**
     * Sort text edits by position, preserving array order for edits at the same position
     * as required by LSP spec.
     *
     * @param edits the text edits to sort
     * @return a new sorted list of text edits
     */
    private static List<TextEdit> sortTextEdits(List<? extends TextEdit> edits) {
        // No need to sort if there's 0 or 1 edit
        if (edits.size() <= 1) {
            return new ArrayList<>(edits);
        }

        // Create indexed entries to preserve original order for edits at the same position
        List<IndexedTextEdit> indexedEdits = new ArrayList<>(edits.size());
        for (int i = 0; i < edits.size(); i++) {
            indexedEdits.add(new IndexedTextEdit(i, edits.get(i)));
        }

        // Sort text edits by position, then by index when positions are equal.
        // The index preserves the original array order for same-position edits,
        // as required by the LSP spec.
        indexedEdits.sort(Comparator
            .comparingInt((IndexedTextEdit e) -> e.edit.getRange().getStart().getLine())
            .thenComparingInt(e -> e.edit.getRange().getStart().getCharacter())
            .thenComparingInt((IndexedTextEdit e) -> e.index));

        // Extract sorted edits
        List<TextEdit> result = new ArrayList<>(indexedEdits.size());
        for (IndexedTextEdit indexed : indexedEdits) {
            result.add(indexed.edit);
        }
        return result;
    }

    /**
     * Open the LSP location in an editor.
     * <p>
     * Not used but declared to support backward compatibility.
     * </p>
     *
     * @param location the LSP location.
     * @param project  the project.
     * @return true if the file was opened and false otherwise.
     */
    public static boolean openInEditor(@Nullable Location location,
                                       @NotNull Project project) {
        return openInEditor(location, null, project);
    }

    /**
     * Open the LSP location in an editor.
     *
     * @param location       the LSP location.
     * @param fileUriSupport the file Uri support.
     * @param project        the project.
     * @return true if the file was opened and false otherwise.
     */
    public static boolean openInEditor(@Nullable Location location,
                                       @Nullable FileUriSupport fileUriSupport,
                                       @NotNull Project project) {
        if (location == null) {
            return false;
        }
        return openInEditor(location.getUri(), location.getRange() != null ? location.getRange().getStart() : null, fileUriSupport, project);
    }

    /**
     * Open the given fileUri with the given position in an editor.
     * <p>
     * Not used but declared to support backward compatibility.
     * </p>
     *
     * @param fileUri  the file Uri.
     * @param position the position.
     * @param project  the project.
     * @return true if the file was opened and false otherwise.
     */
    public static boolean openInEditor(@NotNull String fileUri,
                                       @Nullable Position position,
                                       @NotNull Project project) {
        return openInEditor(fileUri, position, null, project);
    }

    /**
     * Open the given fileUri with the given position in an editor.
     *
     * @param fileUri        the file Uri.
     * @param position       the position.
     * @param fileUriSupport the file Uri support.
     * @param project        the project.
     * @return true if the file was opened and false otherwise.
     */
    public static boolean openInEditor(@NotNull String fileUri,
                                       @Nullable Position position,
                                       @Nullable FileUriSupport fileUriSupport,
                                       @NotNull Project project) {
        return openInEditor(fileUri, position, true, fileUriSupport, project);
    }

    /**
     * Open the given fileUri with the given position in an editor.
     * <p>
     * Not used but declared to support backward compatibility.
     * </p>
     *
     * @param fileUri     the file Uri.
     * @param position    the position.
     * @param focusEditor true if editor will take the focus and false otherwise.
     * @param project     the project.
     * @return true if the file was opened and false otherwise.
     */
    public static boolean openInEditor(@NotNull String fileUri,
                                       @Nullable Position position,
                                       boolean focusEditor,
                                       @NotNull Project project) {
        return openInEditor(fileUri, position, focusEditor, null, project);
    }

    /**
     * Open the given fileUri with the given position in an editor.
     *
     * @param fileUri        the file Uri.
     * @param position       the position.
     * @param focusEditor    true if editor will take the focus and false otherwise.
     * @param fileUriSupport the file Uri support.
     * @param project        the project.
     * @return true if the file was opened and false otherwise.
     */
    public static boolean openInEditor(@NotNull String fileUri,
                                       @Nullable Position position,
                                       boolean focusEditor,
                                       @Nullable FileUriSupport fileUriSupport,
                                       @NotNull Project project) {
        return openInEditor(fileUri, position, focusEditor, false, fileUriSupport, project);
    }

    /**
     * Open the given fileUrl in an editor.
     * <p>
     * Not used but declared to support backward compatibility.
     * </p>
     *
     * <p>
     * the following syntax is supported for fileUrl:
     *     <ul>
     *         <li>file:///C:/Users/username/foo.txt</li>
     *         <li>C:/Users/username/foo.txt</li>
     *         <li>file:///C:/Users/username/foo.txt#L1:5</li>
     *     </ul>
     * </p>
     *
     * @param fileUri            the file Uri to open.
     * @param position           the position.
     * @param focusEditor        true if editor will take the focus and false otherwise.
     * @param createFileIfNeeded true if file must be created if doesn't exist and false otherwise.
     * @param project            the project.
     * @return true if file Url can be opened and false otherwise.
     */
    public static boolean openInEditor(@NotNull String fileUri,
                                       @Nullable Position position,
                                       boolean focusEditor,
                                       boolean createFileIfNeeded,
                                       @NotNull Project project) {
        return openInEditor(fileUri, position, focusEditor, createFileIfNeeded, null, project);
    }

    /**
     * Open the given fileUrl in an editor.
     *
     * <p>
     * the following syntax is supported for fileUrl:
     *     <ul>
     *         <li>file:///C:/Users/username/foo.txt</li>
     *         <li>C:/Users/username/foo.txt</li>
     *         <li>file:///C:/Users/username/foo.txt#L1:5</li>
     *     </ul>
     * </p>
     *
     * @param fileUri            the file Uri to open.
     * @param startPosition      the start position.
     * @param endPosition        the end position to make it selected.
     * @param focusEditor        true if editor will take the focus and false otherwise.
     * @param createFileIfNeeded true if file must be created if doesn't exist and false otherwise.
     * @param fileUriSupport     the file Uri support.
     * @param project            the project.
     * @return true if file Url can be opened and false otherwise.
     */
    public static boolean openInEditor(@NotNull String fileUri,
                                       @Nullable Position startPosition,
                                       @Nullable Position endPosition,
                                       boolean focusEditor,
                                       boolean createFileIfNeeded,
                                       @Nullable FileUriSupport fileUriSupport,
                                       @NotNull Project project) {
        if (startPosition == null) {
            // Try to get position information from the fileUri
            // ex :
            // - file:///c:/Users/azerr/Downloads/simpleTest/simpleTest/yes.lua#L2
            // - file:///c:/Users/azerr/Downloads/simpleTest/simpleTest/yes.lua#L2:5
            // - file:///c%3A/Users/azerr/Downloads/simpleTest/simpleTest/yes.lua%23L2
            String findHash = HASH_SEPARATOR;
            int hashIndex = fileUri.lastIndexOf(findHash);
            if (hashIndex == -1) {
                findHash = ENCODED_HASH_SEPARATOR;
                hashIndex = fileUri.lastIndexOf(findHash);
            }
            boolean hasPosition = hashIndex > 0 && hashIndex != fileUri.length() - 1;
            if (hasPosition) {
                startPosition = toPosition(fileUri.substring(hashIndex + findHash.length()));
                fileUri = fileUri.substring(0, hashIndex);
            }
        }
        VirtualFile file = FileUriSupport.findFileByUri(fileUri, fileUriSupport);
        if (file == null && createFileIfNeeded) {
            // The file doesn't exist,
            // open a dialog to confirm the creation of the file.
            final String uri = fileUri;
            if (ApplicationManager.getApplication().isDispatchThread()) {
                return createFileAndOpenInEditor(uri, project);
            } else {
                AtomicBoolean result = new AtomicBoolean(false);
                ApplicationManager.getApplication().invokeAndWait(() -> {
                    result.set(createFileAndOpenInEditor(uri, project));
                });
                return result.get();
            }
        }
        return openInEditor(file, startPosition, endPosition, focusEditor, project);
    }

    /**
     * Open the given fileUrl in an editor and make the range selected.
     *
     * @param fileUri            the file Uri to open.
     * @param position           the start position.
     * @param focusEditor        true if editor will take the focus and false otherwise.
     * @param createFileIfNeeded true if file must be created if doesn't exist and false otherwise.
     * @param fileUriSupport     the file Uri support.
     * @param project            the project.
     * @return true if file Url can be opened and false otherwise.
     */
    public static boolean openInEditor(@NotNull String fileUri,
                                       @Nullable Position position,
                                       boolean focusEditor,
                                       boolean createFileIfNeeded,
                                       @Nullable FileUriSupport fileUriSupport,
                                       @NotNull Project project) {
        return openInEditor(fileUri, position, null, focusEditor, createFileIfNeeded, fileUriSupport, project);
    }

    private static boolean createFileAndOpenInEditor(@NotNull String fileUri, @NotNull Project project) {
        int result = Messages.showYesNoDialog(LanguageServerBundle.message("lsp.create.file.confirm.dialog.message", fileUri),
                LanguageServerBundle.message("lsp.create.file.confirm.dialog.title"), Messages.getQuestionIcon());
        if (result == Messages.YES) {
            try {
                // Create file
                VirtualFile newFile = LSPIJUtils.createFile(fileUri);
                if (newFile != null) {
                    // Open it in an editor
                    return LSPIJUtils.openInEditor(newFile, null, project);
                }
            } catch (Exception e) {
                Messages.showErrorDialog(LanguageServerBundle.message("lsp.create.file.error.dialog.message", fileUri, e.getMessage()),
                        LanguageServerBundle.message("lsp.create.file.error.dialog.title"));
            }
        }
        return false;
    }

    /**
     * Convert position String 'L1:2' to an LSP {@link Position} and null otherwise.
     *
     * @param positionString the position string (ex: 'L1:2')
     * @return position String 'L1:2' to an LSP {@link Position} and null otherwise.
     */
    private static Position toPosition(String positionString) {
        if (positionString == null || positionString.isEmpty()) {
            return null;
        }
        if (positionString.charAt(0) != 'L') {
            return null;
        }
        positionString = positionString.substring(1, positionString.length());
        String[] positions = positionString.split(":");
        if (positions.length == 0) {
            return null;
        }
        int line = toInt(0, positions) - 1; // Line numbers should be 1-based
        int character = toInt(1, positions);
        return new Position(line, character);
    }

    private static int toInt(int index, String[] positions) {
        if (index < positions.length) {
            try {
                return Integer.valueOf(positions[index]);
            } catch (Exception e) {
            }
        }
        return 0;
    }

    /**
     * Open the given file with the given position in an editor.
     *
     * @param file     the file.
     * @param position the position.
     * @param project  the project.
     * @return true if the file was opened and false otherwise.
     */
    public static boolean openInEditor(@Nullable VirtualFile file,
                                       @Nullable Position position,
                                       @NotNull Project project) {
        return openInEditor(file, position, true, project);
    }

    /**
     * Open the given file with the given position in an editor.
     *
     * @param file          the file.
     * @param startPosition the start position.
     * @param endPosition   the end position to make it selected.
     * @param focusEditor   true if editor will take the focus and false otherwise.
     * @param project       the project.
     * @return true if the file was opened and false otherwise.
     */
    public static boolean openInEditor(@Nullable VirtualFile file,
                                       @Nullable Position startPosition,
                                       @Nullable Position endPosition,
                                       boolean focusEditor,
                                       @NotNull Project project) {
        if (file != null) {
            final Document document = startPosition != null ? LSPIJUtils.getDocument(file) : null;
            if (ApplicationManager.getApplication().isDispatchThread()) {
                return doOpenInEditor(file, startPosition, endPosition, document, focusEditor, project);
            } else {
                AtomicBoolean result = new AtomicBoolean(false);
                ApplicationManager.getApplication().invokeAndWait(() -> {
                    result.set(doOpenInEditor(file, startPosition, endPosition, document, focusEditor, project));
                });
                return result.get();
            }
        }
        return false;
    }

    /**
     * Open the given file with the given position in an editor.
     *
     * @param file        the file.
     * @param position    the position.
     * @param focusEditor true if editor will take the focus and false otherwise.
     * @param project     the project.
     * @return true if the file was opened and false otherwise.
     */
    public static boolean openInEditor(@Nullable VirtualFile file,
                                       @Nullable Position position,
                                       boolean focusEditor,
                                       @NotNull Project project) {
        return openInEditor(file, position, null, focusEditor, project);
    }

    private static boolean doOpenInEditor(@NotNull VirtualFile file,
                                          @Nullable Position startPosition,
                                          @Nullable Position endPosition,
                                          @Nullable Document document,
                                          boolean focusEditor,
                                          @NotNull Project project) {
        // With OpenFileDescriptor.navigateInEditor, which opens the file's editor as FileEditorManager.openFile and
        // openTextEditor did, which 2026.3 deprecates for suspend functions which 2025.3 doesn't have
        if (startPosition == null) {
            return new OpenFileDescriptor(project, file).navigateInEditor(project, true);
        } else {
            if (document != null) {
                int startOffset = LSPIJUtils.toOffset(startPosition, document);
                OpenFileDescriptor desc = new OpenFileDescriptor(project, file, startOffset);
                var editor = desc.navigateInEditor(project, focusEditor)
                        && FileEditorManager.getInstance(project).getSelectedEditor(file) instanceof TextEditor textEditor
                        ? textEditor.getEditor()
                        : null;
                if (editor != null && endPosition != null && !startPosition.equals(endPosition)) {
                    var endOffset = LSPIJUtils.toOffset(endPosition, document);
                    editor.getSelectionModel().setSelection(startOffset, endOffset);
                    editor.getCaretModel().moveToOffset(endOffset);
                }
                return editor != null;
            }
            return false;
        }
    }

    @NotNull
    public static Language getFileLanguage(@NotNull PsiFile file) {
        // file.getLanguage() returns the initial file language
        // but doesn't take care of the LanguageSubstitutor
        // In IJ Quarkus, HTML file language becomes Qute file language by using the QuteLanguageSubstitutor
        // - file.getLanguage() -> HTML language
        // - file.getViewProvider().getBaseLanguage() -> Qute language
        return file.getViewProvider().getBaseLanguage();
    }

    /**
     * Returns the file language of the given file and null otherwise.
     *
     * @param file    the file.
     * @param project the project.
     * @return the file language of the given file and null otherwise.
     */
    @Nullable
    public static Language getFileLanguage(@NotNull VirtualFile file, @NotNull Project project) {
        if (ApplicationManager.getApplication().isReadAccessAllowed()) {
            return doGetFileLanguage(file, project);
        }
        return runCancellableReadAction(() -> doGetFileLanguage(file, project), project);
    }

    @Nullable
    private static Language doGetFileLanguage(@NotNull VirtualFile file, @NotNull Project project) {
        return LanguageUtil.getLanguageForPsi(project, file);
    }

    /**
     * Returns the Uri of the virtual file corresponding to the specified document.
     *
     * @param document the document for which the virtual file is requested.
     * @return the Uri of the file, or null if the document wasn't created from a virtual file.
     */
    public static @Nullable URI toUri(@NotNull Document document) {
        VirtualFile file = getFile(document);
        return file != null ? toUri(file) : null;
    }

    public static @NotNull URI toUri(@NotNull File file) {
        return UriConverterManager.getInstance().toUri(file);
    }

    public static @Nullable URI toUri(@NotNull PsiFile psiFile) {
        VirtualFile file = getFile(psiFile);
        return file != null ? toUri(file) : null;
    }

    public static @NotNull URI toUri(@NotNull VirtualFile file) {
        return UriConverterManager.getInstance().toUri(file);
    }

    public static @Nullable String toUriAsString(@NotNull PsiFile psFile) {
        VirtualFile file = psFile.getVirtualFile();
        return file != null ? toUriAsString(file) : null;
    }

    public static @NotNull String toUriAsString(@NotNull VirtualFile file) {
        return Objects.requireNonNull(FileUriSupport.toString(file, null));
    }

    /**
     * Returns the virtual file corresponding to the specified document.
     *
     * @param document the document for which the virtual file is requested.
     * @return the file, or null if the document wasn't created from a virtual file.
     */
    public static @Nullable VirtualFile getFile(@NotNull Document document) {
        return getFile(document, null);
    }

    /**
     * Returns the virtual file corresponding to the specified document.
     *
     * @param document         the document for which the virtual file is requested.
     * @param parentDisposable the parent disposable to expire the read action when disposed, or null to use ApplicationManager.
     * @return the file, or null if the document wasn't created from a virtual file.
     */
    public static @Nullable VirtualFile getFile(@NotNull Document document, @Nullable Disposable parentDisposable) {
        if (ApplicationManager.getApplication().isReadAccessAllowed()) {
            return FileDocumentManager.getInstance().getFile(document);
        }
        Disposable disposable = parentDisposable != null ? parentDisposable : ApplicationManager.getApplication();
        return runCancellableReadAction(() -> FileDocumentManager.getInstance().getFile(document), disposable);
    }

    /**
     * Returns the Psi file corresponding to the virtual file in the given project.
     *
     * @param file    the virtual file.
     * @param project the project.
     * @return the Psi file corresponding to the virtual file in the given project.
     */
    public static @Nullable PsiFile getPsiFile(@NotNull VirtualFile file, @NotNull Project project) {
        if (ApplicationManager.getApplication().isReadAccessAllowed()) {
            return doGetPsiFile(file, project);
        }
        return runCancellableReadAction(() -> doGetPsiFile(file, project), project);
    }

    /**
     * Returns the Psi file corresponding to the virtual file in the given project. Must be called in a Read Action.
     *
     * @param file    the virtual file.
     * @param project the project.
     * @return the Psi file corresponding to the virtual file in the given project.
     */
    private static @Nullable PsiFile doGetPsiFile(@NotNull VirtualFile file, @NotNull Project project) {
        // Prevent PsiManager.findFile from logging a nasty error if file is not valid.
        return (file.isValid()) ? PsiManager.getInstance(project).findFile(file) : null;
    }


    /**
     * Returns the virtual file corresponding to the PSI file.
     *
     * @param psiFile the PSI file
     * @return the virtual file, or {@code null} if the file exists only in memory.
     */
    public static @Nullable VirtualFile getFile(@NotNull PsiFile psiFile) {
        return psiFile.getVirtualFile();
    }

    /**
     * Returns the virtual file corresponding to the PSI element.
     *
     * @param element the PSI element
     * @return the virtual file, or {@code null} if the file exists only in memory.
     */
    public static @Nullable VirtualFile getFile(@NotNull PsiElement element) {
        PsiFile psFile = element.getContainingFile();
        return psFile != null ? getFile(psFile) : null;
    }

    /**
     * Returns the document corresponding to the virtual file.
     *
     * @param file the virtual file
     * @return the document corresponding to the virtual file, or {@code null} if no document could be found
     */
    public static @Nullable Document getDocument(@NotNull VirtualFile file) {
        return getDocument(file, null);
    }

    /**
     * Returns the document corresponding to the virtual file.
     *
     * @param file             the virtual file
     * @param parentDisposable the parent disposable to expire the read action when disposed, or null to use ApplicationManager.
     * @return the document corresponding to the virtual file, or {@code null} if no document could be found
     */
    public static @Nullable Document getDocument(@NotNull VirtualFile file, @Nullable Disposable parentDisposable) {
        if (ApplicationManager.getApplication().isReadAccessAllowed()) {
            return FileDocumentManager.getInstance().getDocument(file);
        }
        Disposable disposable = parentDisposable != null ? parentDisposable : ApplicationManager.getApplication();
        return runCancellableReadAction(() -> FileDocumentManager.getInstance().getDocument(file), disposable);
    }

    /**
     * Returns the document corresponding to the PSI element
     *
     * @param element the PSI element
     * @return the document corresponding to the PSI element, or {@code null} if no document could be found, or the
     * element is no longer valid
     */
    public static @Nullable Document getDocument(@NotNull PsiElement element) {
        if (ApplicationManager.getApplication().isReadAccessAllowed()) {
            return doGetDocument(element);
        }
        return runCancellableReadAction(() -> doGetDocument(element), element.getProject());
    }

    private static @Nullable Document doGetDocument(@NotNull PsiElement element) {
        // An element that is no longer valid, as the PSI of a file which the IDE has made anew, may throw when asked for
        // its file, as the PSI of a class file and stub-based PSI do (#2709)
        if (!element.isValid()) {
            return null;
        }
        PsiFile psiFile = element.getContainingFile();
        return psiFile != null ? psiFile.getViewProvider().getDocument() : null;
    }

    /**
     * Returns the @{@link Document} associated to the given @{@link URI}, or <code>null</code> if there's no match.
     *
     * @param documentUri the uri of the Document to return
     * @return the @{@link Document} associated to <code>documentUri</code>, or <code>null</code>
     */
    public static @Nullable Document getDocument(@Nullable URI documentUri) {
        if (documentUri == null) {
            return null;
        }
        VirtualFile documentFile = findResourceFor(documentUri.toASCIIString());
        return documentFile != null ? getDocument(documentFile) : null;
    }

    @Nullable
    public static Module getModule(@Nullable VirtualFile file, @NotNull Project project) {
        if (file == null) {
            return null;
        }
        if (ApplicationManager.getApplication().isReadAccessAllowed()) {
            return ProjectFileIndex.getInstance(project).getModuleForFile(file, false);
        }
        return runCancellableReadAction(() -> ProjectFileIndex.getInstance(project).getModuleForFile(file, false), project);
    }

    /**
     * Returns a valid offset from the given position in the given document even if position is invalid.
     *
     * <ul>
     *     <li>If a line number is negative, it defaults to 0.</li>
     *     <li>If a line number is greater than the number of lines in a document, it defaults back to the number of lines in the document.</li>
     *     <li>If the character value is greater than the line length it defaults back to the line length</li>
     * </ul>
     *
     * @param position the LSP position.
     * @param document the IJ document.
     * @return a valid offset from the given position in the given document.
     */
    public static int toOffset(@NotNull Position position, @NotNull Document document) {
        return toOffset(position.getLine(), position.getCharacter(), document);
    }

    public static int toOffset(int line, int character, @NotNull Document document) {
        // See https://github.com/microsoft/vscode-languageserver-node/blob/8e625564b531da607859b8cb982abb7cdb2fbe2e/textDocument/src/main.ts#L304

        // Adjust position line/character according to this comment https://github.com/microsoft/vscode-languageserver-node/blob/ed3cd0f78c1495913bda7318ace2be7f968008af/textDocument/src/main.ts#L26
        if (line >= document.getLineCount()) {
            // The line number is greater than the number of lines in a document, it defaults back to the number of lines in the document.
            return document.getTextLength();
        } else if (line < 0) {
            // The line number is negative, it defaults to 0.
            return 0;
        }
        int lineOffset = document.getLineStartOffset(line);
        int nextLineOffset = document.getLineEndOffset(line);
        // If the character value is greater than the line length it defaults back to the line length
        // Handle the common LSP pattern where Integer.MAX_VALUE indicates "end of line" as a special case.
        if (character == Integer.MAX_VALUE) {
            return nextLineOffset;
        }
        return Math.max(Math.min(lineOffset + character, nextLineOffset), lineOffset);
    }

    /**
     * Returns the LSP position from the given offset in the given document.
     *
     * @param offset   the offset.
     * @param document the document.
     * @return the LSP position from the given offset in the given document.
     */
    @NotNull
    public static Position toPosition(int offset, @NotNull Document document) {
        // Adjust offset
        offset = Math.max(Math.min(offset, document.getTextLength()), 0);
        int line = document.getLineNumber(offset);
        int character = offset - document.getLineStartOffset(line);
        return new Position(line, character);
    }

    @NotNull
    public static List<WorkspaceFolder> toWorkspaceFolders(@NotNull Project project,
                                                           @NotNull FileUriSupport fileUriSupport) {
        Set<VirtualFile> roots = getRoots(project);
        List<WorkspaceFolder> workspaceFolders = new ArrayList<>(roots.size());
        for (var root : roots) {
            String workspaceUri = FileUriSupport.toString(root, fileUriSupport);
            if (workspaceUri != null) {
                WorkspaceFolder folder = new WorkspaceFolder();
                folder.setUri(workspaceUri);
                folder.setName(root.getName());
                workspaceFolders.add(folder);
            }
        }
        return workspaceFolders;
    }

    public static URI toUri(Module module) {
        VirtualFile[] roots = ModuleRootManager.getInstance(module).getContentRoots();
        if (roots.length > 0) {
            return toUri(roots[0]);
        }
        VirtualFile moduleDir = ProjectUtil.guessModuleDir(module);
        if (moduleDir != null) {
            return toUri(moduleDir);
        }
        return toUri(module.getProject());
    }

    /**
     * Return top-level directories which contain files related to the project.
     *
     * @param project the project.
     * @return top-level directories which contain files related to the project.
     */
    @NotNull
    public static Set<VirtualFile> getRoots(Project project) {
        return BaseProjectDirectories.Companion.getBaseDirectories(project);
    }

    public static URI toUri(Project project) {
        VirtualFile[] roots = ProjectRootManager.getInstance(project).getContentRoots();
        if (roots.length > 0) {
            return toUri(roots[0]);
        }
        VirtualFile projectDir = ProjectUtil.guessProjectDir(project);
        if (projectDir == null) {//Most likely when running tests
            String baseDir = project.getBasePath();
            if (baseDir == null) {
                return null;//It's the default project, we're probably screwed
            }
            return toUri(new File(baseDir));
        }
        return toUri(projectDir);
    }

    public static Range toRange(TextRange range, Document document) {
        return new Range(LSPIJUtils.toPosition(range.getStartOffset(), document), LSPIJUtils.toPosition(range.getEndOffset(), document));
    }

    public static @Nullable TextRange toTextRange(@NotNull Range range, @NotNull Document document) {
        return toTextRange(range, document, null, false, -1);
    }

    @ApiStatus.Internal
    public static @Nullable TextRange toTextRange(@NotNull Range range, @NotNull Document document, int docLengthPrefetched) {
        return toTextRange(range, document, null, false, docLengthPrefetched);
    }

    /**
     * Returns the IJ {@link TextRange} from the given LSP range and null otherwise.
     *
     * @param range    the LSP range to convert.
     * @param document the document.
     * @return the IJ {@link TextRange} from the given LSP range and null otherwise.
     * @deprecated use {@link #toTextRange(Range, Document, PsiFile, boolean)}, which takes the PSI file too.
     */
    @Deprecated(since = "0.6.0", forRemoval = true)
    @ApiStatus.ScheduledForRemoval(inVersion = "0.32.0")
    public static @Nullable TextRange toTextRange(@NotNull Range range,
                                                  @NotNull Document document,
                                                  boolean adjust) {
        return toTextRange(range, document, null, adjust, -1);
    }

    /**
     * Returns the IJ {@link TextRange} from the given LSP range and null otherwise.
     *
     * @param range    the LSP range to convert.
     * @param document the document.
     * @param file     the PsiFile or null otherwise.
     * @return the IJ {@link TextRange} from the given LSP range and null otherwise.
     */
    public static @Nullable TextRange toTextRange(@NotNull Range range,
                                                  @NotNull Document document,
                                                  @Nullable PsiFile file,
                                                  boolean adjust) {
        return toTextRange(range, document, file, adjust, -1);
    }

    private static @Nullable TextRange toTextRange(@NotNull Range range,
                                                   @NotNull Document document,
                                                   @Nullable PsiFile file,
                                                   boolean adjust,
                                                   int docLengthPrefetched) {
        try {
            int docLength = docLengthPrefetched >= 0 ? docLengthPrefetched : document.getTextLength();
            int start = LSPIJUtils.toOffset(range.getStart(), document);
            int end = LSPIJUtils.toOffset(range.getEnd(), document);
            if (start > end || end > docLength) {
                // Language server reports invalid range, ignore it.
                return null;
            }
            if (start != end) {
                return new TextRange(start, end);
            }
            if (!adjust) {
                // No adjustment, the TextRange with start/end offset is invalid
                return null;
            }
            // Select token at current offset, if possible
            TextRange tokenRange = getWordRangeAt(document, file, start);
            if (tokenRange != null) {
                return tokenRange;
            }
            // Adjust the end offset if the offset is not at the end of the line.
            if (!isEndOfLine(document, range.getEnd().getLine(), start)) {
                end++;
            }
            return new TextRange(start, end);
        } catch (IndexOutOfBoundsException e) {
            // Language server reports invalid diagnostic, ignore it.
            LOGGER.warn("Invalid LSP text range", e);
            return null;
        }
    }

    private static boolean isEndOfLine(@NotNull Document document, int line, int offset) {
        return offset == document.getLineEndOffset(line);
    }

    /**
     * Returns the word range from the document at given offset and null otherwise.
     *
     * <code><pre>
     *  - fo|o bar -> [foo]
     *  - fo|o.bar() -> [foo]
     *  - foo.b|ar() -> [bar]
     *  - foo.bar(|) -> null
     *  - foo  |  bar -> null
     * </pre></code>
     *
     * @param document
     * @param offset
     * @return the word range from the document at given offset and null otherwise.
     * @deprecated use {@link #getWordRangeAt(Document, PsiFile, int)}, which takes the PSI file too.
     */
    @Deprecated(since = "0.6.0", forRemoval = true)
    @ApiStatus.ScheduledForRemoval(inVersion = "0.32.0")
    @Nullable
    public static TextRange getWordRangeAt(@NotNull Document document,
                                           int offset) {
        return getWordRangeAt(document, null, offset);
    }

    /**
     * Returns the word range from the document at given offset and null otherwise.
     *
     * <code><pre>
     *  - fo|o bar -> [foo]
     *  - fo|o.bar() -> [foo]
     *  - foo.b|ar() -> [bar]
     *  - foo.bar(|) -> null
     *  - foo  |  bar -> null
     * </pre></code>
     *
     * @param document the document.
     * @param file     the PsiFile or null otherwise.
     * @param offset   the offset.
     * @return the word range from the document at given offset and null otherwise.
     */
    @Nullable
    public static TextRange getWordRangeAt(@NotNull Document document,
                                           @Nullable PsiFile file,
                                           int offset) {
        if (offset > document.getTextLength()) {
            offset = document.getTextLength() - 1;
        }
        if (file != null && !SimpleLanguageUtils.isSupported(file.getLanguage())) {
            // It is not TextMate, TEXT file (since those language doesn't tokenize the file)
            // Try to use the PsiElement text range found at the given offset
            TextRange textRange = findBestTextRangeAt(file, offset);
            if (textRange != null) {
                return textRange;
            }
        }

        int start = getLeftOffsetOfPart(document, offset);
        int end = getRightOffsetOfPart(document, offset);
        return (start < end) ? new TextRange(start, end) : null;
    }

    private static TextRange findBestTextRangeAt(@Nullable PsiFile file, int offset) {
        PsiElement element = file != null ? file.findElementAt(Math.max(offset - 1, 0)) : null;
        if (element != null) {
            if (element instanceof PsiWhiteSpace || element.getText().isBlank()) {
                // foo  |  bar --> there is no word at the given offset
                return null;
            }
            TextRange textRange = element.getTextRange();
            if (offset == textRange.getEndOffset()) {
                // my.property|
                // my.property=|
                // my.property|=
                // my.property=v|
                // my.property=value|
                if (textRange.getLength() == 1) {
                    // my.property=| --> =
                    // my.property=v| --> v
                    // In this case (for properties file):
                    // - '=' (equals) must be forbidden
                    // - 'v' (property value) mus be allowed
                    // To fix that with a generic mean, we check if the character is a letter or a digit
                    // FIXME : provide an LSP API getWordRangeAt for a given language server
                    char c = element.getText().charAt(0);
                    if (!Character.isLetterOrDigit(c)) {
                        return null;
                    }
                }
            }
            return textRange;
        }
        return null;
    }

    private static int getLeftOffsetOfPart(Document document, int offset) {
        for (int i = offset - 1; i >= 0; i--) {
            char c = document.getCharsSequence().charAt(i);
            if (!Character.isJavaIdentifierPart(c)) {
                return i + 1;
            }
        }
        return 0;
    }

    private static int getRightOffsetOfPart(Document document, int offset) {
        for (int i = offset; i < document.getTextLength(); i++) {
            char c = document.getCharsSequence().charAt(i);
            if (!Character.isJavaIdentifierPart(c)) {
                return i;
            }
        }
        return document.getTextLength();
    }

    public static void applyWorkspaceEdit(@NotNull WorkspaceEdit edit) {
        applyWorkspaceEdit(edit, null);
    }

    public static void applyWorkspaceEdit(@NotNull WorkspaceEdit edit,
                                          @Nullable String label) {
        applyWorkspaceEdit(edit, label, true);
    }

    /**
     * Applies the workspace edit.
     *
     * @param edit                       the workspace edit.
     * @param label                      the label of the edit.
     * @param saveDocumentsWithoutEditor true to save the changed documents that are not open in an editor once the
     *                                   edit is applied, and false otherwise, as inside a VFS event, where a document
     *                                   cannot be saved. A language server reads such a document from disk, since
     *                                   no didOpen gives it the content, so until the document is saved it does not
     *                                   see the edit. A document with unsaved changes from before the edit is not
     *                                   saved, so that the edit does not persist them. Inside a command, the same
     *                                   documents are saved again after Undo and Redo of the edit.
     * @return the changed documents that are not open in an editor and had no unsaved changes before the edit, for
     * a caller that has to save them later, with {@link #saveDocumentsWithoutEditor(Set)}.
     */
    @ApiStatus.Internal
    public static @NotNull Set<Document> applyWorkspaceEdit(@NotNull WorkspaceEdit edit,
                                                           @Nullable String label,
                                                           boolean saveDocumentsWithoutEditor) {
        Set<Document> documentsToSave = new LinkedHashSet<>();
        applyWorkspaceEdit(edit, label, saveDocumentsWithoutEditor, documentsToSave);
        return documentsToSave;
    }

    /**
     * Applies the workspace edit as {@link #applyWorkspaceEdit(WorkspaceEdit, String, boolean)} does, and stops at
     * a resource operation that cannot be applied: the changes after it can address its new URI, which is then
     * another file, or none. The changes before it stay applied.
     *
     * @param documentsToSave receives the changed documents that are not open in an editor and had no unsaved
     *                        changes before the edit, as they are changed, so that a caller still has them when
     *                        the edit stops.
     * @return why the edit stopped, and null if it was applied.
     */
    @ApiStatus.Internal
    public static @Nullable String applyWorkspaceEdit(@NotNull WorkspaceEdit edit,
                                                      @Nullable String label,
                                                      boolean saveDocumentsWithoutEditor,
                                                      @NotNull Set<Document> documentsToSave) {
        // Documents without an editor and without unsaved changes, captured before their first edit
        Consumer<Document> beforeEdit = document -> {
            if (EditorFactory.getInstance().getEditors(document).length == 0
                    && !FileDocumentManager.getInstance().isDocumentUnsaved(document)) {
                if (saveDocumentsWithoutEditor && documentsToSave.isEmpty()) {
                    // Undo reverts the changes that follow this action before it reaches it, so this
                    // saves the documents in their state after Undo
                    saveOnUndoOrRedo(documentsToSave, true);
                }
                documentsToSave.add(document);
            }
        };
        String failure = null;
        // The snippet edits to start as live templates once the edit is applied
        List<SnippetTextEdits.Interactive> interactiveSnippets = new ArrayList<>();
        if (edit.getDocumentChanges() != null) {
            for (Either<TextDocumentEdit, ResourceOperation> change : edit.getDocumentChanges()) {
                if (change.isLeft()) {
                    var textDocumentEdit = change.getLeft();
                    VirtualFile file = findResourceFor(textDocumentEdit.getTextDocument().getUri());
                    if (file != null) {
                        Document document = getDocument(file);
                        if (document != null) {
                            // A SnippetTextEdit gets the text of its snippet
                            List<TextEdit> textEdits = SnippetTextEdits.toTextEdits(textDocumentEdit.getEdits(), file,
                                    document, interactiveSnippets::add);
                            beforeEdit.accept(document);
                            applyEdits(null, document, textEdits, false);
                        }
                    }
                } else if (change.isRight()) {
                    ResourceOperation resourceOperation = change.getRight();
                    if (resourceOperation instanceof CreateFile createFile) {
                        applyCreateFile(createFile, beforeEdit);
                    } else if (resourceOperation instanceof DeleteFile deleteFile) {
                        applyDeleteFile(deleteFile);
                    } else if (resourceOperation instanceof RenameFile renameFile) {
                        failure = applyRenameFile(renameFile);
                        if (failure != null) {
                            LOGGER.warn("Workspace edit stopped: {}", failure);
                            break;
                        }
                    }
                }
            }
        } else if (edit.getChanges() != null) {
            for (Map.Entry<String, List<TextEdit>> change : edit.getChanges().entrySet()) {
                String fileUri = change.getKey();
                VirtualFile file = findResourceFor(fileUri);
                if (file == null) {
                    try {
                        file = createFile(fileUri);
                    } catch (Exception e) {
                        LOGGER.error("Cannot create file '{}'", fileUri, e);
                    }
                }
                if (file != null) {
                    Document document = getDocument(file);
                    if (document != null) {
                        beforeEdit.accept(document);
                        applyEdits(null, document, change.getValue(), false);
                    }
                }
            }
        }

        if (saveDocumentsWithoutEditor && !documentsToSave.isEmpty()) {
            saveDocumentsWithoutEditor(documentsToSave);
            // Redo applies the changes before it reaches this action, so this saves them after Redo
            saveOnUndoOrRedo(documentsToSave, false);
        }
        if (!interactiveSnippets.isEmpty()) {
            // Only one editor is selected, so the first snippet edit of its document
            interactiveSnippets.get(0).start();
        }
        return failure;
    }

    /**
     * Saves the given documents that still have a valid file and are not open in an editor.
     *
     * @param documents the documents, as returned by {@link #applyWorkspaceEdit(WorkspaceEdit, String, boolean)}.
     */
    @ApiStatus.Internal
    public static void saveDocumentsWithoutEditor(@NotNull Set<Document> documents) {
        // A later operation of the edit can have deleted the file; a rename keeps its document
        for (Document document : documents) {
            VirtualFile file = FileDocumentManager.getInstance().getFile(document);
            if (file != null && file.isValid() && EditorFactory.getInstance().getEditors(document).length == 0) {
                FileDocumentManager.getInstance().saveDocument(document);
            }
        }
    }

    /**
     * Registers, in the current command, an action that saves the documents without an editor on Undo or on Redo.
     * Outside a command the edit cannot be undone, so nothing is registered.
     */
    private static void saveOnUndoOrRedo(@NotNull Set<Document> documents, boolean onUndo) {
        Project project = CommandProcessor.getInstance().getCurrentCommandProject();
        if (project == null) {
            return;
        }
        UndoManager.getInstance(project).undoableActionPerformed(new BasicUndoableAction() {
            @Override
            public void undo() {
                if (onUndo) {
                    saveDocumentsWithoutEditor(documents);
                }
            }

            @Override
            public void redo() {
                if (!onUndo) {
                    saveDocumentsWithoutEditor(documents);
                }
            }

            @Override
            public boolean isGlobal() {
                // The documents have no editor, so the edit can only be undone from the global stack
                return true;
            }
        });
    }

    private static void applyCreateFile(CreateFile createFile, Consumer<Document> beforeEdit) {
        VirtualFile targetFile = findResourceFor(createFile.getUri());
        if (targetFile != null && createFile.getOptions() != null) {
            if (!createFile.getOptions().getIgnoreIfExists()) {
                Document document = getDocument(targetFile);
                if (document != null) {
                    TextEdit textEdit = new TextEdit(new Range(toPosition(0, document), toPosition(document.getTextLength(), document)), "");
                    beforeEdit.accept(document);
                    applyEdits(null, document, Collections.singletonList(textEdit), false);
                }
            }
        } else {
            try {
                String fileUri = createFile.getUri();
                createFile(fileUri);
            } catch (IOException e) {
                LOGGER.warn(e.getLocalizedMessage(), e);
            }
        }
    }

    private static void applyDeleteFile(DeleteFile deleteFile) {
        try {
            VirtualFile resource = findResourceFor(deleteFile.getUri());
            if (resource != null) {
                // TODO: use deleteFile.getOptions()
                resource.delete(null);
            }
        } catch (IOException e) {
            LOGGER.warn(e.getLocalizedMessage(), e);
        }
    }

    /**
     * Applies the rename file operation.
     *
     * @return why the rename cannot be applied, and null if it was applied or its destination is kept
     */
    private static @Nullable String applyRenameFile(RenameFile renameFile) {
        // "documentChanges": [
        //  {
        //    "oldUri": "file://.../foo.clj",
        //    "newUri": "file://.../bar.clj",
        //    "kind": "rename"
        //  }
        //]
        String oldUri = renameFile.getOldUri();
        String newUri = renameFile.getNewUri();
        VirtualFile resource = findResourceFor(oldUri);
        if (resource == null) {
            return "Rename source does not exist: " + oldUri;
        }
        var destination = Paths.get(URI.create(newUri));
        Path destinationParent = destination.getParent();
        if (destinationParent == null) {
            return "Rename destination has no directory: " + newUri;
        }
        if (resource.isDirectory() && destinationParent.startsWith(resource.toNioPath())) {
            return "A directory cannot be moved inside itself: " + newUri;
        }
        String name = destination.getFileName().toString();
        VirtualFile parent;
        try {
            // A missing destination directory is created, as by VS Code
            parent = VfsUtil.createDirectoryIfMissing(destinationParent.toString());
        } catch (IOException e) {
            return "Unable to create the directory of " + newUri + ": " + e.getMessage();
        }
        if (parent == null || !parent.isDirectory()) {
            return "Rename destination directory does not exist: " + newUri;
        }
        VirtualFile existing = parent.findChild(name);
        if (resource.equals(existing)) {
            // The resource itself, as when only the case of its name changes on a case-insensitive file system
            existing = null;
        }
        var options = renameFile.getOptions();
        boolean overwrite = options != null && Boolean.TRUE.equals(options.getOverwrite());
        if (existing != null && !overwrite) {
            if (options != null && Boolean.TRUE.equals(options.getIgnoreIfExists())) {
                return null;
            }
            return "Rename destination already exists: " + newUri;
        }
        boolean moving = !parent.equals(resource.getParent());
        boolean renaming = !resource.getName().equals(name);
        // Moving first would collide with a file of the old name in the destination directory, so the
        // resource is renamed first then, unless that collides too. A temporary name would send the server
        // file operations it did not request.
        VirtualFile atOldName = parent.findChild(resource.getName());
        boolean renameFirst = moving && renaming && atOldName != null && !atOldName.equals(existing);
        VirtualFile atNewName = resource.getParent().findChild(name);
        if (renameFirst && atNewName != null && !atNewName.equals(resource)) {
            return "Cannot rename " + oldUri + " to " + newUri
                    + ": its name is taken in both directories";
        }
        try {
            if (existing != null) {
                existing.delete(null);
            }
            if (renameFirst) {
                resource.rename(null, name);
            }
            if (moving) {
                resource.move(null, parent);
            }
            if (renaming && !renameFirst) {
                resource.rename(null, name);
            }
        } catch (IOException e) {
            return "Unable to rename " + oldUri + " to " + newUri + ": " + e.getMessage();
        }
        return null;
    }

    /**
     * Create the file with the given file Uri.
     *
     * @param fileUri the file Uri.
     * @return the created virtual file and null otherwise.
     * @throws IOException
     */
    public static @Nullable VirtualFile createFile(String fileUri) throws IOException {
        URI targetURI = URI.create(fileUri);
        return createFile(targetURI);
    }

    /**
     * Create the file with the given file Uri.
     *
     * @param fileUri the file Uri.
     * @return the created virtual file and null otherwise.
     * @throws IOException
     */
    public static @Nullable VirtualFile createFile(URI fileUri) throws IOException {
        File newFile = new File(fileUri);
        FileUtils.createParentDirectories(newFile);
        newFile.createNewFile();
        return VfsUtil.findFileByIoFile(newFile, true);
    }

    public static @Nullable VirtualFile findResourceFor(@NotNull File file) {
        return findResourceFor(toUri(file).toString());
    }

    /**
     * Returns the virtual file from the given uri and null otherwise.
     *
     * @param uri the Uri.
     * @return the virtual file from the given uri and null otherwise.
     */
    public static @Nullable VirtualFile findResourceFor(@NotNull String uri) {
        return UriConverterManager.getInstance().findResourceFor(uri);
    }

    /**
     * Returns the editor which is editing the given Psi element and null otherwise.
     *
     * @param element the Psi element.
     * @return the editor which is editing the given Psi element and null otherwise.
     */
    public static @Nullable Editor editorForElement(@Nullable PsiElement element) {
        VirtualFile file = element != null && element.getContainingFile() != null ? element.getContainingFile().getVirtualFile() : null;
        if (file != null) {
            return editorForFile(file, element.getProject());
        }
        return null;
    }

    /**
     * Returns the editors which are editing the given virtual file and an empty array otherwise.
     *
     * @param file    the virtual file.
     * @param project the project.
     * @return the editors which are editing the given virtual file and an empty array otherwise
     */
    public static @NotNull Editor[] editorsForFile(@Nullable VirtualFile file, @NotNull Project project) {
        if (file == null) {
            return new Editor[0];
        }
        return editorsForDocument(getDocument(file), project);
    }

    /**
     * Returns the first editor which is editing the given virtual file and an empty array otherwise.
     *
     * @param file    the virtual file.
     * @param project the project.
     * @return the first editor which is editing the given virtual file and an empty array otherwise
     */
    private static @Nullable Editor editorForFile(@Nullable VirtualFile file, @NotNull Project project) {
        Editor[] editors = editorsForFile(file, project);
        return editors.length > 0 ? editors[0] : null;
    }

    /**
     * Returns the editors which are editing the given document and an empty array otherwise.
     *
     * @param document the document.
     * @param project  the project.
     * @return the editors which are editing the given document and an empty array otherwise
     */
    private static @NotNull Editor[] editorsForDocument(@Nullable Document document, @Nullable Project project) {
        if (document == null) {
            return new Editor[0];
        }
        return EditorFactory.getInstance().getEditors(document, project);
    }

    /**
     * Apply text edits to the given document and move the caret offset of the given editor if needed
     * without saving the document.
     *
     * @param editor   the editor used to update the caret offset after the apply edits and null otherwise.
     * @param document the document to update.
     * @param edits    the text edit list to apply to the given document.
     */
    public static void applyEdits(@Nullable Editor editor,
                                  @NotNull Document document,
                                  @NotNull List<TextEdit> edits) {
        applyEdits(editor, document, edits, false);
    }
    /**
     * Apply text edits to the given document and move the caret offset of the given editor if needed.
     *
     * @param editor   the editor used to update the caret offset after the apply edits and null otherwise.
     * @param document the document to update.
     * @param edits    the text edit list to apply to the given document.
     * @param saveDocument true if document must be saved after the update of the document and false otherwise.
     */
    public static void applyEdits(@Nullable Editor editor,
                                  @NotNull Document document,
                                  @NotNull List<TextEdit> edits,
                                  boolean saveDocument) {
        if (ApplicationManager.getApplication().isWriteAccessAllowed()) {
            doApplyEdits(editor, document, edits, saveDocument);
        } else {
            WriteAction.run(() -> doApplyEdits(editor, document, edits, saveDocument));
        }
    }

    /**
     * Apply text edits to the given document and move the caret offset of the given editor if needed.
     *
     * <p>
     * This method is called in Write Action.
     * </p>
     *
     * @param editor       the editor used to update the caret offset after the apply edits and null otherwise.
     * @param document     the document to update.
     * @param edits        the text edit list to apply to the given document.
     * @param saveDocument true if document must be saved after the update of the document and false otherwise.
     */
    private static void doApplyEdits(@Nullable Editor editor,
                                     @NotNull Document document,
                                     @NotNull List<TextEdit> edits,
                                     boolean saveDocument) {
        // Create an owned copy to insulate against modification of the provided list while processing it
        // We don't sort here because:
        // 1. RangeMarkers capture positions from the original document (S1 in LSP spec)
        // 2. All edits refer to the original document, not intermediate states
        // 3. RangeMarkers automatically adjust as edits are applied
        // 4. The original array order must be preserved for same-position edits
        List<TextEdit> ownedEdits = new ArrayList<>(edits);

        if (ownedEdits.isEmpty()) {
            return;
        }
        // Convert TextEdit positions into RangeMarkers
        final var pairs = new ArrayList<Pair<TextEdit, RangeMarker>>();
        // The index in pairs of the first insert at each offset. The marker of an insert stays in front of text which
        // an earlier insert puts at its offset, so the inserts at an offset are applied as one, with their new texts in
        // array order
        final var firstInserts = new HashMap<Integer, Integer>();
        // The new texts of the inserts at an offset, joined once all edits are seen, by the index of the first in pairs
        final var joinedInserts = new HashMap<Integer, StringBuilder>();
        for (var textEdit : ownedEdits) {
            var range = textEdit.getRange();
            if (range != null) {
                int start = toOffset(range.getStart(), document);
                int end = toOffset(range.getEnd(), document);
                // Range is valid, add it to the converted list
                if (end >= start) {
                    Integer firstInsert = start == end ? firstInserts.putIfAbsent(start, pairs.size()) : null;
                    if (firstInsert == null) {
                        var marker = document.createRangeMarker(start, end);
                        pairs.add(Pair.create(textEdit, marker));
                    } else {
                        // Append the new text to those of the inserts at this offset
                        joinedInserts.computeIfAbsent(firstInsert,
                                        index -> new StringBuilder(StringUtil.notNullize(pairs.get(index).first.getNewText())))
                                .append(StringUtil.notNullize(textEdit.getNewText()));
                    }
                }
            }
        }
        joinedInserts.forEach((index, newText) -> {
            var pair = pairs.get(index);
            pairs.set(index, Pair.create(new TextEdit(pair.first.getRange(), newText.toString()), pair.second));
        });
        if (pairs.isEmpty()) {
            return;
        }
        final int oldCaretOffset = editor != null ? editor.getCaretModel().getOffset() : -1;
        int newCaretOffset = oldCaretOffset;
        // A \r which ends an edit's text and a \n which follows it, in the document or in another edit's text, are one
        // \r\n, so each edit's \r becomes a \n, and once all edits are applied, a \n made of a trailing \r is dropped
        // if a \n of the text follows it. A \n made of a \r which starts an edit's text, alone or in a \r\n, doesn't
        // count: \r followed by \r\n is two line separators. This converts the edits' joined text, as
        // applyEdits(Document, List) does
        final var trailingCrs = new ArrayList<RangeMarker>();
        final var leadingCrs = new ArrayList<RangeMarker>();
        // Apply each text edit to update the given document
        for (var pair : pairs) {
            var edit = pair.first;
            var marker = pair.second;
            int start = marker.getStartOffset();
            String newText = edit.getNewText();
            int increment = applyEdit(start, marker.getEndOffset(), newText, document, oldCaretOffset, false);
            if (newCaretOffset != -1) {
                newCaretOffset += increment;
            }
            if (newText != null && newText.startsWith("\r")) {
                leadingCrs.add(document.createRangeMarker(start, start + 1));
            }
            if (newText != null && newText.endsWith("\r")) {
                int lf = start + StringUtil.convertLineSeparators(newText).length() - 1;
                trailingCrs.add(document.createRangeMarker(lf, lf + 1));
            }
            marker.dispose();
        }
        if (!trailingCrs.isEmpty()) {
            var crs = leadingCrs.stream()
                    .filter(RangeMarker::isValid)
                    .map(RangeMarker::getStartOffset)
                    .collect(Collectors.toSet());
            CharSequence text = document.getCharsSequence();
            var joined = trailingCrs.stream()
                    .filter(cr -> cr.isValid() && cr.getEndOffset() == cr.getStartOffset() + 1)
                    .map(RangeMarker::getStartOffset)
                    .filter(lf -> lf + 1 < text.length() && text.charAt(lf) == '\n' && text.charAt(lf + 1) == '\n'
                            && !crs.contains(lf + 1))
                    .sorted(Comparator.reverseOrder())
                    .toList();
            for (int lf : joined) {
                document.deleteString(lf, lf + 1);
                if (newCaretOffset != -1 && lf < newCaretOffset) {
                    newCaretOffset--;
                }
            }
        }
        trailingCrs.forEach(RangeMarker::dispose);
        leadingCrs.forEach(RangeMarker::dispose);
        if (newCaretOffset > -1 && oldCaretOffset != newCaretOffset) {
            editor.getCaretModel().moveToOffset(newCaretOffset);
        }

        if (saveDocument) {
            // Explicit document save is required to trigger LSPFileListener#contentsChanged immediately for files
            // that are not open in the editor, which will send didChangeWatchedFiles notification to the language server.
            // By default, for such files, IDEA's auto-save logic is used which causes a delay until auto-save happens.
            FileDocumentManager.getInstance().saveDocument(document);
        }
    }

    /**
     * Apply text edit by updating the given document.
     *
     * @param start       the start offset of the text edit.
     * @param end         the end offset of the text edit.
     * @param newText     the text to insert/replace and empty or null if delete must be done.
     * @param document    the document to update.
     * @param caretOffset the current caret offset and -1 if caret must be not moved.
     * @return the increment (positive or negative) used to update caret offset.
     */
    public static int applyEdit(int start,
                                int end,
                                @Nullable String newText,
                                @NotNull Document document,
                                int caretOffset) {
        return applyEdit(start, end, newText, document, caretOffset, true);
    }

    /**
     * Apply text edit by updating the given document.
     *
     * @param start              the start offset of the text edit.
     * @param end                the end offset of the text edit.
     * @param newText            the text to insert/replace and empty or null if delete must be done.
     * @param document           the document to update.
     * @param caretOffset        the current caret offset and -1 if caret must be not moved.
     * @param joinTrailingCr     true if a \r which ends the new text before a \n of the document is dropped, as the \r
     *                           of a \r\n, and false if it becomes a \n, which the caller joins once all its edits
     *                           are applied.
     * @return the increment (positive or negative) used to update caret offset.
     */
    private static int applyEdit(int start,
                                 int end,
                                 @Nullable String newText,
                                 @NotNull Document document,
                                 int caretOffset,
                                 boolean joinTrailingCr) {
        if (StringUtils.isEmpty(newText)) {
            // Delete operation

            // {
            //  "range": {
            //    "start": {
            //      "line": 8,
            //      "character": 1
            //    },
            //    "end": {
            //      "line": 8,
            //      "character": 3
            //    }
            //  },
            //  "newText": ""
            //}
            document.deleteString(start, end);
            return -getIncrement(start, end, caretOffset);
        }

        // A document accepts only \n line separators, and a language server may send \r\n or \r. A \r which ends the
        // new text before a \n of the document is the \r of a \r\n, so drop it rather than make it a second line
        // separator
        CharSequence text = document.getCharsSequence();
        if (joinTrailingCr && newText.endsWith("\r") && end < text.length() && text.charAt(end) == '\n') {
            newText = newText.substring(0, newText.length() - 1);
        }
        newText = StringUtil.convertLineSeparators(newText);

        if (start == end) {
            // Insert operation

            // {
            //  "range": {
            //    "start": {
            //      "line": 8,
            //      "character": 3
            //    },
            //    "end": {
            //      "line": 8,
            //      "character": 3
            //    }
            //  },
            //  "newText": "fmt.Printf(\"s: %v\\n\", s)"
            //}
            document.insertString(start, newText);
            if (start > caretOffset) {
                // <caret>...<start><end>
                // The text edit doesn't impact the caret offset
                return 0;
            }
            // <start><end>...<caret>...
            return newText.length();
        }

        // Replace operation

        // {
        //  "range": {
        //    "start": {
        //      "line": 2,
        //      "character": 7
        //    },
        //    "end": {
        //      "line": 4,
        //      "character": 1
        //    }
        //  },
        //  "newText": "\"fmt\""
        //}
        document.replaceString(start, end, newText);
        return newText.length() - getIncrement(start, end, caretOffset);
    }

    private static int getIncrement(int start, int end, int caret) {
        if (caret == -1) {
            return 0;
        }
        if (start > caret) {
            // <caret>...<start>foo<end>
            // The text edit doesn't impact the caret offset
            return 0;
        }
        if (caret > end) {
            // ...<start>foo<end>...<caret>
            return end - start;
        }
        // ...<start>fo<caret>o<end>...
        return caret - start;
    }

    /**
     * Apply text edits by using the given document without updating and returns the response of the apply text edits.
     *
     * @param document the document used to apply text edits without updating it.
     * @param edits    the text edit list to apply to the given document.
     * @return the response of the apply text edits.
     */
    public static String applyEdits(@NotNull Document document,
                                    @NotNull List<? extends TextEdit> edits) {
        // Sort text edits by position, preserving array order for same-position edits
        List<TextEdit> mutableEdits = sortTextEdits(edits);

        String text = document.getText();
        int lastModifiedOffset = 0;
        List<String> spans = new ArrayList<>(mutableEdits.size() + 1);
        for (TextEdit textEdit : mutableEdits) {
            int startOffset = LSPIJUtils.toOffset(textEdit.getRange().getStart(), document);
            if (startOffset < lastModifiedOffset) {
                throw new Error("Overlapping edit");
            } else if (startOffset > lastModifiedOffset) {
                spans.add(text.substring(lastModifiedOffset, startOffset));
            }
            if (textEdit.getNewText() != null) {
                spans.add(textEdit.getNewText());
            }
            lastModifiedOffset = LSPIJUtils.toOffset(textEdit.getRange().getEnd(), document);
        }
        spans.add(text.substring(lastModifiedOffset));
        // A document accepts only \n line separators, and a language server may reply with \r\n or \r. Convert the
        // joined text, so that a \r which ends an edit and the \n after it stay one line separator
        return StringUtil.convertLineSeparators(String.join("", spans));
    }

    /**
     * Get the tab size for the given editor.
     */
    public static int getTabSize(@NotNull Editor editor) {
        Project project = editor.getProject();
        if (ApplicationManager.getApplication().isReadAccessAllowed()) {
            return editor.getSettings().getTabSize(project);
        }
        return runCancellableReadAction(() -> editor.getSettings().getTabSize(project), project);
    }

    public static boolean isInsertSpaces(@NotNull Editor editor) {
        Project project = editor.getProject();
        if (ApplicationManager.getApplication().isReadAccessAllowed()) {
            return !editor.getSettings().isUseTabCharacter(project);
        }
        return runCancellableReadAction(() -> !editor.getSettings().isUseTabCharacter(project), project);
    }

    /**
     * Returns the project URI of the given project.
     *
     * @param project the project
     * @return the project URI of the given project.
     */
    public static String getProjectUri(Module project) {
        if (project == null) {
            return null;
        }
        return project.getName();
    }

    /**
     * Returns the project URI of the given project.
     *
     * @param project the project
     * @return the project URI of the given project.
     */
    public static String getProjectUri(Project project) {
        if (project == null) {
            return null;
        }
        return project.getName();
    }

    /**
     * Extracts the most specific location information from the provided list of locations or location links.
     *
     * @param locations the locations/links
     * @return the most specific location information that was found based on the provided locations/links
     */
    public static @NotNull List<LocationData> getLocations(@Nullable Either<List<? extends Location>, List<? extends LocationLink>> locations,
                                                           @Nullable LanguageServerItem languageServer) {
        if (locations == null) {
            // textDocument/definition may return null
            return Collections.emptyList();
        }
        if (locations.isLeft()) {
            return locations.getLeft()
                    .stream()
                    .map(l -> new LocationData(new Location(l.getUri(), l.getRange()), languageServer))
                    .toList();

        }
        return locations.getRight()
                .stream()
                .map(l -> new LocationData(new Location(l.getTargetUri(), l.getTargetSelectionRange() != null ? l.getTargetSelectionRange() : l.getTargetRange()), languageServer))
                .toList();
    }

    // IDE version check utilities to support branching logic based on the host IDE version

    /**
     * Determines whether or not the host IDE is at least the specified major/minor version.
     *
     * @param minimumMajorVersion the major version number
     * @param minimumMinorVersion the minor version number
     * @return true if the host IDE is at least the specified major/minor version; otherwise false
     */
    public static boolean isVersionAtLeast(
            int minimumMajorVersion,
            int minimumMinorVersion
    ) {
        return isVersionAtLeast(
                minimumMajorVersion,
                minimumMinorVersion,
                0,
                0
        );
    }

    /**
     * Determines whether or not the host IDE is at least the specified major/minor/patch/hotfix version.
     *
     * @param minimumMajorVersion  the major version number
     * @param minimumMinorVersion  the minor version number
     * @param minimumPatchVersion  the patch version number
     * @param minimumHotfixVersion the hotfix version number
     * @return true if the host IDE is at least the specified major/minor/patch/hotfix version; otherwise false
     */
    public static boolean isVersionAtLeast(
            int minimumMajorVersion,
            int minimumMinorVersion,
            int minimumPatchVersion,
            int minimumHotfixVersion
    ) {
        try {
            Integer majorVersion = getMajorVersion();
            Trinity<Integer, Integer, Integer> minorPatchHotfixVersion = getMinorPatchHotfixVersion();
            if ((majorVersion != null) && (minorPatchHotfixVersion != null)) {
                Integer minorVersion = minorPatchHotfixVersion.getFirst();
                Integer patchVersion = minorPatchHotfixVersion.getSecond();
                Integer hotfixVersion = minorPatchHotfixVersion.getThird();
                if ((majorVersion > minimumMajorVersion) ||
                        ((majorVersion == minimumMajorVersion) && (minorVersion > minimumMinorVersion)) ||
                        ((majorVersion == minimumMajorVersion) && (minorVersion == minimumMinorVersion) && (patchVersion > minimumPatchVersion)) ||
                        ((majorVersion == minimumMajorVersion) && (minorVersion == minimumMinorVersion) && (patchVersion == minimumPatchVersion) && (hotfixVersion >= minimumHotfixVersion))) {
                    return true;
                }
            }
        } catch (Exception e) {
            LOGGER.warn("Failed to check the version number.", e);
        }

        return false;
    }

    @Nullable
    private static Integer getMajorVersion() {
        String majorVersionString = ApplicationInfoEx.getInstanceEx().getMajorVersion();
        return (majorVersionString != null) ? Integer.valueOf(majorVersionString) : null;
    }

    @Nullable
    private static Trinity<Integer, Integer, Integer> getMinorPatchHotfixVersion() {
        String minorVersionString = ApplicationInfoEx.getInstanceEx().getMinorVersion();
        if (StringUtil.isEmpty(minorVersionString)) {
            return null;
        }

        // Might be of the form X.Y.Z, X.Y, or similar
        List<String> minorVersionComponents = StringUtil.split(minorVersionString, ".");
        //noinspection SizeReplaceableByIsEmpty
        int minorVersion = minorVersionComponents.size() > 0 ? Integer.parseInt(minorVersionComponents.get(0)) : 0;
        int patchVersion = minorVersionComponents.size() > 1 ? Integer.parseInt(minorVersionComponents.get(1)) : 0;
        int hotfixVersion = minorVersionComponents.size() > 2 ? Integer.parseInt(minorVersionComponents.get(2)) : 0;
        return Trinity.create(minorVersion, patchVersion, hotfixVersion);
    }
}
