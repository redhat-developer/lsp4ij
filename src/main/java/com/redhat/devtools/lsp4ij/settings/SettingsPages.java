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
package com.redhat.devtools.lsp4ij.settings;

import com.intellij.ide.DataManager;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.options.ex.Settings;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.awt.Component;

/**
 * Opens the settings pages of LSP4IJ from a link.
 */
@ApiStatus.Internal
public final class SettingsPages {

    private SettingsPages() {
    }

    /**
     * Opens the given page: in the settings which show the given component, or, as from the LSP Consoles, in new ones.
     *
     * @param component the component whose link opens the page.
     * @param project   the project whose settings open.
     * @param id        the id of the page.
     * @param type      the class of the page.
     */
    public static void open(@NotNull Component component,
                            @NotNull Project project,
                            @NotNull String id,
                            @NotNull Class<? extends Configurable> type) {
        var settings = Settings.KEY.getData(DataManager.getInstance().getDataContext(component));
        var page = settings != null ? settings.find(id) : null;
        if (page != null) {
            settings.select(page);
        } else {
            ShowSettingsUtil.getInstance().showSettingsDialog(project, type);
        }
    }
}
