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
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.ui.HyperlinkLabel;
import com.intellij.ui.SimpleListCellRenderer;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.ui.components.BorderLayoutPanel;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions.DebugAdapterField;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterServerListener;
import com.redhat.devtools.lsp4ij.dap.settings.DebugAdapterServerListConfigurable;
import com.redhat.devtools.lsp4ij.dap.settings.ui.DebugSessionPanel;
import com.redhat.devtools.lsp4ij.dap.settings.ui.NewDebugAdapterServerDialog;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import com.redhat.devtools.lsp4ij.settings.ui.DescriptionPanel;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import java.awt.FlowLayout;
import java.awt.event.ItemEvent;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * The editor of a DAP run configuration, on one page (#2556): the debug adapter of the settings which it refers to,
 * with Edit… and New…, a hint when it overrides settings of its debug adapter with its own values, the settings of its
 * debug session ({@link DebugSessionPanel}), with the DAP parameters of the debug configuration which it refers to, and
 * its trace.
 * <p>
 * What belongs to the debug adapter, as its command, its environment variables or its mappings, is edited in Settings |
 * Build, Execution, Deployment | Debugger | Debug Adapter Protocol, and never copied into the run configuration: the
 * getters of the run configuration give the values of its debug adapter when it has none of its own, and the options
 * serializer writes what they give, so the editor writes only what the user sets, and removes its own values only when
 * the user asks for it.
 */
@ApiStatus.Internal
public final class DAPRunConfigurationPanel implements Disposable {

    /**
     * An entry of the drop-down of the debug adapters: one of the settings, or the one which the run configuration
     * refers to but which isn't found, as one which was removed, which it keeps.
     *
     * @param id           the id of the debug adapter.
     * @param debugAdapter the debug adapter, or null if it isn't found.
     */
    private record DebugAdapterChoice(@NotNull String id, @Nullable DebugAdapterServerDefinition debugAdapter) {
    }

    private final @NotNull Project project;
    private final @NotNull JComponent component;
    private final @NotNull ComboBox<DebugAdapterChoice> debugAdapterCombo = new ComboBox<>();
    private final @NotNull JButton editButton = new JButton(DAPBundle.message("dap.settings.editor.server.edit"));
    private final @NotNull JButton newButton = new JButton(DAPBundle.message("dap.settings.editor.server.new"));
    private final @NotNull BorderLayoutPanel overrideHint = new BorderLayoutPanel();
    // The text of the hint, which names the settings which the run configuration overrides
    private final @NotNull BorderLayoutPanel overrideText = new BorderLayoutPanel();
    private final @NotNull HyperlinkLabel useDebugAdapterSettingsLink =
            new HyperlinkLabel(DAPBundle.message("dap.settings.editor.override.use"));
    private final @NotNull DebugSessionPanel sessionPanel;
    private final @NotNull ComboBox<ServerTrace> serverTraceComboBox =
            new ComboBox<>(new DefaultComboBoxModel<>(ServerTrace.values()));
    private final @NotNull Runnable changeListener;
    private final @NotNull DebugAdapterServerListener listener = new DebugAdapterServerListener() {

        @Override
        public void handleAdded(@NotNull AddedEvent event) {
            refreshDebugAdaptersLater();
        }

        @Override
        public void handleRemoved(@NotNull RemovedEvent event) {
            refreshDebugAdaptersLater();
        }

        @Override
        public void handleChanged(@NotNull ChangedEvent event) {
            refreshDebugAdaptersLater();
        }
    };

    // The id of the debug adapter which the run configuration refers to, as it stores it: blank, or the one of NONE,
    // which an older LSP4IJ stored, for none
    private @NotNull String serverId = "";
    // The settings of the debug adapter which the run configuration overrides with its own values
    private @NotNull EnumSet<DebugAdapterField> ownFields = EnumSet.noneOf(DebugAdapterField.class);
    // Whether the user asked to remove the own values of the run configuration, which applying it then does
    private boolean clearOwnFields;
    // Set while the panel changes the drop-down of the debug adapters itself, which isn't then a choice of the user
    private boolean updating;
    private boolean disposed;

    /**
     * Creates the editor of a DAP run configuration.
     *
     * @param project        the project, or the default project for the templates of run configurations.
     * @param changeListener told of a change which the watcher of the run configuration editor doesn't see, as a click
     *                       on a link, so that the dialog knows that the run configuration is modified.
     */
    public DAPRunConfigurationPanel(@NotNull Project project, @NotNull Runnable changeListener) {
        this.project = project;
        this.changeListener = changeListener;
        FormBuilder builder = FormBuilder.createFormBuilder();

        // Debug adapter, with Edit… and New…
        debugAdapterCombo.setRenderer(SimpleListCellRenderer.create("", DAPRunConfigurationPanel::getText));
        debugAdapterCombo.addItemListener(e -> {
            if (e.getStateChange() == ItemEvent.SELECTED && !updating
                    && e.getItem() instanceof DebugAdapterChoice choice) {
                chooseDebugAdapter(choice);
            }
        });
        editButton.addActionListener(e -> editDebugAdapter());
        newButton.setToolTipText(DAPBundle.message("dap.settings.editor.server.new.tooltip"));
        newButton.addActionListener(e -> createDebugAdapter());
        var buttons = JBUI.Panels.simplePanel(UIUtil.DEFAULT_HGAP, 0)
                .addToCenter(editButton)
                .addToRight(newButton);
        var debugAdapterRow = JBUI.Panels.simplePanel(UIUtil.DEFAULT_HGAP, 0)
                .addToCenter(debugAdapterCombo)
                .addToRight(buttons);
        var debugAdapterLabel = new JBLabel(DAPBundle.message("dap.settings.editor.server.field"));
        debugAdapterLabel.setLabelFor(debugAdapterCombo);
        builder.addLabeledComponent(debugAdapterLabel, debugAdapterRow);

        // Own values of the settings of the debug adapter, which override them
        useDebugAdapterSettingsLink.addHyperlinkListener(e -> useDebugAdapterSettings());
        var linkPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        linkPanel.add(useDebugAdapterSettingsLink);
        overrideHint.addToCenter(overrideText);
        overrideHint.addToBottom(linkPanel);
        builder.addComponentToRightColumn(overrideHint);

        // Debug Mode, Working directory, File, and the DAP parameters of the debug configuration
        sessionPanel = new DebugSessionPanel(builder, DebugSessionPanel.Mode.REFER, project);
        sessionPanel.setChangeListener(changeListener);

        // Trace, for one debug session
        builder.addLabeledComponent(DAPBundle.message("dap.settings.editor.server.serverTrace.field"),
                serverTraceComboBox);

        // At the height of its fields, so that the platform's "Before launch" follows them
        component = JBUI.Panels.simplePanel().addToTop(builder.getPanel());

        refreshDebugAdapters();
        DebugAdapterManager.getInstance().addDebugAdapterServerListener(listener);
    }

    public @NotNull JComponent getComponent() {
        return component;
    }

    /**
     * Shows the given run configuration, as it is stored.
     *
     * @param configuration the run configuration.
     */
    public void reset(@NotNull DAPRunConfiguration configuration) {
        var options = configuration.getOptions();
        serverId = Objects.requireNonNullElse(configuration.getServerId(), "");
        ownFields = configuration.getOwnDebugAdapterFields();
        clearOwnFields = false;
        sessionPanel.setWorkingDirectory(configuration.getWorkingDirectory());
        sessionPanel.setFile(configuration.getFile());
        sessionPanel.setDebugMode(configuration.getDebugMode());
        sessionPanel.setConfigurationId(DebugMode.LAUNCH, configuration.getLaunchConfigurationId());
        sessionPanel.setConfigurationId(DebugMode.ATTACH, configuration.getAttachConfigurationId());
        sessionPanel.setOwnParameters(DebugMode.LAUNCH, options.getOwnLaunchConfiguration());
        sessionPanel.setOwnParameters(DebugMode.ATTACH, options.getOwnAttachConfiguration());
        sessionPanel.setAttachStartServer(configuration.isAttachStartServer());
        // Its own address and port, and none if it has none: the empty fields show those of the debug adapter
        sessionPanel.setAttachAddress(options.getOwnAttachAddress());
        sessionPanel.setAttachPort(options.getOwnAttachPort());
        serverTraceComboBox.setSelectedItem(configuration.getServerTrace());
        refreshDebugAdapters();
    }

    /**
     * Stores what the user set in the given run configuration: the references to its debug adapter and to its debug
     * configurations, and the settings of its debug session, but no setting of its debug adapter, whose own values it
     * removes only when the user asked for it.
     *
     * @param configuration the run configuration.
     */
    public void apply(@NotNull DAPRunConfiguration configuration) {
        setIfEdited(configuration.getServerId(), serverId, configuration::setServerId);
        configuration.setDebugMode(sessionPanel.getDebugMode());
        setIfEdited(configuration.getWorkingDirectory(), sessionPanel.getWorkingDirectory(),
                configuration::setWorkingDirectory);
        setIfEdited(configuration.getFile(), sessionPanel.getFile(), configuration::setFile);
        setIfEdited(configuration.getLaunchConfigurationId(), sessionPanel.getConfigurationId(DebugMode.LAUNCH),
                configuration::setLaunchConfigurationId);
        setIfEdited(configuration.getAttachConfigurationId(), sessionPanel.getConfigurationId(DebugMode.ATTACH),
                configuration::setAttachConfigurationId);
        // A blank value, without an own copy, refers to the DAP parameters of the debug configuration
        configuration.setLaunchConfiguration(sessionPanel.getOwnParameters(DebugMode.LAUNCH));
        configuration.setAttachConfiguration(sessionPanel.getOwnParameters(DebugMode.ATTACH));
        configuration.setAttachStartServer(sessionPanel.isAttachStartServer());
        // A blank address or port refers to the one of the debug adapter
        configuration.setAttachAddress(sessionPanel.getAttachAddress());
        configuration.setAttachPort(sessionPanel.getAttachPort());
        configuration.setServerTrace((ServerTrace) Objects.requireNonNullElse(serverTraceComboBox.getSelectedItem(),
                ServerTrace.getDefaultValue()));
        if (clearOwnFields) {
            configuration.clearOwnDebugAdapterFields();
        }
    }

    /**
     * Sets a text of the run configuration which defaults to an empty one only when the user changed it: the options
     * store an empty text as none, which isn't the default, and which they would then write, so that the run
     * configuration would differ from the one which was shown, as if it were modified.
     */
    private static void setIfEdited(@Nullable String stored, @NotNull String edited, @NotNull Consumer<String> setter) {
        if (!Objects.requireNonNullElse(stored, "").equals(edited)) {
            setter.accept(edited);
        }
    }

    /**
     * Refreshes the drop-down of the debug adapters from the settings, and what the panel shows of the debug adapter
     * which the run configuration refers to, which may have changed.
     */
    private void refreshDebugAdapters() {
        DebugAdapterServerDefinition debugAdapter = findDebugAdapter();
        // The one which the run configuration refers to but which isn't found is kept, and the check of the run
        // configuration says so
        var missing = debugAdapter == null && DAPRunConfigurationOptions.isDebugAdapterId(serverId)
                ? Stream.of(new DebugAdapterChoice(serverId, null))
                : Stream.<DebugAdapterChoice>empty();
        Comparator<DebugAdapterServerDefinition> byName =
                Comparator.comparing(DebugAdapterServerDefinition::getDisplayName, String.CASE_INSENSITIVE_ORDER);
        var choices = Stream.concat(missing, DebugAdapterManager.getInstance().getDebugAdapterServers().stream()
                        .sorted(byName)
                        .map(server -> new DebugAdapterChoice(server.getId(), server)))
                .toList();
        // None for a run configuration without a debug adapter: there is no entry for none
        var selected = choices.stream()
                .filter(choice -> choice.id().equals(serverId))
                .findFirst()
                .orElse(null);
        updating = true;
        try {
            debugAdapterCombo.setModel(new DefaultComboBoxModel<>(choices.toArray(DebugAdapterChoice[]::new)));
            debugAdapterCombo.setSelectedItem(selected);
        } finally {
            updating = false;
        }
        showDebugAdapter(debugAdapter);
    }

    private void refreshDebugAdaptersLater() {
        var application = ApplicationManager.getApplication();
        if (application.isDispatchThread()) {
            refreshDebugAdaptersIfShown();
        } else {
            // As an installer changes the command of a debug adapter: shown at once, in the modal dialog of the run
            // configurations, and in the settings which Edit… opens over it. It only refreshes this panel
            application.invokeLater(this::refreshDebugAdaptersIfShown, ModalityState.any());
        }
    }

    private void refreshDebugAdaptersIfShown() {
        if (!disposed) {
            refreshDebugAdapters();
        }
    }

    private void showDebugAdapter(@Nullable DebugAdapterServerDefinition debugAdapter) {
        sessionPanel.setDebugAdapter(debugAdapter);
        // The settings have no page for the debug adapters in the templates of run configurations, which the default
        // project has
        editButton.setEnabled(debugAdapter != null && !project.isDefault());
        editButton.setToolTipText(DAPBundle.message(project.isDefault()
                ? "dap.settings.editor.server.edit.tooltip.defaultProject"
                : "dap.settings.editor.server.edit.tooltip"));
        updateOverrideHint(debugAdapter);
    }

    /**
     * Returns the debug adapter which the run configuration refers to.
     *
     * @return the debug adapter, or null if it refers to none, or if it isn't found.
     */
    private @Nullable DebugAdapterServerDefinition findDebugAdapter() {
        return DAPRunConfigurationOptions.isDebugAdapterId(serverId)
                ? DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId)
                : null;
    }

    /**
     * Makes the run configuration refer to the debug adapter which the user chose, as a run configuration created from
     * a file does: to its first launch and attach configurations, the defaults for a mode which it has none for (#2482),
     * and to whether an attach starts it, which it says until it has a transport (#2563). It copies nothing else
     * (#2556), and keeps its own DAP parameters, and its own address and port of an attach. A debug adapter which has
     * predefined debug configurations for one debug mode only selects that debug mode, as Attach for one which only
     * attaches.
     */
    private void chooseDebugAdapter(@NotNull DebugAdapterChoice choice) {
        serverId = choice.id();
        var debugAdapter = choice.debugAdapter();
        if (debugAdapter != null) {
            sessionPanel.setConfigurationId(DebugMode.LAUNCH, getFirstConfigurationId(debugAdapter, DebugMode.LAUNCH));
            sessionPanel.setConfigurationId(DebugMode.ATTACH, getFirstConfigurationId(debugAdapter, DebugMode.ATTACH));
            sessionPanel.setAttachStartServer(debugAdapter instanceof UserDefinedDebugAdapterServerDefinition userDefined
                    && userDefined.isAttachStartServer());
        }
        showDebugAdapter(debugAdapter);
        sessionPanel.selectDebugModeOfDebugAdapter();
        changeListener.run();
    }

    private static @NotNull String getFirstConfigurationId(@NotNull DebugAdapterServerDefinition debugAdapter,
                                                           @NotNull DebugMode debugMode) {
        LaunchConfiguration first = DAPRunConfigurationOptions.findDebugConfiguration(debugAdapter, debugMode, "");
        return first != null ? first.getId() : "";
    }

    /**
     * Opens the debug adapter which the run configuration refers to in Settings | Build, Execution, Deployment |
     * Debugger | Debug Adapter Protocol. Its changes reach the run configuration, which the listener shows.
     */
    private void editDebugAdapter() {
        var debugAdapter = findDebugAdapter();
        if (debugAdapter == null || project.isDefault()) {
            return;
        }
        ShowSettingsUtil.getInstance().showSettingsDialog(project, DebugAdapterServerListConfigurable.class,
                configurable -> configurable.setDisplayNodeName(debugAdapter.getDisplayName()));
    }

    /**
     * Creates a debug adapter in the settings, with the dialog of the settings, which the run configuration then
     * refers to.
     */
    private void createDebugAdapter() {
        var dialog = new NewDebugAdapterServerDialog(project);
        if (!dialog.showAndGet()) {
            return;
        }
        var created = dialog.getCreatedServer();
        if (created == null) {
            return;
        }
        // The listener has shown it already, unless the settings told it later
        refreshDebugAdapters();
        for (int i = 0; i < debugAdapterCombo.getItemCount(); i++) {
            var choice = debugAdapterCombo.getItemAt(i);
            if (choice.debugAdapter() == created) {
                // As a choice of the user
                debugAdapterCombo.setSelectedItem(choice);
                return;
            }
        }
    }

    /**
     * Shows which settings of the debug adapter the run configuration overrides with its own values, as a plugin sets
     * them, or as a run configuration of an older LSP4IJ copied them, with a link which removes them. Without a debug
     * adapter, the run configuration runs with them.
     */
    private void updateOverrideHint(@Nullable DebugAdapterServerDefinition debugAdapter) {
        overrideText.removeAll();
        boolean hasOwnFields = !clearOwnFields && !ownFields.isEmpty();
        overrideHint.setVisible(hasOwnFields);
        if (hasOwnFields) {
            String fields = ownFields.stream()
                    .map(DAPRunConfigurationPanel::getFieldName)
                    .collect(NlsMessages.joiningAnd());
            overrideText.addToCenter(DescriptionPanel.create(DAPBundle.message(debugAdapter != null
                    ? "dap.settings.editor.override.hint"
                    : "dap.settings.editor.override.hint.noDebugAdapter", fields)));
            // Without a debug adapter, the run configuration has nothing else to run with
            useDebugAdapterSettingsLink.setVisible(debugAdapter != null);
        }
        overrideHint.revalidate();
        overrideHint.repaint();
    }

    /**
     * Removes the own values of the settings of the debug adapter when the run configuration is applied: it then uses
     * those of its debug adapter.
     */
    private void useDebugAdapterSettings() {
        clearOwnFields = true;
        updateOverrideHint(findDebugAdapter());
        changeListener.run();
    }

    private static @NotNull @Nls String getFieldName(@NotNull DebugAdapterField field) {
        return DAPBundle.message(switch (field) {
            case COMMAND -> "dap.settings.editor.override.command";
            case ENVIRONMENT_VARIABLES -> "dap.settings.editor.override.environmentVariables";
            case DEBUG_SERVER_WAIT -> "dap.settings.editor.override.debugServerWait";
            case SERVER_MAPPINGS -> "dap.settings.editor.override.mappings";
            case SERVER_NAME -> "dap.settings.editor.override.name";
            case SERVER_URL -> "dap.settings.editor.override.url";
            case INSTALLER_CONFIGURATION -> "dap.settings.editor.override.installer";
        });
    }

    private static @NotNull @Nls String getText(@Nullable DebugAdapterChoice choice) {
        if (choice == null) {
            return "";
        }
        var debugAdapter = choice.debugAdapter();
        return debugAdapter != null
                ? debugAdapter.getDisplayName()
                : DAPBundle.message("dap.settings.editor.server.missing", choice.id());
    }

    @Override
    public void dispose() {
        disposed = true;
        DebugAdapterManager.getInstance().removeDebugAdapterServerListener(listener);
    }
}
