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

import com.intellij.execution.RunManager;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.configurations.RunConfigurationBase;
import com.intellij.execution.ui.RunConfigurationFragmentedEditor;
import com.intellij.execution.ui.RunnerAndConfigurationSettingsEditor;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.AnActionHolder;
import com.intellij.openapi.actionSystem.ToggleAction;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.popup.JBPopup;
import com.intellij.openapi.ui.popup.ListPopup;
import com.intellij.openapi.ui.popup.ListPopupStep;
import com.intellij.openapi.ui.popup.ListSeparator;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.ui.components.DropDownLink;
import com.intellij.util.ui.UIUtil;
import kotlin.jvm.functions.Function1;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * The editor of a DAP run configuration as the Run/Debug Configurations dialog has it (#2557): the fragmented editor,
 * in the editor of the settings of the run configuration, which resets and applies the platform's Before launch
 * fragments, which the fragmented editor alone can't reset. It resets from and applies to a run configuration as
 * {@link DAPSettingsEditor} does, and lists and toggles the options of Modify options as the user does.
 */
public final class DAPFragmentedEditorFixture implements Disposable {

    private final @NotNull Project project;
    private final @NotNull DAPFragmentedSettingsEditor editor;
    private final @NotNull RunnerAndConfigurationSettingsEditor settingsEditor;
    // The settings of each run configuration which the editor edits, as the dialog has one for each
    private final Map<DAPRunConfiguration, RunnerAndConfigurationSettings> settings = new IdentityHashMap<>();

    /**
     * Creates the editor of a new DAP run configuration, which is disposed with the given disposable.
     */
    public DAPFragmentedEditorFixture(@NotNull Project project, @NotNull Disposable parent) {
        this(newConfiguration(project), parent);
    }

    /**
     * Creates the editor of the given DAP run configuration, which is disposed with the given disposable.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public DAPFragmentedEditorFixture(@NotNull DAPRunConfiguration configuration, @NotNull Disposable parent) {
        project = configuration.getProject();
        editor = new DAPFragmentedSettingsEditor(configuration);
        // As ConfigurationSettingsEditorWrapper.createWrapper wraps a fragmented editor, whose type it doesn't know
        settingsEditor = new RunnerAndConfigurationSettingsEditor(settingsOf(configuration),
                (RunConfigurationFragmentedEditor<RunConfigurationBase<?>>) (RunConfigurationFragmentedEditor) editor);
        Disposer.register(parent, this);
        // Which disposes the fragmented editor
        Disposer.register(this, settingsEditor);
    }

    /**
     * Does nothing itself: the editor, registered with Disposer as a child of the fixture, is disposed with it, as the
     * dialog disposes it when it closes, also on Cancel.
     */
    @Override
    public void dispose() {
    }

    /**
     * Creates a DAP run configuration, as one created from a file or added by the user.
     */
    public static @NotNull DAPRunConfiguration newConfiguration(@NotNull Project project) {
        var factory = DAPConfigurationType.getInstance().getConfigurationFactories()[0];
        return (DAPRunConfiguration) RunManager.getInstance(project).createConfiguration("test", factory)
                .getConfiguration();
    }

    public @NotNull DAPFragmentedSettingsEditor getEditor() {
        return editor;
    }

    @NotNull DAPRunConfigurationPanel getPanel() {
        return editor.getPanel();
    }

    /**
     * Returns the page of the editor, as the dialog shows it.
     */
    public @NotNull JComponent getComponent() {
        return settingsEditor.getComponent();
    }

    public void resetFrom(@NotNull DAPRunConfiguration configuration) {
        settingsEditor.resetFrom(settingsOf(configuration));
    }

    public void applyTo(@NotNull DAPRunConfiguration configuration) throws ConfigurationException {
        settingsEditor.applyTo(settingsOf(configuration));
    }

    private @NotNull RunnerAndConfigurationSettings settingsOf(@NotNull DAPRunConfiguration configuration) {
        return settings.computeIfAbsent(configuration, c -> RunManager.getInstance(project)
                .createConfiguration(c, c.getFactory()));
    }

    // Modify options

    /**
     * An option of Modify options: its name, the name of the group which its popup lists it under, and whether it is
     * shown, which the popup marks.
     */
    public record Option(@Nullable String group, @NotNull String name, boolean selected) {
    }

    /**
     * Returns the options which the popup of Modify options lists, in its order.
     */
    public @NotNull List<Option> modifyOptions() {
        return withModifyOptions(step -> {
            List<Option> options = new ArrayList<>();
            String group = null;
            for (Object item : step.getValues()) {
                ListSeparator separator = step.getSeparatorAbove(item);
                if (separator != null) {
                    group = separator.getText();
                }
                options.add(new Option(group, step.getTextFor(item), toggleAction(item).isSelected(event(item))));
            }
            return options;
        });
    }

    /**
     * Adds or removes the option of the given name, as a click on it in the popup of Modify options does.
     */
    public void toggle(@NotNull String name) {
        withModifyOptions(step -> {
            Object item = step.getValues().stream()
                    .filter(candidate -> name.equals(step.getTextFor(candidate)))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError(name + " is not in Modify options"));
            toggleAction(item).actionPerformed(event(item));
            return null;
        });
    }

    private <T> T withModifyOptions(@NotNull Function<ListPopupStep<Object>, T> function) {
        ListPopup popup = createModifyOptionsPopup(getComponent());
        try {
            @SuppressWarnings("unchecked")
            var step = (ListPopupStep<Object>) popup.getListStep();
            return function.apply(step);
        } finally {
            Disposer.dispose(popup);
        }
    }

    /**
     * Creates the popup which a click on the Modify options link of the given page of a fragmented editor shows, as the
     * link builds it, without showing it, which a test can't. The caller disposes it.
     */
    static @NotNull ListPopup createModifyOptionsPopup(@NotNull JComponent page) {
        DropDownLink<?> link = UIUtil.findComponentOfType(page, DropDownLink.class);
        if (link == null) {
            throw new AssertionError("The editor has no Modify options link");
        }
        try {
            Field builder = DropDownLink.class.getDeclaredField("popupBuilder");
            builder.setAccessible(true);
            @SuppressWarnings("unchecked")
            var popupBuilder = (Function1<DropDownLink<?>, JBPopup>) builder.get(link);
            return (ListPopup) popupBuilder.invoke(link);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("The link of Modify options builds its popup", e);
        }
    }

    private static @NotNull ToggleAction toggleAction(@NotNull Object item) {
        return (ToggleAction) ((AnActionHolder) item).getAction();
    }

    private static @NotNull AnActionEvent event(@NotNull Object item) {
        return TestActionEvent.createTestEvent(((AnActionHolder) item).getAction());
    }
}
