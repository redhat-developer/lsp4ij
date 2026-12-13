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
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.fileChooser.FileChooserDescriptor;
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.TextFieldWithBrowseButton;
import com.intellij.ui.DocumentAdapter;
import com.intellij.ui.HyperlinkLabel;
import com.intellij.ui.SimpleListCellRenderer;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBTextField;
import com.intellij.ui.components.fields.ExtendableTextField;
import com.intellij.util.ui.FormBuilder;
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
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.ButtonGroup;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.ScrollPaneConstants;
import javax.swing.event.DocumentEvent;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Insets;
import java.awt.event.ItemEvent;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

import static com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory.DEFAULT_ATTACH_CONFIGURATION_ARRAY;
import static com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory.DEFAULT_LAUNCH_CONFIGURATIONS;
import static com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory.DEFAULT_LAUNCH_CONFIGURATION_ARRAY;

/**
 * The settings of a debug session: its working directory and its file, its debug mode, and the parameters of a launch
 * and of an attach, in cards which the debug mode switches. A card has the drop-down of the predefined debug
 * configurations of the debug adapter for its debug mode, or a hint that it has none (#2567), and the DAP parameters
 * (JSON). The card of an attach has whether it starts the debug adapter, and the address and the port which it connects
 * to otherwise.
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
         * configuration chosen in a drop-down fills the DAP parameters, which are edited as they are.
         */
        EDIT,
        /**
         * The editor of a run configuration, which refers to a debug configuration of its debug adapter (#2556): the
         * DAP parameters of that debug configuration are shown read only, with {@code ${file}} and
         * {@code ${workspaceFolder}} filled in from the File and the Working directory, unless the run configuration has
         * its own copy, which "Edit DAP parameters" makes, and "Reset to the debug configuration" removes. The empty
         * address and port of an attach show those of the debug adapter, which the run uses then.
         */
        REFER
    }

    // The section of the user guide which says where the predefined configurations of a debug adapter come from
    private static final String PREDEFINED_CONFIGURATIONS_URL =
            "https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/UserGuide.md#predefined-configurations";

    // The width of the address and of the port of an attach in a run configuration, where they are often empty, and show
    // the values of the debug adapter. Both take a reference, as $connect.host and $connect.port for Python - Debugpy,
    // or ${connect.port} with braces, whose 15 characters 16 columns show whole in any font: a column is as wide as an
    // "m", which none of them is wider than. The port is as wide as the address, so its row, with its shorter preview,
    // doesn't widen the page
    private static final int ATTACH_FIELD_COLUMNS = 16;

    // The number of lines of the DAP parameters which a run configuration shows at most, beyond which they scroll in
    // their field: so many fit in the Edit Configuration dialog, which opens before a run at 650 x 500, with its page
    // scrolled to them
    private static final int MAX_PARAMETERS_LINES = 15;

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
    // The parameters of the Launch and of the Attach mode, as cards which the Debug Mode radio buttons switch: no tab
    // headers, which would show a mode other than the selected one
    private final @NotNull CardLayout parametersCardLayout;
    private final @NotNull JPanel parametersCards;
    private final @NotNull ParametersCard launch;
    private final @NotNull ParametersCard attach;
    // for attach
    private final @NotNull JBCheckBox attachStartServerCheckBox =
            new JBCheckBox(DAPBundle.message("dap.settings.editor.configuration.attach.startServer.field"));
    private final @NotNull JBTextField attachAddressField = new JBTextField();
    private final @NotNull JBTextField attachPortField = new JBTextField();
    private final @NotNull AttachFieldAndPreviewLabel attachAddressPreview;
    private final @NotNull AttachFieldAndPreviewLabel attachPortPreview;
    // EDIT: the debug configurations of the debug adapter which is edited
    private @Nullable List<LaunchConfiguration> launchConfigurations;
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
    // REFER: set while the panel changes a drop-down itself, which isn't then a choice of the user
    private boolean updating;
    // REFER: told of a change which the watcher of the run configuration editor doesn't see, as a click on a link
    private @NotNull Runnable changeListener = () -> {};

    public DebugSessionPanel(@NotNull FormBuilder builder, @NotNull Mode mode, @NotNull Project project) {
        this.project = project;
        this.mode = mode;
        // As high as the shown card, rather than as the highest one: in a run configuration, what follows the cards
        // follows the shown one, and the Configuration tab of a debug adapter scrolls only when the shown one doesn't
        // fit (#2561)
        parametersCardLayout = new ShownCardLayout();
        parametersCards = new JPanel(parametersCardLayout);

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
        JPanel radioPanel = new JPanel(new FlowLayout(FlowLayout.LEFT));
        radioPanel.add(launchRadioButton);
        radioPanel.add(attachRadioButton);

        // Launch / Attach DAP parameters
        launch = createLaunchCard();
        // Each field takes the address or the port itself, or a reference to a value of the DAP parameters, whose value
        // it shows next to it: a literal value would only be repeated there (#2560). Empty, in a run configuration, it
        // takes the one of the debug adapter, which its placeholder shows
        attachAddressPreview = new AttachFieldAndPreviewLabel(attachAddressField, field -> {
            String address = getAttachValue(field, debugAdapterAttachAddress);
            return LaunchUtils.getParameterKey(address) == null ? ""
                    : LaunchUtils.resolveAttachAddress(address, getAttachParametersForPreview());
        });
        attachPortPreview = new AttachFieldAndPreviewLabel(attachPortField, field -> {
            String port = getAttachValue(field, debugAdapterAttachPort);
            if (LaunchUtils.getParameterKey(port) == null) {
                return "";
            }
            int resolved = LaunchUtils.resolveAttachPort(port, getAttachParametersForPreview());
            return resolved != -1 ? String.valueOf(resolved) : "?";
        });
        attach = createAttachCard();

        String debugModeLabel = DAPBundle.message("dap.settings.editor.configuration.debug.mode");
        String workingDirectoryLabel = DAPBundle.message("dap.settings.editor.configuration.cwd.field");
        String fileLabel = DAPBundle.message("dap.settings.editor.configuration.file.field");
        if (mode == Mode.REFER) {
            // The debug mode first, as it decides what the run sends: the page of a run configuration is about one
            // debug session
            builder.addLabeledComponent(debugModeLabel, radioPanel);
            builder.addLabeledComponent(workingDirectoryLabel, workingDirectoryField);
            builder.addLabeledComponent(fileLabel, fileField);
            // At the height of its content, so that what follows the cards stays next to them
            builder.addComponent(parametersCards);
        } else {
            builder.addLabeledComponent(workingDirectoryLabel, workingDirectoryField);
            builder.addLabeledComponent(fileLabel, fileField);
            builder.addLabeledComponent(debugModeLabel, radioPanel);
            builder.addComponentFillVertically(parametersCards, 0);
        }

        // Select by default launch debugging type.
        selectLaunchDebugMode();
        // Add radio listeners.
        launchRadioButton.addActionListener(event -> selectLaunchDebugMode());
        attachRadioButton.addActionListener(event -> selectAttachDebugMode());
    }

    private static ComboBox<LaunchConfiguration> createLaunchCombo() {
        ComboBox<LaunchConfiguration> combo = new ComboBox<>();
        combo.setRenderer(new SimpleListCellRenderer<>() {
            @Override
            public void customize(@NotNull JList list,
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

    @NotNull
    private FormBuilder addCard(@NotNull JPanel cards, @NotNull DebugMode debugMode) {
        // In a run configuration, the rows of a card keep their heights in a dialog which is narrower than the page, as
        // those of the page do (#2618)
        FormBuilder builder = mode == Mode.REFER
                ? PreferredHeightGridBagLayout.createFormBuilder()
                : FormBuilder.createFormBuilder();
        var cardPanel = new BorderLayoutPanel();
        if (mode == Mode.REFER) {
            cardPanel.addToTop(builder.getPanel());
        } else {
            // The JSON editor of the DAP parameters takes the rest of the Configuration tab of a debug adapter, and
            // scrolls itself, rather than being as high as its text and cut off at the bottom of the tab (#2561)
            cardPanel.addToCenter(builder.getPanel());
        }
        cards.add(cardPanel, debugMode.name());
        return builder;
    }

    private @NotNull ParametersCard createLaunchCard() {
        FormBuilder launchCard = addCard(parametersCards, DebugMode.LAUNCH);
        return new ParametersCard(DebugMode.LAUNCH, launchCard,
                DAPBundle.message("dap.settings.editor.configuration.launch.use"),
                DAPBundle.message(getNoneHintKey(DebugMode.LAUNCH), PREDEFINED_CONFIGURATIONS_URL),
                DAPBundle.message("dap.settings.editor.configuration.launch.parameters.field"));
    }

    private @NotNull ParametersCard createAttachCard() {
        FormBuilder attachCard = addCard(parametersCards, DebugMode.ATTACH);

        // An attach starts the Debug Adapter server, as a launch does, or connects to one which runs at the address and
        // port: these fields apply only then
        attachStartServerCheckBox.addItemListener(e -> updateAttachFields());
        attachCard.addComponent(attachStartServerCheckBox);
        attachCard.addComponent(DescriptionPanel.create(
                DAPBundle.message("dap.settings.editor.configuration.attach.startServer.comment")));

        attachAddressField.setToolTipText(DAPBundle.message("dap.settings.editor.configuration.attach.address.tooltip"));
        attachCard.addLabeledComponent(DAPBundle.message("dap.settings.editor.configuration.attach.address.field"),
                attachAddressPreview);
        attachPortField.setToolTipText(DAPBundle.message("dap.settings.editor.configuration.attach.port.tooltip"));
        attachCard.addLabeledComponent(DAPBundle.message("dap.settings.editor.configuration.attach.port.field"),
                attachPortPreview);
        if (mode == Mode.REFER) {
            // Wide enough for the address and the port of the debug adapter, which they show while they are empty. In
            // the settings, each field is as wide as its text
            attachAddressField.setColumns(ATTACH_FIELD_COLUMNS);
            attachPortField.setColumns(ATTACH_FIELD_COLUMNS);
        }

        var card = new ParametersCard(DebugMode.ATTACH, attachCard,
                DAPBundle.message("dap.settings.editor.configuration.attach.use"),
                DAPBundle.message(getNoneHintKey(DebugMode.ATTACH), PREDEFINED_CONFIGURATIONS_URL),
                DAPBundle.message("dap.settings.editor.configuration.attach.parameters.field"));
        card.parameters.addDocumentListener(new DocumentListener() {
            @Override
            public void documentChanged(com.intellij.openapi.editor.event.@NotNull DocumentEvent event) {
                attachAddressPreview.updatePreview();
                attachPortPreview.updatePreview();
            }
        });
        return card;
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
     * Returns the parameters of the JSON of the Attach card, for the previews of the address and the port, and none
     * while the JSON is invalid, as while a property is typed: a reference to a parameter is then shown as unresolved
     * ("?"), and the editor of the JSON marks the error (#2420).
     */
    private @NotNull Map<String, Object> getAttachParametersForPreview() {
        try {
            var parameters = LaunchUtils.getDapParameters(attach.parameters.getText(), Collections.emptyMap());
            return parameters != null ? parameters : Collections.emptyMap();
        } catch (JsonParseException e) {
            return Collections.emptyMap();
        }
    }

    /**
     * Shows the given debug configurations of the debug adapter which is edited ({@link Mode#EDIT}), and fills the DAP
     * parameters with the first one of each debug mode.
     *
     * @param launchConfigurations the debug configurations, or null to keep the shown ones.
     */
    public void refreshLaunchConfigurations(@Nullable List<LaunchConfiguration> launchConfigurations) {
        requireMode(Mode.EDIT);
        this.launchConfigurations = launchConfigurations;
        if (launchConfigurations != null) {
            List<LaunchConfiguration> launches = launchConfigurations
                    .stream()
                    .filter(l -> l.getType() == DebugMode.LAUNCH)
                    .toList();
            launch.combo.setModel(new DefaultComboBoxModel<>(launches.toArray(new LaunchConfiguration[0])));
            if (!launches.isEmpty()) {
                setLaunchConfiguration(launches.get(0).getContent());
            }
            List<LaunchConfiguration> attaches = launchConfigurations
                    .stream()
                    .filter(l -> l.getType() == DebugMode.ATTACH)
                    .toList();
            attach.combo.setModel(new DefaultComboBoxModel<>(attaches.toArray(new LaunchConfiguration[0])));
            if (!attaches.isEmpty()) {
                setAttachConfiguration(attaches.get(0).getContent());
                if (launches.isEmpty()) {
                    // The DAP server can support only "attach", select "attach" debug mode.
                    selectAttachDebugMode();
                }
            }
        }
    }

    /**
     * Shows the default debug configurations, for a debug adapter which isn't created yet ({@link Mode#EDIT}).
     */
    public void setDefaultLaunchConfigurations() {
        requireMode(Mode.EDIT);
        launch.combo.setModel(new DefaultComboBoxModel<>(DEFAULT_LAUNCH_CONFIGURATION_ARRAY));
        setLaunchConfiguration(DEFAULT_LAUNCH_CONFIGURATION_ARRAY[0].getContent());
        attach.combo.setModel(new DefaultComboBoxModel<>(DEFAULT_ATTACH_CONFIGURATION_ARRAY));
        setAttachConfiguration(DEFAULT_ATTACH_CONFIGURATION_ARRAY[0].getContent());
    }

    public @Nullable List<LaunchConfiguration> getLaunchConfigurations() {
        requireMode(Mode.EDIT);
        return launchConfigurations;
    }

    /**
     * Sets the debug adapter which the run configuration refers to ({@link Mode#REFER}): its predefined debug
     * configurations in the drop-downs, the DAP parameters of the debug configurations which the run configuration
     * refers to, and its address and port of an attach in the placeholders of the empty fields.
     *
     * @param debugAdapter the debug adapter, or null if the run configuration refers to none, or to one which isn't
     *                     found.
     */
    public void setDebugAdapter(@Nullable DebugAdapterServerDefinition debugAdapter) {
        requireMode(Mode.REFER);
        this.debugAdapter = debugAdapter;
        launch.showPredefinedConfigurations();
        attach.showPredefinedConfigurations();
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
            setDebugMode(attaches ? DebugMode.ATTACH : DebugMode.LAUNCH);
        }
    }

    /**
     * Sets the id of the debug configuration of the given debug mode which the run configuration refers to
     * ({@link Mode#REFER}).
     *
     * @param debugMode       the debug mode.
     * @param configurationId the id, or a blank one for the first debug configuration of the debug mode.
     */
    public void setConfigurationId(@NotNull DebugMode debugMode, @Nullable String configurationId) {
        requireMode(Mode.REFER);
        var card = getCard(debugMode);
        card.configurationId = Objects.requireNonNullElse(configurationId, "");
        card.selectConfiguration();
        card.showParameters();
    }

    /**
     * Returns the id of the debug configuration of the given debug mode which the run configuration refers to
     * ({@link Mode#REFER}): the one which it was given, until the user chooses another one.
     *
     * @param debugMode the debug mode.
     * @return the id, or a blank one for the first debug configuration of the debug mode.
     */
    public @NotNull String getConfigurationId(@NotNull DebugMode debugMode) {
        requireMode(Mode.REFER);
        return getCard(debugMode).configurationId;
    }

    /**
     * Sets the run configuration's own DAP parameters of the given debug mode ({@link Mode#REFER}), which are shown to
     * be edited. Without any, those of the debug configuration are shown read only.
     *
     * @param debugMode     the debug mode.
     * @param ownParameters the own DAP parameters, or a blank value for none.
     */
    public void setOwnParameters(@NotNull DebugMode debugMode, @Nullable String ownParameters) {
        requireMode(Mode.REFER);
        var card = getCard(debugMode);
        card.own = StringUtils.isNotBlank(ownParameters);
        if (card.own) {
            card.setParameters(ownParameters);
        }
        card.showParameters();
    }

    /**
     * Returns the run configuration's own DAP parameters of the given debug mode, as they are edited
     * ({@link Mode#REFER}).
     *
     * @param debugMode the debug mode.
     * @return the own DAP parameters, or an empty string if the run configuration has none and uses those of its debug
     * configuration.
     */
    public @NotNull String getOwnParameters(@NotNull DebugMode debugMode) {
        requireMode(Mode.REFER);
        var card = getCard(debugMode);
        return card.own ? card.parameters.getText() : "";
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

    private @NotNull ParametersCard getCard(@NotNull DebugMode debugMode) {
        return debugMode == DebugMode.ATTACH ? attach : launch;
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
            launch.showParameters();
            attach.showParameters();
        }
    }

    /**
     * Returns the given DAP parameters with {@code ${file}} and {@code ${workspaceFolder}} filled in, as the run fills
     * them, from the File and the Working directory as they are edited. Without a File, {@code ${file}} stays: the run
     * then takes the file of the selected editor.
     */
    private @NotNull String fillVariables(@NotNull String parameters) {
        var options = new DAPRunConfigurationOptions();
        options.setFile(getFile());
        options.setWorkingDirectory(getWorkingDirectory());
        return LaunchUtils.fillVariables(parameters, LaunchUtils.createLaunchContext(options, project, null));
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

    private void selectAttachDebugMode() {
        attachRadioButton.setSelected(true);
        showCard(DebugMode.ATTACH);
    }

    private void selectLaunchDebugMode() {
        launchRadioButton.setSelected(true);
        showCard(DebugMode.LAUNCH);
    }

    private void showCard(@NotNull DebugMode debugMode) {
        parametersCardLayout.show(parametersCards, debugMode.name());
        // The height of the cards follows the shown one
        parametersCards.revalidate();
        parametersCards.repaint();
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
        // The debug mode is Attach while its radio button is selected: Launch is deselected before Attach is selected,
        // when the debug mode isn't Attach yet
        attachRadioButton.addItemListener(e -> listener.run());
        attachStartServerCheckBox.addItemListener(e -> listener.run());
    }

    /**
     * Enables the attach address and port only for an attach that connects to a Debug Adapter server which runs.
     */
    private void updateAttachFields() {
        boolean connects = !attachStartServerCheckBox.isSelected();
        attachAddressField.setEnabled(connects);
        attachPortField.setEnabled(connects);
    }

    @NotNull
    public DebugMode getDebugMode() {
        return attachRadioButton.isSelected() ? DebugMode.ATTACH : DebugMode.LAUNCH;
    }

    public void setDebugMode(@Nullable DebugMode debugMode) {
        boolean attachType = debugMode != null && debugMode == DebugMode.ATTACH;
        if (attachType) {
            selectAttachDebugMode();
        } else {
            selectLaunchDebugMode();
        }
    }

    public String getLaunchConfigurationId() {
        requireMode(Mode.EDIT);
        return getSelectedConfigurationId(launch.combo);
    }

    public void setLaunchConfigurationId(@Nullable String launchConfigurationId) {
        requireMode(Mode.EDIT);
        selectLaunchConfigurationById(launchConfigurationId, launch.combo);
    }

    public String getLaunchConfiguration() {
        requireMode(Mode.EDIT);
        return launch.parameters.getText();
    }

    public void setLaunchConfiguration(@Nullable String launchConfiguration) {
        requireMode(Mode.EDIT);
        launch.setParameters(launchConfiguration);
    }

    public String getAttachConfigurationId() {
        requireMode(Mode.EDIT);
        return getSelectedConfigurationId(attach.combo);
    }

    public void setAttachConfigurationId(@Nullable String attachConfigurationId) {
        requireMode(Mode.EDIT);
        selectLaunchConfigurationById(attachConfigurationId, attach.combo);
    }

    public String getAttachConfiguration() {
        requireMode(Mode.EDIT);
        return attach.parameters.getText();
    }

    public void setAttachConfiguration(@Nullable String attachConfiguration) {
        requireMode(Mode.EDIT);
        attach.setParameters(attachConfiguration);
    }

    private static @NotNull String getSelectedConfigurationId(@NotNull ComboBox<LaunchConfiguration> combo) {
        LaunchConfiguration selected = (LaunchConfiguration) combo.getSelectedItem();
        if (selected != null) {
            return selected.getId();
        }
        return "";
    }

    private void selectLaunchConfigurationById(@Nullable String configurationId,
                                               @NotNull ComboBox<LaunchConfiguration> combo) {
        if (configurationId == null || launchConfigurations == null || launchConfigurations.isEmpty()) {
            return;
        }
        var existingConfiguration = launchConfigurations
                .stream()
                .filter(l -> l.getId().equals(configurationId))
                .findFirst();
        if (existingConfiguration.isPresent()) {
            combo.setSelectedItem(existingConfiguration.get());
        }
    }

    private static @NotNull String getText(@Nullable String text) {
        return text != null ? text : "";
    }

    /**
     * The layout of the cards, as high as the shown card, rather than as the highest one, the attach card: in a run
     * configuration, so that the trace follows the card of a launch too, without a gap, and in the Configuration tab of
     * a debug adapter, so that the tab scrolls only when the card of the debug mode doesn't fit in it (#2561). It is as
     * wide as the widest one, so that the page doesn't change its width when the debug mode changes.
     */
    private static final class ShownCardLayout extends CardLayout {

        @Override
        public Dimension preferredLayoutSize(Container parent) {
            return withShownCardHeight(parent, super.preferredLayoutSize(parent), Component::getPreferredSize);
        }

        @Override
        public Dimension minimumLayoutSize(Container parent) {
            return withShownCardHeight(parent, super.minimumLayoutSize(parent), Component::getMinimumSize);
        }

        private static @NotNull Dimension withShownCardHeight(@NotNull Container parent,
                                                              @NotNull Dimension allCards,
                                                              @NotNull Function<Component, Dimension> size) {
            synchronized (parent.getTreeLock()) {
                for (Component card : parent.getComponents()) {
                    if (card.isVisible()) {
                        Insets insets = parent.getInsets();
                        return new Dimension(allCards.width, size.apply(card).height + insets.top + insets.bottom);
                    }
                }
                return allCards;
            }
        }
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

    /**
     * The card of the parameters of one debug mode: the drop-down of the predefined debug configurations, and the DAP
     * parameters, with, in a run configuration, what they come from and the link which changes it.
     */
    private final class ParametersCard {

        private final @NotNull DebugMode debugMode;
        private final @NotNull ComboBox<LaunchConfiguration> combo = createLaunchCombo();
        private final @NotNull JBLabel comboLabel;
        // Says that the debug adapter has no predefined debug configurations of the debug mode
        private final @NotNull JComponent noneHint;
        // REFER: says that the run configuration has no debug adapter, or one which isn't found
        private final @Nullable JComponent noDebugAdapterHint;
        private final @NotNull SchemaBackedJsonTextField parameters = mode == Mode.REFER
                ? new ReferredParametersField(project)
                : new SchemaBackedJsonTextField(project);
        // REFER: says that the DAP parameters are those of the debug configuration, with the link which copies them
        private final @Nullable JComponent referred;
        // REFER: says that they are the run configuration's own ones, with the link which removes them
        private final @Nullable JComponent ownCopy;
        // REFER: the id of the debug configuration which the run configuration refers to, blank for the first one
        private @NotNull String configurationId = "";
        // REFER: whether the run configuration has its own DAP parameters, which are then edited
        private boolean own;

        private ParametersCard(@NotNull DebugMode debugMode,
                               @NotNull FormBuilder card,
                               @NotNull String useLabel,
                               @NotNull String noneHint,
                               @NotNull String parametersLabel) {
            this.debugMode = debugMode;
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
                    LaunchConfiguration selected = (LaunchConfiguration) e.getItem();
                    setParameters(selected.getContent());
                });
            }
            // The drop-down of the predefined configurations of the debug adapter for the debug mode, with its label
            // above it, which are shown only while it has some. Otherwise a hint says that the debug adapter has none for
            // that mode, with a link to how to provide them, as for a user-defined debug adapter created without a
            // template, whose drop-down was empty (#2567), or, in a run configuration, that it has no debug adapter
            comboLabel = new JBLabel(useLabel);
            comboLabel.setLabelFor(combo);
            card.addLabeledComponent(comboLabel, combo, true);
            this.noneHint = DescriptionPanel.create(noneHint);
            card.addComponent(this.noneHint);
            noDebugAdapterHint = mode == Mode.REFER
                    ? DescriptionPanel.create(DAPBundle.message("dap.settings.editor.configuration.none.noDebugAdapter"))
                    : null;
            if (noDebugAdapterHint != null) {
                card.addComponent(noDebugAdapterHint);
            }
            // The configurations of a debug adapter replace the model of the drop-down
            combo.addPropertyChangeListener("model", e -> updateConfigurationChoice());
            updateConfigurationChoice();
            card.addLabeledComponentFillVertically(parametersLabel, parameters);
            if (mode == Mode.REFER) {
                referred = createParametersSource("dap.settings.editor.configuration.parameters.referred",
                        "dap.settings.editor.configuration.parameters.edit", this::editParameters);
                ownCopy = createParametersSource("dap.settings.editor.configuration.parameters.own",
                        "dap.settings.editor.configuration.parameters.reset", this::resetParameters);
                card.addComponent(referred);
                card.addComponent(ownCopy);
                // The watcher of the run configuration editor doesn't see the edits of the JSON of an own copy
                parameters.addDocumentListener(new DocumentListener() {
                    @Override
                    public void documentChanged(com.intellij.openapi.editor.event.@NotNull DocumentEvent event) {
                        if (own) {
                            changeListener.run();
                        }
                    }
                });
                showParameters();
            } else {
                referred = null;
                ownCopy = null;
            }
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
            noneHint.setVisible(!hasConfigurations && !noDebugAdapter);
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
            var linkPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            linkPanel.add(link);
            var source = new BorderLayoutPanel();
            source.addToTop(DescriptionPanel.create(DAPBundle.message(commentKey)));
            source.addToBottom(linkPanel);
            return source;
        }

        private void setParameters(@Nullable String content) {
            parameters.setText(getText(content));
            parameters.setCaretPosition(0);
        }

        /**
         * Shows the predefined debug configurations of the debug adapter, and selects the one which the run
         * configuration refers to.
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
         * Shows the DAP parameters which the run configuration uses: its own ones to edit, else those of the debug
         * configuration which it refers to, read only, with their variables filled in as the run fills them.
         */
        private void showParameters() {
            if (mode != Mode.REFER || referred == null || ownCopy == null) {
                return;
            }
            // An own copy doesn't use the debug configuration, which "Reset to the debug configuration" brings back
            combo.setEnabled(!own);
            parameters.setViewer(!own);
            referred.setVisible(!own);
            ownCopy.setVisible(own);
            if (!own) {
                setParameters(fillVariables(getReferredParameters()));
            }
        }

        /**
         * Returns the DAP parameters of the debug configuration which the run configuration refers to, as they are
         * written, as the run takes them (see {@link DAPRunConfigurationOptions#findDebugConfiguration}).
         */
        private @NotNull String getReferredParameters() {
            var configuration =
                    DAPRunConfigurationOptions.findDebugConfiguration(debugAdapter, debugMode, configurationId);
            return configuration != null ? Objects.requireNonNullElse(configuration.getContent(), "") : "";
        }

        /**
         * Gives the run configuration its own copy of the DAP parameters of its debug configuration, as they are
         * written, to edit.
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
    }
}
