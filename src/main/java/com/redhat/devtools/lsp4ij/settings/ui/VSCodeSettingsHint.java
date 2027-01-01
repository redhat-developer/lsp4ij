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
package com.redhat.devtools.lsp4ij.settings.ui;

import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.settings.VSCodeSettings.Use;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JPanel;
import java.awt.event.ActionListener;
import java.util.function.Consumer;

/**
 * Tells in the Configuration tab of a language server that {@code .vscode/settings.json} has settings for it, and
 * whether they or the configuration which the tab shows win, with a link which opens the file, and one which turns it
 * off for the project, or on again (#2920). It is hidden while the file has none.
 */
@ApiStatus.Internal
public final class VSCodeSettingsHint extends JPanel {

    private static final String FILE = ".vscode/settings.json";

    private final JBLabel label = new JBLabel();
    private final ActionLink link;
    private @NotNull Use use = Use.NONE;
    private boolean sharedByProject;
    private boolean thisProject;

    /**
     * @param openFile opens the file in an editor.
     * @param setUsed  is given whether the file is used, once the user clicks the link: at once, without Apply.
     */
    VSCodeSettingsHint(@NotNull Runnable openFile, @NotNull Consumer<Boolean> setUsed) {
        setLayout(new BoxLayout(this, BoxLayout.X_AXIS));
        // Apart from the editor below it
        setBorder(JBUI.Borders.emptyBottom(4));
        label.setFont(JBUI.Fonts.smallFont());
        label.setForeground(UIUtil.getContextHelpForeground());
        // Shortened with an ellipsis in a narrow settings page, rather than widening it
        label.setMinimumSize(JBUI.emptySize());
        var fileLink = new ActionLink(FILE, (ActionListener) e -> openFile.run());
        fileLink.setFont(JBUI.Fonts.smallFont());
        link = new ActionLink("", (ActionListener) e -> setUsed.accept(use == Use.TURNED_OFF));
        link.setFont(JBUI.Fonts.smallFont());
        add(fileLink);
        add(Box.createHorizontalStrut(JBUI.scale(4)));
        add(label);
        add(Box.createHorizontalStrut(JBUI.scale(10)));
        add(link);
        add(Box.createHorizontalGlue());
        update(Use.NONE, false);
    }

    /**
     * Shows what the language server gets from the file.
     *
     * @param sharedByProject true if the project shares the language server, whose configuration wins over the file.
     */
    public void update(@NotNull Use use, boolean sharedByProject) {
        this.use = use;
        this.sharedByProject = sharedByProject;
        update();
    }

    /**
     * Shows whether the file, or the configuration which the tab shows, wins.
     *
     * @param thisProject true if the tab shows the configuration of this project, and false for all projects.
     */
    void setThisProject(boolean thisProject) {
        this.thisProject = thisProject;
        update();
    }

    private void update() {
        boolean used = use != Use.TURNED_OFF;
        String text = LanguageServerBundle.message(!used
                ? "language.server.vscode.settings.hint.turned.off"
                : thisProject || sharedByProject
                ? "language.server.vscode.settings.hint.used.below"
                : "language.server.vscode.settings.hint.used.over");
        label.setText(text);
        label.setToolTipText(text);
        link.setText(LanguageServerBundle.message(used
                ? "language.server.vscode.settings.hint.turn.off"
                : "language.server.vscode.settings.hint.turn.on"));
        setVisible(use != Use.NONE);
    }
}
