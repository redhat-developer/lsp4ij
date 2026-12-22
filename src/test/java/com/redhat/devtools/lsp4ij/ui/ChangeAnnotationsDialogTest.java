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

import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.testFramework.LightPlatformTestCase;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.ChangeAnnotations;

import java.util.List;
import java.util.Set;

/**
 * The dialog which asks which groups of the changes of a workspace edit to apply, whose form the Kotlin UI DSL lays out
 * (#2798), shows a check box for each group and applies the checked ones.
 */
public class ChangeAnnotationsDialogTest extends LightPlatformTestCase {

    public void testTheUncheckedGroupIsNotApplied() {
        var dialog = new ChangeAnnotationsDialog(getProject(), "Rename", List.of(
                new ChangeAnnotations.Group("Rename a", null, 1, List.of("a.txt")),
                new ChangeAnnotations.Group("Rename b", null, 1, List.of("b.txt"))));
        try {
            // The form, made again, whose check boxes the dialog reads
            var checkBoxes = UIUtil.findComponentsOfType(dialog.createCenterPanel(), JBCheckBox.class);
            assertEquals("A check box for each group", 2, checkBoxes.size());
            checkBoxes.stream()
                    .filter(checkBox -> "Rename b".equals(checkBox.getText()))
                    .findFirst()
                    .orElseThrow()
                    .setSelected(false);

            assertEquals(Set.of("Rename a"), dialog.getCheckedLabels());
        } finally {
            dialog.close(DialogWrapper.CANCEL_EXIT_CODE);
        }
    }
}
