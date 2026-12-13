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
package com.redhat.devtools.lsp4ij.dap.settings.ui;

import com.intellij.util.ui.FormBuilder;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.awt.Container;
import java.awt.GridBagLayout;
import java.awt.GridBagLayoutInfo;

/**
 * The layout of a form of the editor of a DAP run configuration, which keeps the preferred heights of its rows when it
 * is narrower than its preferred width (#2618).
 * <p>
 * A {@link GridBagLayout} which is smaller than its preferred size in one direction lays out all its components at
 * their minimum sizes, in both. The form of a run configuration is as high as its preferred height, which the dialog
 * gives it, but a narrow dialog, as the Edit Configuration dialog which opens before a run at a fixed size, gives it
 * less than its preferred width: its rows would then lose height, the JSON editor of the DAP parameters would be cut to
 * a few lines, and the height which they no longer take would be split above the first row and below the last one.
 * This layout keeps the preferred sizes while the form is as high as its preferred height: the columns which take extra
 * width, as the one of the fields, give up the width which the form lacks, and the fields become narrower.
 */
@ApiStatus.Internal
public final class PreferredHeightGridBagLayout extends GridBagLayout {

    // Set while the layout lays out a container which is as high as its preferred height
    private boolean keepPreferredHeights;

    /**
     * Creates a form builder whose panel has this layout.
     *
     * @return the form builder.
     */
    public static @NotNull FormBuilder createFormBuilder() {
        var builder = FormBuilder.createFormBuilder();
        // Before a row is added: a layout keeps the constraints of the components which are added to it
        builder.getPanel().setLayout(new PreferredHeightGridBagLayout());
        return builder;
    }

    @Override
    protected void arrangeGrid(Container parent) {
        // Lower than that, the rows give up height as a GridBagLayout does
        keepPreferredHeights = parent.getHeight() >= preferredLayoutSize(parent).height;
        try {
            super.arrangeGrid(parent);
        } finally {
            keepPreferredHeights = false;
        }
    }

    @Override
    protected GridBagLayoutInfo getLayoutInfo(Container parent, int sizeflag) {
        // The minimum sizes, which the layout takes when the container is smaller than its preferred size, are then the
        // preferred ones, whose width the columns which take extra width give up
        return super.getLayoutInfo(parent, keepPreferredHeights ? PREFERREDSIZE : sizeflag);
    }
}
