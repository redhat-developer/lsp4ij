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
package com.redhat.devtools.lsp4ij.launching.ui;

import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import org.jetbrains.annotations.NotNull;

import javax.swing.JComponent;
import javax.swing.JScrollPane;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;

/**
 * The New Language Server dialog fits its fields, whether a template is loaded before it is shown, as Import... in the
 * settings loads it, or after, as Import template... in the dialog (#2766).
 */
public class NewLanguageServerDialogSizeTest extends BasePlatformTestCase {

    public void testTheServerTabFitsTheDialogWhenATemplateIsLoadedBeforeTheDialogIsShown() {
        var dialog = new NewLanguageServerDialog(getProject());
        try {
            // The CSS template, whose command, resolved, is as long as the dialog shows
            dialog.loadFromTemplate(cssTemplate());

            assertTheServerTabFits(dialog);
        } finally {
            Disposer.dispose(dialog.getDisposable());
        }
    }

    public void testTheServerTabFitsTheDialogWithoutATemplate() {
        var dialog = new NewLanguageServerDialog(getProject());
        try {
            assertTheServerTabFits(dialog);
        } finally {
            Disposer.dispose(dialog.getDisposable());
        }
    }

    public void testTheDialogHasTheSameSizeWithAndWithoutATemplate() {
        var empty = new NewLanguageServerDialog(getProject());
        var loaded = new NewLanguageServerDialog(getProject());
        try {
            loaded.loadFromTemplate(cssTemplate());

            assertEquals(contentOf(empty).getPreferredSize(), contentOf(loaded).getPreferredSize());
        } finally {
            Disposer.dispose(empty.getDisposable());
            Disposer.dispose(loaded.getDisposable());
        }
    }

    /**
     * Lays the dialog out at the size which it opens with, its preferred size, and checks that the Server tab shows its
     * fields whole, without a horizontal scroll bar.
     */
    private static void assertTheServerTabFits(@NotNull NewLanguageServerDialog dialog) {
        JComponent content = contentOf(dialog);
        Dimension size = content.getPreferredSize();
        content.setSize(size);
        layOut(content);

        var name = dialog.getPreferredFocusedComponent();
        var serverTab = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, name);
        assertNotNull(serverTab);
        JViewport viewport = serverTab.getViewport();
        assertTrue("the Server tab is " + viewport.getView().getWidth() + " wide, in a dialog of " + size
                        + " which shows " + viewport.getWidth() + " of it",
                viewport.getView().getWidth() <= viewport.getWidth());
    }

    // The content of the dialog, which it is packed around
    private static @NotNull JComponent contentOf(@NotNull NewLanguageServerDialog dialog) {
        Component component = dialog.getPreferredFocusedComponent();
        assertNotNull(component);
        while (component.getParent() instanceof JComponent parent) {
            component = parent;
        }
        return (JComponent) component;
    }

    private static void layOut(@NotNull Component component) {
        component.doLayout();
        if (component instanceof Container container) {
            for (Component child : container.getComponents()) {
                layOut(child);
            }
        }
    }

    private static @NotNull LanguageServerTemplate cssTemplate() {
        return LanguageServerTemplateManager.getInstance().getTemplates().stream()
                .filter(template -> "vscode-css-language-server".equals(template.getId()))
                .findFirst()
                .orElseThrow();
    }
}
