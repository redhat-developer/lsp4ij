/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.settings;

import com.intellij.openapi.util.Disposer;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.JBUI;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import org.jetbrains.annotations.NotNull;

import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;

/**
 * The tab Configuration of the page Language Servers (LSP4IJ), next to the tab Servers with the list of language
 * servers: the settings for all of them, the file operations timeout and the GitHub token of the installers (#2383).
 */
final class LanguageServersConfigurationTab {

    private JSpinner fileOperationsTimeoutSpinner;
    private GitHubTokenField gitHubTokenField;

    @NotNull JComponent createComponent() {        fileOperationsTimeoutSpinner = new JSpinner(
                new SpinnerNumberModel(
                        LanguageServerSettings.DEFAULT_FILE_OPERATIONS_TIMEOUT,
                        0, 60000, 500));
        fileOperationsTimeoutSpinner.setToolTipText(
                LanguageServerBundle.messageHtml("language.server.fileOperations.timeout.tooltip"));

        JPanel timeoutRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        timeoutRow.add(fileOperationsTimeoutSpinner);
        // The GitHub token of the installers, for the whole IDE (#2188)
        gitHubTokenField = new GitHubTokenField();
        JPanel settingsPanel = gitHubTokenField.addTo(FormBuilder.createFormBuilder()
                        .addLabeledComponent(new JLabel(
                                LanguageServerBundle.message("language.server.fileOperations.timeout")), timeoutRow))
                .getPanel();
        settingsPanel.setBorder(JBUI.Borders.empty(5));

        // At the top of the tab
        JPanel tab = new JPanel(new BorderLayout());
        tab.add(settingsPanel, BorderLayout.NORTH);
        reset();
        return tab;
    }

    boolean isModified() {
        if (fileOperationsTimeoutSpinner != null
                && (int) fileOperationsTimeoutSpinner.getValue() != GlobalLanguageServerSettings.getInstance().getFileOperationsTimeout()) {
            return true;
        }
        return gitHubTokenField != null && gitHubTokenField.isModified();
    }

    void apply() {
        if (fileOperationsTimeoutSpinner != null) {
            GlobalLanguageServerSettings.getInstance()
                    .setFileOperationsTimeout((int) fileOperationsTimeoutSpinner.getValue());
        }
        if (gitHubTokenField != null) {
            // Asynchronous: a token which the Password Safe doesn't store stays modified, and the field says why
            gitHubTokenField.apply();
        }
    }

    void reset() {
        if (fileOperationsTimeoutSpinner != null) {
            fileOperationsTimeoutSpinner.setValue(
                    GlobalLanguageServerSettings.getInstance().getFileOperationsTimeout());
        }
        if (gitHubTokenField != null) {
            gitHubTokenField.reset();
        }
    }

    void dispose() {
        if (gitHubTokenField != null) {
            Disposer.dispose(gitHubTokenField);
            gitHubTokenField = null;
        }
        fileOperationsTimeoutSpinner = null;
    }
}
