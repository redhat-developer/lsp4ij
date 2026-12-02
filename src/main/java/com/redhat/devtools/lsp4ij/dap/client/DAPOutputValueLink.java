/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.client;

import com.intellij.execution.filters.HyperlinkInfoBase;
import com.intellij.execution.impl.ConsoleViewImpl;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.ScrollPaneFactory;
import com.intellij.ui.awt.RelativePoint;
import com.intellij.util.ui.JBUI;
import com.intellij.xdebugger.frame.XValue;
import com.intellij.xdebugger.impl.evaluate.quick.XDebuggerTreeCreator;
import com.redhat.devtools.lsp4ij.dap.client.variables.DAPOutputValue;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * The link after a structured output of a DAP session, which shows the tree of its value in a popup, as the value popup
 * of an expression does (#2168). The debug adapter is asked for the children as the tree is expanded, as long as the
 * program hasn't stopped or resumed since the output: then the tree says that the program has run.
 */
final class DAPOutputValueLink extends HyperlinkInfoBase {

    // How much of the output the title of the popup shows
    private static final int TITLE_LENGTH = 60;

    private final @NotNull DAPClient client;
    private final @NotNull String output;
    private final int variablesReference;
    private final int epoch;

    DAPOutputValueLink(@NotNull DAPClient client, @NotNull String output, int variablesReference, int epoch) {
        this.client = client;
        this.output = output;
        this.variablesReference = variablesReference;
        this.epoch = epoch;
    }

    /**
     * Returns the value that the link shows.
     */
    @NotNull XValue getValue() {
        return DAPOutputValue.of(client, output.strip(), variablesReference, epoch);
    }

    @Override
    public void navigate(@NotNull Project project, @Nullable RelativePoint hyperlinkLocationPoint) {
        var debugProcess = client.getDebugProcess();
        if (!(debugProcess.getSession().getConsoleView() instanceof ConsoleViewImpl console)) {
            return;
        }
        var editor = console.getEditor();
        if (editor == null) {
            return;
        }
        var title = StringUtil.shortenTextWithEllipsis(output.strip().lines().findFirst().orElse(""), TITLE_LENGTH, 0);
        // The tree of the value, as the value popup of an expression has it, whose nodes ask for their children
        var tree = new XDebuggerTreeCreator(project, debugProcess.getEditorsProvider(), null, null)
                .createTree(Pair.create(getValue(), title));
        var popup = JBPopupFactory.getInstance()
                .createComponentPopupBuilder(ScrollPaneFactory.createScrollPane(tree), tree)
                .setTitle(title)
                .setResizable(true)
                .setMovable(true)
                .setRequestFocus(true)
                .setMinSize(JBUI.size(300, 150))
                .createPopup();
        if (tree instanceof Disposable disposableTree) {
            Disposer.register(popup, disposableTree);
        }
        if (hyperlinkLocationPoint != null) {
            popup.show(hyperlinkLocationPoint);
        } else {
            popup.showInBestPositionFor(editor);
        }
    }
}
