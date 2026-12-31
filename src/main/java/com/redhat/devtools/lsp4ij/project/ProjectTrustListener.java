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
package com.redhat.devtools.lsp4ij.project;

import com.intellij.ide.trustedProjects.TrustedProjectsListener;
import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.settings.VSCodeSettings;
import org.jetbrains.annotations.NotNull;

/**
 * Loads the language servers and the debug adapters which a project shares once the user trusts it in the banner of
 * its editors, or in a dialog of the IDE, rather than only from LSP4IJ (#2774). The trusted locations of the settings
 * name no project to the listeners, if they tell them at all. The user-defined language servers which run get the
 * settings of the {@code .vscode/settings.json} of the project then too (#2920).
 * <p>
 * {@link TrustedProjectsListener} is experimental: an exception to the rule that LSP4IJ uses no experimental API, as
 * nothing else of the IDE tells it. It stays alone in this class, which only {@code plugin.xml} refers to: in an IDE
 * where it changed, only this class fails, and the user trusts the project from the notification of LSP4IJ.
 */
final class ProjectTrustListener implements TrustedProjectsListener {

    @Override
    public void onProjectTrusted(@NotNull Project project) {
        var loader = project.isDisposed() ? null : project.getServiceIfCreated(ProjectServersLoader.class);
        // Without it, the project isn't open yet, and loads its servers as it opens
        if (loader != null) {
            loader.projectTrusted();
        }
        var vsCodeSettings = project.isDisposed() ? null : project.getServiceIfCreated(VSCodeSettings.class);
        // Without it, no language server asked for its settings yet
        if (vsCodeSettings != null) {
            vsCodeSettings.projectTrusted();
        }
    }
}
