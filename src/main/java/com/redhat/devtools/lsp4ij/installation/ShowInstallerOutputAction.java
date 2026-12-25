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
package com.redhat.devtools.lsp4ij.installation;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerOutput;
import com.redhat.devtools.lsp4ij.internal.NotificationLinks;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.awt.Component;

/**
 * Show Installer Output, the action of the notification which says how the installation of a language server ended,
 * whether it failed or not (#2772). It shows what the installation printed in a window over the one it was started
 * from, which doesn't block it: over the Settings dialog, which the LSP Consoles are behind, and whether or not the LSP
 * Consoles ever showed the language server, as they get the output of an installation only once they do. It answers
 * nothing, as a link of the message, so that the balloon of a success fades as before. It keeps only what the
 * installation printed, not its context, nor its project, which a notification that IntelliJ keeps in its history
 * would otherwise keep once the Settings page it was started from, or the project, is closed (#2657).
 */
@ApiStatus.Internal
public final class ShowInstallerOutputAction extends DumbAwareAction implements NotificationLinks.ShowingAction {

    private final @NotNull InstallerOutput output;
    private final @NotNull String serverName;

    /**
     * Creates the action which shows what the given installation printed.
     *
     * @param output     what the installation printed.
     * @param serverName the name of the language server, for the title of the window, or an empty name.
     */
    public ShowInstallerOutputAction(@NotNull InstallerOutput output, @NotNull String serverName) {
        super(LanguageServerBundle.message("server.installer.notification.show.output"),
                LanguageServerBundle.message("server.installer.notification.show.output.description"), null);
        this.output = output;
        this.serverName = serverName;
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        Component component = e.getData(PlatformCoreDataKeys.CONTEXT_COMPONENT);
        // Over the window of the link, as the Settings dialog, rather than behind it; a notification whose balloon is
        // gone puts it over the frame of the project
        Component parent = component != null && component.isShowing() ? component : null;
        new InstallerOutputDialog(getProject(e), parent, serverName, output.getPrinted()).show();
    }

    private static @NotNull Project getProject(@NotNull AnActionEvent e) {
        Project project = e.getProject();
        return project != null && !project.isDisposed() ? project : ProjectManager.getInstance().getDefaultProject();
    }
}
