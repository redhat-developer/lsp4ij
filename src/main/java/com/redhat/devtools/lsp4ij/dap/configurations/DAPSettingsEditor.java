/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.configurations;

import com.intellij.openapi.options.SettingsEditor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.VisibleForTesting;

import javax.swing.*;

/**
 * Debug Adapter Protocol (DAP) settings editor: the editor of a DAP run configuration, on one page, which refers to a
 * debug adapter of the settings (see {@link DAPRunConfigurationPanel}).
 *
 * @deprecated since 0.31.1, a {@link DAPRunConfiguration} has the platform's fragmented editor, as the Application and
 * Gradle run configurations have, which {@link DAPRunConfiguration#getConfigurationEditor()} gives (#2557). A plugin
 * whose {@link DebugAdapterDescriptorFactory#getConfigurationEditor} returns this editor keeps it, and gets the
 * fragmented editor once it no longer overrides that method. This holds for a {@link DAPRunConfiguration} only. A run
 * configuration of a plugin's own class, which extends {@link DAPRunConfigurationBase} and not
 * {@link DAPRunConfiguration}, can use neither this editor nor the fragmented one, which both edit a
 * {@link DAPRunConfiguration}: it gives an editor of its own, from its {@code getConfigurationEditor()} or from the
 * {@link DebugAdapterDescriptorFactory#getConfigurationEditor} of its factory.
 */
@Deprecated(since = "0.31.1")
public class DAPSettingsEditor extends SettingsEditor<DAPRunConfiguration> {

    private final @NotNull Project project;
    private final @NotNull DAPRunConfigurationPanel panel;

    public DAPSettingsEditor(@NotNull Project project) {
        this.project = project;
        // A change which the watcher of the editor doesn't see, as a click on a link, tells the dialog itself that the
        // run configuration is modified
        panel = new DAPRunConfigurationPanel(project, this::fireEditorStateChanged);
    }

    /**
     * Returns the panel of this editor, for the tests of its package.
     *
     * @return the panel.
     */
    @VisibleForTesting
    @NotNull DAPRunConfigurationPanel getPanel() {
        return panel;
    }

    @Override
    protected void resetEditorFrom(@NotNull DAPRunConfiguration runConfiguration) {
        panel.reset(runConfiguration);
    }

    @Override
    protected void applyEditorTo(@NotNull DAPRunConfiguration runConfiguration) {
        panel.apply(runConfiguration);
    }

    @NotNull
    @Override
    protected JComponent createEditor() {
        return panel.getComponent();
    }

    public @NotNull Project getProject() {
        return project;
    }

    @Override
    protected void disposeEditor() {
        super.disposeEditor();
        Disposer.dispose(panel);
    }
}
