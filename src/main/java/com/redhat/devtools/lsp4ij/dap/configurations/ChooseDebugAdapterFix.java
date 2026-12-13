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
package com.redhat.devtools.lsp4ij.dap.configurations;

import com.intellij.ide.nls.NlsMessages;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.options.ConfigurationQuickFix;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.ui.SimpleListCellRenderer;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.settings.ServerReferenceChoices;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * The fix of the check of a run configuration which refers to a debug adapter which several debug adapters of the
 * settings match, as a shared run configuration does in another IDE, where its debug adapter has another id (#2587): a
 * popup lists them by name, and the workspace of the project keeps the one which the user chooses
 * ({@link ServerReferenceChoices}) for the id which the run configuration stores. The run configuration keeps that id:
 * a shared file which stored the id of this IDE would change with each commit of another IDE.
 */
final class ChooseDebugAdapterFix implements ConfigurationQuickFix {

    private final @NotNull Project project;
    private final @NotNull String storedId;
    private final @NotNull String label;
    private final @NotNull List<DebugAdapterServerDefinition> candidates;

    /**
     * Creates the fix of a run configuration which several debug adapters match.
     *
     * @param project    the project of the run configuration, whose workspace keeps the choice.
     * @param storedId   the id of the debug adapter which the run configuration stores.
     * @param label      how the run configuration names that debug adapter, which isn't found.
     * @param candidates the debug adapters which match it, in the order of their names.
     */
    ChooseDebugAdapterFix(@NotNull Project project,
                          @NotNull String storedId,
                          @NotNull String label,
                          @NotNull List<DebugAdapterServerDefinition> candidates) {
        this.project = project;
        this.storedId = storedId;
        this.label = label;
        this.candidates = List.copyOf(candidates);
    }

    @Override
    public void applyFix(@NotNull DataContext dataContext) {
        JBPopupFactory.getInstance()
                .createPopupChooserBuilder(candidates)
                .setTitle(DAPBundle.message("dap.settings.editor.configuration.server.choose", label))
                .setRenderer(SimpleListCellRenderer.<DebugAdapterServerDefinition>create((label, candidate, index) ->
                        label.setText(candidate != null ? toName(candidate, candidates) : "")))
                .setItemChosenCallback(this::choose)
                .createPopup()
                .showInBestPositionFor(dataContext);
    }

    /**
     * Keeps the given debug adapter, which the user chose, for the run configurations which store the id of the one
     * which isn't found.
     *
     * @param debugAdapter the chosen debug adapter.
     */
    void choose(@NotNull DebugAdapterServerDefinition debugAdapter) {
        if (!project.isDisposed()) {
            ServerReferenceChoices.getInstance(project).choose(ServerReferenceChoices.Kind.DEBUG_ADAPTER, storedId,
                    debugAdapter.getId());
        }
    }

    /**
     * Returns the debug adapters which the popup lists.
     *
     * @return the debug adapters which match the one which isn't found, in the order of their names.
     */
    @NotNull List<DebugAdapterServerDefinition> getCandidates() {
        return candidates;
    }

    /**
     * Returns the names of the given debug adapters, which match the one of a run configuration, as a check names them.
     *
     * @param candidates the debug adapters.
     * @return their names, each in quotes.
     */
    static @NotNull @Nls String toNames(@NotNull List<DebugAdapterServerDefinition> candidates) {
        return candidates.stream()
                .map(candidate -> DAPBundle.message("dap.settings.editor.configuration.server.candidate",
                        toName(candidate, candidates)))
                .collect(NlsMessages.joiningAnd());
    }

    /**
     * Returns the name of the given debug adapter among the others, with its id if another has the same name, as the
     * debug adapters which match a run configuration by its name have.
     */
    private static @NotNull @Nls String toName(@NotNull DebugAdapterServerDefinition candidate,
                                               @NotNull List<DebugAdapterServerDefinition> candidates) {
        String name = candidate.getDisplayName();
        boolean sameName = candidates.stream()
                .anyMatch(other -> other != candidate && name.equals(other.getDisplayName()));
        return sameName ? DAPBundle.message("dap.settings.editor.server.nameAndId", name, candidate.getId()) : name;
    }
}
