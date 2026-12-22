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
package com.redhat.devtools.lsp4ij.dap.settings.ui;

import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.settings.ui.CommandLineWidget;
import com.redhat.devtools.lsp4ij.ui.FormPanelBuilder;

/**
 * The empty Command field of a debug adapter says that it starts the debug adapter, while it said "the language
 * server", as the field of a language server does (#2569).
 */
public class DebugAdapterCommandPlaceholderTest extends BasePlatformTestCase {

    public void testTheEmptyCommandOfADebugAdapterNamesTheDebugAdapter() {
        var panel = new DebugAdapterServerPanel(new FormPanelBuilder(), null,
                DebugAdapterServerPanel.EditionMode.NEW_USER_DEFINED, getProject());

        assertEquals(DAPBundle.message("dap.settings.editor.server.command.emptyText"),
                panel.getCommandLineWidget().getEmptyText().getText());
    }

    public void testTheEmptyCommandOfALanguageServerStillNamesTheLanguageServer() {
        assertEquals(LanguageServerBundle.message("language.server.command.emptyText"),
                new CommandLineWidget().getEmptyText().getText());
    }
}
