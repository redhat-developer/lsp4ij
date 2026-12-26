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

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.util.Disposer;
import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.JBUI;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import com.redhat.devtools.lsp4ij.ui.FormPanelBuilder;
import com.redhat.devtools.lsp4ij.ui.LanguageServerSuggestionEditorNotificationProvider;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.util.List;
import java.util.function.Supplier;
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
    // The templates, null until something loaded them, and what loads them, which reads them from the JAR of LSP4IJ
    private final @NotNull Supplier<@Nullable LanguageServerTemplateManager> loadedTemplates;
    private final @NotNull Runnable loadTemplates;

    LanguageServersConfigurationTab() {
        this(() -> ApplicationManager.getApplication().getServiceIfCreated(LanguageServerTemplateManager.class),
                LanguageServerTemplateManager::getInstance);
    }

    LanguageServersConfigurationTab(@NotNull Supplier<@Nullable LanguageServerTemplateManager> loadedTemplates,
                                    @NotNull Runnable loadTemplates) {
        this.loadedTemplates = loadedTemplates;
        this.loadTemplates = loadTemplates;
    }

    @NotNull JComponent createComponent() {
        fileOperationsTimeoutSpinner = new JSpinner(
                new SpinnerNumberModel(
                        LanguageServerSettings.DEFAULT_FILE_OPERATIONS_TIMEOUT,
                        0, 60000, 500));
        fileOperationsTimeoutSpinner.setToolTipText(
                LanguageServerBundle.messageHtml("language.server.fileOperations.timeout.tooltip"));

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
        JPanel settingsPanel = gitHubTokenField.addTo(new FormPanelBuilder()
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
        loadTemplatesInBackground();
        return tab;
    }

    /**
     * Loads the templates if nothing did yet, not on the UI thread, as it reads them from the JAR of LSP4IJ, and then
     * shows the names of the dismissed ones. The New Language Server dialog of the page has them then too.
     */
    private void loadTemplatesInBackground() {
        if (loadedTemplates.get() != null) {
            return;
        }
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            loadTemplates.run();
            // Over the Settings dialog, which is modal
            ApplicationManager.getApplication().invokeLater(this::updateDismissedSuggestions, ModalityState.any());
        });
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
     * and the link only while there are some. Until the templates are loaded, it shows their ids.
     */
    private void updateDismissedSuggestions() {
        if (dismissedSuggestionsLabel == null || suggestAgainLink == null) {
            return;
        }
        List<String> ids = suggestAgainRequested
                ? List.of()
                : LanguageServerSuggestionEditorNotificationProvider.getDismissedTemplateIds();
        var templates = loadedTemplates.get();
        dismissedSuggestionsLabel.setText(ids.isEmpty()
                ? LanguageServerBundle.message("language.server.suggest.dismissed.none")
                : ids.stream()
                .map(id -> {
                    var template = templates != null ? templates.findTemplateById(id) : null;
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
