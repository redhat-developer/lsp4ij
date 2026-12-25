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
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.ui;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileChooser.FileChooserDescriptor;
import com.intellij.openapi.fileChooser.FileChooserDialog;
import com.intellij.openapi.fileChooser.FileChooserFactory;
import com.intellij.openapi.fileChooser.FileSaverDescriptor;
import com.intellij.openapi.fileChooser.FileSaverDialog;
import com.intellij.openapi.fileChooser.PathChooserDialog;
import com.intellij.openapi.fileChooser.impl.FileChooserFactoryImpl;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileWrapper;
import com.intellij.testFramework.ServiceContainerUtil;
import com.intellij.util.Consumer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.awt.Component;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Stands in for the file choosers of the IDE, as the user who cancels them, and keeps the descriptor of each chooser
 * that was opened, so that a test checks that LSP4IJ opens IntelliJ's own chooser rather than the native dialog of
 * macOS and Windows (#2771).
 */
public final class RecordingFileChoosers {

    private final List<FileChooserDescriptor> opened = new CopyOnWriteArrayList<>();

    private RecordingFileChoosers() {
    }

    /**
     * Replaces the file choosers of the IDE until the given parent is disposed.
     *
     * @param parent the parent, as the test root disposable.
     * @return the choosers, which keep the descriptors of those opened.
     */
    public static @NotNull RecordingFileChoosers install(@NotNull Disposable parent) {
        var choosers = new RecordingFileChoosers();
        FileChooserFactory factory = new FileChooserFactoryImpl() {
            @Override
            public @NotNull FileChooserDialog createFileChooser(@NotNull FileChooserDescriptor descriptor,
                                                                @Nullable Project project,
                                                                @Nullable Component parent) {
                choosers.opened.add(descriptor);
                return (chooserProject, toSelect) -> VirtualFile.EMPTY_ARRAY;
            }

            @Override
            public @NotNull PathChooserDialog createPathChooser(@NotNull FileChooserDescriptor descriptor,
                                                                @Nullable Project project,
                                                                @Nullable Component parent) {
                choosers.opened.add(descriptor);
                return new PathChooserDialog() {
                    @Override
                    public void choose(@Nullable VirtualFile toSelect,
                                       @NotNull Consumer<? super List<VirtualFile>> callback) {
                        // Cancelled: the callback is called only with a choice
                    }
                };
            }

            @Override
            public @NotNull FileSaverDialog createSaveFileDialog(@NotNull FileSaverDescriptor descriptor,
                                                                 @Nullable Project project) {
                choosers.opened.add(descriptor);
                return new FileSaverDialog() {
                    @Override
                    public @Nullable VirtualFileWrapper save(@Nullable VirtualFile baseDir, @Nullable String filename) {
                        return null;
                    }

                    @Override
                    public @Nullable VirtualFileWrapper save(@Nullable Path baseDir, @Nullable String filename) {
                        return null;
                    }
                };
            }
        };
        ServiceContainerUtil.replaceService(ApplicationManager.getApplication(), FileChooserFactory.class, factory,
                parent);
        return choosers;
    }

    /**
     * Returns the descriptor of the one chooser which was opened, once checked that it is IntelliJ's own chooser.
     *
     * @return the descriptor.
     */
    public @NotNull FileChooserDescriptor theOneOpenedInTheIdeChooser() {
        assertEquals("one chooser was opened: " + opened, 1, opened.size());
        FileChooserDescriptor descriptor = opened.get(0);
        assertTrue("IntelliJ's own chooser, rather than the native dialog of macOS and Windows",
                descriptor.isForcedToUseIdeaFileChooser());
        return descriptor;
    }
}
