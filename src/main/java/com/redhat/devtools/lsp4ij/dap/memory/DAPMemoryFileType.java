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
package com.redhat.devtools.lsp4ij.dap.memory;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.fileTypes.FileType;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import org.jetbrains.annotations.NotNull;

import javax.swing.Icon;

/**
 * The type of the files of the Memory view (#2112), which only its editor shows.
 */
public final class DAPMemoryFileType implements FileType {

    public static final DAPMemoryFileType INSTANCE = new DAPMemoryFileType();

    private DAPMemoryFileType() {
    }

    @Override
    public @NotNull String getName() {
        return "DAP Memory";
    }

    @Override
    public @NotNull String getDescription() {
        return DAPBundle.message("dap.memory.file.type.description");
    }

    @Override
    public @NotNull String getDefaultExtension() {
        return "";
    }

    @Override
    public Icon getIcon() {
        return AllIcons.Debugger.Db_primitive;
    }

    @Override
    public boolean isBinary() {
        // An empty text, whose editor its provider hides (FileEditorPolicy.HIDE_DEFAULT_EDITOR): a file without a
        // document can't be opened where IntelliJ opens files as text, as in its tests
        return false;
    }

    @Override
    public boolean isReadOnly() {
        return true;
    }
}
