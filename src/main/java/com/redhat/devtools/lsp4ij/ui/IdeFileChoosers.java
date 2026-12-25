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

import com.intellij.openapi.fileChooser.FileChooserDescriptor;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

/**
 * The descriptors of the file choosers of LSP4IJ, which open IntelliJ's own chooser on every operating system, rather
 * than the native dialog which macOS and Windows open by default (#2771). IntelliJ's chooser shows the folders of the
 * project, has a path field with completion, and shows the description of the descriptor, and so the language servers
 * choose their files as the debug adapters, and the File and Working directory of a DAP run configuration, do (#2485).
 */
@ApiStatus.Internal
public final class IdeFileChoosers {

    private IdeFileChoosers() {
    }

    /**
     * Makes the given descriptor open IntelliJ's own chooser, for a file to open or to save alike.
     *
     * @param descriptor the descriptor.
     * @param <T>        the type of the descriptor, as {@code FileSaverDescriptor}.
     * @return the given descriptor.
     */
    public static <T extends FileChooserDescriptor> @NotNull T inIdeChooser(@NotNull T descriptor) {
        descriptor.setForcedToUseIdeaFileChooser(true);
        return descriptor;
    }

    /**
     * Returns the descriptor of the chooser of an extracted template folder, the folder of a {@code template.json}: a
     * single folder, in IntelliJ's own chooser.
     *
     * @param title       the title of the chooser.
     * @param description what the chooser asks for.
     * @return the descriptor.
     */
    public static @NotNull FileChooserDescriptor templateFolder(@NotNull String title, @NotNull String description) {
        FileChooserDescriptor descriptor = new FileChooserDescriptor(false, true,
                false, false, false, false);
        descriptor.setTitle(title);
        descriptor.setDescription(description);
        return inIdeChooser(descriptor);
    }
}
