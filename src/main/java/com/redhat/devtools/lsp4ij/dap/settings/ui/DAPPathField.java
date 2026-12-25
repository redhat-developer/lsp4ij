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
package com.redhat.devtools.lsp4ij.dap.settings.ui;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.Application;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileChooser.FileChooserDescriptor;
import com.intellij.openapi.fileChooser.ex.FileTextFieldImpl;
import com.intellij.openapi.fileChooser.ex.LocalFsFinder;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.TextBrowseFolderListener;
import com.intellij.openapi.ui.TextFieldWithBrowseButton;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.ui.IdeFileChoosers;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JTextField;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Map;
import java.util.function.Supplier;

/**
 * A path field of the DAP run configuration, its {@code File} or its {@code Working directory}, which works from the
 * directory that a relative path in it is relative to, as the run configuration resolves the path
 * ({@link DAPRunConfigurationOptions#resolvePath}): its browse button opens IntelliJ's file chooser at the path, or at
 * that directory when the field is empty, and its path completion completes a relative path from that directory, and
 * shows while the user types.
 */
public class DAPPathField extends TextFieldWithBrowseButton {

    private final @NotNull FileChooserDescriptor descriptor;
    private final @NotNull Supplier<@Nullable String> directory;
    private final @Nullable Project project;
    // Whether the run expands IntelliJ's macros in the path, as in a working directory, and so the browse button too
    private boolean expandsMacros;
    // Finds the files of the path completion, a relative path from the directory, which it gets when the field gets
    // the focus: the working directory, which a relative File is relative to, can only change in its own field
    private final @NotNull LocalFsFinder finder = new LocalFsFinder();

    /**
     * Creates a path field.
     *
     * @param field      the text field.
     * @param descriptor what the browse button chooses: a file, or a folder.
     * @param project    the project.
     * @param directory  gives the directory which a relative path in the field is relative to, or null if there is none.
     */
    public DAPPathField(@NotNull JTextField field,
                        @NotNull FileChooserDescriptor descriptor,
                        @Nullable Project project,
                        @NotNull Supplier<@Nullable String> directory) {
        super(field);
        this.descriptor = descriptor;
        this.directory = directory;
        this.project = project;
        // IntelliJ's own chooser, which shows the project and starts where the run configuration resolves the path,
        // rather than the native dialog of macOS and Windows
        IdeFileChoosers.inIdeChooser(descriptor);
        addBrowseFolderListener(new TextBrowseFolderListener(descriptor, project) {
            @Override
            protected @Nullable VirtualFile getInitialFile() {
                return DAPPathField.this.getInitialFile();
            }
        });
        updateCompletionDirectory();
        field.addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent e) {
                updateCompletionDirectory();
            }
        });
        installCompletion(field, descriptor);
    }

    /**
     * Installs the path completion of the field, as IntelliJ installs its own, only in a UI: with the finder of this
     * field, and shown while the user types. IntelliJ's own shows only once the user asked for it with Ctrl+Space.
     */
    private void installCompletion(@NotNull JTextField field, @NotNull FileChooserDescriptor descriptor) {
        Application application = ApplicationManager.getApplication();
        if (application == null || application.isUnitTestMode() || application.isHeadlessEnvironment()) {
            return;
        }
        new FileTextFieldImpl(field, finder, new LocalFsFinder.FileChooserFilter(descriptor, true), Map.of(), null) {
            {
                myAutopopup = true;
            }
        };
    }

    /**
     * Has the path completion complete a relative path from the directory which it is relative to, and not complete
     * one when there is no such directory.
     */
    void updateCompletionDirectory() {
        finder.withBaseDir(toAbsolutePath(getDirectory()));
    }

    /**
     * Returns the finder of the files of the path completion.
     *
     * @return the finder of the files of the path completion.
     */
    @NotNull LocalFsFinder getCompletionFinder() {
        return finder;
    }

    @Override
    protected void installPathCompletion(FileChooserDescriptor fileChooserDescriptor, @Nullable Disposable parent) {
        // IntelliJ's path completion completes a relative path from the user's home directory, and shows only once the
        // user asked for it with Ctrl+Space: the constructor installs its own instead (installCompletion)
    }

    /**
     * Returns what the browse button chooses.
     *
     * @return what the browse button chooses.
     */
    public @NotNull FileChooserDescriptor getFileChooserDescriptor() {
        return descriptor;
    }

    /**
     * Returns the directory which a relative path in the field is relative to.
     *
     * @return the directory which a relative path in the field is relative to, or null if there is none.
     */
    public @Nullable String getDirectory() {
        return directory.get();
    }

    /**
     * Sets whether the run expands IntelliJ's macros, as {@code $PROJECT_DIR$}, in the path of this field, as in a
     * working directory: the browse button then opens the file chooser at the path with its macros expanded.
     *
     * @param expandsMacros whether the run expands the macros of the path.
     */
    public void setExpandsMacros(boolean expandsMacros) {
        this.expandsMacros = expandsMacros;
    }

    /**
     * Returns the file at which the browse button opens the file chooser: the path in the field, or without one the
     * directory which a relative path is relative to, or else the closest of their parents which exists.
     *
     * @return the file at which the file chooser opens, or null if there is none, and the file chooser then opens
     * where it last did.
     */
    public @Nullable VirtualFile getInitialFile() {
        String text = expandsMacros ? DAPRunConfigurationOptions.expandMacros(getText(), project) : getText();
        String path = getInitialPath(text, getDirectory());
        return path != null ? findClosestExisting(path) : null;
    }

    /**
     * Returns the path at which the browse button opens the file chooser: the given text resolved against the given
     * directory, as the run configuration resolves it, or without a text the given directory.
     *
     * @param text      the text of the field.
     * @param directory the directory which a relative path is relative to, or null if there is none.
     * @return the path at which the file chooser opens, or null if there is none.
     */
    static @Nullable String getInitialPath(@Nullable String text, @Nullable String directory) {
        String path = StringUtils.isBlank(text) ? directory : DAPRunConfigurationOptions.resolvePath(text.trim(), directory);
        return StringUtils.isBlank(path) ? null : path;
    }

    /**
     * Returns the file of the given absolute path, or else the closest of its parents which exists.
     *
     * @param path the path.
     * @return the file or its closest existing parent, or null if the path isn't absolute or none exists.
     */
    static @Nullable VirtualFile findClosestExisting(@NotNull String path) {
        Path file = toAbsolutePath(path);
        if (file == null) {
            return null;
        }
        for (Path each = file.normalize(); each != null; each = each.getParent()) {
            VirtualFile found = LocalFileSystem.getInstance().findFileByNioFile(each);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    /**
     * Returns the given path if it is absolute.
     *
     * @param path the path, or null.
     * @return the path, or null if it is null, blank or not absolute.
     */
    private static @Nullable Path toAbsolutePath(@Nullable String path) {
        if (StringUtils.isBlank(path)) {
            return null;
        }
        try {
            Path file = Path.of(path);
            return file.isAbsolute() ? file : null;
        } catch (InvalidPathException e) {
            return null;
        }
    }
}
