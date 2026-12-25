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

import com.intellij.execution.ui.ConsoleView;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerOutput.PrintedText;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * Makes the window of Show Installer Output for the tests of other packages, as the screenshots of the docs (#2772).
 */
public final class InstallerOutputDialogs {

    private InstallerOutputDialogs() {
    }

    /**
     * Returns the window of Show Installer Output, over the frame of the given project, with the given texts.
     */
    public static @NotNull DialogWrapper create(@NotNull Project project, @NotNull String serverName,
                                                @NotNull List<PrintedText> printed) {
        return new InstallerOutputDialog(project, null, serverName, printed);
    }

    /**
     * Returns the console of the given window of Show Installer Output.
     */
    public static @NotNull ConsoleView getConsole(@NotNull DialogWrapper dialog) {
        return ((InstallerOutputDialog) dialog).getConsole();
    }
}
