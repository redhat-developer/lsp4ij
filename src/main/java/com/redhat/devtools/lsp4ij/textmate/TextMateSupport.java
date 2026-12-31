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

import com.intellij.openapi.application.ApplicationManager;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.Collection;

/**
 * What LSP4IJ needs of the TextMate plugin of the IDE, which the user can disable (#3045).
 */
@ApiStatus.Internal
public interface TextMateSupport {

    /**
     * Returns the support, or null if the TextMate plugin is disabled.
     */
    static @Nullable TextMateSupport getInstance() {
        return ApplicationManager.getApplication().getService(TextMateSupport.class);
    }

    /**
     * Returns true if the IDE has colors for a file of one of the given names, of a file type which isn't plain text,
     * as the one of a plugin, or of a TextMate bundle. Not on the EDT, as it can load the bundles.
     *
     * @param fileNames names, as {@code a.ex}.
     */
    boolean hasColors(@NotNull Collection<String> fileNames);

    /**
     * Returns true if the IDE can read everything of the bundle in the given folder: it reports a bundle which it can't
     * read to the user as an error, also if only the comments or the brackets of one of its languages are wrong.
     */
    boolean canRead(@NotNull Path directory);

    /**
     * Registers the installed grammars of LSP4IJ, and colors the open files of TextMate again. Not on the EDT.
     */
    void reload();
}
