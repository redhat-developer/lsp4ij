/*******************************************************************************
 * Copyright (c) 2024 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.semanticTokens.inspector;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.ui.SimpleToolWindowPanel;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.JBFont;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import javax.swing.*;
import java.awt.*;
import java.util.List;

/**
 * Semantic tokens 'detail' panel show on the left of the semantic tokens inspector view.
 */
public class SemanticTokensInspectorDetail extends SimpleToolWindowPanel implements Disposable {

    private final SemanticTokensInspectorToolWindowPanel panel;

    private final JBCheckBox showTextAttributesCheckBox = new JBCheckBox(LanguageServerBundle.message("lsp.semantic.tokens.inspector.show.text.attributes"));
    private final JBCheckBox showTokenTypeCheckBox = new JBCheckBox(LanguageServerBundle.message("lsp.semantic.tokens.inspector.show.token.type"));
    private final JBCheckBox showTokenModifiersCheckBox = new JBCheckBox(LanguageServerBundle.message("lsp.semantic.tokens.inspector.show.token.modifiers"));

    // How many tokens of the data of an answer are shown, which can have tens of thousands
    static final int MAX_DATA_TOKENS = 1000;

    // The answer of the language server that the tokens of the selected file come from (#2349)
    private final JBLabel languageServerLabel = new JBLabel();
    private final JBLabel tokenTypesLabel = new JBLabel();
    private final JBLabel tokenModifiersLabel = new JBLabel();
    private final JBTextArea dataArea = new JBTextArea();

    public SemanticTokensInspectorDetail(SemanticTokensInspectorToolWindowPanel panel) {
        super(true, false);
        this.panel = panel;
        this.setContent(createUI());
    }

    private JPanel createUI() {
        FormBuilder builder = FormBuilder
                .createFormBuilder()
                .setFormLeftIndent(10);
        builder.addComponent(showTextAttributesCheckBox);
        builder.addComponent(showTokenTypeCheckBox);
        builder.addComponent(showTokenModifiersCheckBox);
        builder.addSeparator();
        builder.addComponent(languageServerLabel);
        tokenTypesLabel.setAllowAutoWrapping(true);
        tokenModifiersLabel.setAllowAutoWrapping(true);
        builder.addComponent(tokenTypesLabel);
        builder.addComponent(tokenModifiersLabel);
        dataArea.setEditable(false);
        dataArea.setFont(JBFont.create(new Font(Font.MONOSPACED, Font.PLAIN, JBFont.label().getSize())));
        builder.addLabeledComponentFillVertically(LanguageServerBundle.message("lsp.semantic.tokens.inspector.data"),
                new JBScrollPane(dataArea));
        showAnswer(null);

        showTextAttributesCheckBox.addChangeListener(e -> panel.refresh());
        showTokenTypeCheckBox.addChangeListener(e -> panel.refresh());
        showTokenModifiersCheckBox.addChangeListener(e -> panel.refresh());

        showTextAttributesCheckBox.setSelected(true);
        return builder.getPanel();
    }

    /**
     * Shows the answer of the language server that the given tokens come from: its name, its legend and its data.
     *
     * @param data the tokens of the selected file, or null when none is selected.
     */
    void showAnswer(@Nullable SemanticTokensInspectorData data) {
        var legend = data != null ? data.legend() : null;
        languageServerLabel.setText(LanguageServerBundle.message("lsp.semantic.tokens.inspector.language.server",
                data != null && data.languageServer() != null ? data.languageServer() : "-"));
        tokenTypesLabel.setText(LanguageServerBundle.message("lsp.semantic.tokens.inspector.legend.types",
                legend != null ? String.join(", ", legend.getTokenTypes()) : "-"));
        tokenModifiersLabel.setText(LanguageServerBundle.message("lsp.semantic.tokens.inspector.legend.modifiers",
                legend != null ? String.join(", ", legend.getTokenModifiers()) : "-"));
        var text = data != null && data.data() != null ? formatData(data.data(), MAX_DATA_TOKENS) : "";
        if (!text.equals(dataArea.getText())) {
            dataArea.setText(text);
            dataArea.setCaretPosition(0);
        }
    }

    /**
     * Returns the data of the answer that is shown, as text.
     */
    @TestOnly
    @NotNull String getShownData() {
        return dataArea.getText();
    }

    /**
     * Returns the given data of an answer as a line per token, of its five integers: line, character, length, type
     * and modifiers, both relative as the answer has them, up to the given number of tokens.
     *
     * @param data      the data of an answer.
     * @param maxTokens the number of tokens to show.
     * @return the data as a line per token.
     */
    static @NotNull String formatData(@NotNull List<Integer> data, int maxTokens) {
        int tokens = data.size() / 5;
        var text = new StringBuilder();
        for (int token = 0; token < tokens && token < maxTokens; token++) {
            for (int i = 0; i < 5; i++) {
                if (i > 0) {
                    text.append(' ');
                }
                text.append(data.get(token * 5 + i));
            }
            text.append('\n');
        }
        if (tokens > maxTokens) {
            text.append(LanguageServerBundle.message("lsp.semantic.tokens.inspector.data.more", tokens - maxTokens));
        }
        return text.toString();
    }

    public boolean isShowTextAttributes() {
        return showTextAttributesCheckBox.isSelected();
    }

    public boolean isShowTokenType() {
        return showTokenTypeCheckBox.isSelected();
    }

    public boolean isShowTokenModifiers() {
        return showTokenModifiersCheckBox.isSelected();
    }

    @Override
    public void dispose() {

    }
}
