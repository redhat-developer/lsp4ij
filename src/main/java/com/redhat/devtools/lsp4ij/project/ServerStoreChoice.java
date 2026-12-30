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
package com.redhat.devtools.lsp4ij.project;

import com.intellij.ide.trustedProjects.TrustedProjects;
import com.intellij.openapi.project.Project;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBRadioButton;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.Box;
import javax.swing.ButtonGroup;
import javax.swing.JComponent;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;

/**
 * Where a new server is stored, which the New Language Server and the New Debug Adapter dialogs ask above their fields
 * (G19 of #2588): in the settings of this IDE, for all projects, as before, which is the default, or in the project,
 * which shares it in {@code .lsp4ij} with everybody who uses the project. The project is offered only if it can share
 * servers ({@link ProjectServersLoader#getFolder}) and is trusted, as LSP4IJ starts no server of an untrusted project,
 * and its servers are loaded, which a project whose servers wait for the trust from LSP4IJ doesn't have yet, also once
 * the trusted locations of the IDE have it: a new server could take the id of one which waits. The dialog asks {@link
 * #whyNotIn} again as it validates its fields, and as it creates the server, as the trust may have changed meanwhile.
 */
@ApiStatus.Internal
public final class ServerStoreChoice {

    private static final Logger LOGGER = LoggerFactory.getLogger(ServerStoreChoice.class);

    private final @Nullable Project project;
    // The folder of the servers of the kind of the dialog in the project, as .lsp4ij/lsp, or null if it can't share any
    private final @Nullable Path folders;
    private final @NotNull String kindFolder;
    private final JBRadioButton ideButton = new JBRadioButton(LanguageServerBundle.message("new.server.dialog.store.in.ide"), true);
    private final JBRadioButton projectButton = new JBRadioButton(LanguageServerBundle.message("new.server.dialog.store.in.project"));
    private final JBLabel hint = new JBLabel();
    private final JPanel component = new JPanel(new BorderLayout());
    private @Nullable String name;
    // The keys of the names of the folders which the project has, which a new folder doesn't take, as the hint shows
    // it: listed once, as the project is chosen, rather than as each key is typed; create() lists them again. Null
    // until then
    private @Nullable Set<String> usedFolderNames;

    /**
     * Creates the choice of a dialog which creates a server of the given kind in the given project.
     *
     * @param project         the project of the dialog, or null for a dialog which has none.
     * @param languageServers true for a language server, false for a debug adapter.
     */
    public ServerStoreChoice(@Nullable Project project, boolean languageServers) {
        this.project = project;
        this.kindFolder = languageServers
                ? ProjectServersLoader.LANGUAGE_SERVERS_FOLDER
                : ProjectServersLoader.DEBUG_ADAPTERS_FOLDER;
        Path projectFolder = project != null ? ProjectServersLoader.getFolder(project) : null;
        this.folders = projectFolder != null ? projectFolder.resolve(kindFolder) : null;
        var group = new ButtonGroup();
        group.add(ideButton);
        group.add(projectButton);
        String unavailable = whyNotIn(project);
        projectButton.setEnabled(unavailable == null);
        projectButton.setToolTipText(unavailable);
        hint.setForeground(UIUtil.getContextHelpForeground());
        hint.setMinimumSize(JBUI.emptySize());
        hint.setBorder(JBUI.Borders.emptyLeft(12));
        // The hint at the right of the choices, on their line, which it doesn't leave: a long name of a folder is cut
        // short, which its tooltip tells whole
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        buttons.add(ideButton);
        buttons.add(Box.createHorizontalStrut(JBUI.scale(8)));
        buttons.add(projectButton);
        component.add(buttons, BorderLayout.WEST);
        component.add(hint, BorderLayout.CENTER);
        ideButton.addItemListener(e -> updateHint());
        projectButton.addItemListener(e -> updateHint());
        updateHint();
    }

    /**
     * Returns true if a server can be stored in the given project now: it can share servers, as one with a directory
     * of its own on disk, it is trusted, and its servers don't wait for its trust.
     *
     * @param project a project, or null.
     * @return true if a server can be stored in the project.
     */
    public static boolean canStoreIn(@Nullable Project project) {
        return whyNotIn(project) == null;
    }

    /**
     * Returns why a server can't be stored in the given project now, which the choice of the project tells as its
     * tooltip, and a dialog in which the user chose the project as its error, or null if it can be.
     *
     * @param project a project, or null.
     * @return why a server can't be stored in the project, or null.
     */
    public static @Nullable String whyNotIn(@Nullable Project project) {
        if (project == null || project.isDisposed() || ProjectServersLoader.getFolder(project) == null) {
            return LanguageServerBundle.message("new.server.dialog.store.in.project.unavailable");
        }
        if (!TrustedProjects.isProjectTrusted(project)) {
            return LanguageServerBundle.message("new.server.dialog.store.in.project.untrusted");
        }
        if (ProjectServersLoader.getInstance(project).isWaitingForTrust()) {
            // Trusted in the trusted locations of the IDE, which name no project to the listeners: nothing loaded
            return LanguageServerBundle.message("new.server.dialog.store.in.project.not.loaded");
        }
        return null;
    }

    /**
     * Returns the row of the choice, which the dialog adds with the label of {@link #getLabel()}.
     */
    public @NotNull JComponent getComponent() {
        return component;
    }

    public static @NotNull String getLabel() {
        return LanguageServerBundle.message("new.server.dialog.store.in");
    }

    /**
     * Returns true if the user chose to store the server in the project, which can store it.
     */
    public boolean isProjectChosen() {
        return projectButton.isSelected() && projectButton.isEnabled();
    }

    /**
     * Runs the given listener once the user chose another place to store the server in.
     *
     * @param listener the listener.
     */
    public void addChoiceListener(@NotNull Runnable listener) {
        projectButton.addItemListener(e -> listener.run());
    }

    /**
     * Sets the name of the server, which gives the name of its folder in the project, which the hint shows.
     *
     * @param name the name of the server, as the user typed it.
     */
    public void setName(@Nullable String name) {
        this.name = name;
        updateHint();
    }

    private void updateHint() {
        if (isProjectChosen() && folders != null) {
            if (usedFolderNames == null) {
                try {
                    usedFolderNames = ProjectServerFolders.usedFolderNames(folders);
                } catch (IOException e) {
                    // The hint shows the folder of the name then, and the creation tells why it can't be listed
                    LOGGER.warn("Couldn't list the folders of '{}'", folders, e);
                    usedFolderNames = Set.of();
                }
            }
            // The folder which the server would get, as ProjectLanguageServers.create gives it, with the folders which
            // the project had as it was chosen
            Path folder = ProjectServerFolders.newFolder(folders, usedFolderNames, name);
            hint.setText(LanguageServerBundle.message("new.server.dialog.store.in.project.hint",
                    ProjectServersLoader.FOLDER_NAME + "/" + kindFolder + "/" + folder.getFileName()));
        } else {
            hint.setText(LanguageServerBundle.message("new.server.dialog.store.in.ide.hint"));
        }
        hint.setToolTipText(hint.getText());
    }

    @TestOnly
    public @NotNull JBRadioButton getProjectButton() {
        return projectButton;
    }

    @TestOnly
    public @NotNull JBLabel getHint() {
        return hint;
    }

    /**
     * Returns the project of the dialog, which stores the server when {@link #isProjectChosen()}.
     */
    public @Nullable Project getProject() {
        return project;
    }
}
