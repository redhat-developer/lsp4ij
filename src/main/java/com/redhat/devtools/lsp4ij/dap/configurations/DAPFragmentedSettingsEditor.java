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

import com.intellij.execution.ui.BeforeRunComponent;
import com.intellij.execution.ui.BeforeRunFragment;
import com.intellij.execution.ui.CommonTags;
import com.intellij.execution.ui.RunConfigurationFragmentedEditor;
import com.intellij.execution.ui.SettingsEditorFragment;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.util.Disposer;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationPanel.Part;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import javax.swing.JComponent;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * The editor of a DAP run configuration in the platform's fragmented editor, as the Application and Gradle run
 * configurations have it (#2557): a short form with what every run configuration needs, its debug adapter, its debug
 * mode, its debug configuration and the command which the run starts the debug adapter with, and, under Modify options,
 * what few run configurations need, which shows only while it has a value: the working directory, the file, the run
 * configuration's own DAP parameters and the trace. Before launch, and the options which show the settings before the
 * run and open or focus the tool window, are the platform's.
 * <p>
 * Its fragments show the parts of {@link DAPRunConfigurationPanel}, which resets and applies them all at once, as for
 * {@link DAPSettingsEditor}, so that a run configuration is stored as that editor stored it. An option which the user
 * removes has no value, as the options of the platform's run configurations.
 * <p>
 * A DAP run configuration has it unless the factory of its debug adapter gives an editor of its own
 * ({@link DAPRunConfiguration#getConfigurationEditor()}).
 */
@ApiStatus.Internal
public final class DAPFragmentedSettingsEditor extends RunConfigurationFragmentedEditor<DAPRunConfiguration> {

    private final @NotNull DAPRunConfigurationPanel panel;

    public DAPFragmentedSettingsEditor(@NotNull DAPRunConfiguration configuration) {
        // Without run configuration extensions, which a DAP run configuration has none of
        super(configuration);
        // A change which the watchers of the fragments don't see, as a click on a link, tells the dialog itself that
        // the run configuration is modified
        panel = new DAPRunConfigurationPanel(configuration.getProject(), this::fireEditorStateChanged, true);
        Disposer.register(this, panel);
    }

    /**
     * Returns the panel whose parts the fragments show, for the tests of its package.
     *
     * @return the panel.
     */
    @VisibleForTesting
    @NotNull DAPRunConfigurationPanel getPanel() {
        return panel;
    }

    @Override
    protected List<SettingsEditorFragment<DAPRunConfiguration, ?>> createRunFragments() {
        List<SettingsEditorFragment<DAPRunConfiguration, ?>> fragments = new ArrayList<>();
        // Before launch, as a fragment which the editor places itself, rather than below the page (#2566). A DAP run
        // configuration has no build task of its own, which the fragment would leave out of the tasks that show it
        fragments.add(BeforeRunFragment.createBeforeRun(new BeforeRunComponent(this), null));
        // "Show the run/debug configuration settings before start", "Open run/debug tool window when started" and
        // "Focus run/debug tool window when started", under Modify options, which the dialog shows as "Show this
        // page", "Activate tool window" and "Focus tool window" only below an editor which isn't fragmented
        fragments.addAll(BeforeRunFragment.createGroup());
        // Allow multiple instances, which the dialog shows only above an editor which isn't fragmented too, and only
        // when the factory of the run configuration lets the user choose it
        // The working directory goes in the group of IntelliJ's options of the operating system, under the name which
        // that option gives it in the language of the IDE, as ExecutionBundle, which names it, is internal
        String operatingSystem = DAPBundle.message("dap.settings.editor.fragment.group.operatingSystem");
        var factory = mySettings.getFactory();
        if (factory != null && factory.getSingletonPolicy().isPolicyConfigurable()) {
            SettingsEditorFragment<DAPRunConfiguration, ?> parallelRun = CommonTags.parallelRun();
            fragments.add(parallelRun);
            operatingSystem = Objects.requireNonNullElse(parallelRun.getGroup(), operatingSystem);
        }

        String debug = DAPBundle.message("dap.settings.editor.fragment.group.debug");
        // In the order of the form of DAPSettingsEditor
        fragments.add(new PartFragment("dap.debugAdapter", Part.DEBUG_ADAPTER));
        fragments.add(new PartFragment("dap.debugMode", Part.DEBUG_MODE));
        fragments.add(new PartFragment("dap.workingDirectory", Part.WORKING_DIRECTORY,
                DAPBundle.message("dap.settings.editor.fragment.workingDirectory"),
                operatingSystem,
                DAPBundle.message("dap.settings.editor.fragment.workingDirectory.hint"),
                configuration -> StringUtils.isNotBlank(configuration.getWorkingDirectory())));
        fragments.add(new PartFragment("dap.file", Part.FILE,
                DAPBundle.message("dap.settings.editor.fragment.file"), debug,
                DAPBundle.message("dap.settings.editor.fragment.file.hint"),
                configuration -> StringUtils.isNotBlank(configuration.getFile())));
        fragments.add(new PartFragment("dap.debugConfiguration", Part.DEBUG_CONFIGURATION));
        fragments.add(new PartFragment("dap.parameters", Part.PARAMETERS,
                DAPBundle.message("dap.settings.editor.fragment.parameters"), debug,
                DAPBundle.message("dap.settings.editor.fragment.parameters.hint"),
                configuration -> StringUtils.isNotBlank(configuration.getOptions().getOwnDapParameters())));
        fragments.add(new PartFragment("dap.command", Part.COMMAND));
        fragments.add(new PartFragment("dap.trace", Part.TRACE,
                DAPBundle.message("dap.settings.editor.fragment.trace"), debug,
                DAPBundle.message("dap.settings.editor.fragment.trace.hint"),
                configuration -> configuration.getServerTrace() != ServerTrace.off));
        return fragments;
    }

    @Override
    public void resetEditorFrom(@NotNull DAPRunConfiguration configuration) {
        // All the parts at once, in the order which they depend on each other in, before the editor shows the options
        // which have a value
        panel.reset(configuration);
        super.resetEditorFrom(configuration);
    }

    @Override
    public void applyEditorTo(@NotNull DAPRunConfiguration configuration) throws ConfigurationException {
        // As DAPSettingsEditor applies them, before the fragments, which store the platform's options and the values of
        // the options of the panel again, as the panel stored them
        panel.apply(configuration);
        super.applyEditorTo(configuration);
    }

    /**
     * A fragment which shows a part of the panel: always, in the short form, or, as an option under Modify options,
     * while it has a value, or once the user adds it. The panel resets and applies all the parts. An option stores its
     * own value again, as the editor applies it alone too, to a copy of the run configuration, to tell the user that an
     * option without a value will be hidden, and empties its field once the user removes it.
     */
    private final class PartFragment extends SettingsEditorFragment<DAPRunConfiguration, JComponent> {

        private final @NotNull Part part;

        /**
         * Creates a fragment of the short form, which is always shown, and which the user can't remove.
         */
        private PartFragment(@NotNull String id, @NotNull Part part) {
            super(id, null, null, panel.getPart(part), (configuration, component) -> {},
                    (configuration, component) -> {}, configuration -> true);
            this.part = part;
            setRemovable(false);
        }

        /**
         * Creates an option under Modify options, which is shown while it has a value, or once the user adds it.
         */
        private PartFragment(@NotNull String id, @NotNull Part part, @NotNull @Nls String name,
                             @NotNull @Nls String group, @NotNull @Nls String actionHint,
                             @NotNull Predicate<DAPRunConfiguration> hasValue) {
            super(id, name, group, panel.getPart(part), (configuration, component) -> {},
                    (configuration, component) -> panel.applyPart(part, configuration),
                    hasValue);
            this.part = part;
            setActionHint(actionHint);
            // Which the editor focuses once the user adds the option
            setEditorGetter(component -> panel.getField(part));
        }

        @Override
        public void toggle(boolean selected, @Nullable AnActionEvent e) {
            if (!selected && isRemovable()) {
                // As the field would be emptied: an option which isn't shown has no value
                panel.clearPart(part);
            }
            super.toggle(selected, e);
        }
    }
}
