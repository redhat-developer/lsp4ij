/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.configurations;

import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.settings.ui.ServerMappingsPanel;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import com.redhat.devtools.lsp4ij.ui.FormPanelBuilder;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

/**
 * The mappings of a debug adapter: those of a language server, with the title of a debug adapter and without the
 * Language Id column.
 *
 * @deprecated the settings page of a debug adapter shows its mappings with {@link ServerMappingsPanel}, as the one of a
 * language server does (#2571): use
 * {@link ServerMappingsPanel#ServerMappingsPanel(FormPanelBuilder, boolean, String, boolean)}.
 */
@Deprecated(since = "0.31.0", forRemoval = true)
@ApiStatus.ScheduledForRemoval(inVersion = "0.32.0")
public class DAPServerMappingsPanel extends ServerMappingsPanel {

    @ApiStatus.Internal
    public DAPServerMappingsPanel(FormPanelBuilder builder, boolean editable) {
        super(builder, editable, DAPBundle.message("dap.settings.editor.mappings.title"), false);
    }

    /**
     * Refreshes the language, file type and file name pattern mappings defined by the DAP factory.
     *
     * @param languageMappings    language mappings.
     * @param allFileTypeMappings file type and pattern mappings.
     * @deprecated use {@link #setMappings(List)} with all the mappings.
     */
    @Deprecated(since = "0.31.0", forRemoval = true)
    @ApiStatus.ScheduledForRemoval(inVersion = "0.32.0")
    public void refreshMappings(@NotNull List<ServerMappingSettings> languageMappings,
                                @NotNull List<ServerMappingSettings> allFileTypeMappings) {
        List<ServerMappingSettings> mappings = new ArrayList<>(languageMappings);
        mappings.addAll(allFileTypeMappings);
        setMappings(mappings);
    }
}
