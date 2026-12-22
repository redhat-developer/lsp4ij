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

import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.ide.nls.NlsMessages;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.templates.ServerTemplate;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import javax.swing.Box;
import javax.swing.JComponent;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.event.ActionListener;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.function.Supplier;

/**
 * The row of the settings page of a server which a project shares (#2588) which tells where it is stored, with a link
 * which opens the {@code template.json} of its folder, and, below it, which of its values belong to this machine only,
 * which an Apply doesn't write to the folder, so that an edit of one doesn't publish the other. The row follows the
 * folder of the server, which a rename of the folder changes, once the page is updated ({@link #update}).
 */
@ApiStatus.Internal
public final class StoredInRow {

    private final @NotNull Project project;
    private final @NotNull Supplier<@NotNull Path> folder;
    private final @NotNull JComponent component;
    private final @NotNull ActionLink folderLink;
    private final @NotNull JBLabel localValuesHint = new JBLabel();

    /**
     * Creates the row of the folder of a server of the given project.
     *
     * @param project the project.
     * @param folder  the folder of the server as it is now, as {@code getFolder()} of its definition gives it.
     */
    public StoredInRow(@NotNull Project project, @NotNull Supplier<@NotNull Path> folder) {
        this.project = project;
        this.folder = folder;
        JPanel folderPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        folderPanel.add(new JBLabel(LanguageServerBundle.message("language.server.project.stored.in")));
        folderPanel.add(Box.createHorizontalStrut(JBUI.scale(4)));
        folderLink = new ActionLink(folderText(project, folder.get()), (ActionListener) e -> openTemplate());
        folderPanel.add(folderLink);
        // On the line of the link, which it doesn't leave in a narrow page: it is cut short there, rather than make the
        // page wider
        JBLabel shared = new JBLabel(LanguageServerBundle.message("language.server.project.stored.in.shared"));
        shared.setForeground(UIUtil.getContextHelpForeground());
        shared.setMinimumSize(JBUI.emptySize());
        JPanel row = new JPanel(new BorderLayout());
        row.add(folderPanel, BorderLayout.WEST);
        row.add(shared, BorderLayout.CENTER);
        localValuesHint.setForeground(UIUtil.getContextHelpForeground());
        localValuesHint.setVisible(false);
        component = JBUI.Panels.simplePanel(row).addToBottom(localValuesHint);
    }

    public @NotNull JComponent getComponent() {
        return component;
    }

    /**
     * Shows the folder of the server as it is now, and which values of the server belong to this machine only, or
     * hides that hint.
     *
     * @param localValues the hint, or null for none.
     */
    public void update(@Nullable String localValues) {
        folderLink.setText(folderText(project, folder.get()));
        localValuesHint.setText(localValues != null ? localValues : "");
        localValuesHint.setVisible(localValues != null && !localValues.isEmpty());
    }

    @TestOnly
    public @NotNull JBLabel getLocalValuesHint() {
        return localValuesHint;
    }

    @TestOnly
    public @NotNull ActionLink getFolderLink() {
        return folderLink;
    }

    /**
     * Returns the hint which tells which values of a server which a project shares belong to this machine only, which
     * the workspace of the project keeps and an Apply doesn't write to its folder (#2815), or an empty text if it has
     * none.
     *
     * @param command     true if it has a command which an installer set on this machine, which its folder doesn't have.
     * @param inputs      true if the inputs of its command have values.
     * @param environment true if it has environment variables, or doesn't include those of the system.
     * @return the hint, or an empty text.
     */
    public static @NotNull String localValuesText(boolean command, boolean inputs, boolean environment) {
        var values = new ArrayList<String>(3);
        if (command) {
            values.add(LanguageServerBundle.message("language.server.project.local.values.command"));
        }
        if (inputs) {
            values.add(LanguageServerBundle.message("language.server.project.local.values.inputs"));
        }
        if (environment) {
            values.add(LanguageServerBundle.message("language.server.project.local.values.environment"));
        }
        return values.isEmpty() ? "" : LanguageServerBundle.message("language.server.project.local.values",
                values.stream().collect(NlsMessages.joiningAnd()));
    }

    /**
     * Returns the given folder of the project as the user knows it, as {@code .lsp4ij/lsp/foo}.
     *
     * @param project the project.
     * @param folder  a folder in the project.
     * @return the folder, from the folder which has {@code .lsp4ij}, or its whole path if it isn't in it.
     */
    public static @NotNull String folderText(@NotNull Project project, @NotNull Path folder) {
        Path projectFolder = ProjectServersLoader.getFolder(project);
        if (projectFolder != null && projectFolder.getParent() != null && folder.startsWith(projectFolder)) {
            return projectFolder.getParent().relativize(folder).toString().replace('\\', '/');
        }
        return folder.toString();
    }

    /**
     * Opens the {@code template.json} of the folder in an editor, or tells that the folder has none, as once a pull
     * removed it, which the next load of the folder tells too.
     */
    private void openTemplate() {
        if (project.isDisposed()) {
            return;
        }
        Path folderPath = folder.get();
        Path templatePath = folderPath.resolve(ServerTemplate.TEMPLATE_FILE_NAME);
        // As the disk has it: the VFS may still have a file which a pull deleted, until it is refreshed
        VirtualFile template = Files.isRegularFile(templatePath)
                ? LocalFileSystem.getInstance().refreshAndFindFileByNioFile(templatePath)
                : null;
        if (template == null || template.isDirectory()) {
            Messages.showWarningDialog(component, LanguageServerBundle.message("language.server.project.stored.in.missing",
                            folderText(project, folderPath), ServerTemplate.TEMPLATE_FILE_NAME),
                    LanguageServerBundle.message("language.server.project.stored.in"));
            return;
        }
        new OpenFileDescriptor(project, template).navigate(true);
    }
}
