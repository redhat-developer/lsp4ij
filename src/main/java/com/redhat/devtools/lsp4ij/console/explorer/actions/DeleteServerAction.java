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
package com.redhat.devtools.lsp4ij.console.explorer.actions;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.LanguageServerStoreActions;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Delete (only) user defined language server action: Delete Server, or Delete Servers when several are selected, in
 * the LSP Consoles and on the settings page of the language servers alike (#2765). A language server of the IDE is
 * deleted once the user confirmed it, and one of the project with its folder, once the user confirmed that it is
 * removed for everybody who uses the project. It needs no index, so it works while the project indexes, as the Remove
 * button which it replaced on the settings page did.
 */
public class DeleteServerAction extends AnAction implements DumbAware {

    private final @NotNull Supplier<? extends @NotNull List<? extends LanguageServerDefinition>> serversSupplier;
    private final @NotNull ActionUpdateThread updateThread;
    private final @Nullable Project project;
    private final @NotNull BiPredicate<@NotNull Project, @NotNull ProjectUserDefinedLanguageServerDefinition> removeFromProject;

    public DeleteServerAction(LanguageServerDefinition languageServerDefinition) {
        this(List.of(languageServerDefinition));
    }

    /**
     * Creates the action which deletes the user-defined language servers of the given ones, as several selected in
     * the LSP Consoles.
     *
     * @param servers the language servers.
     */
    @ApiStatus.Internal
    public DeleteServerAction(@NotNull List<? extends LanguageServerDefinition> servers) {
        this(() -> servers, ActionUpdateThread.BGT, null, LanguageServerStoreActions::removeFromProject);
    }

    /**
     * Creates the action which deletes the user-defined language servers which the given supplier gives, as those
     * selected on the settings page of the language servers.
     *
     * @param serversSupplier   gives the language servers.
     * @param updateThread      the thread of the update of the action, which reads the supplier.
     * @param project           the project, or null for the one of the event of the action.
     * @param removeFromProject removes a language server of the project, with its folder, once the user confirmed it,
     *                          and returns whether it removed it.
     */
    @ApiStatus.Internal
    public DeleteServerAction(@NotNull Supplier<? extends @NotNull List<? extends LanguageServerDefinition>> serversSupplier,
                              @NotNull ActionUpdateThread updateThread,
                              @Nullable Project project,
                              @NotNull BiPredicate<@NotNull Project, @NotNull ProjectUserDefinedLanguageServerDefinition> removeFromProject) {
        this.serversSupplier = serversSupplier;
        this.updateThread = updateThread;
        this.project = project;
        this.removeFromProject = removeFromProject;
        getTemplatePresentation().setText(LanguageServerBundle.message("action.lsp.console.explorer.delete.server.text"));
        getTemplatePresentation().setDescription(LanguageServerBundle.message("action.lsp.console.explorer.delete.server.description"));
        getTemplatePresentation().setIcon(AllIcons.General.Remove);
    }

    @Override
    public void update(@NotNull AnActionEvent e) {
        Project project = projectOf(e);
        List<LanguageServerDefinition> servers = getDeletableServers();
        boolean single = servers.size() <= 1;
        e.getPresentation().setText(LanguageServerBundle.message(single
                ? "action.lsp.console.explorer.delete.server.text"
                : "action.lsp.console.explorer.delete.servers.text"));
        e.getPresentation().setDescription(LanguageServerBundle.message(single
                ? "action.lsp.console.explorer.delete.server.description"
                : "action.lsp.console.explorer.delete.servers.description"));
        e.getPresentation().setEnabled((project == null || !project.isDisposed()) && !servers.isEmpty());
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        var project = projectOf(e);
        if (project == null || project.isDisposed()) {
            return;
        }
        List<LanguageServerDefinition> servers = getDeletableServers();
        // A language server of the project asks on its own, as its folder is removed for everybody
        List<LanguageServerDefinition> ofTheIde = servers.stream()
                .filter(server -> !(server instanceof ProjectUserDefinedLanguageServerDefinition))
                .toList();
        if (!ofTheIde.isEmpty() && !confirm(project, ofTheIde)) {
            return;
        }
        for (var server : servers) {
            if (server instanceof ProjectUserDefinedLanguageServerDefinition projectServer) {
                // With its folder, once the user confirmed that it is removed for everybody (#2588), rather than
                // unregistered until the next load of .lsp4ij, which has it still
                removeFromProject.test(project, projectServer);
            } else {
                LanguageServersRegistry.getInstance().removeServerDefinition(project, server);
            }
        }
    }

    /**
     * Asks the user to confirm that the given language servers of the IDE are deleted, naming the language server, or
     * the number of them and their names.
     *
     * @return true if the user confirmed it.
     */
    private static boolean confirm(@NotNull Project project, @NotNull List<LanguageServerDefinition> servers) {
        boolean single = servers.size() == 1;
        String message = single
                ? LanguageServerBundle.message("action.lsp.console.explorer.delete.server.confirm.dialog.message",
                servers.get(0).getDisplayName())
                : LanguageServerBundle.message("action.lsp.console.explorer.delete.servers.confirm.dialog.message",
                servers.size(), servers.stream()
                        .map(LanguageServerDefinition::getDisplayName)
                        .collect(Collectors.joining(", ")));
        String title = LanguageServerBundle.message(single
                ? "action.lsp.console.explorer.delete.server.confirm.dialog.title"
                : "action.lsp.console.explorer.delete.servers.confirm.dialog.title");
        return Messages.showOkCancelDialog(project, message, title,
                LanguageServerBundle.message("action.lsp.console.explorer.delete.server.confirm.dialog.ok"),
                Messages.getCancelButton(), Messages.getWarningIcon()) == Messages.OK;
    }

    private @NotNull List<LanguageServerDefinition> getDeletableServers() {
        return serversSupplier.get().stream()
                .filter(UserDefinedLanguageServerDefinition.class::isInstance)
                .map(LanguageServerDefinition.class::cast)
                .toList();
    }

    private @Nullable Project projectOf(@NotNull AnActionEvent e) {
        return project != null ? project : e.getProject();
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return updateThread;
    }
}
