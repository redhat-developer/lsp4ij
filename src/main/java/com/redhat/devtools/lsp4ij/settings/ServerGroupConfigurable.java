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
package com.redhat.devtools.lsp4ij.settings;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.ui.MasterDetailsComponent;
import com.intellij.openapi.ui.NamedConfigurable;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.util.function.Supplier;

/**
 * A group of the list of the Language Servers or the Debug Adapter Protocol settings, which the list shows once the
 * project shares servers in {@code .lsp4ij} (G20 of #2588): the servers of the project, and those of the IDE, with the
 * servers of the plugins. Its page tells where the servers of the group are stored.
 */
@ApiStatus.Internal
public final class ServerGroupConfigurable extends NamedConfigurable<ServerGroupConfigurable.Group> {

    /**
     * Where the servers of a group are stored.
     */
    public enum Group {
        /**
         * In {@code .lsp4ij} of the project, which shares them with everybody who uses the project.
         */
        PROJECT,
        /**
         * In the settings of this IDE, for all projects, or in a plugin.
         */
        IDE
    }

    private final @NotNull Group group;
    private final @NotNull String displayName;
    private final @NotNull Supplier<? extends @NotNull JComponent> details;
    // The page, which holds what details made, which updatePage() makes again
    private @Nullable JPanel component;

    /**
     * Creates a group of the given kind.
     *
     * @param group       where the servers of the group are stored.
     * @param displayName the name of the group, as the list shows it.
     * @param details     creates the page of the group, which tells where its servers are stored.
     */
    public ServerGroupConfigurable(@NotNull Group group,
                                   @NotNull String displayName,
                                   @NotNull Supplier<? extends @NotNull JComponent> details) {
        super(false, null);
        this.group = group;
        this.displayName = displayName;
        this.details = details;
    }

    /**
     * Returns true if the given node of a list is the one of a group of the given kind.
     *
     * @param node  a node of the list.
     * @param group the kind of group.
     * @return true if it is the node of that group.
     */
    public static boolean isGroup(@Nullable Object node, @NotNull Group group) {
        return node instanceof MasterDetailsComponent.MyNode myNode
                && myNode.getConfigurable() instanceof ServerGroupConfigurable configurable
                && configurable.group == group;
    }

    /**
     * Returns true if the given node of a list is the one of a group.
     *
     * @param node a node of the list.
     * @return true if it is the node of a group.
     */
    public static boolean isGroup(@Nullable Object node) {
        return node instanceof MasterDetailsComponent.MyNode myNode
                && myNode.getConfigurable() instanceof ServerGroupConfigurable;
    }

    @Override
    public void setDisplayName(String name) {
        // The name of a group isn't editable
    }

    @Override
    public Group getEditableObject() {
        return group;
    }

    @Override
    public String getBannerSlogan() {
        return displayName;
    }

    @Override
    public JComponent createOptionsPanel() {
        if (component == null) {
            component = new JPanel(new BorderLayout());
            component.setBorder(JBUI.Borders.empty(8, 10));
            component.add(details.get(), BorderLayout.CENTER);
        }
        return component;
    }

    /**
     * Makes the page again, if it was made, as once the project is trusted, which no longer has servers which wait for
     * its trust.
     */
    public void updatePage() {
        if (component != null) {
            component.removeAll();
            component.add(details.get(), BorderLayout.CENTER);
            component.revalidate();
            component.repaint();
        }
    }

    @Override
    public String getDisplayName() {
        return displayName;
    }

    @Override
    public @Nullable Icon getIcon(boolean expanded) {
        return group == Group.PROJECT ? AllIcons.Nodes.Folder : AllIcons.Nodes.HomeFolder;
    }

    @Override
    public boolean isModified() {
        return false;
    }

    @Override
    public void apply() throws ConfigurationException {
        // A group has nothing to save
    }

    @Override
    public void disposeUIResources() {
        component = null;
    }
}
