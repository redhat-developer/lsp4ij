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
package com.redhat.devtools.lsp4ij.dap.settings.ui;

import com.google.gson.JsonParseException;
import com.intellij.diff.requests.SimpleDiffRequest;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.fileChooser.FileChooserDescriptor;
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.DocumentAdapter;
import com.intellij.ui.HyperlinkLabel;
import com.intellij.ui.SimpleListCellRenderer;
import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBTextField;
import com.intellij.ui.components.fields.ExtendableTextField;
import com.intellij.ui.components.panels.VerticalLayout;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.ui.components.BorderLayoutPanel;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.client.LaunchUtils;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.settings.ui.DescriptionPanel;
import com.redhat.devtools.lsp4ij.settings.ui.SchemaBackedJsonTextField;
import com.redhat.devtools.lsp4ij.templates.TemplateComparison;
import com.redhat.devtools.lsp4ij.ui.FormPanelBuilder;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.AbstractButton;
import javax.swing.ButtonGroup;
import javax.swing.DefaultComboBoxModel;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingConstants;
import javax.swing.border.Border;
import javax.swing.event.DocumentEvent;
import javax.swing.plaf.basic.BasicRadioButtonUI;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.ItemEvent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

import static com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory.DEFAULT_LAUNCH_CONFIGURATIONS;

/**
 * The settings of a debug session, in one form for both debug modes, as the Transport of a language server (#2558):
 * its working directory and its file, its debug mode, with the fields which only an attach has next to Attach, and
 * the debug configuration of the debug mode with its DAP parameters, once, below. Only an attach has the address and
 * the port which it connects to, and whether it starts the debug adapter: they stay where they are, disabled, for a
 * launch, so that the form doesn't move when the debug mode changes. The drop-down lists the predefined debug
 * configurations of the debug adapter for the debug mode, or a hint says that it has none (#2567). A run configuration
 * refers to one debug configuration, of its debug mode, and has its own DAP parameters of its debug mode only, which
 * it stores once (#2559).
 * <p>
 * The Configuration tab of the settings page of a debug adapter and of the dialog of a new one edits them
 * ({@link Mode#EDIT}), and the editor of a run configuration refers to them ({@link Mode#REFER}).
 */
@ApiStatus.Internal
public final class DebugSessionPanel {

    /**
     * Where the panel is, which decides what its debug configurations and its DAP parameters do.
     */
    public enum Mode {
        /**
         * The Configuration tab of the settings page of a debug adapter and of the dialog of a new one: a debug
         * configuration chosen in the drop-down fills the DAP parameters, which are edited as they are.
         */
        EDIT,
        /**
         * The editor of a run configuration, which refers to a debug configuration of its debug adapter (#2556): the
         * DAP parameters of that debug configuration are shown read only, with {@code ${file}} and
         * {@code ${workspaceFolder}} filled in from the File and the Working directory, unless the run configuration
         * has its own copy, which "Edit DAP parameters" makes, and "Reset to the debug configuration" removes. The
         * empty address and port of an attach show those of the debug adapter, which the run uses then. Switching the
         * debug mode refers to the first debug configuration of the new debug mode, without an own copy, which was
         * meant for the other one (#2559), but switching back before the run configuration is applied brings back what
         * it had in that debug mode.
         */
        REFER
    }

    /**
     * A part of the form, which the fragmented editor of a run configuration shows as a fragment of its own (#2557),
     * and which the other forms show one below the other.
     */
    public enum Part {
        /**
         * Launch or Attach, with the fields which only an attach has.
         */
        DEBUG_MODE,
        WORKING_DIRECTORY,
        FILE,
        /**
         * The drop-down of the predefined debug configurations of the debug mode, or the hint which says why there are
         * none.
         */
        DEBUG_CONFIGURATION,
        /**
         * The DAP parameters, with, in a run configuration, the line which says where they come from.
         */
        PARAMETERS
    }

    /**
     * What a run configuration had in a debug mode which the user switched away from ({@link Mode#REFER}).
     *
     * @param configurationId the id of the debug configuration of the debug mode, blank for the first one.
     * @param ownParameters   its own DAP parameters of the debug mode, as they were edited, or null if it had none.
     */
    private record DebugModeChoice(@NotNull String configurationId, @Nullable String ownParameters) {
    }

    /**
     * What the Configuration tab of a debug adapter showed in a debug mode which the user switched away from
     * ({@link Mode#EDIT}).
     *
     * @param configuration the debug configuration which was selected, or null if there was none.
     * @param parameters    the DAP parameters, as they were edited.
     */
    private record EditedDraft(@Nullable LaunchConfiguration configuration, @NotNull String parameters) {
    }

    // The section of the user guide which says where the predefined configurations of a debug adapter come from
    private static final String PREDEFINED_CONFIGURATIONS_URL =
            "https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/UserGuide.md#predefined-configurations";

    // The width of the address and of the port of an attach, which a run configuration often leaves empty, to show the
    // values of the debug adapter. Both take a reference, as $connect.host and $connect.port for Python - Debugpy, or
    // ${connect.port} with braces, whose 15 characters 16 columns show whole in any font: a column is as wide as an
    // "m", which none of them is wider than. The port is as wide as the address, so that the line of the two doesn't
    // change its width with what they show
    private static final int ATTACH_FIELD_COLUMNS = 16;

    // The number of lines of the DAP parameters which a run configuration shows at most, beyond which they scroll in
    // their field: so many fit in the Edit Configuration dialog, which opens before a run at 650 x 500, with its page
    // scrolled to them
    private static final int MAX_PARAMETERS_LINES = 15;
    // The length up to which a link under the own DAP parameters gives the name of the debug configuration and of its
    // debug adapter, whose comment above gives them whole (#2756)
    private static final int MAX_LINK_NAME_LENGTH = 40;

    // Where an attach without an address connects: the loopback addresses
    private static final String LOOPBACK_ADDRESS = "localhost";

    private final @NotNull Project project;
    private final @NotNull Mode mode;
    // The text field which TextFieldWithBrowseButton creates itself, kept for its placeholder
    private final @NotNull JBTextField workingDirectoryTextField = new ExtendableTextField(10);
    private final @NotNull DAPPathField workingDirectoryField;
    private final @NotNull DAPPathField fileField;
    private final @NotNull JRadioButton launchRadioButton =
            new JRadioButton(DAPBundle.message("dap.settings.editor.configuration.debug.mode.launch"));
    private final @NotNull JRadioButton attachRadioButton =
            new JRadioButton(DAPBundle.message("dap.settings.editor.configuration.debug.mode.attach"));
    // Attach: whether it starts the debug adapter, and the address and the port which it connects to otherwise
    private final @NotNull JBCheckBox attachStartServerCheckBox =
            new JBCheckBox(DAPBundle.message("dap.settings.editor.configuration.attach.startServer.field"));
    // The comment of the check box, under its text, which says what an attach does: shown for an attach only, as a
    // launch has no use for its three lines
    private final @NotNull JComponent attachStartServerComment = alignedWithTextOf(DescriptionPanel.create(
                    DAPBundle.message("dap.settings.editor.configuration.attach.startServer.comment")),
            attachRadioButton, attachStartServerCheckBox);
    private final @NotNull JBLabel attachAddressLabel =
            new JBLabel(DAPBundle.message("dap.settings.editor.configuration.attach.address.field"));
    private final @NotNull JBLabel attachPortLabel =
            new JBLabel(DAPBundle.message("dap.settings.editor.configuration.attach.port.field"));
    // Under the Port, as the attach port of a language server says (#2563): enabled as the Port, while an attach connects
    // to a debug adapter which runs, and disabled otherwise rather than hidden, as the fields of an attach, so that
    // nothing moves when the debug mode or the check box changes (#2558)
    private final @NotNull JBLabel attachPortHint =
            new JBLabel(DAPBundle.message("dap.settings.editor.configuration.attach.port.hint"));
    private final @NotNull JBTextField attachAddressField = new JBTextField();
    private final @NotNull JBTextField attachPortField = new JBTextField();
    private final @NotNull AttachFieldAndPreviewLabel attachAddressPreview;
    private final @NotNull AttachFieldAndPreviewLabel attachPortPreview;
    // The debug configuration of the debug mode and its DAP parameters, once, for either debug mode
    private final @NotNull ComboBox<LaunchConfiguration> combo = createLaunchCombo();
    private final @NotNull JBLabel comboLabel =
            new JBLabel(DAPBundle.message("dap.settings.editor.configuration.debugConfiguration.field"));
    // Say that the debug adapter has no predefined debug configurations of the debug mode, one for each debug mode
    private final @NotNull Map<DebugMode, JComponent> noneHints = new EnumMap<>(DebugMode.class);
    // REFER: says that the run configuration has no debug adapter, or one which isn't found
    private final @Nullable JComponent noDebugAdapterHint;
    private final @NotNull SchemaBackedJsonTextField parameters;
    // REFER: says that the DAP parameters are those of the debug configuration, with the link which copies them
    private final @Nullable JComponent referred;
    // REFER: says that they are the run configuration's own ones, with the link which removes them
    private final @Nullable JComponent ownCopy;
    // REFER: the comment and the link of the own DAP parameters, which name the debug configuration which the run
    // configuration refers to and its debug adapter: in the editor of a run configuration, "the debug configuration"
    // can be read as the configuration which is edited (#2756)
    private final @Nullable BorderLayoutPanel ownCopyComment;
    private final @Nullable HyperlinkLabel resetLink;
    // REFER: above the link which removes them, compares them with those of the debug configuration which the run
    // configuration refers to (#2736)
    private final @Nullable ActionLink compareLink;
    // The debug mode which the form shows
    private @NotNull DebugMode debugMode = DebugMode.LAUNCH;
    // EDIT: the debug configurations of the debug adapter which is edited, as they were given
    private @Nullable List<LaunchConfiguration> launchConfigurations;
    // EDIT: the debug configurations which the drop-down offers, those which were given or the default ones
    private @NotNull List<LaunchConfiguration> shownConfigurations = List.of();
    // REFER: the debug adapter which the run configuration refers to, or null if it refers to none, or to one which
    // isn't found: the default debug configurations then stand in for it, as when it runs
    private @Nullable DebugAdapterServerDefinition debugAdapter;
    // REFER: the address and the port of an attach of the debug adapter, which the run uses while the fields are empty,
    // and which their placeholders show
    private @NotNull String debugAdapterAttachAddress = "";
    private @NotNull String debugAdapterAttachPort = "";
    // REFER: whether an empty address connects to the loopback addresses rather than to the address of the debug
    // adapter, as a run configuration which an older LSP4IJ stored with a copy of its debug adapter does until it is
    // converted
    private boolean loopbackAttachAddress;
    // REFER: the id of the debug configuration of the debug mode which the run configuration refers to, blank for the
    // first one
    private @NotNull String configurationId = "";
    // REFER: whether the run configuration has its own DAP parameters, of its debug mode, which are then edited
    private boolean own;
    // REFER: what the run configuration had in a debug mode which the user switched away from since it was shown, which
    // switching back brings back, so that edited DAP parameters aren't lost before it is applied: it stores those of
    // the debug mode which it is applied in only (#2559)
    private final @NotNull Map<DebugMode, DebugModeChoice> choicesOfOtherModes = new EnumMap<>(DebugMode.class);
    // EDIT: what the Configuration tab showed in a debug mode which the user switched away from, which switching back
    // brings back while the debug configurations stay, as the forms of Launch and Attach which this one replaced each
    // kept theirs, though the settings don't keep them
    private final @NotNull Map<DebugMode, EditedDraft> draftsOfOtherModes = new EnumMap<>(DebugMode.class);
    // REFER: set while the panel changes the drop-down itself, which isn't then a choice of the user
    private boolean updating;
    // REFER: told of a change which the watcher of the run configuration editor doesn't see, as a click on a link
    private @NotNull Runnable changeListener = () -> {};
    // REFER: told when whether the run starts the debug adapter may have changed
    private final @NotNull List<Runnable> startingDebugAdapterListeners = new ArrayList<>();

    public DebugSessionPanel(@NotNull FormPanelBuilder builder, @NotNull Mode mode, @NotNull Project project) {
        this(part -> builder, mode, project);
    }

    /**
     * Creates the form of the settings of a debug session, each part in the form which the given function gives it,
     * in the order of the mode: one form for all of them, or a form for each, as the fragmented editor of a run
     * configuration has (#2557).
     *
     * @param builders the form of each part.
     * @param mode     where the panel is.
     * @param project  the project.
     */
    public DebugSessionPanel(@NotNull Function<Part, FormPanelBuilder> builders, @NotNull Mode mode,
                             @NotNull Project project) {
        this.project = project;
        this.mode = mode;
        // In a run configuration, as high as their JSON, up to so many lines, beyond which they scroll (#2618)
        parameters = mode == Mode.REFER ? new ReferredParametersField(project) : new SchemaBackedJsonTextField(project);

        // A relative working directory is relative to the project's directory
        workingDirectoryField = new DAPPathField(workingDirectoryTextField,
                FileChooserDescriptorFactory.createSingleFolderDescriptor(), project, project::getBasePath);
        // As the run, which expands IntelliJ's macros in the working directory
        workingDirectoryField.setExpandsMacros(true);
        // A file, a folder or a jar, as the deprecated FileChooserDescriptorFactory.createSingleFileDescriptor() lets
        // you choose: a program to debug can be a folder, such as a Go package
        var fileDescriptor = new FileChooserDescriptor(true, true, true, true, false, false);
        // A relative file is relative to the working directory, and without one to the project's directory
        fileField = new DAPPathField(new ExtendableTextField(10), fileDescriptor, project,
                () -> DAPRunConfigurationOptions.getFileDirectory(
                        DAPRunConfigurationOptions.expandMacros(workingDirectoryField.getText(), project),
                        project.getBasePath()));
        // The file decides where the Debug Adapter runs without a working directory
        updateWorkingDirectoryEmptyText();
        fileField.getTextField().getDocument().addDocumentListener(new DocumentAdapter() {
            @Override
            protected void textChanged(@NotNull DocumentEvent e) {
                updateWorkingDirectoryEmptyText();
                refreshReferredParameters();
            }
        });
        workingDirectoryField.getTextField().getDocument().addDocumentListener(new DocumentAdapter() {
            @Override
            protected void textChanged(@NotNull DocumentEvent e) {
                refreshReferredParameters();
            }
        });

        ButtonGroup buttonGroup = new ButtonGroup();
        buttonGroup.add(launchRadioButton);
        buttonGroup.add(attachRadioButton);

        // Each field takes the address or the port itself, or a reference to a value of the DAP parameters, whose value
        // it shows next to it: a literal value would only be repeated there (#2560). Empty, in a run configuration, it
        // takes the one of the debug adapter, which its placeholder shows. A launch has no DAP parameters of an attach
        // to resolve it in
        attachAddressPreview = new AttachFieldAndPreviewLabel(attachAddressField, field -> {
            String address = getAttachValue(field, debugAdapterAttachAddress);
            return debugMode != DebugMode.ATTACH || LaunchUtils.getParameterKey(address) == null ? ""
                    : LaunchUtils.resolveAttachAddress(address, getAttachParametersForPreview());
        });
        attachPortPreview = new AttachFieldAndPreviewLabel(attachPortField, field -> {
            String port = getAttachValue(field, debugAdapterAttachPort);
            if (debugMode != DebugMode.ATTACH || LaunchUtils.getParameterKey(port) == null) {
                return "";
            }
            int resolved = LaunchUtils.resolveAttachPort(port, getAttachParametersForPreview());
            return resolved != -1 ? String.valueOf(resolved) : "?";
        });
        attachAddressField.setToolTipText(
                DAPBundle.messageHtml("dap.settings.editor.configuration.attach.address.tooltip"));
        attachPortField.setToolTipText(DAPBundle.messageHtml("dap.settings.editor.configuration.attach.port.tooltip"));
        attachPortHint.setForeground(JBUI.CurrentTheme.ContextHelp.FOREGROUND);
        attachAddressLabel.setLabelFor(attachAddressPreview);
        attachPortLabel.setLabelFor(attachPortPreview);
        // Wide enough for the address and the port of the debug adapter, which they show in a run configuration while
        // they are empty, and of a width of their own, so that the port doesn't move as the address is typed on their
        // line, nor an empty field shrink to nothing in the settings, where the fields of an attach always show (#2558)
        attachAddressField.setColumns(ATTACH_FIELD_COLUMNS);
        attachPortField.setColumns(ATTACH_FIELD_COLUMNS);
        // An attach starts the Debug Adapter server, as a launch does, or connects to one which runs at the address and
        // port: these fields apply only then
        attachStartServerCheckBox.addItemListener(e -> updateAttachFields());

        // Labels which the fragmented editor of a run configuration can align with those of its other fragments
        // (#2557), as their own forms don't
        var workingDirectoryLabel = new JBLabel(DAPBundle.message("dap.settings.editor.configuration.cwd.field"));
        workingDirectoryLabel.setLabelFor(workingDirectoryField);
        var fileLabel = new JBLabel(DAPBundle.message("dap.settings.editor.configuration.file.field"));
        fileLabel.setLabelFor(fileField);
        if (mode == Mode.REFER) {
            // The debug mode first, as it decides what the run sends: the page of a run configuration is about one
            // debug session
            addDebugMode(builders.apply(Part.DEBUG_MODE));
            builders.apply(Part.WORKING_DIRECTORY).addLabeledComponent(workingDirectoryLabel, workingDirectoryField);
            builders.apply(Part.FILE).addLabeledComponent(fileLabel, fileField);
        } else {
            builders.apply(Part.WORKING_DIRECTORY).addLabeledComponent(workingDirectoryLabel, workingDirectoryField);
            builders.apply(Part.FILE).addLabeledComponent(fileLabel, fileField);
            addDebugMode(builders.apply(Part.DEBUG_MODE));
        }

        // The drop-down of the predefined configurations of the debug adapter for the debug mode, with its label above
        // it, which are shown only while it has some. Otherwise a hint says that the debug adapter has none for that
        // mode, with a link to how to provide them, as for a user-defined debug adapter created without a template,
        // whose drop-down was empty (#2567), or, in a run configuration, that it has no debug adapter. Its tooltip says
        // what it is (#2562): in a run configuration, what it refers to, and in the settings, what it shows
        comboLabel.setLabelFor(combo);
        String comboTooltip = DAPBundle.message(mode == Mode.REFER
                ? "dap.settings.editor.configuration.debugConfiguration.tooltip"
                : "dap.settings.editor.configuration.debugConfiguration.tooltip.settings");
        comboLabel.setToolTipText(comboTooltip);
        combo.setToolTipText(comboTooltip);
        var configurationForm = builders.apply(Part.DEBUG_CONFIGURATION);
        configurationForm.addLabeledComponent(comboLabel, combo, true);
        for (var hintMode : DebugMode.values()) {
            var hint = DescriptionPanel.create(
                    DAPBundle.message(getNoneHintKey(hintMode), PREDEFINED_CONFIGURATIONS_URL));
            noneHints.put(hintMode, hint);
            configurationForm.addComponent(hint);
        }
        noDebugAdapterHint = mode == Mode.REFER
                ? DescriptionPanel.create(DAPBundle.message("dap.settings.editor.configuration.none.noDebugAdapter"))
                : null;
        if (noDebugAdapterHint != null) {
            configurationForm.addComponent(noDebugAdapterHint);
        }
        // The configurations of a debug adapter replace the model of the drop-down
        combo.addPropertyChangeListener("model", e -> updateConfigurationChoice());
        if (mode == Mode.REFER) {
            combo.addItemListener(e -> {
                if (e.getStateChange() == ItemEvent.SELECTED && !updating
                        && e.getItem() instanceof LaunchConfiguration chosen) {
                    configurationId = chosen.getId();
                    showParameters();
                    changeListener.run();
                }
            });
        } else {
            combo.addItemListener(e -> {
                if (e.getStateChange() == ItemEvent.SELECTED && e.getItem() instanceof LaunchConfiguration selected) {
                    setParameters(selected.getContent());
                }
            });
        }

        var parametersLabel = new JBLabel(DAPBundle.message("dap.settings.editor.configuration.parameters.field"));
        parametersLabel.setLabelFor(parameters);
        var parametersForm = builders.apply(Part.PARAMETERS);
        parametersForm.addComponent(parametersLabel);
        if (mode == Mode.REFER) {
            // At the height of its text, so that what follows it stays next to it
            parametersForm.addComponent(parameters).withoutGapAbove();
            referred = createParametersSource("dap.settings.editor.configuration.parameters.referred",
                    "dap.settings.editor.configuration.parameters.edit", this::editParameters);
            compareLink = TemplateComparison.createLink(
                    DAPBundle.message("dap.settings.editor.configuration.parameters.compare"),
                    this::compareWithDebugConfiguration);
            // Shown disabled, rather than hidden as a disabled link hides itself, so that its tooltip says why there is
            // nothing to compare with
            compareLink.setAutoHideOnDisable(false);
            resetLink = new HyperlinkLabel(DAPBundle.message("dap.settings.editor.configuration.parameters.reset"));
            resetLink.addHyperlinkListener(e -> resetParameters());
            ownCopyComment = new BorderLayoutPanel();
            // The compare link first, as what to look at before resetting them
            ownCopy = createParametersSource(ownCopyComment, compareLink, resetLink);
            parametersForm.addComponent(referred);
            parametersForm.addComponent(ownCopy);
            // The watcher of the run configuration editor doesn't see the edits of the JSON of an own copy
            parameters.addDocumentListener(new DocumentListener() {
                @Override
                public void documentChanged(com.intellij.openapi.editor.event.@NotNull DocumentEvent event) {
                    if (own) {
                        changeListener.run();
                    }
                }
            });
        } else {
            // The JSON editor of the DAP parameters takes the rest of the Configuration tab of a debug adapter, and
            // scrolls itself, rather than being as high as its text and cut off at the bottom of the tab (#2561)
            parametersForm.addComponentFillVertically(parameters).withoutGapAbove();
            referred = null;
            ownCopy = null;
            ownCopyComment = null;
            resetLink = null;
            compareLink = null;
        }
        parameters.addDocumentListener(new DocumentListener() {
            @Override
            public void documentChanged(com.intellij.openapi.editor.event.@NotNull DocumentEvent event) {
                attachAddressPreview.updatePreview();
                attachPortPreview.updatePreview();
            }
        });

        // Select by default launch debugging type.
        showDebugMode(DebugMode.LAUNCH);
        // Add radio listeners: a click of the user, which the radio button has selected already
        launchRadioButton.addActionListener(event -> switchDebugMode(DebugMode.LAUNCH));
        attachRadioButton.addActionListener(event -> switchDebugMode(DebugMode.ATTACH));
    }

    /**
     * Adds the debug mode to the form: Launch, and below it Attach, with what only an attach has on lines of their own
     * below it, aligned with its text, as the address and the port are too wide to follow it on its line in a run
     * configuration. They are disabled for a launch, rather than hidden, so that they don't move when the debug mode
     * changes (#2558): only the comment of the check box, which says what an attach does, is hidden for a launch. The
     * Address and the Port are on lines of their own too ({@link #createAttachFields()}).
     */
    private void addDebugMode(@NotNull FormPanelBuilder builder) {
        var debugModeLabel = new JBLabel(DAPBundle.message("dap.settings.editor.configuration.debug.mode"));
        builder.addLabeledComponent(debugModeLabel, atPreferredWidth(launchRadioButton));
        debugModeLabel.setLabelFor(launchRadioButton);
        builder.addComponentToRightColumn(atPreferredWidth(attachRadioButton));
        builder.addComponentToRightColumn(alignedWithTextOf(atPreferredWidth(createAttachFields()), attachRadioButton));
        builder.addComponentToRightColumn(alignedWithTextOf(atPreferredWidth(attachStartServerCheckBox),
                attachRadioButton));
        // Under the text of the check box, which it is the comment of
        builder.addComponentToRightColumn(attachStartServerComment).withoutGapAbove();
    }

    /**
     * Returns the Address and the Port of an attach, each on a line of its own, their fields aligned. On one line, a
     * long address, or the long value of the DAP parameters which an address which refers to them shows next to it,
     * made the line wrap in a narrow dialog, which, as high as one line, cut the Port off, as it did the links of the
     * hint of the own values (#2618).
     */
    private @NotNull JComponent createAttachFields() {
        var fields = new JPanel(new GridBagLayout());
        var constraints = new GridBagConstraints();
        constraints.anchor = GridBagConstraints.LINE_START;
        constraints.gridy = 0;
        constraints.gridx = 0;
        fields.add(attachAddressLabel, constraints);
        constraints.gridx = 1;
        fields.add(attachAddressPreview, constraints);
        constraints.gridy = 1;
        constraints.insets = JBUI.insetsTop(UIUtil.DEFAULT_VGAP);
        constraints.gridx = 0;
        fields.add(attachPortLabel, constraints);
        constraints.gridx = 1;
        fields.add(attachPortPreview, constraints);
        // Under the field of the Port
        constraints.gridy = 2;
        constraints.insets = JBUI.emptyInsets();
        fields.add(attachPortHint, constraints);
        return fields;
    }

    /**
     * Returns the given components on one line, at their preferred width, rather than stretched to the width of the
     * form, as a radio button would be, which would then toggle at a click far to the right of its text.
     */
    private static @NotNull JComponent atPreferredWidth(@NotNull Component... components) {
        var line = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        for (var component : components) {
            line.add(component);
        }
        return line;
    }

    /**
     * Returns the given component in a panel which starts it where the text of the given buttons, nested in each other,
     * starts, as a field of a radio button is aligned with its text.
     */
    private static @NotNull JComponent alignedWithTextOf(@NotNull JComponent component,
                                                         @NotNull AbstractButton... buttons) {
        var panel = new BorderLayoutPanel();
        panel.addToCenter(component);
        // Computed as the panel is laid out, from the buttons as the look and feel draws them then
        panel.setBorder(new Border() {
            @Override
            public void paintBorder(Component c, Graphics g, int x, int y, int width, int height) {
            }

            @Override
            public Insets getBorderInsets(Component c) {
                int left = 0;
                for (var button : buttons) {
                    left += getTextOffset(button);
                }
                return new Insets(0, left, 0, 0);
            }

            @Override
            public boolean isBorderOpaque() {
                return false;
            }
        });
        return panel;
    }

    /**
     * Returns where the text of the given radio button or check box starts, after its icon, which its look and feel
     * may draw without giving it to the button.
     */
    private static int getTextOffset(@NotNull AbstractButton button) {
        Icon icon = button.getIcon();
        if (icon == null && button.getUI() instanceof BasicRadioButtonUI ui) {
            icon = ui.getDefaultIcon();
        }
        return UIUtil.getButtonTextHorizontalOffset(button, button.getPreferredSize(), icon);
    }

    private static ComboBox<LaunchConfiguration> createLaunchCombo() {
        ComboBox<LaunchConfiguration> combo = new ComboBox<>();
        combo.setRenderer(new SimpleListCellRenderer<>() {
            @Override
            public void customize(@NotNull JList<? extends LaunchConfiguration> list,
                                  @Nullable LaunchConfiguration launch,
                                  int index,
                                  boolean selected,
                                  boolean hasFocus) {
                if (launch == null) {
                    setText("");
                } else {
                    setText(launch.getName());
                }
            }
        });
        return combo;
    }

    /**
     * Returns the key of the hint of a debug adapter which has no predefined configurations for the given debug mode.
     * The settings say what a run configuration uses then, as they don't keep the DAP parameters which are edited there
     * (#2558). A run configuration shows them read only: it uses the default ones, unless Edit DAP parameters gives it
     * its own copy.
     */
    private @NotNull String getNoneHintKey(@NotNull DebugMode debugMode) {
        if (mode == Mode.REFER) {
            return debugMode == DebugMode.ATTACH
                    ? "dap.settings.editor.configuration.attach.none.runConfiguration"
                    : "dap.settings.editor.configuration.launch.none.runConfiguration";
        }
        return debugMode == DebugMode.ATTACH
                ? "dap.settings.editor.configuration.attach.none"
                : "dap.settings.editor.configuration.launch.none";
    }

    /**
     * Returns the address or the port of an attach which the given field gives: its text, and while it is empty the
     * given value of the debug adapter, in a run configuration, which the run then uses.
     */
    private static @NotNull String getAttachValue(@NotNull JBTextField field, @NotNull String debugAdapterValue) {
        return StringUtils.isBlank(field.getText()) ? debugAdapterValue : field.getText();
    }

    /**
     * Returns the parameters of the JSON of an attach, for the previews of the address and the port, and none while the
     * JSON is invalid, as while a property is typed: a reference to a parameter is then shown as unresolved ("?"), and
     * the editor of the JSON marks the error (#2420).
     */
    private @NotNull Map<String, Object> getAttachParametersForPreview() {
        try {
            var dapParameters = LaunchUtils.getDapParameters(parameters.getText(), Collections.emptyMap());
            return dapParameters != null ? dapParameters : Collections.emptyMap();
        } catch (JsonParseException e) {
            return Collections.emptyMap();
        }
    }

    /**
     * Shows the given debug configurations of the debug adapter which is edited ({@link Mode#EDIT}), and fills the DAP
     * parameters with the first one of the debug mode. A debug adapter which has attach configurations only selects the
     * Attach debug mode.
     *
     * @param launchConfigurations the debug configurations, or null to keep the shown ones.
     */
    public void refreshLaunchConfigurations(@Nullable List<LaunchConfiguration> launchConfigurations) {
        requireMode(Mode.EDIT);
        this.launchConfigurations = launchConfigurations;
        if (launchConfigurations != null) {
            shownConfigurations = launchConfigurations;
            draftsOfOtherModes.clear();
            boolean launches = launchConfigurations.stream().anyMatch(l -> l.getType() == DebugMode.LAUNCH);
            boolean attaches = launchConfigurations.stream().anyMatch(l -> l.getType() == DebugMode.ATTACH);
            // The DAP server can support only "attach", select "attach" debug mode.
            showDebugMode(attaches && !launches ? DebugMode.ATTACH : debugMode);
        }
    }

    /**
     * Shows the default debug configurations, for a debug adapter which isn't created yet ({@link Mode#EDIT}).
     */
    public void setDefaultLaunchConfigurations() {
        requireMode(Mode.EDIT);
        shownConfigurations = DEFAULT_LAUNCH_CONFIGURATIONS;
        draftsOfOtherModes.clear();
        showDebugMode(debugMode);
    }

    public @Nullable List<LaunchConfiguration> getLaunchConfigurations() {
        requireMode(Mode.EDIT);
        return launchConfigurations;
    }

    /**
     * Shows the debug configurations of the debug mode which the debug adapter which is edited has
     * ({@link Mode#EDIT}), and the DAP parameters of the first one: the settings don't keep which one is shown. In a
     * debug mode which the user switched away from, it shows the one which was selected, with the DAP parameters as
     * they were edited.
     */
    private void showEditedConfigurations() {
        var configurations = shownConfigurations.stream()
                .filter(configuration -> configuration.getType() == debugMode)
                .toArray(LaunchConfiguration[]::new);
        combo.setModel(new DefaultComboBoxModel<>(configurations));
        var draft = draftsOfOtherModes.remove(debugMode);
        if (draft == null) {
            setParameters(configurations.length > 0 ? configurations[0].getContent() : "");
            return;
        }
        if (draft.configuration() != null) {
            // Which fills the DAP parameters with its own, which the edited ones then replace
            combo.setSelectedItem(draft.configuration());
        }
        setParameters(draft.parameters());
    }

    /**
     * Sets the debug adapter which the run configuration refers to ({@link Mode#REFER}): its predefined debug
     * configurations in the drop-down, the DAP parameters of the debug configuration which the run configuration refers
     * to, and its address and port of an attach in the placeholders of the empty fields.
     *
     * @param debugAdapter the debug adapter, or null if the run configuration refers to none, or to one which isn't
     *                     found.
     */
    public void setDebugAdapter(@Nullable DebugAdapterServerDefinition debugAdapter) {
        requireMode(Mode.REFER);
        this.debugAdapter = debugAdapter;
        showPredefinedConfigurations();
        showAttachOfDebugAdapter();
    }

    /**
     * Sets whether an empty address of an attach connects to the loopback addresses ({@link Mode#REFER}), rather than
     * to the address of the debug adapter, as a run configuration which an older LSP4IJ stored with a copy of its debug
     * adapter does until it is converted: the placeholder of the empty field then shows {@code localhost}, where it
     * connects.
     *
     * @param loopbackAttachAddress true if an empty address connects to the loopback addresses.
     */
    public void setLoopbackAttachAddress(boolean loopbackAttachAddress) {
        requireMode(Mode.REFER);
        this.loopbackAttachAddress = loopbackAttachAddress;
        showAttachOfDebugAdapter();
    }

    /**
     * Shows the address and the port of an attach which the run uses while the fields are empty, those of the debug
     * adapter, in their placeholders and previews.
     */
    private void showAttachOfDebugAdapter() {
        var userDefined = debugAdapter instanceof UserDefinedDebugAdapterServerDefinition server ? server : null;
        debugAdapterAttachAddress = loopbackAttachAddress ? LOOPBACK_ADDRESS
                : userDefined != null ? Objects.requireNonNullElse(userDefined.getAttachAddress(), "") : "";
        debugAdapterAttachPort = userDefined != null ? Objects.requireNonNullElse(userDefined.getAttachPort(), "") : "";
        attachAddressField.getEmptyText().setText(debugAdapterAttachAddress);
        attachPortField.getEmptyText().setText(debugAdapterAttachPort);
        attachAddressField.repaint();
        attachPortField.repaint();
        attachAddressPreview.updatePreview();
        attachPortPreview.updatePreview();
    }

    /**
     * Selects the debug mode which the debug adapter has predefined debug configurations for, when it has them for one
     * debug mode only ({@link Mode#REFER}): Attach for one with attach configurations only, as the Configuration tab of
     * its settings selects it, and Launch for one with launch configurations only. With both, or none, the debug mode
     * stays as it is. For a debug adapter which the user chooses, not for the one of a run configuration which is
     * shown as it is stored.
     */
    public void selectDebugModeOfDebugAdapter() {
        requireMode(Mode.REFER);
        boolean launches = !getPredefinedConfigurations(debugAdapter, DebugMode.LAUNCH).isEmpty();
        boolean attaches = !getPredefinedConfigurations(debugAdapter, DebugMode.ATTACH).isEmpty();
        if (launches != attaches) {
            switchDebugMode(attaches ? DebugMode.ATTACH : DebugMode.LAUNCH);
        }
    }

    /**
     * Sets the id of the debug configuration of the debug mode which the run configuration refers to
     * ({@link Mode#REFER}): set the debug mode first.
     *
     * @param configurationId the id, or a blank one for the first debug configuration of the debug mode.
     */
    public void setConfigurationId(@Nullable String configurationId) {
        requireMode(Mode.REFER);
        this.configurationId = Objects.requireNonNullElse(configurationId, "");
        selectConfiguration();
        showParameters();
    }

    /**
     * Gives the debug configurations which the run configuration referred to in the debug modes which the user switched
     * away from since it was shown their new ids ({@link Mode#REFER}), as a write of the folder of its debug adapter, one
     * which a project shares, renamed them (#2588): switching back refers to them by their new ids, rather than to the
     * first debug configuration of the debug mode, as to one which the debug adapter no longer has.
     *
     * @param configurationIds the new id of each debug configuration, by its debug mode and its old id.
     */
    public void renameConfigurationIdsOfOtherModes(@NotNull Map<DebugMode, Map<String, String>> configurationIds) {
        requireMode(Mode.REFER);
        choicesOfOtherModes.replaceAll((otherMode, choice) -> {
            String renamed = configurationIds.getOrDefault(otherMode, Map.of()).get(choice.configurationId());
            return renamed != null ? new DebugModeChoice(renamed, choice.ownParameters()) : choice;
        });
    }

    /**
     * Returns the id of the debug configuration of the debug mode which the run configuration refers to
     * ({@link Mode#REFER}): the one which it was given, until the user chooses another one, or another debug mode.
     *
     * @return the id, or a blank one for the first debug configuration of the debug mode.
     */
    public @NotNull String getConfigurationId() {
        requireMode(Mode.REFER);
        return configurationId;
    }

    /**
     * Sets the run configuration's own DAP parameters of the debug mode ({@link Mode#REFER}), which are shown to be
     * edited: set the debug mode first. Without any, those of the debug configuration are shown read only.
     *
     * @param ownParameters the own DAP parameters, or a blank value for none.
     */
    public void setOwnParameters(@Nullable String ownParameters) {
        requireMode(Mode.REFER);
        own = StringUtils.isNotBlank(ownParameters);
        if (own) {
            setParameters(ownParameters);
        }
        showParameters();
    }

    /**
     * Returns the run configuration's own DAP parameters of the debug mode, as they are edited ({@link Mode#REFER}).
     *
     * @return the own DAP parameters, or an empty string if the run configuration has none and uses those of its debug
     * configuration.
     */
    public @NotNull String getOwnParameters() {
        requireMode(Mode.REFER);
        return own ? parameters.getText() : "";
    }

    /**
     * Returns the run configuration's own DAP parameters of the given debug mode ({@link Mode#REFER}): those which are
     * edited, in the debug mode which is shown, and otherwise those which it had in that debug mode when the user
     * switched away from it, for a switch back.
     *
     * @param debugMode the debug mode.
     * @return the own DAP parameters, or an empty string if the run configuration has none of that debug mode.
     */
    public @NotNull String getOwnParameters(@NotNull DebugMode debugMode) {
        requireMode(Mode.REFER);
        if (debugMode == this.debugMode) {
            return getOwnParameters();
        }
        var choice = choicesOfOtherModes.get(debugMode);
        return choice != null && choice.ownParameters() != null ? choice.ownParameters() : "";
    }

    /**
     * Sets the run configuration's own DAP parameters of the given debug mode ({@link Mode#REFER}): those which are
     * edited, in the debug mode which is shown, and otherwise those which a switch back to that debug mode brings.
     *
     * @param debugMode     the debug mode.
     * @param ownParameters the own DAP parameters, or a blank value for none.
     */
    public void setOwnParameters(@NotNull DebugMode debugMode, @Nullable String ownParameters) {
        requireMode(Mode.REFER);
        if (debugMode == this.debugMode) {
            setOwnParameters(ownParameters);
            return;
        }
        var choice = choicesOfOtherModes.get(debugMode);
        choicesOfOtherModes.put(debugMode, new DebugModeChoice(choice != null ? choice.configurationId() : "",
                StringUtils.isNotBlank(ownParameters) ? ownParameters : null));
    }

    /**
     * Forgets what the run configuration had in a debug mode which the user switched away from ({@link Mode#REFER}),
     * as another run configuration, or the stored one again, is shown.
     */
    public void forgetChoicesOfOtherModes() {
        requireMode(Mode.REFER);
        choicesOfOtherModes.clear();
    }

    /**
     * Forgets the debug configurations which the run configuration referred to in the debug modes which the user
     * switched away from ({@link Mode#REFER}), as the user chose another debug adapter, whose debug configurations of
     * the same ids may be others: a switch back refers to its first one. Their own DAP parameters stay, as those of the
     * debug mode which is shown do.
     */
    public void forgetConfigurationsOfOtherModes() {
        requireMode(Mode.REFER);
        choicesOfOtherModes.replaceAll((debugMode, choice) -> new DebugModeChoice("", choice.ownParameters()));
    }

    /**
     * Switches to the given debug mode as the user does ({@link Mode#REFER}): what the run configuration has in the
     * debug mode which it leaves is kept for a switch back, before what it had in the given one for the debug adapter
     * which the user chose again is set.
     *
     * @param debugMode the debug mode.
     */
    public void switchToDebugMode(@NotNull DebugMode debugMode) {
        requireMode(Mode.REFER);
        switchDebugMode(debugMode);
    }

    /**
     * Returns the field of the given part which the user edits, which the fragmented editor of a run configuration
     * focuses once the user adds the fragment of the part (#2557).
     *
     * @param part the part.
     * @return the field.
     */
    public @NotNull JComponent getField(@NotNull Part part) {
        return switch (part) {
            case DEBUG_MODE -> debugMode == DebugMode.ATTACH ? attachRadioButton : launchRadioButton;
            case WORKING_DIRECTORY -> workingDirectoryField.getTextField();
            case FILE -> fileField.getTextField();
            case DEBUG_CONFIGURATION -> combo;
            // The editor in it, which the focus goes to, rather than the panel around it
            case PARAMETERS -> parameters.getComponent();
        };
    }

    /**
     * Sets what is told of a change which the watcher of a run configuration editor doesn't see, as a click on a link,
     * or the choice of a debug configuration ({@link Mode#REFER}).
     *
     * @param changeListener the listener.
     */
    public void setChangeListener(@NotNull Runnable changeListener) {
        requireMode(Mode.REFER);
        this.changeListener = changeListener;
    }

    /**
     * Checks that the panel is in the given mode, as a method which only that mode has needs: in a run configuration,
     * the JSON shown is the one of its debug configuration, with its variables filled in, which must never be stored as
     * the DAP parameters of the debug adapter, and the settings have no debug configuration to refer to.
     */
    private void requireMode(@NotNull Mode expected) {
        if (mode != expected) {
            throw new IllegalStateException("Only in the " + expected + " mode of the panel, which is in the " + mode
                    + " mode");
        }
    }

    /**
     * Shows again the DAP parameters which a run configuration refers to ({@link Mode#REFER}), with
     * {@code ${file}} and {@code ${workspaceFolder}} filled in from the File and the Working directory, which changed.
     */
    private void refreshReferredParameters() {
        if (mode == Mode.REFER) {
            showParameters();
        }
    }

    /**
     * Returns the given DAP parameters with {@code ${file}} and {@code ${workspaceFolder}} filled in, as the run fills
     * them, from the File and the Working directory as they are edited. Without a File, {@code ${file}} stays: the run
     * then takes the file of the selected editor.
     */
    private @NotNull String fillVariables(@NotNull String dapParameters) {
        var options = new DAPRunConfigurationOptions();
        options.setFile(getFile());
        options.setWorkingDirectory(getWorkingDirectory());
        return LaunchUtils.fillVariables(dapParameters, LaunchUtils.createLaunchContext(options, project, null));
    }

    /**
     * Returns the debug configurations of the given debug mode which the given debug adapter predefines, without the
     * default ones. Without any, it returns none: the run then uses the default debug configuration of the debug mode,
     * and the hint says how to provide some (#2567).
     */
    private static @NotNull List<LaunchConfiguration> getPredefinedConfigurations(
            @Nullable DebugAdapterServerDefinition debugAdapter,
            @NotNull DebugMode debugMode) {
        if (debugAdapter == null) {
            return List.of();
        }
        List<LaunchConfiguration> configurations = debugAdapter.getFactory().getLaunchConfigurations();
        if (configurations == null) {
            return List.of();
        }
        return configurations.stream()
                .filter(configuration -> configuration.getType() == debugMode
                        && !DEFAULT_LAUNCH_CONFIGURATIONS.contains(configuration))
                .toList();
    }

    /**
     * Switches to the given debug mode, as the user does with its radio button, and as the choice of a debug adapter
     * with predefined debug configurations of one debug mode only does: in a run configuration, it refers to the first
     * debug configuration of the new debug mode, as a new run configuration does, without its own DAP parameters,
     * which were meant for the other debug mode, as a launch and an attach take different ones (#2559), but to the
     * debug configuration and with the own DAP parameters which it had in the new debug mode before the user switched
     * away from it, since it was shown. In the settings, it shows the first debug configuration of the debug adapter
     * for the new debug mode, or the one which was selected in it before the user switched away from it, with the DAP
     * parameters as they were edited.
     */
    private void switchDebugMode(@NotNull DebugMode newDebugMode) {
        if (newDebugMode == debugMode) {
            return;
        }
        if (mode == Mode.REFER) {
            // What it has in the debug mode which it leaves, as it is edited, for a switch back
            choicesOfOtherModes.put(debugMode, new DebugModeChoice(configurationId, own ? parameters.getText() : null));
            var before = choicesOfOtherModes.remove(newDebugMode);
            var first = debugAdapter != null
                    ? DAPRunConfigurationOptions.findDebugConfiguration(debugAdapter, newDebugMode, "")
                    : null;
            // The one which it had in the new debug mode while its debug adapter has it, as another one may have been
            // chosen since, and otherwise the first one: without a debug adapter, the first one of the default debug
            // configurations, which stand in for it
            configurationId = before != null && DAPRunConfigurationOptions.findDebugConfiguration(debugAdapter,
                    newDebugMode, before.configurationId()) != null
                    ? before.configurationId()
                    : first != null ? first.getId() : "";
            own = before != null && before.ownParameters() != null;
            if (own) {
                setParameters(before.ownParameters());
            }
        } else {
            // What it shows in the debug mode which it leaves, for a switch back
            draftsOfOtherModes.put(debugMode, new EditedDraft(combo.getItem(), parameters.getText()));
        }
        showDebugMode(newDebugMode);
        if (mode == Mode.REFER) {
            changeListener.run();
        }
    }

    /**
     * Shows the given debug mode: its radio button, the fields of an attach enabled for an attach only, and the debug
     * configurations of the debug mode, with the DAP parameters of the one which is selected.
     */
    private void showDebugMode(@NotNull DebugMode newDebugMode) {
        debugMode = newDebugMode;
        (newDebugMode == DebugMode.ATTACH ? attachRadioButton : launchRadioButton).setSelected(true);
        updateAttachFields();
        if (mode == Mode.REFER) {
            showPredefinedConfigurations();
        } else {
            showEditedConfigurations();
        }
        updateConfigurationChoice();
        attachAddressPreview.updatePreview();
        attachPortPreview.updatePreview();
    }

    /**
     * Shows the drop-down of the predefined debug configurations while the debug adapter has some, and otherwise the
     * hint which says why there are none: the debug adapter has none of the debug mode, or, in a run configuration,
     * there is no debug adapter, or it isn't found, which the default debug configurations then stand in for.
     */
    private void updateConfigurationChoice() {
        boolean hasConfigurations = combo.getModel().getSize() > 0;
        boolean noDebugAdapter = noDebugAdapterHint != null && debugAdapter == null;
        comboLabel.setVisible(hasConfigurations);
        combo.setVisible(hasConfigurations);
        noneHints.forEach((hintMode, hint) ->
                hint.setVisible(!hasConfigurations && !noDebugAdapter && hintMode == debugMode));
        if (noDebugAdapterHint != null) {
            noDebugAdapterHint.setVisible(!hasConfigurations && noDebugAdapter);
        }
    }

    /**
     * Creates the line under the DAP parameters which says where they come from, with the link which changes it.
     */
    private static @NotNull JComponent createParametersSource(@NotNull String commentKey,
                                                              @NotNull String linkKey,
                                                              @NotNull Runnable action) {
        var link = new HyperlinkLabel(DAPBundle.message(linkKey));
        link.addHyperlinkListener(e -> action.run());
        return createParametersSource(DescriptionPanel.create(DAPBundle.messageHtmlBody(commentKey)), link);
    }

    /**
     * Creates the line under the DAP parameters which says where they come from, the given comment, with the given
     * links below it. The links are one below the other, as those of the hint of the own values: on one row, a dialog
     * narrower than the page would wrap the second one to a row which the panel, as high as one row, cuts off (#2618).
     */
    private static @NotNull JComponent createParametersSource(@NotNull JComponent comment,
                                                              @NotNull JComponent... links) {
        var linkPanel = new JPanel(new VerticalLayout(0, SwingConstants.LEFT));
        for (var link : links) {
            linkPanel.add(link);
        }
        var source = new BorderLayoutPanel();
        source.addToTop(comment);
        source.addToBottom(linkPanel);
        return source;
    }

    private void setParameters(@Nullable String content) {
        parameters.setText(getText(content));
        parameters.setCaretPosition(0);
    }

    /**
     * Shows the predefined debug configurations of the debug adapter for the debug mode, and selects the one which the
     * run configuration refers to ({@link Mode#REFER}).
     */
    private void showPredefinedConfigurations() {
        updating = true;
        try {
            combo.setModel(new DefaultComboBoxModel<>(getPredefinedConfigurations(debugAdapter, debugMode)
                    .toArray(new LaunchConfiguration[0])));
        } finally {
            updating = false;
        }
        selectConfiguration();
        showParameters();
    }

    /**
     * Selects the debug configuration which the run configuration refers to in the drop-down, the first one for a
     * blank id, as the run takes it, and none if it isn't predefined, as a default one, or one which was removed.
     */
    private void selectConfiguration() {
        LaunchConfiguration selected = null;
        for (int i = 0; i < combo.getItemCount(); i++) {
            var configuration = combo.getItemAt(i);
            if (StringUtils.isBlank(configurationId) || configurationId.equals(configuration.getId())) {
                selected = configuration;
                break;
            }
        }
        updating = true;
        try {
            combo.setSelectedItem(selected);
        } finally {
            updating = false;
        }
    }

    /**
     * Shows the DAP parameters which the run configuration uses ({@link Mode#REFER}): its own ones to edit, else those
     * of the debug configuration which it refers to, read only, with their variables filled in as the run fills them.
     */
    private void showParameters() {
        if (mode != Mode.REFER || referred == null || ownCopy == null || compareLink == null) {
            return;
        }
        // An own copy doesn't use the debug configuration, which "Reset to the debug configuration" brings back
        combo.setEnabled(!own);
        parameters.setViewer(!own);
        referred.setVisible(!own);
        ownCopy.setVisible(own);
        showOwnCopySource(compareLink);
        TemplateComparison.setAvailable(compareLink,
                DAPBundle.message("dap.settings.editor.configuration.parameters.compare.tooltip"),
                getNothingToCompareWith());
        if (!own) {
            setParameters(fillVariables(getReferredParameters()));
        }
    }

    /**
     * Names, in the comment and the links of the own DAP parameters, the debug configuration which the run configuration
     * refers to and its debug adapter (#2756), or says "the debug configuration" when the debug adapter isn't found,
     * when the comparison is disabled, with a tooltip which says why. That is the one the copy was made from, unless
     * another debug adapter was chosen since, which keeps the copy: Compare and Reset then use the debug configuration
     * which the run configuration refers to in it, which the texts name. The links shorten a long name, which the
     * comment above them gives whole.
     */
    private void showOwnCopySource(@NotNull ActionLink compareLink) {
        if (ownCopyComment == null || resetLink == null) {
            return;
        }
        var configuration = findReferredConfiguration();
        String comment;
        if (debugAdapter != null && configuration != null) {
            String name = Objects.requireNonNullElse(configuration.getName(), "");
            String adapterName = debugAdapter.getDisplayName();
            comment = DAPBundle.messageHtmlBody("dap.settings.editor.configuration.parameters.own.named", name,
                    adapterName);
            String shortName = StringUtil.trimMiddle(name, MAX_LINK_NAME_LENGTH);
            String shortAdapterName = StringUtil.trimMiddle(adapterName, MAX_LINK_NAME_LENGTH);
            compareLink.setText(DAPBundle.message("dap.settings.editor.configuration.parameters.compare.named",
                    shortName, shortAdapterName));
            resetLink.setHyperlinkText(DAPBundle.message("dap.settings.editor.configuration.parameters.reset.named",
                    shortName, shortAdapterName));
        } else {
            comment = DAPBundle.messageHtmlBody("dap.settings.editor.configuration.parameters.own");
            compareLink.setText(DAPBundle.message("dap.settings.editor.configuration.parameters.compare"));
            resetLink.setHyperlinkText(DAPBundle.message("dap.settings.editor.configuration.parameters.reset"));
        }
        ownCopyComment.removeAll();
        ownCopyComment.addToCenter(DescriptionPanel.create(comment));
        ownCopyComment.revalidate();
        ownCopyComment.repaint();
    }

    /**
     * Returns the DAP parameters of the debug configuration which the run configuration refers to, as they are
     * written, as the run takes them (see {@link DAPRunConfigurationOptions#findDebugConfiguration}).
     */
    private @NotNull String getReferredParameters() {
        var configuration = findReferredConfiguration();
        return configuration != null ? Objects.requireNonNullElse(configuration.getContent(), "") : "";
    }

    /**
     * Returns the debug configuration which the run configuration refers to, as the run finds it: without a debug
     * adapter, the default one of the debug mode.
     */
    private @Nullable LaunchConfiguration findReferredConfiguration() {
        return DAPRunConfigurationOptions.findDebugConfiguration(debugAdapter, debugMode, configurationId);
    }

    /**
     * Returns why the own DAP parameters have no debug configuration to compare with (#2736): the run configuration
     * has no debug adapter, or one which isn't found, or its debug adapter doesn't have the debug configuration which
     * it refers to any more. A default debug configuration, which stands in for a debug adapter which has none of the
     * debug mode, is the one which they are compared with: the one which Edit DAP parameters copied, unless another
     * debug adapter was chosen since, which keeps the copy.
     *
     * @return why there is nothing to compare with, or null if there is a debug configuration.
     */
    private @Nullable @Nls String getNothingToCompareWith() {
        if (debugAdapter == null) {
            return DAPBundle.message("dap.settings.editor.configuration.parameters.compare.noDebugAdapter");
        }
        if (findReferredConfiguration() == null) {
            return DAPBundle.message("dap.settings.editor.configuration.parameters.compare.notFound", configurationId,
                    debugAdapter.getDisplayName());
        }
        return null;
    }

    /**
     * Compare with debug configuration (#2736): shows the run configuration's own DAP parameters, as they are edited,
     * against those of the debug configuration which it refers to, the one which Edit DAP parameters copied them from
     * unless another debug adapter was chosen since, which keeps the copy, in the diff viewer of the IDE, as Compare with template shows a server against its template. The debug configuration is
     * on the left, read only, as it is written, and the own DAP parameters on the right, which the diff viewer edits
     * through the document of their field: what the user takes over changes the field, which Apply of the editor
     * saves, and Cancel drops. Nothing changes by itself, as a run configuration may be shared. Own DAP parameters
     * which are those of the debug configuration are said to be so.
     */
    private void compareWithDebugConfiguration() {
        var configuration = findReferredConfiguration();
        if (!own || debugAdapter == null || configuration == null || compareLink == null) {
            // The link is hidden or disabled then
            return;
        }
        String name = configuration.getName();
        var part = TemplateComparison.Part.edited(project,
                DAPBundle.message("dap.settings.editor.configuration.parameters.field"),
                Objects.requireNonNullElse(configuration.getContent(), ""),
                parameters);
        String title = DAPBundle.message("dap.settings.editor.configuration.parameters.compare.title", name);
        String debugConfigurationTitle = DAPBundle.message(
                "dap.settings.editor.configuration.parameters.compare.debugConfiguration", name,
                debugAdapter.getDisplayName());
        String ownTitle = DAPBundle.message("dap.settings.editor.configuration.parameters.compare.own");
        List<SimpleDiffRequest> requests = part.isSame()
                ? List.of()
                : List.of(TemplateComparison.createRequest(project, title, part, debugConfigurationTitle, ownTitle));
        TemplateComparison.show(project, compareLink, requests,
                DAPBundle.message("dap.settings.editor.configuration.parameters.compare.same", name),
                DAPBundle.message("dap.settings.editor.configuration.parameters.compare.same.title"));
    }

    /**
     * Gives the run configuration its own copy of the DAP parameters of its debug configuration, as they are written,
     * to edit.
     */
    private void editParameters() {
        own = true;
        setParameters(getReferredParameters());
        showParameters();
        changeListener.run();
    }

    /**
     * Removes the run configuration's own DAP parameters: it uses those of its debug configuration again.
     */
    private void resetParameters() {
        own = false;
        showParameters();
        changeListener.run();
    }

    public String getWorkingDirectory() {
        return workingDirectoryField.getText();
    }

    public void setWorkingDirectory(String workingDirectory) {
        this.workingDirectoryField.setText(getText(workingDirectory));
    }

    /**
     * Shows in the empty working directory field where the Debug Adapter runs without one: in the directory of the
     * file, and without a file in the project's directory.
     */
    private void updateWorkingDirectoryEmptyText() {
        workingDirectoryTextField.getEmptyText().setText(DAPBundle.message(StringUtils.isBlank(fileField.getText())
                ? "dap.settings.editor.configuration.cwd.emptyText"
                : "dap.settings.editor.configuration.cwd.emptyText.file"));
        workingDirectoryTextField.repaint();
    }

    public String getFile() {
        return fileField.getText();
    }

    public void setFile(String file) {
        this.fileField.setText(getText(file));
    }

    public String getAttachAddress() {
        return attachAddressField.getText();
    }

    public void setAttachAddress(String attachAddress) {
        this.attachAddressField.setText(getText(attachAddress));
    }

    public String getAttachPort() {
        return attachPortField.getText();
    }

    public void setAttachPort(String attachPort) {
        this.attachPortField.setText(getText(attachPort));
    }

    /**
     * Returns true if an attach starts the command of the Debug Adapter server, as a launch does, instead of connecting
     * to one which runs at the attach address and port.
     *
     * @return true if an attach starts the command of the Debug Adapter server.
     */
    public boolean isAttachStartServer() {
        return attachStartServerCheckBox.isSelected();
    }

    public void setAttachStartServer(boolean attachStartServer) {
        attachStartServerCheckBox.setSelected(attachStartServer);
        updateAttachFields();
    }

    /**
     * Returns true if the run starts the debug adapter ({@link Mode#REFER}): a launch starts it, and an attach which
     * starts it, rather than connecting to one which runs.
     *
     * @return true if the run starts the debug adapter.
     */
    public boolean isStartingDebugAdapter() {
        requireMode(Mode.REFER);
        return getDebugMode() == DebugMode.LAUNCH || isAttachStartServer();
    }

    /**
     * Adds what is told when whether the run starts the debug adapter may have changed ({@link Mode#REFER}): the debug
     * mode, or whether an attach starts it, as the user or the panel itself changes them.
     *
     * @param listener the listener.
     */
    public void addStartingDebugAdapterListener(@NotNull Runnable listener) {
        requireMode(Mode.REFER);
        startingDebugAdapterListeners.add(listener);
    }

    /**
     * Enables what only an attach has for an attach only, and the attach address and port only for an attach that
     * connects to a Debug Adapter server which runs, and shows the comment of the check box for an attach only.
     */
    private void updateAttachFields() {
        boolean attach = debugMode == DebugMode.ATTACH;
        boolean connects = attach && !attachStartServerCheckBox.isSelected();
        attachStartServerCheckBox.setEnabled(attach);
        attachStartServerComment.setVisible(attach);
        for (var component : List.of(attachAddressLabel, attachAddressField, attachPortLabel, attachPortField)) {
            component.setEnabled(connects);
        }
        attachPortHint.setEnabled(connects);
        // Whether the run starts the debug adapter changes with the debug mode and with the check box, which both
        // come here
        startingDebugAdapterListeners.forEach(Runnable::run);
    }

    @NotNull
    public DebugMode getDebugMode() {
        return debugMode;
    }

    /**
     * Shows the given debug mode, as a run configuration stores it, before its debug configuration and its own DAP
     * parameters are set. In the settings, it switches as the user does: the debug mode which is shown keeps its
     * debug configuration and its DAP parameters as they are edited, and another one shows the first debug
     * configuration of the debug adapter for it, or the one which it showed before it was switched away from, as the
     * forms of Launch and Attach each kept theirs.
     *
     * @param debugMode the debug mode, or null for a launch.
     */
    public void setDebugMode(@Nullable DebugMode debugMode) {
        DebugMode newDebugMode = debugMode == DebugMode.ATTACH ? DebugMode.ATTACH : DebugMode.LAUNCH;
        if (mode == Mode.EDIT) {
            switchDebugMode(newDebugMode);
        } else {
            showDebugMode(newDebugMode);
        }
    }

    /**
     * Returns the id of the debug configuration which the drop-down shows ({@link Mode#EDIT}).
     *
     * @return the id, or an empty string if it shows none.
     */
    public @NotNull String getEditedConfigurationId() {
        requireMode(Mode.EDIT);
        LaunchConfiguration selected = (LaunchConfiguration) combo.getSelectedItem();
        return selected != null ? selected.getId() : "";
    }

    /**
     * Shows the debug configuration of the given id, of the debug mode, in the drop-down ({@link Mode#EDIT}), which
     * fills the DAP parameters with it.
     *
     * @param configurationId the id, or null to keep the shown one.
     */
    public void setEditedConfigurationId(@Nullable String configurationId) {
        requireMode(Mode.EDIT);
        if (configurationId == null) {
            return;
        }
        for (int i = 0; i < combo.getItemCount(); i++) {
            var configuration = combo.getItemAt(i);
            if (configurationId.equals(configuration.getId())) {
                combo.setSelectedItem(configuration);
                return;
            }
        }
    }

    /**
     * Returns the DAP parameters which are shown ({@link Mode#EDIT}).
     *
     * @return the DAP parameters, as they are edited.
     */
    public @NotNull String getEditedParameters() {
        requireMode(Mode.EDIT);
        return parameters.getText();
    }

    /**
     * Shows the given DAP parameters ({@link Mode#EDIT}).
     *
     * @param dapParameters the DAP parameters, or null for none.
     */
    public void setEditedParameters(@Nullable String dapParameters) {
        requireMode(Mode.EDIT);
        setParameters(dapParameters);
    }

    private static @NotNull String getText(@Nullable String text) {
        return text != null ? text : "";
    }

    /**
     * The DAP parameters of a run configuration ({@link Mode#REFER}): as high as their JSON, up to
     * {@link #MAX_PARAMETERS_LINES} lines, and otherwise the editor scrolls itself, with a scroll bar, so that its
     * caret stays in sight (#2618). The page of a run configuration, which the dialog scrolls, doesn't follow the caret
     * of an editor on it, and a scroll pane around the editor would break its keyboard navigation (#655). Its minimum
     * height is its preferred height, so that a layout which falls back to the minimum sizes doesn't cut it to a few
     * lines.
     */
    private static final class ReferredParametersField extends SchemaBackedJsonTextField {

        private ReferredParametersField(@NotNull Project project) {
            super(project);
            // The text field of the platform shows none: one shows while the JSON is higher than the field
            addSettingsProvider(editor -> editor.getScrollPane()
                    .setVerticalScrollBarPolicy(ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED));
        }

        @Override
        public Dimension getPreferredSize() {
            Dimension size = super.getPreferredSize();
            var editor = getEditor();
            if (editor != null) {
                // What the field has around the text of its editor, with so many lines of it at most
                int around = size.height - editor.getContentComponent().getPreferredSize().height;
                size.height = Math.min(size.height, around + MAX_PARAMETERS_LINES * editor.getLineHeight());
            }
            return size;
        }

        @Override
        public Dimension getMinimumSize() {
            Dimension size = super.getMinimumSize();
            size.height = Math.max(size.height, getPreferredSize().height);
            return size;
        }
    }
}
