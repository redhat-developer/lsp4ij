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
import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.JBUI;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.internal.UiTexts;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import com.redhat.devtools.lsp4ij.ui.LanguageServerSuggestionEditorNotificationProvider;
import org.jetbrains.annotations.NotNull;

import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.util.List;
import java.util.stream.Collectors;

/**
 * The tab Configuration of the page Language Servers (LSP4IJ), next to the tab Servers with the list of language
 * servers: the settings for all of them, the file operations timeout and the GitHub token of the installers (#2383), and
 * the templates whose suggestion the user dismissed in the banner of a file, which it can make the banner suggest again
 * (#1173).
 */
final class LanguageServersConfigurationTab {

    private JSpinner fileOperationsTimeoutSpinner;
    private GitHubTokenField gitHubTokenField;
    private JBLabel dismissedSuggestionsLabel;
    private ActionLink suggestAgainLink;
    // Set by "Suggest them again", which Apply does
    private boolean suggestAgainRequested;

    @NotNull JComponent createComponent() {        fileOperationsTimeoutSpinner = new JSpinner(
                new SpinnerNumberModel(
                        LanguageServerSettings.DEFAULT_FILE_OPERATIONS_TIMEOUT,
                        0, 60000, 500));
        fileOperationsTimeoutSpinner.setToolTipText(
                UiTexts.html(LanguageServerBundle.message("language.server.fileOperations.timeout.tooltip")));

        JPanel timeoutRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        timeoutRow.add(fileOperationsTimeoutSpinner);
        // The GitHub token of the installers, for the whole IDE (#2188)
        gitHubTokenField = new GitHubTokenField();
        // The templates which the banner of a file no longer suggests, and the link which suggests them again (#1173)
        dismissedSuggestionsLabel = new JBLabel();
        suggestAgainLink = new ActionLink(LanguageServerBundle.message("language.server.suggest.dismissed.again"), e -> {
            suggestAgainRequested = true;
            updateDismissedSuggestions();
        });
        suggestAgainLink.setToolTipText(LanguageServerBundle.message("language.server.suggest.dismissed.again.tooltip"));
        JPanel dismissedSuggestionsRow = new JPanel(new FlowLayout(FlowLayout.LEFT, JBUI.scale(8), 0));
        dismissedSuggestionsRow.add(dismissedSuggestionsLabel);
        dismissedSuggestionsRow.add(suggestAgainLink);
        JPanel settingsPanel = gitHubTokenField.addTo(FormBuilder.createFormBuilder()
                        .addLabeledComponent(new JLabel(
                                LanguageServerBundle.message("language.server.fileOperations.timeout")), timeoutRow))
                .addLabeledComponent(new JLabel(LanguageServerBundle.message("language.server.suggest.dismissed")),
                        dismissedSuggestionsRow)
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
        if (suggestAgainRequested
                && !LanguageServerSuggestionEditorNotificationProvider.getDismissedTemplateIds().isEmpty()) {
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
        if (suggestAgainRequested) {
            LanguageServerSuggestionEditorNotificationProvider.suggestDismissedAgain();
            suggestAgainRequested = false;
            updateDismissedSuggestions();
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
        suggestAgainRequested = false;
        updateDismissedSuggestions();
    }

    /**
     * Shows the names of the templates whose suggestion the user dismissed, none once "Suggest them again" is clicked,
     * and the link only while there are some.
     */
    private void updateDismissedSuggestions() {
        if (dismissedSuggestionsLabel == null || suggestAgainLink == null) {
            return;
        }
        List<String> ids = suggestAgainRequested
                ? List.of()
                : LanguageServerSuggestionEditorNotificationProvider.getDismissedTemplateIds();
        var templates = LanguageServerTemplateManager.getInstance();
        dismissedSuggestionsLabel.setText(ids.isEmpty()
                ? LanguageServerBundle.message("language.server.suggest.dismissed.none")
                : ids.stream()
                .map(id -> {
                    var template = templates.findTemplateById(id);
                    return template != null ? template.getName() : id;
                })
                .collect(Collectors.joining(", ")));
        suggestAgainLink.setVisible(!ids.isEmpty());
    }

    void dispose() {
        if (gitHubTokenField != null) {
            Disposer.dispose(gitHubTokenField);
            gitHubTokenField = null;
        }
        fileOperationsTimeoutSpinner = null;
        dismissedSuggestionsLabel = null;
        suggestAgainLink = null;
    }
}
