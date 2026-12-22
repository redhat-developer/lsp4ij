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
package com.redhat.devtools.lsp4ij.settings.ui;

import com.intellij.testFramework.LightPlatformTestCase;
import com.intellij.ui.components.JBTextField;
import com.redhat.devtools.lsp4ij.ui.FormPanelBuilder;

import javax.swing.JComponent;
import java.awt.Dimension;

/**
 * The description of a language server or a debug adapter, a comment of the Kotlin UI DSL, can be narrower than its
 * comment, as a form in a narrow dialog makes it: since IntelliJ 2026.1 the DSL keeps a field of a form as wide as its
 * minimum width (#2798).
 */
public class DescriptionPanelTest extends LightPlatformTestCase {

    private static final String DESCRIPTION = "A language server which checks the files of a project as they are typed. "
            .repeat(4);

    public void testTheDescriptionCanBeNarrowerThanItsCommentButNotLower() {
        JComponent description = DescriptionPanel.create(DESCRIPTION);

        Dimension minimumSize = description.getMinimumSize();
        assertEquals(0, minimumSize.width);
        assertTrue("The description keeps the height of its comment", minimumSize.height > 0);
    }

    public void testAFormWithADescriptionCanBeNarrowerThanTheDescription() {
        JComponent description = DescriptionPanel.create(DESCRIPTION);
        var form = new FormPanelBuilder()
                .addComponent(description)
                .addLabeledComponent("Name:", new JBTextField())
                .getPanel();

        assertTrue("The form can be narrower than the description",
                form.getMinimumSize().width < description.getPreferredSize().width);
    }

    public void testABlankDescriptionTakesNoSpace() {
        JComponent description = DescriptionPanel.create("  ");

        assertEquals(new Dimension(0, 0), description.getPreferredSize());
        assertEquals(new Dimension(0, 0), description.getMinimumSize());
    }
}
