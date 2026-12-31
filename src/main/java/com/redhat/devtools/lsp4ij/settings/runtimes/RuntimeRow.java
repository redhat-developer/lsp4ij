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
package com.redhat.devtools.lsp4ij.settings.runtimes;

import com.redhat.devtools.lsp4ij.installation.definition.tasks.RuntimeLookup;
import com.redhat.devtools.lsp4ij.installation.download.InstalledRuntimes.InstalledRuntime;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * A row of the list of the runtimes (#3007): a runtime, as it is found in the same way for all of its servers.
 *
 * @param runtime   what is found.
 * @param usedBy    the names of the language servers and debug adapters which need it, with their kind.
 * @param installed the version of LSP4IJ's own which it is, or null for one of the user (#3017).
 */
record RuntimeRow(@NotNull RuntimeLookup runtime,
                  @NotNull List<String> usedBy,
                  @Nullable InstalledRuntime installed) {

    RuntimeRow {
        usedBy = List.copyOf(usedBy);
    }
}
