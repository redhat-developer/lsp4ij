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
package com.redhat.devtools.lsp4ij.ui;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.ChangeAnnotations;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.ui.FormPanelBuilder;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import javax.swing.JComponent;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Asks the user to confirm the changes of a workspace edit whose change annotations need confirmation (#2246): a check
 * box per label, checked, with the number of its changes and their files, and the annotation's description as tooltip.
 * The other changes of the edit are applied as they are.
 */
public class ChangeAnnotationsDialog extends DialogWrapper {

    // How many file names a group shows
    private static final int MAX_FILES = 3;

    private final @Nullable String title;
    private final @NotNull Map<String, JBCheckBox> checkBoxes = new LinkedHashMap<>();
    private final @NotNull List<ChangeAnnotations.Group> groups;

    @VisibleForTesting
    ChangeAnnotationsDialog(@NotNull Project project,
                            @Nullable String title,
                            @NotNull List<ChangeAnnotations.Group> groups) {
        super(project);
        this.title = title;
        this.groups = groups;
        setTitle(LanguageServerBundle.message("lsp.change.annotations.dialog.title"));
        setOKButtonText(LanguageServerBundle.message("lsp.change.annotations.dialog.apply"));
        init();
    }

    /**
     * Asks the user which groups of changes to apply.
     *
     * @return the labels of the checked groups, or null when the user cancels.
     */
    public static @Nullable Set<String> confirm(@NotNull Project project,
                                                @Nullable String title,
                                                @NotNull List<ChangeAnnotations.Group> groups) {
        var dialog = new ChangeAnnotationsDialog(project, title, groups);
        return dialog.showAndGet() ? dialog.getCheckedLabels() : null;
    }

    @Override
    protected @NotNull JComponent createCenterPanel() {
        var builder = new FormPanelBuilder();
        builder.addComponent(new JBLabel(title != null
                ? LanguageServerBundle.message("lsp.change.annotations.dialog.header.of", title)
                : LanguageServerBundle.message("lsp.change.annotations.dialog.header")));
        for (var group : groups) {
            var checkBox = new JBCheckBox(group.label(), true);
            checkBox.setToolTipText(group.description());
            checkBoxes.put(group.label(), checkBox);
            builder.addVerticalGap(4);
            builder.addComponent(checkBox);
            var files = group.files().size() > MAX_FILES
                    ? String.join(", ", group.files().subList(0, MAX_FILES)) + ", …"
                    : String.join(", ", group.files());
            var changes = new JBLabel(LanguageServerBundle.message("lsp.change.annotations.dialog.changes",
                    group.changes(), StringUtil.notNullize(files)), UIUtil.ComponentStyle.SMALL, UIUtil.FontColor.BRIGHTER);
            changes.setBorder(JBUI.Borders.emptyLeft(24));
            builder.addComponent(changes);
        }
        return builder.getPanel();
    }

    @VisibleForTesting
    @NotNull Set<String> getCheckedLabels() {
        return checkBoxes.entrySet().stream()
                .filter(entry -> entry.getValue().isSelected())
                .map(Map.Entry::getKey)
                .collect(Collectors.toSet());
    }
}
