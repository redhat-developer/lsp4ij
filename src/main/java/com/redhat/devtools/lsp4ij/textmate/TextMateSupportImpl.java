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
package com.redhat.devtools.lsp4ij.textmate;

import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.editor.highlighter.EditorHighlighterFactory;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.fileTypes.UnknownFileType;
import com.intellij.openapi.project.Project;
import com.intellij.util.concurrency.AppExecutorUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.plugins.textmate.TextMateFileType;
import org.jetbrains.plugins.textmate.TextMateService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.Collection;

/**
 * The support with the TextMate plugin, which {@code plugin-textmate.xml} registers.
 */
@ApiStatus.Internal
public final class TextMateSupportImpl implements TextMateSupport {

    private static final Logger LOGGER = LoggerFactory.getLogger(TextMateSupportImpl.class);

    @Override
    public boolean hasColors(@NotNull Collection<String> fileNames) {
        return fileNames.stream().anyMatch(name -> isOfAnotherFileType(name)
                || TextMateService.getInstance().getLanguageDescriptorByFileName(name) != null);
    }

    private static boolean isOfAnotherFileType(@NotNull String fileName) {
        FileType type = FileTypeManager.getInstance().getFileTypeByFileName(fileName);
        return type != UnknownFileType.INSTANCE && type != PlainTextFileType.INSTANCE
                && type != TextMateFileType.INSTANCE;
    }

    @Override
    public boolean canRead(@NotNull Path directory) {
        try {
            var reader = TextMateService.getInstance().readBundle(directory);
            if (reader == null) {
                return false;
            }
            // The sequences read the files only when they are iterated, and a grammar its own only when it is asked
            // for. It is empty if its file isn't there or is broken
            for (var grammars = reader.readGrammars().iterator(); grammars.hasNext(); ) {
                if (grammars.next().getPlist().getValue().entries().isEmpty()) {
                    return false;
                }
            }
            reader.readPreferences().iterator().forEachRemaining(preferences -> {
            });
            reader.readSnippets().iterator().forEachRemaining(snippet -> {
            });
            return true;
        } catch (RuntimeException e) {
            LOGGER.debug("The IDE can't read the TextMate bundle {}", directory, e);
            return false;
        }
    }

    @Override
    public void reload() {
        TextMateService.getInstance().reloadEnabledBundles();
        // The IDE colors the open files again only if the names or the scopes changed, which a new version of a grammar
        // keeps
        for (Editor editor : EditorFactory.getInstance().getAllEditors()) {
            if (editor instanceof EditorEx editorEx && editor.getProject() != null) {
                colorAgain(editorEx, editor.getProject());
            }
        }
    }

    private static void colorAgain(@NotNull EditorEx editor, @NotNull Project project) {
        ReadAction.nonBlocking(() -> {
                    var file = FileDocumentManager.getInstance().getFile(editor.getDocument());
                    if (file == null || file.getFileType() != TextMateFileType.INSTANCE) {
                        return null;
                    }
                    var highlighter = EditorHighlighterFactory.getInstance().createEditorHighlighter(project, file);
                    highlighter.setText(editor.getDocument().getImmutableCharSequence());
                    return highlighter;
                })
                .expireWhen(() -> editor.isDisposed() || project.isDisposed())
                .finishOnUiThread(ModalityState.nonModal(), highlighter -> {
                    if (highlighter != null) {
                        editor.setHighlighter(highlighter);
                    }
                })
                .submit(AppExecutorUtil.getAppExecutorService());
    }
}
