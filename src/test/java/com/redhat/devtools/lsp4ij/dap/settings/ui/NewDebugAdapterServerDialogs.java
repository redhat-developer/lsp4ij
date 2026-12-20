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
package com.redhat.devtools.lsp4ij.dap.settings.ui;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileChooser.FileChooserDescriptor;
import com.intellij.openapi.fileChooser.FileChooserDialog;
import com.intellij.openapi.fileChooser.FileChooserFactory;
import com.intellij.openapi.fileChooser.FileSaverDescriptor;
import com.intellij.openapi.fileChooser.FileSaverDialog;
import com.intellij.openapi.fileChooser.FileTextField;
import com.intellij.openapi.fileChooser.PathChooserDialog;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.ServiceContainerUtil;
import com.intellij.ui.UiInterceptors;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JTextField;
import java.awt.Component;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Loads a template in the New Debug Adapter Server dialog, as the user does with Choose template..., for the tests of
 * other packages, as those which render the screenshots of the documentation, and stands in for the user where the
 * import of a template folder shows the file chooser and the dialog.
 */
public final class NewDebugAdapterServerDialogs {

    private NewDebugAdapterServerDialogs() {
    }

    /**
     * Loads the given template in the given dialog.
     *
     * @param dialog   the dialog.
     * @param template the template.
     */
    public static void loadFromTemplate(@NotNull NewDebugAdapterServerDialog dialog, @NotNull DAPTemplate template) {
        dialog.loadFromTemplate(template);
    }

    /**
     * Returns the name which the given dialog shows for the debug adapter.
     *
     * @param dialog the dialog.
     * @return the name.
     */
    public static @NotNull String getServerName(@NotNull NewDebugAdapterServerDialog dialog) {
        return dialog.getDebugAdapterServerPanel().getServerName();
    }

    /**
     * Has each file chooser which shows until the given disposable is disposed choose the given folder, as the user
     * does, or nothing, as when the user cancels it: what else the file choosers of the IDE do, as the completion of a
     * path field, stays as it is.
     *
     * @param folder the folder, or null for a chooser which the user cancels.
     * @param parent the disposable, as the one of the test.
     * @return the descriptors of the choosers which show, in their order.
     */
    public static @NotNull List<FileChooserDescriptor> chooseFolder(@Nullable VirtualFile folder,
                                                                    @NotNull Disposable parent) {
        List<FileChooserDescriptor> shown = new CopyOnWriteArrayList<>();
        var ide = FileChooserFactory.getInstance();
        var chooser = new FileChooserFactory() {
            @Override
            public @NotNull FileChooserDialog createFileChooser(@NotNull FileChooserDescriptor descriptor,
                                                                @Nullable Project project,
                                                                @Nullable Component component) {
                shown.add(descriptor);
                return (chooserProject, toSelect) -> folder != null
                        ? new VirtualFile[]{folder}
                        : VirtualFile.EMPTY_ARRAY;
            }

            @Override
            public @NotNull PathChooserDialog createPathChooser(@NotNull FileChooserDescriptor descriptor,
                                                                @Nullable Project project,
                                                                @Nullable Component component) {
                return ide.createPathChooser(descriptor, project, component);
            }

            @Override
            public @NotNull FileSaverDialog createSaveFileDialog(@NotNull FileSaverDescriptor descriptor,
                                                                 @Nullable Project project) {
                return ide.createSaveFileDialog(descriptor, project);
            }

            @Override
            public @NotNull FileSaverDialog createSaveFileDialog(@NotNull FileSaverDescriptor descriptor,
                                                                 @NotNull Component component) {
                return ide.createSaveFileDialog(descriptor, component);
            }

            @Override
            public @NotNull FileTextField createFileTextField(@NotNull FileChooserDescriptor descriptor,
                                                              boolean showHidden,
                                                              @Nullable Disposable disposable) {
                return ide.createFileTextField(descriptor, showHidden, disposable);
            }

            @Override
            public void installFileCompletion(@NotNull JTextField field,
                                              @NotNull FileChooserDescriptor descriptor,
                                              boolean showHidden,
                                              @Nullable Disposable disposable) {
                ide.installFileCompletion(field, descriptor, showHidden, disposable);
            }
        };
        ServiceContainerUtil.replaceService(ApplicationManager.getApplication(), FileChooserFactory.class, chooser,
                parent);
        return shown;
    }

    /**
     * Has the next New Debug Adapter Server dialog which shows, until the given disposable is disposed, pressed OK, as
     * the user does, once the given consumer has checked what it shows: the dialog creates the debug adapter, as it
     * does on OK.
     *
     * @param parent the disposable, as the one of the test.
     * @param check  checks the dialog before OK is pressed.
     * @return the dialog once it shows, in a list which is empty until then.
     */
    public static @NotNull List<NewDebugAdapterServerDialog> confirmNextDialog(
            @NotNull Disposable parent,
            @NotNull Consumer<NewDebugAdapterServerDialog> check) {
        List<NewDebugAdapterServerDialog> shown = new CopyOnWriteArrayList<>();
        UiInterceptors.registerPossible(parent, new UiInterceptors.UiInterceptor<>(NewDebugAdapterServerDialog.class) {
            @Override
            protected void doIntercept(@NotNull NewDebugAdapterServerDialog dialog) {
                shown.add(dialog);
                check.accept(dialog);
                dialog.doOKAction();
            }
        });
        return shown;
    }
}
