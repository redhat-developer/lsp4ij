/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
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
import com.intellij.execution.configuration.EnvironmentVariablesComponent;
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.fileChooser.FileChooserDescriptor;
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.TextFieldWithBrowseButton;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.ui.DocumentAdapter;
import com.intellij.ui.HyperlinkLabel;
import com.intellij.ui.SimpleListCellRenderer;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTabbedPane;
import com.intellij.ui.components.JBTextField;
import com.intellij.ui.components.fields.ExtendableTextField;
import com.intellij.ui.scale.JBUIScale;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.ui.components.BorderLayoutPanel;
import com.redhat.devtools.lsp4ij.settings.ui.DescriptionPanel;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.dap.*;
import com.redhat.devtools.lsp4ij.dap.client.LaunchUtils;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPServerMappingsPanel;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.installation.CommandLineUpdater;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import com.redhat.devtools.lsp4ij.settings.ui.CommandLineWidget;
import com.redhat.devtools.lsp4ij.settings.ui.InstallerPanel;
import com.redhat.devtools.lsp4ij.settings.ui.SchemaBackedJsonTextField;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory.DEFAULT_ATTACH_CONFIGURATION_ARRAY;
import static com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory.DEFAULT_LAUNCH_CONFIGURATION_ARRAY;
import static com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils.resolveCommandLine;

/**
 * UI panel to define a Debug Adapter Server.
 */
public class DebugAdapterServerPanel implements Disposable {

    // The section of the user guide which says where the predefined configurations of a debug adapter come from
    private static final String PREDEFINED_CONFIGURATIONS_URL =
            "https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/UserGuide.md#predefined-configurations";

    private static final int COMMAND_LENGTH_MAX = 140;

    private final Project project;
    private DebugAdapterServerDefinition currentServer;
    private boolean initialized;
    private JBTabbedPane mainTabbedPane;
    private List<LaunchConfiguration> launchConfigurations;
    private AttachFieldAndPreviewLabel attachPortPreview;
    private AttachFieldAndPreviewLabel attachAddressPreview;
    private InstallerPanel installerPanel;
    // Server settings
    private ComboBox<DebugAdapterServerDefinition> debugAdapterServerCombo;
    private JBTextField serverNameField;
    private @Nullable String serverUrl;
    private HyperlinkLabel serverUrlHyperlink;
    // Server / Launch settings
    private @Nullable EnvironmentVariablesComponent environmentVariables;
    private CommandLineWidget commandLine;
    private DAPDebugServerWaitStrategyPanel debugServerWaitStrategyPanel;
    // Server trace
    private ComboBox<ServerTrace> serverTraceComboBox;
    // Mappings settings
    private DAPServerMappingsPanel mappingsPanel;
    // Configuration settings
    // The parameters of the Launch and of the Attach mode, as cards which the Debug Mode radio buttons switch: no tab
    // headers, which would show a mode other than the selected one
    private JPanel parametersCards;
    private CardLayout parametersCardLayout;
    private JRadioButton launchRadioButton;
    private JRadioButton attachRadioButton;
    // for launch
    private TextFieldWithBrowseButton workingDirectoryField;
    private JBTextField workingDirectoryTextField;
    private TextFieldWithBrowseButton fileField;
    private ComboBox<LaunchConfiguration> launchCombo;
    private SchemaBackedJsonTextField launchConfigurationField;
    // for attach
    private JBCheckBox attachStartServerCheckBox;
    private JBTextField attachAddressField;
    private JBTextField attachPortField;
    private ComboBox<LaunchConfiguration> attachCombo;
    private SchemaBackedJsonTextField attachConfigurationField;
    public DebugAdapterServerPanel(@NotNull FormBuilder builder,
                                   @Nullable JComponent description,
                                   @NotNull EditionMode mode,
                                   @NotNull Project project) {
        this(builder, description, mode, false, project);
    }

    public DebugAdapterServerPanel(@NotNull FormBuilder builder,
                                   @Nullable JComponent description,
                                   @NotNull EditionMode mode,
                                   boolean showFactoryCombo,
                                   @NotNull Project project) {
        this.project = project;
        createUI(builder, description, mode, showFactoryCombo);
    }

    private static DebugAdapterServerDefinition[] getServerDefinitions() {
        List<DebugAdapterServerDefinition> servers = new ArrayList<>();
        servers.add(UserDefinedDebugAdapterServerDefinition.NONE);
        servers.addAll(DebugAdapterManager.getInstance().getDebugAdapterServers());
        return servers.toArray(new DebugAdapterServerDefinition[0]);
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

    private static FormBuilder addTab(JBTabbedPane tabbedPane, String tabTitle) {
        return addTab(tabbedPane, tabTitle, true);
    }

    @NotNull
    private static FormBuilder addTab(JBTabbedPane tabbedPane, String tabTitle, boolean addToTop) {
        FormBuilder builder = FormBuilder.createFormBuilder();
        var tabPanel = new BorderLayoutPanel();
        if (addToTop) {
            tabPanel.addToTop(builder.getPanel());
        } else {
            tabPanel.addToCenter(builder.getPanel());
        }
        tabbedPane.add(tabTitle, tabPanel);
        return builder;
    }

    /**
     * Update preview command label with expanded macro response if needed.
     *
     * @param commandLine         the command line which could contains macro syntax.
     * @param previewCommandLabel the preview command label.
     * @param project             the project.
     * @see <a href="https://www.jetbrains.com/help/idea/built-in-macros.html">Built In Macro</a>
     */
    private static void updatePreviewCommand(@NotNull CommandLineWidget commandLine,
                                             @NotNull JLabel previewCommandLabel,
                                             @NotNull Project project) {
        commandLine.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                updateLabel(previewCommandLabel);
            }

            private void updateLabel(JLabel previewCommandLabel) {
                String preview = resolveCommandLine(commandLine.getText(), project);
                if (preview.equals(commandLine.getText())) {
                    previewCommandLabel.setToolTipText("");
                    previewCommandLabel.setText("");
                } else {
                    previewCommandLabel.setToolTipText(preview);
                    String shortPreview = preview.length() > COMMAND_LENGTH_MAX ? preview.substring(0, COMMAND_LENGTH_MAX) + "..." : preview;
                    previewCommandLabel.setText(shortPreview);
                }
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                updateLabel(previewCommandLabel);
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                updateLabel(previewCommandLabel);
            }
        });
    }

    private static JLabel createLabelForComponent(@NotNull @NlsContexts.Label String labelText, @NotNull JComponent component) {
        JLabel label = new JLabel(UIUtil.replaceMnemonicAmpersand(labelText));
        label.setLabelFor(component);
        return label;
    }

    @NotNull
    private static String getCommandLine(@NotNull UserDefinedDebugAdapterServerDefinition entry) {
        StringBuilder command = new StringBuilder();
        if (entry.getCommandLine() != null) {
            if (!command.isEmpty()) {
                command.append(' ');
            }
            command.append(entry.getCommandLine());
        }
        return command.toString();
    }

    private void createUI(FormBuilder builder, JComponent description, EditionMode mode, boolean showFactoryCombo) {
        mainTabbedPane = new JBTabbedPane();
        builder.addComponentFillVertically(mainTabbedPane, 0);

        // Server tab
        addServerTab(mainTabbedPane, description, mode, showFactoryCombo);
        // Mappings tab
        addMappingsTab(mainTabbedPane, mode);
        // Configuration tab
        addConfigurationTab(mainTabbedPane);
        if (mode != EditionMode.EDIT_EXTENSION && !showFactoryCombo) {
            // Installer tab, which runs the installer on the settings page of a user-defined debug adapter, as the LSP
            // console does for a language server (#2570), but not in the dialog of a new debug adapter, which isn't
            // created yet. A run configuration has none: the installer of its debug adapter runs, never its own (#2565)
            addInstallerTab(mainTabbedPane, mode == EditionMode.EDIT_USER_DEFINED);
        }
    }

    private void addServerTab(JBTabbedPane tabbedPane, JComponent description, EditionMode mode, boolean showFactoryCombo) {
        FormBuilder serverTab = addTab(tabbedPane, DAPBundle.message("dap.settings.editor.server.tab"));
        if (description != null) {
            serverTab.addComponent(description, 0);
        }
        if (showFactoryCombo) {
            debugAdapterServerCombo = new ComboBox<>(new DefaultComboBoxModel<>(getServerDefinitions()));
            debugAdapterServerCombo.setRenderer(new SimpleListCellRenderer<>() {
                @Override
                public void customize(@NotNull JList list,
                                      @Nullable DebugAdapterServerDefinition serverDefinition,
                                      int index,
                                      boolean selected,
                                      boolean hasFocus) {
                    if (serverDefinition == null) {
                        setText("");
                    } else {
                        setText(serverDefinition.getName());
                    }
                }
            });
            // Add Listener when server is selected, it must update Configuration / Mappings and Server tabs
            debugAdapterServerCombo.addItemListener(e -> {
                currentServer = (DebugAdapterServerDefinition) e.getItem();
                if (currentServer instanceof UserDefinedDebugAdapterServerDefinition userDefinedServer) {
                    if (userDefinedServer != UserDefinedDebugAdapterServerDefinition.NONE) {
                        loadFromServerDefinition(userDefinedServer);
                    } else {
                        setServerUrl(null);
                    }
                }
            });

            JPanel serverPanel = new JPanel(new FlowLayout(FlowLayout.LEFT));
            serverPanel.add(debugAdapterServerCombo);
            serverPanel.add(new JLabel(DAPBundle.message("dap.settings.editor.server.factory.or")));

            var hyperLink = createHyperlinkLabel();
            serverPanel.add(hyperLink);
            serverTab.addLabeledComponent(DAPBundle.message("dap.settings.editor.server.factory.field"), serverPanel);

        }
        createServerUrl(serverTab);
        if (mode == EditionMode.NEW_USER_DEFINED) {
            // Server name
            createServerNameField(serverTab);
        }
        if (mode != EditionMode.EDIT_EXTENSION) {
            environmentVariables = new EnvironmentVariablesComponent();
            serverTab.addComponent(environmentVariables);
            // Command line
            createCommandLineField(serverTab);
        }
        // Connecting server configuration
        debugServerWaitStrategyPanel = new DAPDebugServerWaitStrategyPanel();
        serverTab.addLabeledComponent(DAPBundle.message("dap.settings.editor.server.connecting.strategy.label"), debugServerWaitStrategyPanel, true);

        serverTraceComboBox = new ComboBox<>(new DefaultComboBoxModel<>(ServerTrace.values()));
        serverTab.addLabeledComponent(DAPBundle.message("dap.settings.editor.server.serverTrace.field"), serverTraceComboBox);
    }

    private @NotNull HyperlinkLabel createHyperlinkLabel() {
        var hyperLink = new HyperlinkLabel(DAPBundle.message("dap.settings.editor.server.factory.create"));
        hyperLink.addHyperlinkListener(e -> {
            var dialog = new NewDebugAdapterServerDialog(project);
            dialog.show();
            if (dialog.isOK()) {
                var createdFactory = dialog.getCreatedServer();
                if (createdFactory != null) {
                    debugAdapterServerCombo.setModel(new DefaultComboBoxModel<>(getServerDefinitions()));
                    debugAdapterServerCombo.setSelectedItem(createdFactory);
                }
            }
        });
        return hyperLink;
    }

    private void addMappingsTab(JBTabbedPane tabbedPane, EditionMode mode) {
        FormBuilder mappingsTab = addTab(tabbedPane, DAPBundle.message("dap.settings.editor.mappings.tab"));
        this.mappingsPanel = new DAPServerMappingsPanel(mappingsTab, mode != EditionMode.EDIT_EXTENSION);
    }

    private void addConfigurationTab(JBTabbedPane tabbedPane) {
        FormBuilder configurationTab = addTab(tabbedPane, DAPBundle.message("dap.settings.editor.configuration.tab"));

        // The text field which TextFieldWithBrowseButton creates itself, kept for its placeholder
        workingDirectoryTextField = new ExtendableTextField(10);
        // A relative working directory is relative to the project's directory
        var workingDirectoryPathField = new DAPPathField(workingDirectoryTextField,
                FileChooserDescriptorFactory.createSingleFolderDescriptor(), getProject(), () -> getProject().getBasePath());
        // As the run, which expands IntelliJ's macros in the working directory
        workingDirectoryPathField.setExpandsMacros(true);
        workingDirectoryField = workingDirectoryPathField;
        configurationTab.addLabeledComponent(DAPBundle.message("dap.settings.editor.configuration.cwd.field"), workingDirectoryField);

        // A file, a folder or a jar, as the deprecated FileChooserDescriptorFactory.createSingleFileDescriptor() lets
        // you choose: a program to debug can be a folder, such as a Go package
        var fileDescriptor = new FileChooserDescriptor(true, true, true, true, false, false);
        // A relative file is relative to the working directory, and without one to the project's directory
        fileField = new DAPPathField(new ExtendableTextField(10), fileDescriptor, getProject(),
                () -> DAPRunConfigurationOptions.getFileDirectory(
                        DAPRunConfigurationOptions.expandMacros(workingDirectoryField.getText(), getProject()),
                        getProject().getBasePath()));
        configurationTab.addLabeledComponent(DAPBundle.message("dap.settings.editor.configuration.file.field"), fileField);
        // The file decides where the Debug Adapter runs without a working directory
        updateWorkingDirectoryEmptyText();
        fileField.getTextField().getDocument().addDocumentListener(new DocumentAdapter() {
            @Override
            protected void textChanged(@NotNull DocumentEvent e) {
                updateWorkingDirectoryEmptyText();
            }
        });

        ButtonGroup buttonGroup = new ButtonGroup();
        launchRadioButton = new JRadioButton(DAPBundle.message("dap.settings.editor.configuration.debug.mode.launch"));
        buttonGroup.add(launchRadioButton);
        attachRadioButton = new JRadioButton(DAPBundle.message("dap.settings.editor.configuration.debug.mode.attach"));
        buttonGroup.add(attachRadioButton);

        JPanel radioPanel = new JPanel(new FlowLayout(FlowLayout.LEFT));
        radioPanel.add(launchRadioButton);
        radioPanel.add(attachRadioButton);
        configurationTab.addLabeledComponent(DAPBundle.message("dap.settings.editor.configuration.debug.mode"), radioPanel);

        // Launch / Attach DAP parameters
        parametersCardLayout = new CardLayout();
        parametersCards = new JPanel(parametersCardLayout);
        // Launch card
        createLaunchCard(parametersCards);
        // Attach card
        createAttachCard(parametersCards);
        configurationTab.addComponentFillVertically(parametersCards, 0);

        // Select by default launch debugging type.
        selectLaunchDebugMode();
        // Add radio listeners.
        launchRadioButton.addActionListener(event -> {
            selectLaunchDebugMode();
        });
        attachRadioButton.addActionListener(event -> {
            selectAttachDebugMode();
        });

    }

    private void addInstallerTab(@NotNull JBTabbedPane tabbedPane, boolean canExecuteInstaller) {
        FormBuilder installerTab = addTab(tabbedPane, DAPBundle.message("dap.settings.editor.installer.tab"), false);
        this.installerPanel = new InstallerPanel(installerTab, canExecuteInstaller, project);
    }

    public void setCommandLineUpdater(@Nullable CommandLineUpdater commandLineUpdater) {
        this.installerPanel.setCommandLineUpdater(commandLineUpdater);
    }

    @NotNull
    private static FormBuilder addCard(@NotNull JPanel cards, @NotNull DebugMode debugMode) {
        FormBuilder builder = FormBuilder.createFormBuilder();
        var cardPanel = new BorderLayoutPanel();
        cardPanel.addToTop(builder.getPanel());
        cards.add(cardPanel, debugMode.name());
        return builder;
    }

    private void createLaunchCard(@NotNull JPanel cards) {
        FormBuilder launchCard = addCard(cards, DebugMode.LAUNCH);

        launchCombo = createLaunchCombo();
        launchCombo.addItemListener(e -> {
            LaunchConfiguration selected = (LaunchConfiguration) e.getItem();
            setLaunchConfiguration(selected.getContent());
        });
        addConfigurationChoice(launchCard, DAPBundle.message("dap.settings.editor.configuration.launch.use"),
                DAPBundle.message("dap.settings.editor.configuration.launch.none", PREDEFINED_CONFIGURATIONS_URL), launchCombo);
        launchConfigurationField = new SchemaBackedJsonTextField(project);
        launchCard.addLabeledComponentFillVertically(DAPBundle.message("dap.settings.editor.configuration.launch.parameters.field"), launchConfigurationField);
    }

    private void createAttachCard(@NotNull JPanel cards) {
        FormBuilder attachCard = addCard(cards, DebugMode.ATTACH);

        // An attach starts the Debug Adapter server, as a launch does, or connects to one which runs at the address and
        // port: these fields apply only then
        attachStartServerCheckBox = new JBCheckBox(DAPBundle.message("dap.settings.editor.configuration.attach.startServer.field"));
        attachStartServerCheckBox.addItemListener(e -> updateAttachFields());
        attachCard.addComponent(attachStartServerCheckBox);
        attachCard.addComponent(DescriptionPanel.create(DAPBundle.message("dap.settings.editor.configuration.attach.startServer.comment")));

        // Each field takes the address or the port itself, or a reference to a value of the DAP parameters, whose value
        // it shows next to it: a literal value would only be repeated there (#2560)
        attachAddressField = new JBTextField();
        attachAddressField.setToolTipText(DAPBundle.message("dap.settings.editor.configuration.attach.address.tooltip"));
        attachAddressPreview = new AttachFieldAndPreviewLabel(attachAddressField, field ->
                LaunchUtils.getParameterKey(field.getText()) == null ? ""
                        : LaunchUtils.resolveAttachAddress(field.getText(), getAttachParametersForPreview()));
        attachCard.addLabeledComponent(DAPBundle.message("dap.settings.editor.configuration.attach.address.field"),
                attachAddressPreview);

        attachPortField = new JBTextField();
        attachPortField.setToolTipText(DAPBundle.message("dap.settings.editor.configuration.attach.port.tooltip"));
        attachPortPreview = new AttachFieldAndPreviewLabel(attachPortField, field -> {
            if (LaunchUtils.getParameterKey(field.getText()) == null) {
                return "";
            }
            int port = LaunchUtils.resolveAttachPort(field.getText(), getAttachParametersForPreview());
            return port != -1 ? String.valueOf(port) : "?";
        });
        attachCard.addLabeledComponent(DAPBundle.message("dap.settings.editor.configuration.attach.port.field"),
                attachPortPreview);

        attachCombo = createLaunchCombo();
        attachCombo.addItemListener(e -> {
            LaunchConfiguration selected = (LaunchConfiguration) e.getItem();
            setAttachConfiguration(selected.getContent());
        });
        addConfigurationChoice(attachCard, DAPBundle.message("dap.settings.editor.configuration.attach.use"),
                DAPBundle.message("dap.settings.editor.configuration.attach.none", PREDEFINED_CONFIGURATIONS_URL), attachCombo);
        attachConfigurationField = new SchemaBackedJsonTextField(project);
        attachConfigurationField
                .addDocumentListener(new com.intellij.openapi.editor.event.DocumentListener() {
                    @Override
                    public void documentChanged(com.intellij.openapi.editor.event.@NotNull DocumentEvent event) {
                        attachAddressPreview.updatePreview();
                        attachPortPreview.updatePreview();
                    }
                });
        attachCard.addLabeledComponentFillVertically(DAPBundle.message("dap.settings.editor.configuration.attach.parameters.field"), attachConfigurationField);
    }

    /**
     * Adds the drop-down of the predefined configurations of the debug adapter for one debug mode, with its label above
     * it, which are shown only while it has some. Otherwise the given hint says that the debug adapter has none for that
     * mode, with a link to how to provide them, as for a user-defined debug adapter created without a template, whose
     * drop-down was empty (#2567).
     */
    private static void addConfigurationChoice(@NotNull FormBuilder card,
                                               @NotNull String label,
                                               @NotNull String hint,
                                               @NotNull ComboBox<LaunchConfiguration> combo) {
        var comboLabel = new JBLabel(label);
        comboLabel.setLabelFor(combo);
        card.addLabeledComponent(comboLabel, combo, true);
        JComponent none = DescriptionPanel.create(hint);
        card.addComponent(none);
        Runnable update = () -> {
            boolean hasConfigurations = combo.getModel().getSize() > 0;
            comboLabel.setVisible(hasConfigurations);
            combo.setVisible(hasConfigurations);
            none.setVisible(!hasConfigurations);
        };
        // The configurations of a debug adapter replace the model of the drop-down
        combo.addPropertyChangeListener("model", e -> update.run());
        update.run();
    }

    /**
     * Returns the parameters of the JSON of the Attach card, for the previews of the address and the port, and none
     * while the JSON is invalid, as while a property is typed: a reference to a parameter is then shown as unresolved
     * ("?"), and the editor of the JSON marks the error (#2420).
     */
    private @NotNull Map<String, Object> getAttachParametersForPreview() {
        try {
            var parameters = LaunchUtils.getDapParameters(attachConfigurationField.getText(), Collections.emptyMap());
            return parameters != null ? parameters : Collections.emptyMap();
        } catch (JsonParseException e) {
            return Collections.emptyMap();
        }
    }

    public void refreshLaunchConfigurations(@Nullable List<LaunchConfiguration> launchConfigurations) {
        this.launchConfigurations = launchConfigurations;
        if (launchConfigurations != null) {
            List<LaunchConfiguration> launches = launchConfigurations
                    .stream()
                    .filter(l -> l.getType() == DebugMode.LAUNCH)
                    .toList();
            launchCombo.setModel(new DefaultComboBoxModel<LaunchConfiguration>(launches.toArray(new LaunchConfiguration[0])));
            if (!launches.isEmpty()) {
                setLaunchConfiguration(launches.get(0).getContent());
            }
            List<LaunchConfiguration> attaches = launchConfigurations
                    .stream()
                    .filter(l -> l.getType() == DebugMode.ATTACH)
                    .toList();
            attachCombo.setModel(new DefaultComboBoxModel<LaunchConfiguration>(attaches.toArray(new LaunchConfiguration[0])));
            if (!attaches.isEmpty()) {
                setAttachConfiguration(attaches.get(0).getContent());
                if (launches.isEmpty()) {
                    // The DAP server can support only "attach", select "attach" debug mode.
                    selectAttachDebugMode();
                }
            }
        }
    }

    private void selectAttachDebugMode() {
        attachRadioButton.setSelected(true);
        parametersCardLayout.show(parametersCards, DebugMode.ATTACH.name());
    }

    private void selectLaunchDebugMode() {
        launchRadioButton.setSelected(true);
        parametersCardLayout.show(parametersCards, DebugMode.LAUNCH.name());
    }

    private void createServerUrl(@NotNull FormBuilder serverTab) {
        // Add hidden server url
        serverUrlHyperlink = new HyperlinkLabel();
        serverUrlHyperlink.setTextWithHyperlink(LanguageServerBundle.message("language.server.url", ""));
        serverUrlHyperlink.setVisible(false);
        serverTab.addComponent(serverUrlHyperlink, 0);
    }

    private void createServerNameField(FormBuilder builder) {
        serverNameField = new JBTextField();
        builder.addLabeledComponent(DAPBundle.message("dap.settings.editor.server.name.field"), serverNameField);
    }

    private void createCommandLineField(FormBuilder builder) {
        commandLine = new CommandLineWidget(DAPBundle.message("dap.settings.editor.server.command.emptyText"));
        JBScrollPane scrollPane = new JBScrollPane(commandLine);
        scrollPane.setMinimumSize(new Dimension(JBUIScale.scale(600), JBUIScale.scale(100)));
        JLabel previewCommandLabel = createLabelForComponent("", scrollPane);
        updatePreviewCommand(commandLine, previewCommandLabel, project);
        builder.addLabeledComponent(DAPBundle.message("dap.settings.editor.server.command.field"), scrollPane, true);
        builder.addComponent(previewCommandLabel, 0);
    }

    // Server settings
    public void updateSelectedTab(@Nullable String serverId) {
        if (!initialized) {
            // If DAP server is not configured, the Server tab must be selected
            if (StringUtils.isEmpty(serverId) && getCommandLine().isEmpty()) {
                mainTabbedPane.setSelectedIndex(0);
            } else {
                mainTabbedPane.setSelectedIndex(2);
            }
            initialized = true;
        }
    }

    private void loadFromServerDefinition(@NotNull UserDefinedDebugAdapterServerDefinition serverDefinition) {
        // Update name
        setServerName(serverDefinition.getDisplayName());

        // Update url
        setServerUrl(serverDefinition.getUrl());

        // Update wait for trace
        updateDebugServerWaitStrategy(null, serverDefinition.getConnectTimeout(),
                serverDefinition.getDebugServerReadyPattern());

        // Update command
        String command = getCommandLine(serverDefinition);
        this.setCommandLine(command);
        setEnvData(EnvironmentVariablesData.create(serverDefinition.getUserEnvironmentVariables(), serverDefinition.isIncludeSystemEnvironmentVariables()));

        // Update mappings
        mappingsPanel.refreshMappings(serverDefinition.getLanguageMappings(), serverDefinition.getFileTypeMappings());

        // Update DAP parameters
        var launchConfigurations = serverDefinition.getLaunchConfigurations();
        refreshLaunchConfigurations(launchConfigurations);
        setAttachAddress(serverDefinition.getAttachAddress());
        setAttachPort(serverDefinition.getAttachPort());
        setAttachStartServer(serverDefinition.isAttachStartServer());

        // Update installer configuration
        setInstallerConfiguration(serverDefinition.getInstallerConfiguration());
    }

    public JBTextField getServerNameField() {
        return serverNameField;
    }

    public String getServerId() {
        var serverDefinition = (DebugAdapterServerDefinition) debugAdapterServerCombo.getSelectedItem();
        return serverDefinition != null ? serverDefinition.getId() : "";
    }

    // Server settings

    public void setServerId(@Nullable String serverId) {
        // A run configuration without a debug adapter stores the id of NONE, which is only an entry of the drop-down, and
        // one whose debug adapter was removed stores an id which is no longer found: both get the default configurations,
        // as a run configuration without a server id does, so that the drop-downs aren't left empty (#2554)
        DebugAdapterServerDefinition serverDefinition = StringUtils.isNotBlank(serverId)
                ? DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId)
                : null;
        if (serverDefinition != null) {
            currentServer = serverDefinition;
            if (debugAdapterServerCombo != null) {
                debugAdapterServerCombo.setSelectedItem(serverDefinition);
            } else {
                if (currentServer instanceof UserDefinedDebugAdapterServerDefinition userDefinedServer) {
                    loadFromServerDefinition(userDefinedServer);
                }
            }
        } else {
            // Initialize launch configuration with default value
            launchCombo.setModel(new DefaultComboBoxModel<>(DEFAULT_LAUNCH_CONFIGURATION_ARRAY));
            setLaunchConfiguration(DEFAULT_LAUNCH_CONFIGURATION_ARRAY[0].getContent());
            attachCombo.setModel(new DefaultComboBoxModel<>(DEFAULT_ATTACH_CONFIGURATION_ARRAY));
            setAttachConfiguration(DEFAULT_ATTACH_CONFIGURATION_ARRAY[0].getContent());
        }
    }

    public String getServerName() {
        if (serverNameField == null) {
            return "";
        }
        return serverNameField.getText();
    }

    public void setServerName(String serverName) {
        if (serverNameField != null) {
            this.serverNameField.setText(getText(serverName));
        }
    }

    public @Nullable String getServerUrl() {
        return serverUrl;
    }

    public void setServerUrl(@Nullable String serverUrl) {
        this.serverUrl = serverUrl;
        if (serverUrl == null || StringUtils.isEmpty(serverUrl)) {
            serverUrlHyperlink.setVisible(false);
        } else {
            serverUrlHyperlink.setVisible(true);
            serverUrlHyperlink.setHyperlinkTarget(serverUrl);
        }
    }

    public void updateDebugServerWaitStrategy(@Nullable DebugServerWaitStrategy debugServerWaitStrategy,
                                              int waitForTimeout,
                                              @Nullable String debugServerReadyPattern) {
        debugServerWaitStrategyPanel.update(debugServerWaitStrategy, waitForTimeout, debugServerReadyPattern);
    }

    private @Nullable EnvironmentVariablesComponent getEnvironmentVariables() {
        return environmentVariables;
    }

    private @NlsSafe @Nullable String getText(@Nullable String text) {
        return text != null ? text : "";
    }

    public String getCommandLine() {
        return commandLine.getText();
    }

    public void setCommandLine(String commandLine) {
        this.commandLine.setText(getText(commandLine));
    }

    public CommandLineWidget getCommandLineWidget() {
        return commandLine;
    }

    public void setEnvData(@Nullable EnvironmentVariablesData envData) {
        if (environmentVariables != null) {
            environmentVariables.setEnvData(envData != null ? envData : EnvironmentVariablesData.DEFAULT);
        }
    }

    public @NotNull EnvironmentVariablesData getEnvData() {
        if (environmentVariables != null) {
            return environmentVariables.getEnvData();
        }
        return EnvironmentVariablesData.DEFAULT;
    }

    public DAPDebugServerWaitStrategyPanel getDebugServerWaitStrategyPanel() {
        return debugServerWaitStrategyPanel;
    }

    public ServerTrace getServerTrace() {
        return (ServerTrace) serverTraceComboBox.getSelectedItem();
    }

    public void setServerTrace(ServerTrace serverTrace) {
        serverTraceComboBox.setSelectedItem(serverTrace);
    }

    public DAPServerMappingsPanel getMappingsPanel() {
        return mappingsPanel;
    }

    // Mappings settings

    public @NotNull List<ServerMappingSettings> getMappings() {
        return mappingsPanel.getAllMappings();
    }

    public void setMappings(@NotNull List<ServerMappingSettings> serverMappings) {
        mappingsPanel.setMappings(serverMappings);
    }

    public String getWorkingDirectory() {
        return workingDirectoryField.getText();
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

    // Configuration settings

    public void setWorkingDirectory(String workingDirectory) {
        this.workingDirectoryField.setText(getText(workingDirectory));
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
        LaunchConfiguration selected = (LaunchConfiguration) launchCombo.getSelectedItem();
        if (selected != null) {
            return selected.getId();
        }
        return "";
    }

    public void setLaunchConfigurationId(@Nullable String launchConfigurationId) {
        selectLaunchConfigurationById(launchConfigurationId, launchCombo);
    }

    public String getLaunchConfiguration() {
        return launchConfigurationField.getText();
    }

    public void setLaunchConfiguration(@Nullable String launchConfiguration) {
        this.launchConfigurationField.setText(getText(launchConfiguration));
        this.launchConfigurationField.setCaretPosition(0);
    }

    public String getAttachConfiguration() {
        return attachConfigurationField.getText();
    }

    public void setAttachConfiguration(@Nullable String attachConfiguration) {
        this.attachConfigurationField.setText(getText(attachConfiguration));
        this.attachConfigurationField.setCaretPosition(0);
    }

    public String getAttachConfigurationId() {
        LaunchConfiguration selected = (LaunchConfiguration) attachCombo.getSelectedItem();
        if (selected != null) {
            return selected.getId();
        }
        return "";
    }

    public void setAttachConfigurationId(@Nullable String attachConfigurationId) {
        selectLaunchConfigurationById(attachConfigurationId, attachCombo);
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

    public List<LaunchConfiguration> getLaunchConfigurations() {
        return launchConfigurations;
    }

    public Project getProject() {
        return project;
    }

    public ComboBox<ServerTrace> getServerTraceComboBox() {
        return serverTraceComboBox;
    }

    public @Nullable String getInstallerConfiguration() {
        return installerPanel != null ? installerPanel.getInstallerConfigurationWidget().getText() : null;
    }

    public void setInstallerConfiguration(@Nullable String installerConfiguration) {
        if (installerPanel == null) {
            return;
        }
        var installerConfigurationWidget = installerPanel.getInstallerConfigurationWidget();
        installerConfigurationWidget.setText(getText(installerConfiguration));
        installerConfigurationWidget.setCaretPosition(0);
    }

    public @Nullable DebugAdapterServerDefinition getCurrentServer() {
        return currentServer;
    }

    @Override
    public void dispose() {
        if (installerPanel != null) {
            // Through the Disposer, which disposes its console too, as the settings page of a user-defined debug adapter
            // has one, rather than only the panel
            Disposer.dispose(installerPanel);
        }
    }

    public enum EditionMode {
        NEW_USER_DEFINED,
        EDIT_USER_DEFINED,
        EDIT_EXTENSION;
    }
}
