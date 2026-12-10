/*******************************************************************************
 * Copyright (c) 2024 Red Hat Inc. and others.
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
package com.redhat.devtools.lsp4ij.settings.ui;

import com.intellij.ui.components.JBTextArea;
import com.intellij.util.ui.JBFont;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import org.jetbrains.annotations.NotNull;

/**
 * Command line widget used to fill the command to start a language server, or a debug adapter.
 */
public class CommandLineWidget extends JBTextArea {

    /**
     * Creates the widget for the command of a language server.
     */
    public CommandLineWidget() {
        this(LanguageServerBundle.message("language.server.command.emptyText"));
    }

    /**
     * Creates the widget with the given text, which it shows while it's empty.
     *
     * @param emptyText the text shown while the widget is empty, as what the command starts.
     */
    public CommandLineWidget(@NotNull String emptyText) {
        super(5, 0);
        super.setLineWrap(true);
        super.setWrapStyleWord(true);
        super.setFont(JBFont.regular());
        super.getEmptyText().setText(emptyText);
    }
}
