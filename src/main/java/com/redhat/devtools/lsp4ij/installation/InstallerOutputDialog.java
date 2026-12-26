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

import com.intellij.CommonBundle;
import com.intellij.execution.filters.TextConsoleBuilderFactory;
import com.intellij.execution.impl.ConsoleViewImpl;
import com.intellij.execution.ui.ConsoleView;
import com.intellij.execution.ui.ConsoleViewContentType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.util.Disposer;
import com.intellij.util.ui.JBUI;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerOutput.PrintedText;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import javax.swing.Action;
import javax.swing.JComponent;
import java.awt.Component;
import java.util.List;

/**
 * The window of Show Installer Output (#2772): a console with what an installation printed, which doesn't block the
 * window it is over, as the Settings dialog, so that both stay open.
 */
final class InstallerOutputDialog extends DialogWrapper {

    private final @NotNull ConsoleView console;

    InstallerOutputDialog(@NotNull Project project,
                          @Nullable Component parent,
                          @NotNull String serverName,
                          @NotNull List<PrintedText> printed) {
        super(project, parent, true, IdeModalityType.MODELESS);
        // With a parent, as the Settings dialog, DialogWrapper makes a modal dialog whatever the modality it is given,
        // which would block the Settings dialog and the frame until it is closed. As a child of the Settings dialog,
        // it isn't blocked by it
        setModal(false);
        console = TextConsoleBuilderFactory.getInstance().createBuilder(project).getConsole();
        Disposer.register(getDisposable(), console);
        if (printed.isEmpty()) {
            console.print(LanguageServerBundle.message("server.installer.output.dialog.empty") + "\n",
                    ConsoleViewContentType.SYSTEM_OUTPUT);
        }
        printed.forEach(text -> console.print(text.text(), text.contentType()));
        setTitle(serverName.isBlank()
                ? LanguageServerBundle.message("server.installer.output.dialog.title.unnamed")
                : LanguageServerBundle.message("server.installer.output.dialog.title", serverName));
        setCancelButtonText(CommonBundle.getCloseButtonText());
        init();
        // The console, whose editor init() made, writes its text to it later, once no modal dialog shows: over the
        // Settings dialog, the window would stay empty (#2896)
        if (console instanceof ConsoleViewImpl consoleView) {
            consoleView.flushDeferredText();
        }
    }

    @Override
    protected @NotNull JComponent createCenterPanel() {
        JComponent component = console.getComponent();
        component.setPreferredSize(JBUI.size(800, 500));
        return component;
    }

    @Override
    protected Action @NotNull [] createActions() {
        return new Action[]{getCancelAction()};
    }

    @Override
    protected @NotNull String getDimensionServiceKey() {
        return "lsp4ij.installer.output";
    }

    @VisibleForTesting
    @NotNull ConsoleView getConsole() {
        return console;
    }
}
