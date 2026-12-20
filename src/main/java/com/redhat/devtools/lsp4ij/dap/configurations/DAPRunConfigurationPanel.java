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
import com.intellij.ide.nls.NlsMessages;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.ui.HyperlinkLabel;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBTextField;
import com.intellij.ui.components.panels.VerticalLayout;
import com.intellij.ui.dsl.listCellRenderer.BuilderKt;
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
import com.redhat.devtools.lsp4ij.dap.settings.ui.DebugAdapterServerPanel;
import com.redhat.devtools.lsp4ij.dap.settings.ui.DebugSessionPanel;
import com.redhat.devtools.lsp4ij.dap.settings.ui.NewDebugAdapterServerDialog;
import com.redhat.devtools.lsp4ij.dap.settings.ui.PreferredHeightGridBagLayout;
import com.redhat.devtools.lsp4ij.installation.CommandLineUpdater;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.project.ProjectDebugAdapters;
import com.redhat.devtools.lsp4ij.settings.ServerReference;
import com.redhat.devtools.lsp4ij.settings.ServerReferenceChoices;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import com.redhat.devtools.lsp4ij.settings.ui.DescriptionPanel;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagLayout;
import java.awt.event.ItemEvent;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * The editor of a DAP run configuration, on one page (#2556): the debug adapter of the settings which it refers to,
 * with Edit… and New…, a hint when it overrides settings of its debug adapter with its own values, the settings of its
 * debug session ({@link DebugSessionPanel}), with the DAP parameters of the debug configuration of its debug mode which
 * it refers to, the command which starts its debug adapter, read only, and its trace.
 * <p>
 * What belongs to the debug adapter, as its command, its environment variables or its mappings, is edited in Settings |
 * Build, Execution, Deployment | Debugger | Debug Adapter Protocol, and never copied into the run configuration: the
 * getters of the run configuration give the values of its debug adapter when it has none of its own, and a value which
 * the editor set from them would become an own value, which the options serializer then writes, and which a later
 * change of the debug adapter wouldn't reach. So the editor writes only what the user sets, and removes the own values
 * of the run configuration only when the user asks for it, or chooses another debug adapter, which they were copied
 * for. It writes the debug configuration of the debug mode only, which a run configuration stores once (#2559).
 * <p>
 * A run configuration which the migration of #2556 leaves with its own values, since it is stored in a shared file, or
 * which runs with them without a debug adapter, can be converted on request, as the migration converts the others
 * ({@link DAPRunConfigurationMigration#convert}). A debug adapter which that conversion creates is added to the
 * settings only once the run configuration is applied (#2624).
 * <p>
 * Its parts ({@link Part}) are in one form, for {@link DAPSettingsEditor}, or each in a form of its own, which a
 * fragment of {@link DAPFragmentedSettingsEditor} shows (#2557). Either way, the panel resets and applies all of them
 * at once, in the order which they depend on each other in.
 */
@ApiStatus.Internal
public final class DAPRunConfigurationPanel implements Disposable {

    private static final Logger LOGGER = LoggerFactory.getLogger(DAPRunConfigurationPanel.class);

    /**
     * A part of the editor, which the fragmented editor shows as a fragment (#2557), and {@link DAPSettingsEditor} in
     * one form, in this order.
     */
    enum Part {
        /**
         * The drop-down of the debug adapters with Edit… and New…, and the hint of the own values which override the
         * settings of the debug adapter, with its links.
         */
        DEBUG_ADAPTER,
        DEBUG_MODE,
        WORKING_DIRECTORY,
        FILE,
        DEBUG_CONFIGURATION,
        PARAMETERS,
        /**
         * The command which the run starts the debug adapter with, read only, while the run starts it.
         */
        COMMAND,
        TRACE;

        private static @NotNull Part of(@NotNull DebugSessionPanel.Part part) {
            return switch (part) {
                case DEBUG_MODE -> DEBUG_MODE;
                case WORKING_DIRECTORY -> WORKING_DIRECTORY;
                case FILE -> FILE;
                case DEBUG_CONFIGURATION -> DEBUG_CONFIGURATION;
                case PARAMETERS -> PARAMETERS;
            };
        }
    }

    /**
     * An entry of the drop-down of the debug adapters: one of the settings, or the one which the run configuration
     * refers to but which isn't found, as one which was removed, which it keeps.
     *
     * @param id           the id of the debug adapter.
     * @param debugAdapter the debug adapter, or null if it isn't found.
     */
    private record DebugAdapterChoice(@NotNull String id, @Nullable DebugAdapterServerDefinition debugAdapter) {
    }

    /**
     * What the run configuration chose for its debug sessions with a debug adapter.
     *
     * @param debugMode         the debug mode.
     * @param configurationId   the id of the debug configuration of the debug mode.
     * @param ownParameters     its own DAP parameters of the debug mode, or an empty string if it has none.
     * @param attachStartServer whether an attach starts the debug adapter.
     */
    private record SessionChoices(@NotNull DebugMode debugMode,
                                  @NotNull String configurationId,
                                  @NotNull String ownParameters,
                                  boolean attachStartServer) {

        /**
         * Returns these choices with the new id of their debug configuration, if the given renames have one.
         *
         * @param configurationIds the new id of each debug configuration, by its debug mode and its old id.
         */
        @NotNull SessionChoices withRenamedConfigurationId(
                @NotNull Map<DebugMode, Map<String, String>> configurationIds) {
            String renamed = configurationIds.getOrDefault(debugMode, Map.of()).get(configurationId);
            return renamed != null ? new SessionChoices(debugMode, renamed, ownParameters, attachStartServer) : this;
        }
    }

    /**
     * The own DAP parameters of the run configuration, of its debug mode, and its own address and port of an attach,
     * as they are edited.
     *
     * @param debugMode     the debug mode which the own DAP parameters are of.
     * @param parameters    the own DAP parameters, or an empty string for none.
     * @param attachAddress the own address of an attach, or an empty string for none.
     * @param attachPort    the own port of an attach, or an empty string for none.
     */
    private record OwnSessionValues(@NotNull DebugMode debugMode,
                                    @NotNull String parameters,
                                    @NotNull String attachAddress,
                                    @NotNull String attachPort) {
    }

    /**
     * What a conversion which the user asked for changed in the editor, which choosing a debug adapter after it, before
     * the run configuration is applied, brings back (#2624): the conversion drops own DAP parameters, an address or a
     * port which equal those of the debug adapter which it uses, and the own DAP parameters of a run configuration
     * without a debug adapter become the debug configurations of the one which it creates, which is dropped with it.
     *
     * @param ownFields the settings of the debug adapter which the run configuration overrides before the conversion.
     * @param before    the own DAP parameters, address and port of an attach before the conversion.
     * @param after     those which the conversion set, which are brought back only where the user didn't change them
     *                  since.
     */
    private record ConversionChanges(@NotNull EnumSet<DebugAdapterField> ownFields,
                                     @NotNull OwnSessionValues before,
                                     @NotNull OwnSessionValues after) {
    }

    private final @NotNull Project project;
    // The one form of all the parts, or, in the fragmented editor, the part of the debug adapter, which the dialogs of
    // the panel open over
    private final @NotNull JComponent component;
    // In the fragmented editor, the form of each part, which a fragment shows (#2557)
    private final @NotNull Map<Part, JComponent> parts = new EnumMap<>(Part.class);
    private final @NotNull ComboBox<DebugAdapterChoice> debugAdapterCombo = new ComboBox<>();
    private final @NotNull JButton editButton = new JButton(DAPBundle.message("dap.settings.editor.server.edit"));
    private final @NotNull JButton newButton = new JButton(DAPBundle.message("dap.settings.editor.server.new"));
    private final @NotNull JButton importButton = new JButton(DAPBundle.message("dap.settings.editor.server.import"));
    private final @NotNull BorderLayoutPanel overrideHint = new BorderLayoutPanel();
    // The text of the hint, which names the settings which the run configuration overrides
    private final @NotNull BorderLayoutPanel overrideText = new BorderLayoutPanel();
    private final @NotNull HyperlinkLabel useDebugAdapterSettingsLink =
            new HyperlinkLabel(DAPBundle.message("dap.settings.editor.override.use"));
    private final @NotNull HyperlinkLabel convertLink =
            new HyperlinkLabel(DAPBundle.message("dap.settings.editor.override.convert"));
    // Shows the values which the links change, which the editor doesn't show (#2622)
    private final @NotNull HyperlinkLabel compareLink =
            new HyperlinkLabel(DAPBundle.message("dap.settings.editor.override.compare"));
    private final @NotNull DebugSessionPanel sessionPanel;
    // The command which the run starts the debug adapter with, read only (#2634): the one of the debug adapter, or the
    // run configuration's own one, neither of which the editor edits
    private final @NotNull JBLabel commandLabel =
            new JBLabel(DAPBundle.message("dap.settings.editor.server.command.field"));
    // Narrow, in a panel which the form makes as wide as the page: a long command scrolls in the field, rather than
    // widening the page
    private final @NotNull JBTextField commandField = new JBTextField(10);
    private final @NotNull BorderLayoutPanel commandRow = JBUI.Panels.simplePanel().addToCenter(commandField);
    // The command with its macros expanded, as the Server tab of the debug adapter shows it, but no wider than the
    // field, which the form makes as wide as the page: a long one is cut, rather than widening the page, and the
    // tooltip of the label shows it whole
    private final @NotNull JBLabel expandedCommandLabel = new JBLabel() {

        @Override
        public Dimension getPreferredSize() {
            return asWideAsTheField(super.getPreferredSize());
        }

        @Override
        public Dimension getMinimumSize() {
            return asWideAsTheField(super.getMinimumSize());
        }

        private @NotNull Dimension asWideAsTheField(@NotNull Dimension size) {
            return new Dimension(Math.min(size.width, commandField.getPreferredSize().width), size.height);
        }
    };
    // Says that the debug adapter has no command, with the link which opens its settings
    private final @NotNull BorderLayoutPanel noCommandHint = new BorderLayoutPanel();
    private final @NotNull HyperlinkLabel enterCommandLink =
            new HyperlinkLabel(DAPBundle.message("dap.settings.editor.server.command.none.edit"));
    private final @NotNull JBLabel serverTraceLabel =
            new JBLabel(DAPBundle.message("dap.settings.editor.server.serverTrace.field"));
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
    // The id of the debug adapter which the shown run configuration refers to, as it is stored
    private @NotNull String storedServerId = "";
    // What the run configuration chose for the debug adapter which it refers to, as it is stored, once the user chose
    // another one: choosing it again restores it, rather than the defaults of the debug adapter
    private @Nullable SessionChoices storedSessionChoices;
    // The reference of the shown run configuration to its debug adapter, which finds it in another IDE, where it has
    // another id, by the choice of the user, its template or its name (#2587)
    private @Nullable ServerReference storedReference;
    // How the drop-down names the debug adapter which the run configuration refers to, if it isn't found
    private @NotNull String missingDebugAdapterLabel = "";
    // The settings of the debug adapter which the run configuration overrides with its own values
    private @NotNull EnumSet<DebugAdapterField> ownFields = EnumSet.noneOf(DebugAdapterField.class);
    // Whether an older LSP4IJ stored the run configuration with a copy of its debug adapter, whose wait it runs with
    // also when it has none
    private boolean copyOfDebugAdapter;
    // Whether the user asked to remove the own values of the run configuration, which applying it then does
    private boolean clearOwnFieldsRequested;
    // The conversion which the user asked for, which the log tells once the shown run configuration is applied. A debug
    // adapter which it created is added to the settings only then (#2624): until then, the drop-down shows it as new
    private @Nullable DAPRunConfigurationMigration.Conversion conversion;
    // What that conversion changed in the editor, while it isn't applied
    private @Nullable ConversionChanges conversionChanges;
    // The own installer which the conversion of a run configuration without a debug adapter keeps, as the migration
    // keeps it, unused, with the id of the debug adapter which the run configuration then refers to
    private @NotNull String convertedInstaller = "";
    private @NotNull String convertedServerId = "";
    // The new ids which the writes of the folder of a debug adapter, one which the project shares, gave its debug
    // configurations since the run configuration was shown, or which they took back once its copy of a debug adapter
    // of the IDE went, by their debug mode and their ids before the first, by the id of the debug adapter, which the
    // run configuration follows as it is applied with it (#2588). By its id, not by the instance which was renamed:
    // Move to IDE of a copy renames the debug configurations of the debug adapter of the IDE, and replaces it then
    private final @NotNull Map<String, Map<DebugMode, Map<String, String>>> renamedConfigurationIds = new HashMap<>();
    // The run configuration which the editor shows, whose own values a conversion takes, as the editor doesn't edit them
    private @Nullable DAPRunConfiguration shown;
    // Whether the run configuration is one of LSP4IJ itself, which can be converted, not one of a plugin
    private boolean ofLsp4ij;
    // Whether the run configuration is stored in a shared file, which the migration leaves as it is
    private boolean shared;
    // Set while the panel changes the drop-down of the debug adapters itself, which isn't then a choice of the user
    private boolean updating;
    private boolean disposed;

    /**
     * Creates the editor of a DAP run configuration, in one form.
     *
     * @param project        the project, or the default project for the templates of run configurations.
     * @param changeListener told of a change which the watcher of the run configuration editor doesn't see, as a click
     *                       on a link, so that the dialog knows that the run configuration is modified.
     */
    public DAPRunConfigurationPanel(@NotNull Project project, @NotNull Runnable changeListener) {
        this(project, changeListener, false);
    }

    /**
     * Creates the editor of a DAP run configuration.
     *
     * @param project        the project, or the default project for the templates of run configurations.
     * @param changeListener told of a change which the watcher of the run configuration editor doesn't see, as a click
     *                       on a link, so that the dialog knows that the run configuration is modified.
     * @param fragmented     whether each part has a form of its own, which a fragment of the fragmented editor shows
     *                       ({@link #getPart}), rather than one form for all of them.
     */
    DAPRunConfigurationPanel(@NotNull Project project, @NotNull Runnable changeListener, boolean fragmented) {
        this.project = project;
        this.changeListener = changeListener;
        // Its rows keep their heights in a dialog which is narrower than the page (#2618)
        FormBuilder oneForm = fragmented ? null : PreferredHeightGridBagLayout.createFormBuilder();
        Map<Part, FormBuilder> forms = new EnumMap<>(Part.class);
        Function<Part, FormBuilder> formOf = part -> forms.computeIfAbsent(part,
                newPart -> oneForm != null ? oneForm : PreferredHeightGridBagLayout.createFormBuilder());
        FormBuilder builder = formOf.apply(Part.DEBUG_ADAPTER);

        // Debug adapter, with Edit… and New…
        debugAdapterCombo.setRenderer(BuilderKt.textListCellRenderer(this::getText));
        debugAdapterCombo.addItemListener(e -> {
            if (e.getStateChange() == ItemEvent.SELECTED && !updating
                    && e.getItem() instanceof DebugAdapterChoice choice) {
                chooseDebugAdapter(choice);
            }
        });
        editButton.addActionListener(e -> editDebugAdapter());
        newButton.setToolTipText(DAPBundle.message("dap.settings.editor.server.new.tooltip"));
        newButton.addActionListener(e -> createDebugAdapter());
        importButton.setToolTipText(DAPBundle.message("dap.settings.editor.server.import.tooltip"));
        importButton.addActionListener(e -> importDebugAdapter());
        var buttons = JBUI.Panels.simplePanel(UIUtil.DEFAULT_HGAP, 0)
                .addToCenter(editButton)
                .addToRight(JBUI.Panels.simplePanel(UIUtil.DEFAULT_HGAP, 0)
                        .addToCenter(newButton)
                        .addToRight(importButton));
        var debugAdapterRow = JBUI.Panels.simplePanel(UIUtil.DEFAULT_HGAP, 0)
                .addToCenter(debugAdapterCombo)
                .addToRight(buttons);
        var debugAdapterLabel = new JBLabel(DAPBundle.message("dap.settings.editor.server.field"));
        debugAdapterLabel.setLabelFor(debugAdapterCombo);
        builder.addLabeledComponent(debugAdapterLabel, debugAdapterRow);

        // Own values of the settings of the debug adapter, which override them
        useDebugAdapterSettingsLink.addHyperlinkListener(e -> useDebugAdapterSettings());
        convertLink.addHyperlinkListener(e -> convert());
        // A debug adapter which it creates is added to the settings only once the run configuration is applied
        convertLink.setToolTipText(DAPBundle.message("dap.settings.editor.override.convert.tooltip"));
        compareLink.addHyperlinkListener(e -> showDifferences());
        compareLink.setToolTipText(DAPBundle.message("dap.settings.editor.override.compare.tooltip"));
        // One below the other: on one row, a dialog narrower than the page wrapped the second one to a row which the
        // panel, as high as one row, cut off (#2618). A layout which wraps them only when needed gets the height of
        // two rows only from a second layout at the narrower width, which nothing makes as the dialog opens
        var linkPanel = new JPanel(new VerticalLayout(0, SwingConstants.LEFT));
        // First, as what to look at before choosing one of the others
        linkPanel.add(compareLink);
        linkPanel.add(useDebugAdapterSettingsLink);
        linkPanel.add(convertLink);
        overrideHint.addToCenter(overrideText);
        overrideHint.addToBottom(linkPanel);
        builder.addComponentToRightColumn(overrideHint);

        // Debug Mode, Working directory, File, and the DAP parameters of the debug configuration
        sessionPanel = new DebugSessionPanel(part -> formOf.apply(Part.of(part)), DebugSessionPanel.Mode.REFER,
                project);
        sessionPanel.setChangeListener(changeListener);

        // The command which the run starts the debug adapter with, below what decides whether the run starts it, the
        // debug mode and whether an attach starts it, so that showing or hiding it doesn't move them (#2634)
        commandField.setEditable(false);
        commandField.getEmptyText().setText(DAPBundle.message("dap.settings.editor.server.command.none.emptyText"));
        commandLabel.setLabelFor(commandField);
        var commandForm = formOf.apply(Part.COMMAND);
        commandForm.addLabeledComponent(commandLabel, commandRow);
        // Without a gap above: the form puts an empty label at their left, whose gap would stay while they are hidden
        commandForm.addComponentToRightColumn(expandedCommandLabel, 0);
        enterCommandLink.addHyperlinkListener(e -> editDebugAdapter());
        var enterCommandPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        enterCommandPanel.add(enterCommandLink);
        noCommandHint.addToCenter(
                DescriptionPanel.create(DAPBundle.message("dap.settings.editor.server.command.none")));
        noCommandHint.addToBottom(enterCommandPanel);
        commandForm.addComponentToRightColumn(noCommandHint, 0);
        sessionPanel.addStartingDebugAdapterListener(this::updateCommand);

        // Trace, for one debug session
        serverTraceLabel.setLabelFor(serverTraceComboBox);
        formOf.apply(Part.TRACE).addLabeledComponent(serverTraceLabel, serverTraceComboBox);

        if (oneForm != null) {
            // At the height of its fields, so that the platform's "Before launch" follows them
            component = JBUI.Panels.simplePanel().addToTop(oneForm.getPanel());
        } else {
            forms.forEach((part, form) -> parts.put(part, new PartPanel(form.getPanel(), () -> hasContent(part))));
            alignLabels(forms.values());
            component = parts.get(Part.DEBUG_ADAPTER);
        }

        refreshDebugAdapters();
        DebugAdapterManager.getInstance().addDebugAdapterServerListener(listener);
        if (!project.isDefault()) {
            // The debug adapters which the project shares, and those of the IDE which they replace (#2588), and the new
            // ids which a write of the folder of one gives its debug configurations, as Apply of its settings, which
            // Edit... opens over the editor, writes it
            var projectAdapters = ProjectDebugAdapters.getInstance(project);
            projectAdapters.addDebugAdapterServerListener(listener);
            projectAdapters.addDebugConfigurationIdsListener(this::followRenamedDebugConfigurationIds, this);
        }
        // A debug adapter which the user chose in this IDE, as with the fix of the check of the run configuration:
        // later, as the choice may come from the drop-down itself, which isn't changed while it tells its own choice
        ServerReferenceChoices.getInstance(project).addChangeListener(() -> ApplicationManager.getApplication()
                .invokeLater(this::refreshDebugAdaptersIfShown, ModalityState.any()), this);
    }

    /**
     * Returns the form of all the parts, or, in the fragmented editor, the part of the debug adapter.
     *
     * @return the component.
     */
    public @NotNull JComponent getComponent() {
        return component;
    }

    /**
     * Returns the form of the given part, which a fragment of the fragmented editor shows (#2557).
     *
     * @param part the part.
     * @return the form of the part.
     */
    @NotNull JComponent getPart(@NotNull Part part) {
        return Objects.requireNonNull(parts.get(part), "Only the panel of the fragmented editor has parts");
    }

    /**
     * Returns true if the given part has something to show: the command only while the run starts the debug adapter.
     * The form of a part is shown only then, as the fragment which shows it would otherwise keep its gap.
     *
     * @param part the part.
     * @return true if the part has something to show.
     */
    private boolean hasContent(@NotNull Part part) {
        return part != Part.COMMAND || commandRow.isVisible();
    }

    /**
     * Returns the field of the given part which the user edits, which the fragmented editor focuses once the user adds
     * its fragment.
     *
     * @param part the part.
     * @return the field.
     */
    @NotNull JComponent getField(@NotNull Part part) {
        return switch (part) {
            case DEBUG_ADAPTER -> debugAdapterCombo;
            case COMMAND -> commandField;
            case TRACE -> serverTraceComboBox;
            case DEBUG_MODE, WORKING_DIRECTORY, FILE, DEBUG_CONFIGURATION, PARAMETERS ->
                    sessionPanel.getField(toSessionPart(part));
        };
    }

    /**
     * Stores the value of the given part, which a fragment of the fragmented editor shows, in the given run
     * configuration, as {@link #apply} stores it (#2557). The editor checks a fragment alone too, on a copy of the run
     * configuration, to tell the user that an option without a value will be hidden. A fragment which the user removed
     * has no value, as {@link #clearPart} empties its field.
     *
     * @param part          the part: the working directory, the file, the DAP parameters or the trace, which the user
     *                      can remove.
     * @param configuration the run configuration.
     */
    void applyPart(@NotNull Part part, @NotNull DAPRunConfiguration configuration) {
        switch (part) {
            case WORKING_DIRECTORY -> setIfEdited(configuration.getWorkingDirectory(),
                    sessionPanel.getWorkingDirectory(), configuration::setWorkingDirectory);
            case FILE -> setIfEdited(configuration.getFile(), sessionPanel.getFile(), configuration::setFile);
            // Of the debug mode of the run configuration, as apply() sets it first
            case PARAMETERS -> configuration.setDapParameters(sessionPanel.getOwnParameters());
            case TRACE -> configuration.setServerTrace(getServerTrace());
            default -> throw new IllegalArgumentException("The " + part + " part is always shown");
        }
    }

    /**
     * Empties the field of the given part, as the user removes its fragment from the fragmented editor: the
     * working directory and the file, the run configuration's own DAP parameters, as "Reset to the debug configuration"
     * removes them, or the trace, which is then off.
     *
     * @param part the part: the working directory, the file, the DAP parameters or the trace, which the user can
     *             remove.
     */
    void clearPart(@NotNull Part part) {
        switch (part) {
            case WORKING_DIRECTORY -> sessionPanel.setWorkingDirectory("");
            case FILE -> sessionPanel.setFile("");
            case PARAMETERS -> sessionPanel.setOwnParameters("");
            case TRACE -> serverTraceComboBox.setSelectedItem(ServerTrace.getDefaultValue());
            default -> throw new IllegalArgumentException("The " + part + " part is always shown");
        }
    }

    private static @NotNull DebugSessionPanel.Part toSessionPart(@NotNull Part part) {
        return switch (part) {
            case DEBUG_MODE -> DebugSessionPanel.Part.DEBUG_MODE;
            case WORKING_DIRECTORY -> DebugSessionPanel.Part.WORKING_DIRECTORY;
            case FILE -> DebugSessionPanel.Part.FILE;
            case DEBUG_CONFIGURATION -> DebugSessionPanel.Part.DEBUG_CONFIGURATION;
            case PARAMETERS -> DebugSessionPanel.Part.PARAMETERS;
            case DEBUG_ADAPTER, COMMAND, TRACE ->
                    throw new IllegalArgumentException("The " + part + " part isn't one of the debug session");
        };
    }

    /**
     * Aligns the fields of the forms of the parts, which the fragmented editor shows one below the other, as one form
     * aligns them: the label of each one as wide as the widest of them, also of a part which isn't shown, so that the
     * fields don't move as the user adds or removes an option.
     */
    private static void alignLabels(@NotNull Collection<FormBuilder> forms) {
        List<JBLabel> labels = forms.stream()
                .map(FormBuilder::getPanel)
                .flatMap(form -> Stream.of(form.getComponents())
                        .filter(component -> isLabelOfARow(form, component))
                        .map(JBLabel.class::cast))
                .toList();
        labels.stream()
                .max(Comparator.comparingInt(label -> label.getPreferredSize().width))
                .ifPresent(widest -> labels.forEach(label -> label.setAnchor(widest)));
    }

    /**
     * Returns true if the given component of a form is the label of a row, at the left of its field, and not a label
     * above a field, or the empty label which the form puts at the left of a component of the right column.
     */
    private static boolean isLabelOfARow(@NotNull JPanel form, @NotNull Component component) {
        if (!(component instanceof JBLabel label) || StringUtils.isBlank(label.getText())
                || !(form.getLayout() instanceof GridBagLayout layout)) {
            return false;
        }
        var constraints = layout.getConstraints(component);
        return constraints.gridx == 0 && constraints.gridwidth == 1;
    }

    /**
     * Shows the given run configuration, as it is stored.
     *
     * @param configuration the run configuration.
     */
    public void reset(@NotNull DAPRunConfiguration configuration) {
        var options = configuration.getOptions();
        renamedConfigurationIds.clear();
        serverId = Objects.requireNonNullElse(configuration.getServerId(), "");
        storedServerId = serverId;
        storedSessionChoices = null;
        storedReference = options.getServerReference();
        missingDebugAdapterLabel = options.getMissingDebugAdapterLabel(serverId);
        ownFields = configuration.getOwnDebugAdapterFields();
        copyOfDebugAdapter = options.isCopyOfDebugAdapter();
        clearOwnFieldsRequested = false;
        // A debug adapter which a conversion created, which the settings don't have, is dropped
        clearConversion();
        var pending = options.getPendingDebugAdapter();
        if (pending != null && pending.getId().equals(serverId)
                && DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId) == null) {
            // A copy of a run configuration whose conversion isn't applied yet, as Copy Configuration makes it, refers
            // to the debug adapter which that conversion created: it adds it to the settings once it is applied too
            conversion = DAPRunConfigurationMigration.Conversion.ofCopy(pending);
            conversion.hold();
            // It refers to that debug adapter alone: none of the settings, of its template or its name, stands in for
            // it (#2587)
            storedReference = null;
        }
        convertedInstaller = "";
        convertedServerId = "";
        shown = configuration;
        ofLsp4ij = DAPRunConfigurationMigration.isOfLsp4ij(configuration);
        shared = isShared(configuration);
        sessionPanel.setWorkingDirectory(configuration.getWorkingDirectory());
        sessionPanel.setFile(configuration.getFile());
        // The debug configuration of its debug mode, which a run configuration of an earlier LSP4IJ stored with the one
        // of the other debug mode, which the run doesn't use, and which the editor doesn't show (#2559)
        sessionPanel.forgetChoicesOfOtherModes();
        sessionPanel.setDebugMode(configuration.getDebugMode());
        sessionPanel.setConfigurationId(configuration.getDebugConfigurationId());
        sessionPanel.setOwnParameters(options.getOwnDapParameters());
        sessionPanel.setAttachStartServer(configuration.isAttachStartServer());
        // Its own address and port, and none if it has none: the empty fields show those of the debug adapter
        sessionPanel.setAttachAddress(options.getOwnAttachAddress());
        sessionPanel.setAttachPort(options.getOwnAttachPort());
        serverTraceComboBox.setSelectedItem(configuration.getServerTrace());
        refreshDebugAdapters();
    }

    /**
     * Stores what the user set in the given run configuration: the references to its debug adapter and to the debug
     * configuration of its debug mode, and the settings of its debug session, but no setting of its debug adapter,
     * whose own values it removes only when the user asked for it, or chose another debug adapter. The dialog applies
     * the editor to a copy of the run configuration too, as it checks it, which isn't the shown run configuration.
     * A debug adapter which a conversion created is added to the settings once the shown run configuration is applied,
     * and a copy finds it until then.
     *
     * @param configuration the run configuration.
     */
    public void apply(@NotNull DAPRunConfiguration configuration) {
        var pending = getPendingDebugAdapter();
        boolean refersToPending = pending != null && pending.getId().equals(serverId);
        if (refersToPending && configuration == shown && conversion != null) {
            // Only now that the run configuration which the user converted refers to it: Cancel leaves the settings as
            // they were (#2624)
            conversion.addCreatedDebugAdapter();
        }
        configuration.getOptions().setPendingDebugAdapter(refersToPending && configuration != shown ? pending : null);
        boolean chosen = !Objects.requireNonNullElse(configuration.getServerId(), "").equals(serverId);
        setIfEdited(configuration.getServerId(), serverId, configuration::setServerId);
        boolean clearOwnFields = isClearingOwnFields();
        var debugAdapter = findDebugAdapter();
        if ((chosen || clearOwnFields) && debugAdapter != null && debugAdapter.getId().equals(serverId)) {
            // Which names it if it is removed later, and finds it in another IDE. Not one which stands in for the
            // debug adapter of another IDE, as one of a shared run configuration (#2587), whose name and template the
            // file keeps
            configuration.getOptions().rememberDebugAdapter(debugAdapter);
        }
        var renamed = debugAdapter != null ? renamedConfigurationIds.get(debugAdapter.getId()) : null;
        if (renamed != null) {
            // The ids of the debug configurations of both debug modes as the write of the folder of the debug adapter
            // renamed them in the run configuration which the editor shows a copy of, which the copy would otherwise
            // give back their old ids
            configuration.getOptions().renameDebugConfigurationIds(renamed);
        }
        DebugMode debugMode = sessionPanel.getDebugMode();
        // The debug configuration of the other debug mode, which a run configuration of an earlier LSP4IJ, or a preset
        // of a plugin, stored too, and which the editor doesn't show, stays as it is stored while the debug mode and
        // the debug adapter stay, so that a run configuration which wasn't changed is stored as it was. Once either
        // changes, or its own values are removed, as a conversion removes them, it is dropped: it was meant for the
        // other debug mode, or the other debug adapter (#2559)
        boolean keepsOtherDebugMode = debugMode == configuration.getDebugMode() && !chosen && !clearOwnFields;
        configuration.setDebugMode(debugMode);
        setIfEdited(configuration.getWorkingDirectory(), sessionPanel.getWorkingDirectory(),
                configuration::setWorkingDirectory);
        setIfEdited(configuration.getFile(), sessionPanel.getFile(), configuration::setFile);
        // Of the debug mode, which is set: an id only when it changed, so that an empty one which an earlier LSP4IJ
        // wrote stays as it was, while a new blank one isn't written. A blank value, without an own copy, refers to the
        // DAP parameters of the debug configuration
        setIfEdited(configuration.getDebugConfigurationId(), sessionPanel.getConfigurationId(),
                configuration::setDebugConfigurationId);
        configuration.setDapParameters(sessionPanel.getOwnParameters());
        if (!keepsOtherDebugMode) {
            configuration.getOptions().keepDebugConfigurationOfDebugModeOnly();
        }
        configuration.setAttachStartServer(sessionPanel.isAttachStartServer());
        // A blank address or port refers to the one of the debug adapter
        configuration.setAttachAddress(sessionPanel.getAttachAddress());
        configuration.setAttachPort(sessionPanel.getAttachPort());
        configuration.setServerTrace(getServerTrace());
        if (clearOwnFields) {
            configuration.clearOwnDebugAdapterFields();
            if (!convertedInstaller.isEmpty() && convertedServerId.equals(serverId)) {
                // As the migration keeps it: no run runs it, and the debug adapter doesn't get it, but the deprecated
                // getInstallerConfiguration() still gives it
                configuration.getOptions().setOwnInstallerConfiguration(convertedInstaller);
            }
            // Without own values, it uses those of its debug adapter, also if an older LSP4IJ stored it as a copy
            configuration.getOptions().setRefersToDebugAdapter();
            if (configuration == shown && conversion != null && conversion.debugAdapter().getId().equals(serverId)) {
                // Once, as the run configuration which the user converted is applied: the debug adapter, which other
                // run configurations may use, gets its exception breakpoint filters only then
                conversion.copyExceptionFilters();
                DAPRunConfigurationMigration.logConversion(configuration.getName(), conversion);
                clearConversion();
            }
        }
    }

    private @NotNull ServerTrace getServerTrace() {
        return (ServerTrace) Objects.requireNonNullElse(serverTraceComboBox.getSelectedItem(),
                ServerTrace.getDefaultValue());
    }

    /**
     * Returns true if applying the run configuration removes its own values of the settings of its debug adapter: the
     * user asked for it, or chose another debug adapter than the one which it refers to, which they were copied for.
     */
    private boolean isClearingOwnFields() {
        return clearOwnFieldsRequested || !serverId.equals(storedServerId);
    }

    /**
     * Returns true if an empty address of an attach connects to the loopback addresses, rather than to the address of
     * the debug adapter: the run configuration is a copy which an older LSP4IJ stored, which applying it doesn't make
     * refer to its debug adapter.
     */
    private boolean isLoopbackAttachAddress() {
        return copyOfDebugAdapter && !isClearingOwnFields();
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
        // The one which the run configuration refers to but which isn't found, or which several match, is kept, and the
        // check of the run configuration says so
        var missing = debugAdapter == null && DAPRunConfigurationOptions.isDebugAdapterId(serverId)
                ? Stream.of(new DebugAdapterChoice(serverId, null))
                : Stream.<DebugAdapterChoice>empty();
        Comparator<DebugAdapterServerDefinition> byName =
                Comparator.comparing(DebugAdapterServerDefinition::getDisplayName, String.CASE_INSENSITIVE_ORDER);
        // With the one which a conversion created, which the settings get once the run configuration is applied
        var debugAdapters = Stream.concat(DebugAdapterManager.getInstance().getDebugAdapterServers(project).stream(),
                Stream.ofNullable(getPendingDebugAdapter()));
        var choices = Stream.concat(missing, debugAdapters
                        .sorted(byName)
                        .map(server -> new DebugAdapterChoice(server.getId(), server)))
                .toList();
        // None for a run configuration without a debug adapter: there is no entry for none. The debug adapter which
        // stands in for the one of another IDE (#2587) is selected, while the run configuration keeps its id
        String selectedId = debugAdapter != null ? debugAdapter.getId() : serverId;
        var selected = choices.stream()
                .filter(choice -> choice.id().equals(selectedId))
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

    /**
     * Follows the new ids which a write of the folder of the debug adapter which the run configuration refers to, one
     * which the project shares, gave its debug configurations (#2588), and the ids of a debug adapter of the IDE which
     * they take back once the copy of it in the project is gone: the project renames them in its run configurations,
     * but not in the copy which the editor edits, which would give them back their old ids as it is applied. The debug
     * configuration which the editor shows takes its new id, and so does the one which the user chose in the debug mode
     * which they switched away from since, and the run configuration is applied with the new ids of both debug modes.
     * While the editor shows another debug adapter, which the user chose, the debug adapter which the run configuration
     * refers to keeps what it chose for it with the new ids, which choosing it again restores, and the run configuration
     * is applied with them once it refers to it again; the debug adapter which the editor shows keeps its choice.
     */
    private void followRenamedDebugConfigurationIds(@NotNull DebugAdapterServerDefinition definition,
                                                   @NotNull Map<DebugMode, Map<String, String>> configurationIds) {
        if (disposed) {
            return;
        }
        boolean shown = findDebugAdapter() == definition;
        boolean left = !shown && storedSessionChoices != null && findStoredDebugAdapter() == definition;
        if (!shown && !left) {
            return;
        }
        // After those of an earlier write since the run configuration was shown, as of Copy to Project and then of an
        // Apply in Edit..., while the dialog shows: the copy which the editor edits still has the ids from before
        // both, which the run configuration follows to the last ones
        renamedConfigurationIds.merge(definition.getId(), configurationIds, ProjectDebugAdapters::followedBy);
        if (left) {
            // What the run configuration chose for the debug adapter which the user left, which choosing it again
            // restores
            storedSessionChoices = storedSessionChoices.withRenamedConfigurationId(configurationIds);
            return;
        }
        String id = sessionPanel.getConfigurationId();
        String renamed = id.isEmpty()
                ? null
                : configurationIds.getOrDefault(sessionPanel.getDebugMode(), Map.of()).get(id);
        if (renamed != null && !renamed.equals(id)) {
            sessionPanel.setConfigurationId(renamed);
        }
        // And those which the user chose in the other debug mode before switching away from it
        sessionPanel.renameConfigurationIdsOfOtherModes(configurationIds);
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

    /**
     * Returns true if the given run configuration is stored in a shared file: in {@code .run} or in
     * {@code .idea/runConfigurations}, as its stored settings say. One which isn't stored yet isn't.
     */
    private boolean isShared(@NotNull DAPRunConfiguration configuration) {
        if (project.isDefault()) {
            return false;
        }
        var settings = RunManager.getInstance(project).findSettings(configuration);
        return settings != null && settings.isShared();
    }

    private void showDebugAdapter(@Nullable DebugAdapterServerDefinition debugAdapter) {
        sessionPanel.setLoopbackAttachAddress(isLoopbackAttachAddress());
        sessionPanel.setDebugAdapter(debugAdapter);
        // The settings have no page for the debug adapters in the templates for new projects, which the default project
        // has, nor for one which a conversion created, until the run configuration is applied
        boolean pending = debugAdapter != null && debugAdapter == getPendingDebugAdapter();
        editButton.setEnabled(debugAdapter != null && !project.isDefault() && !pending);
        editButton.setToolTipText(DAPBundle.message(project.isDefault()
                ? "dap.settings.editor.server.edit.tooltip.defaultProject"
                : pending
                ? "dap.settings.editor.server.edit.tooltip.pending"
                : "dap.settings.editor.server.edit.tooltip"));
        updateOverrideHint(debugAdapter);
        updateCommand();
    }

    /**
     * Returns the debug adapter which the run configuration refers to: the one which it stores is found as the run
     * configuration finds it, and in another IDE, where it has another id, as the one of a shared run configuration,
     * by the choice of the user, its template or its name (#2587).
     *
     * @return the debug adapter, of the settings, or which a conversion created, or null if it refers to none, if it
     * isn't found, or if several match it.
     */
    private @Nullable DebugAdapterServerDefinition findDebugAdapter() {
        if (!DAPRunConfigurationOptions.isDebugAdapterId(serverId)) {
            return null;
        }
        var pending = getPendingDebugAdapter();
        if (pending != null && pending.getId().equals(serverId)) {
            // The debug adapter which a conversion created, which the settings don't have until the run configuration
            // is applied (#2624)
            return pending;
        }
        return serverId.equals(storedServerId) && storedReference != null
                ? resolveStoredReference().server()
                : DebugAdapterManager.getInstance().getDebugAdapterServerById(project, serverId);
    }

    /**
     * Returns the debug adapter which the conversion which the user asked for created, while the settings don't have
     * it: applying the run configuration adds it to them (#2624).
     *
     * @return the debug adapter which isn't in the settings yet, or null if there is none.
     */
    private @Nullable UserDefinedDebugAdapterServerDefinition getPendingDebugAdapter() {
        var requested = conversion;
        if (requested == null || !requested.created()) {
            return null;
        }
        var debugAdapter = requested.debugAdapter();
        return DebugAdapterManager.getInstance().getDebugAdapterServerById(debugAdapter.getId()) == null
                ? debugAdapter
                : null;
    }

    /**
     * Returns the debug adapter which the shown run configuration refers to as it is stored, as
     * {@link #findDebugAdapter()} finds it while the editor shows it, also once the user chose another one.
     *
     * @return the debug adapter, or null if it refers to none, if it isn't found, or if several match it.
     */
    private @Nullable DebugAdapterServerDefinition findStoredDebugAdapter() {
        if (!DAPRunConfigurationOptions.isDebugAdapterId(storedServerId)) {
            return null;
        }
        return storedReference != null
                ? resolveStoredReference().server()
                : DebugAdapterManager.getInstance().getDebugAdapterServerById(project, storedServerId);
    }

    private @NotNull ServerReference.Resolution<DebugAdapterServerDefinition> resolveStoredReference() {
        return storedReference != null && DAPRunConfigurationOptions.isDebugAdapterId(storedServerId)
                ? DAPRunConfigurationOptions.resolveDebugAdapter(storedReference, project)
                : new ServerReference.Resolution<>(null, List.of());
    }

    /**
     * Returns true if the given debug adapter is one of those which match the debug adapter which the shown run
     * configuration refers to, which isn't found by its id, as the one of a shared run configuration in another IDE.
     */
    private boolean standsInForStoredDebugAdapter(@NotNull DebugAdapterServerDefinition debugAdapter) {
        return DAPRunConfigurationOptions.isDebugAdapterId(storedServerId)
                && DebugAdapterManager.getInstance().getDebugAdapterServerById(project, storedServerId) == null
                && resolveStoredReference().candidates().contains(debugAdapter);
    }

    /**
     * Makes the run configuration refer to the debug adapter which the user chose, as a run configuration created from
     * a file does: to its first debug configuration of the debug mode, the default one for a mode which it has none for
     * (#2482), and to whether an attach starts it, which it says until it has a transport (#2563). It copies nothing
     * else (#2556), and keeps its own DAP parameters, and its own address and port of an attach. Its own values of the
     * settings of the debug adapter, which were copies meant for the debug adapter which it refers to, as an older
     * LSP4IJ, or a preset of a plugin, made them, are removed once it is applied, so that it uses those of the chosen
     * one. A debug adapter which has predefined debug configurations for one debug mode only selects that debug mode,
     * as Attach for one which only attaches, which drops its own DAP parameters, meant for the other debug mode.
     * Choosing the debug adapter which the run configuration refers to again, before it is applied, restores what it
     * chose for it, its debug mode, debug configuration and whether an attach starts it, rather than the defaults of
     * the debug adapter, and its own DAP parameters, unless it has others of that debug mode now.
     * A conversion which the user asked for before is dropped ({@link #dropConversion()}).
     */
    private void chooseDebugAdapter(@NotNull DebugAdapterChoice choice) {
        rememberStoredSessionChoices();
        dropConversion();
        var debugAdapter = choice.debugAdapter();
        if (debugAdapter != null && standsInForStoredDebugAdapter(debugAdapter)) {
            // One of those which match the debug adapter of another IDE, which a shared run configuration refers to
            // (#2587): the workspace keeps it, at once, as the fix of the check does, and the run configuration keeps
            // the id of the other IDE, and its debug configuration, one of the same template. Back from another
            // debug adapter, which the user chose before, what it chose, with what the user changed since, comes back
            var restored = serverId.equals(storedServerId) ? null : storedSessionChoices;
            serverId = storedServerId;
            ServerReferenceChoices.getInstance(project).choose(ServerReferenceChoices.Kind.DEBUG_ADAPTER,
                    storedServerId, debugAdapter.getId());
            showDebugAdapter(debugAdapter);
            if (restored != null) {
                restoreSessionChoices(restored);
                // Those of the debug adapter which it leaves
                sessionPanel.forgetConfigurationsOfOtherModes();
            }
            changeListener.run();
            return;
        }
        serverId = choice.id();
        var restored = serverId.equals(storedServerId) ? storedSessionChoices : null;
        showDebugAdapter(debugAdapter);
        if (restored != null) {
            restoreSessionChoices(restored);
        } else {
            sessionPanel.selectDebugModeOfDebugAdapter();
            if (debugAdapter != null) {
                sessionPanel.setConfigurationId(getFirstConfigurationId(debugAdapter, sessionPanel.getDebugMode()));
                sessionPanel.setAttachStartServer(
                        debugAdapter instanceof UserDefinedDebugAdapterServerDefinition userDefined
                                && userDefined.isAttachStartServer());
            }
        }
        // Those of the debug adapter which it leaves, whose ids may name other debug configurations of the chosen one
        sessionPanel.forgetConfigurationsOfOtherModes();
        changeListener.run();
    }

    /**
     * Restores what the run configuration chose for the debug adapter which it refers to, once the debug adapter is
     * shown: its debug mode, its debug configuration, whether an attach starts it, and its own DAP parameters of that
     * debug mode, which a switch of the debug mode since dropped, as the choice of a debug adapter with debug
     * configurations of the other debug mode only makes, but those which it has of that debug mode now, which the user
     * may have edited since, also with another debug adapter before switching away from that debug mode.
     */
    private void restoreSessionChoices(@NotNull SessionChoices choices) {
        // The debug mode first, which the debug configuration and the own DAP parameters are of, as the user switches
        // it, so that a switch back brings back what the debug mode which it leaves has, as its edited DAP parameters,
        // and the debug mode which it switches to brings back its own
        sessionPanel.switchToDebugMode(choices.debugMode());
        sessionPanel.setConfigurationId(choices.configurationId());
        String own = sessionPanel.getOwnParameters();
        sessionPanel.setOwnParameters(own.isEmpty() ? choices.ownParameters() : own);
        sessionPanel.setAttachStartServer(choices.attachStartServer());
    }

    /**
     * Remembers what the run configuration chose for the debug adapter which it refers to, with what the user changed
     * since, when the editor leaves that debug adapter, by the drop-down or by a conversion, so that choosing it again
     * restores them.
     */
    private void rememberStoredSessionChoices() {
        if (serverId.equals(storedServerId)) {
            storedSessionChoices = new SessionChoices(sessionPanel.getDebugMode(),
                    sessionPanel.getConfigurationId(),
                    sessionPanel.getOwnParameters(),
                    sessionPanel.isAttachStartServer());
        }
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
        if (debugAdapter == null || project.isDefault() || debugAdapter == getPendingDebugAdapter()) {
            return;
        }
        // By its id: two debug adapters may have the same name
        ShowSettingsUtil.getInstance().showSettingsDialog(project, DebugAdapterServerListConfigurable.class,
                configurable -> configurable.setDisplayNodeId(debugAdapter.getId()));
    }

    /**
     * Creates a debug adapter in the settings, with the dialog of the settings, which the run configuration then
     * refers to.
     */
    private void createDebugAdapter() {
        createDebugAdapter(new NewDebugAdapterServerDialog(project));
    }

    /**
     * Creates a debug adapter in the settings from a template folder which the user chooses, with the dialog of the
     * settings filled from it, as Import… of the settings does, which the run configuration then refers to.
     */
    private void importDebugAdapter() {
        var dialog = NewDebugAdapterServerDialog.chooseAndCreateImportedDialog(project, importButton);
        if (dialog != null) {
            createDebugAdapter(dialog);
        }
    }

    private void createDebugAdapter(@NotNull NewDebugAdapterServerDialog dialog) {
        // As Add of the settings shows it: the debug adapter is created only if the user confirmed it
        dialog.show();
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
     * adapter, the run configuration runs with them. An own URL or installer, which a run doesn't use, is named apart.
     * A run configuration of LSP4IJ itself which the migration converts ({@link DAPRunConfigurationMigration#canConvert}),
     * with a user-defined debug adapter or with none, has a link which converts it the same way: one in a shared file,
     * which the migration leaves as it is, one which runs with its own values without a debug adapter, and one which
     * has own values since the project opened, as one which is no longer shared. Only own values which a run uses, or a
     * copy of a user-defined debug adapter without a wait of its own, which runs without the one of its debug adapter,
     * have it: a name, a URL or an installer alone are only dropped, as the migration drops them.
     */
    private void updateOverrideHint(@Nullable DebugAdapterServerDefinition debugAdapter) {
        overrideText.removeAll();
        boolean hasOwnFields = !isClearingOwnFields() && !ownFields.isEmpty();
        // A copy of a user-defined debug adapter without a wait of its own runs without the wait of its debug adapter,
        // also without other own values, as one in a shared file which the migration left as it is
        boolean copyOfUserDefined = !isClearingOwnFields() && copyOfDebugAdapter
                && debugAdapter instanceof UserDefinedDebugAdapterServerDefinition
                && !ownFields.contains(DebugAdapterField.DEBUG_SERVER_WAIT);
        overrideHint.setVisible(hasOwnFields || copyOfUserDefined);
        if (hasOwnFields || copyOfUserDefined) {
            // Those which a run uses, and the URL and the installer, which it doesn't
            var unusedFields = EnumSet.of(DebugAdapterField.SERVER_URL, DebugAdapterField.INSTALLER_CONFIGURATION);
            var usedFields = EnumSet.copyOf(ownFields);
            usedFields.removeAll(unusedFields);
            unusedFields.retainAll(ownFields);
            String hint = usedFields.isEmpty() ? "" : DAPBundle.message(debugAdapter != null
                    ? "dap.settings.editor.override.hint"
                    : "dap.settings.editor.override.hint.noDebugAdapter", toNames(usedFields));
            if (copyOfUserDefined) {
                String copyHint = DAPBundle.message("dap.settings.editor.override.hint.copy");
                hint = hint.isEmpty() ? copyHint : hint + " " + copyHint;
            }
            if (!unusedFields.isEmpty()) {
                hint = usedFields.isEmpty()
                        ? DAPBundle.message("dap.settings.editor.override.hint.unusedOnly", toNames(unusedFields))
                        : hint + " " + DAPBundle.message("dap.settings.editor.override.hint.unused",
                        toNames(unusedFields));
            }
            // Not for a name, a URL or an installer alone, which a run doesn't use, and which "Use the debug adapter's
            // settings" drops: the migration keeps the own installer of a run configuration without a debug adapter, so
            // that each one which it converted would offer it
            var runFields = EnumSet.of(DebugAdapterField.COMMAND, DebugAdapterField.ENVIRONMENT_VARIABLES,
                    DebugAdapterField.DEBUG_SERVER_WAIT, DebugAdapterField.SERVER_MAPPINGS);
            runFields.retainAll(ownFields);
            boolean canConvert = ofLsp4ij
                    && (DAPRunConfigurationMigration.canConvert(debugAdapter, runFields) || copyOfUserDefined);
            if (canConvert && shared) {
                hint = DAPBundle.message("dap.settings.editor.override.hint.shared", hint);
            }
            overrideText.addToCenter(DescriptionPanel.create(hint));
            // Without a debug adapter, the run configuration has nothing else to run with
            useDebugAdapterSettingsLink.setVisible(debugAdapter != null);
            convertLink.setVisible(canConvert);
            // With values which a run uses, against those of a user-defined debug adapter, which the conversion compares
            // them with: not those of a debug adapter of a plugin, which a plugin gives
            compareLink.setVisible(debugAdapter instanceof UserDefinedDebugAdapterServerDefinition
                    && (!runFields.isEmpty() || copyOfUserDefined));
        }
        overrideHint.revalidate();
        overrideHint.repaint();
    }

    /**
     * Converts the run configuration as it is edited, as the migration of #2556 converts the others: it then uses a
     * debug adapter of the settings with its own values, the one which it refers to if they equal its settings, else
     * an equal one, and otherwise a new one, which the drop-down then shows, and which is added to the settings once
     * the run configuration is applied, so that Cancel leaves the settings as they are (#2624). Applying the run
     * configuration removes its own values, but the own installer of one without a debug adapter, which it keeps,
     * unused, as the migration does.
     */
    private void convert() {
        var configuration = shown;
        if (configuration == null) {
            return;
        }
        var before = getOwnSessionValues();
        var converted = createEditedCopy(configuration);
        var converting = DAPRunConfigurationMigration.convert(converted, configuration.getName(), true);
        if (converting == null) {
            // The link is shown only for a run configuration which can be converted
            LOGGER.warn("The DAP run configuration '{}' could not be converted to use a debug adapter of the settings",
                    configuration.getName());
            return;
        }
        conversion = converting;
        // Where the conversions of other run configurations find a debug adapter which it created
        converting.hold();
        var ownFieldsBefore = ownFields;
        var options = converted.getOptions();
        rememberStoredSessionChoices();
        serverId = Objects.requireNonNullElse(converted.getServerId(), "");
        convertedInstaller = options.getOwnInstallerConfiguration();
        convertedServerId = serverId;
        ownFields = converted.getOwnDebugAdapterFields();
        clearOwnFieldsRequested = true;
        sessionPanel.setConfigurationId(converted.getDebugConfigurationId());
        sessionPanel.setOwnParameters(options.getOwnDapParameters());
        sessionPanel.setAttachAddress(options.getOwnAttachAddress());
        sessionPanel.setAttachPort(options.getOwnAttachPort());
        conversionChanges = new ConversionChanges(ownFieldsBefore, before, getOwnSessionValues());
        refreshDebugAdapters();
        changeListener.run();
    }

    /**
     * Returns a copy of the given run configuration with what the editor shows: the own values of the run configuration,
     * which the editor doesn't change, with what the user edited.
     */
    private @NotNull DAPRunConfiguration createEditedCopy(@NotNull DAPRunConfiguration configuration) {
        var copy = (DAPRunConfiguration) DAPConfigurationType.getInstance().getConfigurationFactories()[0]
                .createTemplateConfiguration(project);
        copy.setName(configuration.getName());
        configuration.copyTo(copy);
        apply(copy);
        return copy;
    }

    /**
     * Shows the values which the run configuration runs with against those of its debug adapter in the diff viewer, with
     * what "Move them to a debug adapter of the settings" does (#2622).
     */
    private void showDifferences() {
        var comparison = getDifferences();
        if (comparison != null) {
            DAPOwnValuesComparison.show(project, component, comparison);
        }
    }

    /**
     * Returns the values which the run configuration runs with against those of its user-defined debug adapter, as
     * "Show differences" shows them, or null if it has no user-defined debug adapter.
     *
     * @return the comparison, or null.
     */
    @VisibleForTesting
    @Nullable DAPOwnValuesComparison.Comparison getDifferences() {
        var configuration = shown;
        if (configuration == null) {
            return null;
        }
        var copy = createEditedCopy(configuration);
        // The debug adapter which the conversion converts from, which the editor shows
        if (!(copy.getOptions().getDebugAdapterServer() instanceof UserDefinedDebugAdapterServerDefinition debugAdapter)) {
            return null;
        }
        return DAPOwnValuesComparison.compare(copy, configuration.getName(), debugAdapter, convertLink.isVisible());
    }

    /**
     * Drops the conversion which the user asked for, as they choose a debug adapter after it, before the run
     * configuration is applied (#2624): a debug adapter which it created isn't added to the settings, and leaves the
     * drop-down, and the editor shows the run configuration as before the conversion, with its own values, and with
     * the own DAP parameters, address and port of an attach which the conversion dropped or changed, but those which
     * the user changed since. Choosing the debug adapter which the run configuration refers to then keeps its own
     * values, and choosing another one drops them once it is applied, as without a conversion.
     */
    private void dropConversion() {
        if (conversion == null) {
            return;
        }
        var changes = conversionChanges;
        var pending = getPendingDebugAdapter();
        if (pending != null && debugAdapterCombo.getModel() instanceof DefaultComboBoxModel<DebugAdapterChoice> model) {
            // Not the selected entry, as another one is chosen: the drop-down keeps its selection
            model.removeElement(new DebugAdapterChoice(pending.getId(), pending));
        }
        clearConversion();
        if (changes == null) {
            // A copy which refers to the debug adapter which the conversion of the copied run configuration created
            // changed nothing in the editor
            return;
        }
        ownFields = changes.ownFields();
        clearOwnFieldsRequested = false;
        convertedInstaller = "";
        convertedServerId = "";
        var current = getOwnSessionValues();
        var before = changes.before();
        var after = changes.after();
        // Its own DAP parameters of the debug mode which they are of, also when a switch of the debug mode since left
        // them for a switch back to it
        var debugMode = before.debugMode();
        if (isRestored(sessionPanel.getOwnParameters(debugMode), before.parameters(), after.parameters())) {
            sessionPanel.setOwnParameters(debugMode, before.parameters());
        }
        if (isRestored(current.attachAddress(), before.attachAddress(), after.attachAddress())) {
            sessionPanel.setAttachAddress(before.attachAddress());
        }
        if (isRestored(current.attachPort(), before.attachPort(), after.attachPort())) {
            sessionPanel.setAttachPort(before.attachPort());
        }
    }

    /**
     * Forgets the conversion which the user asked for, and releases a debug adapter which it created, which the
     * conversions of other run configurations then no longer find, but those which use it too.
     */
    private void clearConversion() {
        var held = conversion;
        if (held != null) {
            held.release();
        }
        conversion = null;
        conversionChanges = null;
    }

    /**
     * Returns true if a value which a conversion changed is brought back as it was before: the user didn't change it
     * since.
     */
    private static boolean isRestored(@NotNull String current, @NotNull String before, @NotNull String after) {
        return !before.equals(after) && current.equals(after);
    }

    private @NotNull OwnSessionValues getOwnSessionValues() {
        return new OwnSessionValues(sessionPanel.getDebugMode(), sessionPanel.getOwnParameters(),
                Objects.requireNonNullElse(sessionPanel.getAttachAddress(), ""),
                Objects.requireNonNullElse(sessionPanel.getAttachPort(), ""));
    }

    /**
     * Removes the own values of the settings of the debug adapter when the run configuration is applied: it then uses
     * those of its debug adapter.
     */
    private void useDebugAdapterSettings() {
        clearOwnFieldsRequested = true;
        // Which drops the own installer too
        convertedInstaller = "";
        // An empty address then connects to the address of the debug adapter
        sessionPanel.setLoopbackAttachAddress(isLoopbackAttachAddress());
        updateOverrideHint(findDebugAdapter());
        // The command of the debug adapter, rather than its own one
        updateCommand();
        changeListener.run();
    }

    private static @NotNull @Nls String toNames(@NotNull EnumSet<DebugAdapterField> fields) {
        return fields.stream()
                .map(DAPRunConfigurationPanel::getFieldName)
                .collect(NlsMessages.joiningAnd());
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

    private @NotNull @Nls String getText(@Nullable DebugAdapterChoice choice) {
        if (choice == null) {
            return "";
        }
        var debugAdapter = choice.debugAdapter();
        if (debugAdapter != null) {
            // One which a conversion created says that the settings don't have it yet
            return debugAdapter == getPendingDebugAdapter()
                    ? DAPBundle.message("dap.settings.editor.server.pending", debugAdapter.getDisplayName())
                    : debugAdapter.getDisplayName();
        }
        if (choice.id().equals(storedServerId) && resolveStoredReference().isAmbiguous()) {
            // Several of the settings match it, as the one of a shared run configuration in another IDE (#2587)
            return DAPBundle.message("dap.settings.editor.server.ambiguous", missingDebugAdapterLabel);
        }
        // By its last known name too, as the run configuration which refers to it knows it
        return DAPBundle.message("dap.settings.editor.server.missing",
                choice.id().equals(storedServerId) ? missingDebugAdapterLabel : choice.id());
    }

    /**
     * Shows the command which the run starts the debug adapter with, read only, when the run starts it: in the Launch
     * debug mode, and in the Attach one when it starts the debug adapter (#2634). Below it, its macros expanded, as the
     * Server tab of the debug adapter shows them, or, for a user-defined debug adapter without a command, a hint with a
     * link which opens its settings. Without a command, a debug adapter which a plugin brings is started as its plugin
     * starts it, and without a debug adapter, the hints of the debug configurations say what the run uses: neither
     * shows the row.
     */
    private void updateCommand() {
        var debugAdapter = findDebugAdapter();
        String command = resolveRunCommand(debugAdapter);
        boolean noCommand = StringUtils.isBlank(command);
        boolean visible = sessionPanel.isStartingDebugAdapter()
                && (!noCommand || debugAdapter instanceof UserDefinedDebugAdapterServerDefinition);
        commandLabel.setVisible(visible);
        commandRow.setVisible(visible);
        commandField.setText(command);
        // From its start, rather than from its end, where setting the text leaves the caret
        commandField.setCaretPosition(0);
        boolean ownCommand = !isClearingOwnFields() && ownFields.contains(DebugAdapterField.COMMAND);
        commandField.setToolTipText(DAPBundle.message(ownCommand
                ? "dap.settings.editor.server.command.own.tooltip"
                : "dap.settings.editor.server.command.readOnly.tooltip"));
        DebugAdapterServerPanel.showExpandedCommand(command, expandedCommandLabel, project);
        expandedCommandLabel.setVisible(visible && !expandedCommandLabel.getText().isEmpty());
        noCommandHint.setVisible(visible && noCommand);
        // As Edit…, which the link does: the settings have no page for the debug adapters in the templates for new
        // projects, which the default project has, nor for one which a conversion created, until the run configuration
        // is applied
        enterCommandLink.setVisible(!project.isDefault() && debugAdapter != getPendingDebugAdapter());
        var commandPart = parts.get(Part.COMMAND);
        if (commandPart != null) {
            // The whole fragment, whose gap would otherwise stay
            commandPart.setVisible(visible);
        }
        commandRow.revalidate();
        commandRow.repaint();
    }

    /**
     * Returns the command which the run starts the debug adapter with, as the run takes it
     * ({@link DAPRunConfigurationOptions#getRunCommand()}): the run configuration's own command, else the current one
     * of its debug adapter. Once applying the run configuration removes its own values, as after the user chose another
     * debug adapter, it is the command of the debug adapter which the run configuration then uses.
     */
    private @NotNull String resolveRunCommand(@Nullable DebugAdapterServerDefinition debugAdapter) {
        var configuration = shown;
        if (configuration != null && !isClearingOwnFields()) {
            // It refers to the debug adapter as it is stored: through the getter of its options, which those of a
            // plugin may override
            return configuration.getOptions().getRunCommand();
        }
        return debugAdapter instanceof CommandLineUpdater server
                ? Objects.requireNonNullElse(server.getCommandLine(), "")
                : "";
    }

    @Override
    public void dispose() {
        disposed = true;
        clearConversion();
        DebugAdapterManager.getInstance().removeDebugAdapterServerListener(listener);
        var projectAdapters = ProjectDebugAdapters.getInstanceIfCreated(project);
        if (projectAdapters != null) {
            projectAdapters.removeDebugAdapterServerListener(listener);
        }
    }

    /**
     * The form of a part, which a fragment of the fragmented editor shows: its minimum height is its preferred height,
     * as the one form of the parts keeps its rows at their preferred heights ({@link PreferredHeightGridBagLayout}),
     * since the page of the fragments, narrower than its preferred width in a narrow dialog, lays them out at their
     * minimum sizes, which would cut the JSON of the DAP parameters, or a hint, off (#2618). It is hidden while its
     * part has nothing to show, as the command while the run doesn't start the debug adapter.
     */
    private static final class PartPanel extends BorderLayoutPanel {

        private final @NotNull BooleanSupplier hasContent;

        private PartPanel(@NotNull JComponent form, @NotNull BooleanSupplier hasContent) {
            this.hasContent = hasContent;
            addToCenter(form);
        }

        @Override
        public void setVisible(boolean visible) {
            // Hidden while the part has nothing to show, whatever shows it: the fragmented editor shows the form of a
            // fragment once the fragment is selected, and, from IntelliJ 2026.3, after each reset and apply, which the
            // dialog does to see whether the run configuration is modified
            super.setVisible(visible && hasContent.getAsBoolean());
        }

        @Override
        public Dimension getMinimumSize() {
            Dimension size = super.getMinimumSize();
            size.height = Math.max(size.height, getPreferredSize().height);
            return size;
        }
    }
}
