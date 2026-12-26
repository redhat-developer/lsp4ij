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

import com.intellij.execution.configuration.EnvironmentVariablesComponent;
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.ui.DocumentAdapter;
import com.intellij.ui.HyperlinkLabel;
import com.intellij.ui.ScrollPaneFactory;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTabbedPane;
import com.intellij.ui.components.JBTextField;
import com.intellij.ui.scale.JBUIScale;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.ui.components.BorderLayoutPanel;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.DebugServerWaitStrategy;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.installation.CommandLineUpdater;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.installation.updates.InstalledReleases;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import com.redhat.devtools.lsp4ij.settings.ui.CommandLineWidget;
import com.redhat.devtools.lsp4ij.settings.ui.InstallerPanel;
import com.redhat.devtools.lsp4ij.settings.ui.JsonTextField;
import com.redhat.devtools.lsp4ij.settings.ui.ServerMappingsPanel;
import com.redhat.devtools.lsp4ij.settings.ui.TransportFields;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import com.redhat.devtools.lsp4ij.ui.FormPanelBuilder;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

import static com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils.resolveCommandLine;

/**
 * UI panel to define a Debug Adapter Server: the settings page of a debug adapter, and the dialog of a new one. Its
 * Configuration tab is a {@link DebugSessionPanel}, which the editor of a run configuration has too, to refer to the
 * debug configurations of its debug adapter.
 * <p>
 * It is public for LSP4IJ's other packages, as the editor of a run configuration, and not for plugins: a plugin
 * customizes the debug session through {@code DebugAdapterDescriptorFactory} and its descriptor (#2750).
 */
@ApiStatus.Internal
public class DebugAdapterServerPanel implements Disposable {

    private static final int COMMAND_LENGTH_MAX = 140;

    private final Project project;
    private DebugAdapterServerDefinition currentServer;
    private InstallerPanel installerPanel;
    // Server settings
    private JBTextField serverNameField;
    private @Nullable String serverUrl;
    private HyperlinkLabel serverUrlHyperlink;
    // Server / Launch settings
    // The standard input and output, or a socket, for a user-defined debug adapter only (#2563)
    private @Nullable TransportFields transportFields;
    private @Nullable EnvironmentVariablesComponent environmentVariables;
    private CommandLineWidget commandLine;
    private DAPDebugServerWaitStrategyPanel debugServerWaitStrategyPanel;
    // Server trace
    private ComboBox<ServerTrace> serverTraceComboBox;
    // Mappings settings
    private ServerMappingsPanel mappingsPanel;
    // Configuration settings
    private DebugSessionPanel sessionPanel;
    // Puts the panels of the forms of the tabs into the tabs, once their rows are added: the Kotlin UI DSL lays out a
    // form when its panel is created (#2798); null once they are put, when a tab can no longer be added
    private @Nullable List<Runnable> tabPanels = new ArrayList<>();

    @ApiStatus.Internal
    public DebugAdapterServerPanel(@NotNull FormPanelBuilder builder,
                                   @Nullable JComponent description,
                                   @NotNull EditionMode mode,
                                   @NotNull Project project) {
        this.project = project;
        createUI(builder, description, mode);
    }

    /**
     * Creates the panel of a debug adapter.
     *
     * @param builder          the builder of the form which the panel is added to.
     * @param description      the description of the debug adapter, or null.
     * @param mode             what the panel edits.
     * @param showFactoryCombo ignored.
     * @param project          the project.
     * @deprecated since 0.31.0, the editor of a run configuration chooses its debug adapter itself, and no longer
     * uses this panel: use {@link #DebugAdapterServerPanel(FormPanelBuilder, JComponent, EditionMode, Project)}.
     */
    @Deprecated(since = "0.31.0")
    @ApiStatus.Internal
    public DebugAdapterServerPanel(@NotNull FormPanelBuilder builder,
                                   @Nullable JComponent description,
                                   @NotNull EditionMode mode,
                                   boolean showFactoryCombo,
                                   @NotNull Project project) {
        this(builder, description, mode, project);
    }

    private @NotNull List<Runnable> tabPanels() {
        if (tabPanels == null) {
            throw new IllegalStateException("The panels of the tabs are made: a tab added now would stay empty");
        }
        return tabPanels;
    }

    private FormPanelBuilder addTab(JBTabbedPane tabbedPane, String tabTitle) {
        return addTab(tabbedPane, tabTitle, true);
    }

    @NotNull
    private FormPanelBuilder addTab(JBTabbedPane tabbedPane, String tabTitle, boolean addToTop) {
        FormPanelBuilder builder = new FormPanelBuilder();
        var tabPanel = new BorderLayoutPanel();
        if (addToTop) {
            tabPanels().add(() -> tabPanel.addToTop(builder.getPanel()));
            // A tab of fields scrolls inside the tab when they don't fit, so that the tab headers stay visible, as the
            // tabs of fields of a language server do: the settings page itself doesn't scroll, and cut off what didn't
            // fit (#2561)
            tabbedPane.add(tabTitle, ScrollPaneFactory.createScrollPane(tabPanel, true));
        } else {
            // A tab whose content fills it, such as a JSON editor, which scrolls itself, is not put in a scroll pane:
            // a scroll pane around a JSON editor breaks its keyboard navigation (#655)
            tabPanels().add(() -> tabPanel.addToCenter(builder.getPanel()));
            tabbedPane.add(tabTitle, tabPanel);
        }
        return builder;
    }

    /**
     * Adds a tab of fields and of a JSON editor which takes the rest of the tab, as the Configuration tab: its content
     * fills the tab, while the tab is high enough for it, and scrolls inside the tab otherwise, so that the tab headers
     * stay visible (#2561).
     */
    @NotNull
    private FormPanelBuilder addFilledTab(JBTabbedPane tabbedPane, String tabTitle) {
        FormPanelBuilder builder = new FormPanelBuilder();
        var tabPanel = new FillOrScrollPanel();
        tabPanels().add(() -> tabPanel.addToCenter(builder.getPanel()));
        tabbedPane.add(tabTitle, ScrollPaneFactory.createScrollPane(tabPanel, true));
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
                showExpandedCommand(commandLine.getText(), previewCommandLabel, project);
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

    /**
     * Shows in the given label the given command with its macros expanded, as a run expands them, and nothing when it
     * has none: the label under the command of the Server tab, and under the one of the editor of a run configuration,
     * which shows it read only (#2634). A long one is cut, and the tooltip of the label shows it whole.
     *
     * @param commandLine         the command, which can contain macros.
     * @param previewCommandLabel the label which shows it with its macros expanded.
     * @param project             the project, whose macros, as {@code $PROJECT_DIR$}, are expanded.
     */
    @ApiStatus.Internal
    public static void showExpandedCommand(@NotNull String commandLine,
                                           @NotNull JLabel previewCommandLabel,
                                           @NotNull Project project) {
        String preview = resolveCommandLine(commandLine, project);
        if (preview.equals(commandLine)) {
            previewCommandLabel.setToolTipText("");
            previewCommandLabel.setText("");
        } else {
            previewCommandLabel.setToolTipText(preview);
            String shortPreview = preview.length() > COMMAND_LENGTH_MAX
                    ? preview.substring(0, COMMAND_LENGTH_MAX) + "..."
                    : preview;
            previewCommandLabel.setText(shortPreview);
        }
    }

    private static JLabel createLabelForComponent(@NotNull @NlsContexts.Label String labelText, @NotNull JComponent component) {
        JLabel label = new JLabel(UIUtil.replaceMnemonicAmpersand(labelText));
        label.setLabelFor(component);
        return label;
    }

    private void createUI(FormPanelBuilder builder, JComponent description, EditionMode mode) {
        var mainTabbedPane = new JBTabbedPane();
        builder.addComponentFillVertically(mainTabbedPane).withoutGapAbove();

        // Server tab
        addServerTab(mainTabbedPane, description, mode);
        // Mappings tab
        addMappingsTab(mainTabbedPane, mode);
        // Configuration tab
        addConfigurationTab(mainTabbedPane);
        if (mode != EditionMode.EDIT_EXTENSION) {
            // Installer tab, which runs the installer on the settings page of a user-defined debug adapter, as the LSP
            // console does for a language server (#2570), but not in the dialog of a new debug adapter, which isn't
            // created yet
            addInstallerTab(mainTabbedPane, mode == EditionMode.EDIT_USER_DEFINED);
        }
        tabPanels().forEach(Runnable::run);
        tabPanels = null;
    }

    private void addServerTab(JBTabbedPane tabbedPane, JComponent description, EditionMode mode) {
        FormPanelBuilder serverTab = addTab(tabbedPane, DAPBundle.message("dap.settings.editor.server.tab"));
        if (description != null) {
            serverTab.addComponent(description).withoutGapAbove();
        }
        createServerUrl(serverTab);
        if (mode == EditionMode.NEW_USER_DEFINED) {
            // Server name
            createServerNameField(serverTab);
        }
        if (mode != EditionMode.EDIT_EXTENSION) {
            // Standard input and output, or a socket, first, as for a language server: it says what the command and
            // the log pattern give (#2563)
            transportFields = TransportFields.forDebugAdapter(
                    DAPBundle.message("dap.settings.editor.server.socket.port.hint", UserDefinedTransport.PORT_MACRO));
            transportFields.addTo(serverTab);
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

    private void addMappingsTab(JBTabbedPane tabbedPane, EditionMode mode) {
        FormPanelBuilder mappingsTab = addFilledTab(tabbedPane, DAPBundle.message("dap.settings.editor.mappings.tab"));
        // The mappings of a language server, without its Language Id column (#2571): its tables fill the tab, and scroll
        // themselves
        this.mappingsPanel = new ServerMappingsPanel(mappingsTab, mode != EditionMode.EDIT_EXTENSION,
                DAPBundle.message("dap.settings.editor.mappings.title"), false);
    }

    private void addConfigurationTab(JBTabbedPane tabbedPane) {
        FormPanelBuilder configurationTab = addFilledTab(tabbedPane,
                DAPBundle.message("dap.settings.editor.configuration.tab"));
        sessionPanel = new DebugSessionPanel(configurationTab, DebugSessionPanel.Mode.EDIT, project);
    }

    private void addInstallerTab(@NotNull JBTabbedPane tabbedPane, boolean canExecuteInstaller) {
        FormPanelBuilder installerTab = addTab(tabbedPane, DAPBundle.message("dap.settings.editor.installer.tab"), false);
        this.installerPanel = new InstallerPanel(installerTab, canExecuteInstaller,
                ServerInstallerDescriptor.ServerKind.DEBUG_ADAPTER, project);
    }

    public void setCommandLineUpdater(@Nullable CommandLineUpdater commandLineUpdater) {
        this.installerPanel.setCommandLineUpdater(commandLineUpdater);
    }

    /**
     * Sets the debug adapter whose installer the Installer tab runs, which shows when a newer release of what it
     * downloaded is available (#2835).
     *
     * @param debugAdapterId the id of the debug adapter.
     */
    @ApiStatus.Internal
    public void setInstalledDebugAdapter(@NotNull String debugAdapterId) {
        if (installerPanel != null) {
            // Not on the page of a debug adapter which a plugin brings, which has no Installer tab
            installerPanel.setInstalledServerKey(InstalledReleases.debugAdapterKey(debugAdapterId));
        }
    }

    public void refreshLaunchConfigurations(@Nullable List<LaunchConfiguration> launchConfigurations) {
        sessionPanel.refreshLaunchConfigurations(launchConfigurations);
    }

    private void createServerUrl(@NotNull FormPanelBuilder serverTab) {
        // Add hidden server url
        serverUrlHyperlink = new HyperlinkLabel();
        serverUrlHyperlink.setTextWithHyperlink(LanguageServerBundle.message("language.server.url", ""));
        serverUrlHyperlink.setVisible(false);
        serverTab.addComponent(serverUrlHyperlink).withoutGapAbove();
    }

    private void createServerNameField(FormPanelBuilder builder) {
        serverNameField = new JBTextField();
        builder.addLabeledComponent(DAPBundle.message("dap.settings.editor.server.name.field"), serverNameField);
    }

    private void createCommandLineField(FormPanelBuilder builder) {
        commandLine = new CommandLineWidget(DAPBundle.message("dap.settings.editor.server.command.emptyText"));
        JBScrollPane scrollPane = new JBScrollPane(commandLine);
        scrollPane.setMinimumSize(new Dimension(JBUIScale.scale(600), JBUIScale.scale(100)));
        JLabel previewCommandLabel = createLabelForComponent("", scrollPane);
        updatePreviewCommand(commandLine, previewCommandLabel, project);
        builder.addLabeledComponent(DAPBundle.message("dap.settings.editor.server.command.field"), scrollPane, true);
        builder.addComponent(previewCommandLabel).withoutGapAbove();
    }

    public JBTextField getServerNameField() {
        return serverNameField;
    }

    /**
     * Did select the tab which the editor of a run configuration showed first, when it used this panel.
     *
     * @param serverId ignored.
     * @deprecated since 0.31.0, the editor of a run configuration no longer uses this panel, which has no tab to select
     * for it: it does nothing.
     */
    @Deprecated(since = "0.31.0")
    public void updateSelectedTab(@Nullable String serverId) {
        // Nothing to select: the editor of a run configuration is DAPRunConfigurationPanel (#2556)
    }

    /**
     * Returns the id of the debug adapter which the panel shows.
     *
     * @return the id of the debug adapter, or an empty string if it shows none, as the dialog of a new one.
     */
    public String getServerId() {
        return currentServer != null ? currentServer.getId() : "";
    }

    // Server settings

    /**
     * Shows the debug configurations of the user-defined debug adapter of the given id, as only it has them: the
     * settings page shows its other settings itself. Without a debug adapter, as in the dialog of a new one, the default
     * debug configurations are shown. For a debug adapter of a plugin, the panel only keeps it.
     *
     * @param serverId the id of the debug adapter, or a blank one.
     */
    public void setServerId(@Nullable String serverId) {
        setServer(StringUtils.isNotBlank(serverId)
                ? DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId)
                : null);
    }

    /**
     * Shows the debug configurations of the given debug adapter, as {@link #setServerId(String)} does for the one of
     * its id: a debug adapter of a project, which the settings of the IDE don't have, is given itself (#2588).
     *
     * @param serverDefinition the debug adapter, or null for none.
     */
    public void setServer(@Nullable DebugAdapterServerDefinition serverDefinition) {
        if (serverDefinition != null) {
            currentServer = serverDefinition;
            if (serverDefinition instanceof UserDefinedDebugAdapterServerDefinition userDefinedServer) {
                sessionPanel.refreshLaunchConfigurations(userDefinedServer.getLaunchConfigurations());
            }
        } else {
            // Initialize launch configuration with default value
            sessionPanel.setDefaultLaunchConfigurations();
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

    /**
     * Returns how LSP4IJ talks to the debug adapter, as the Server tab shows it (#2563).
     *
     * @return the transport, or the standard input and output for a debug adapter of a plugin, which has no transport
     * to set.
     */
    public @NotNull UserDefinedTransport getTransport() {
        return transportFields != null ? transportFields.getTransport() : UserDefinedTransport.STDIO;
    }

    /**
     * Shows how LSP4IJ talks to the debug adapter, for a user-defined debug adapter only.
     *
     * @param transport the transport.
     */
    public void setTransport(@NotNull UserDefinedTransport transport) {
        if (transportFields != null) {
            transportFields.setTransport(transport);
        }
    }

    /**
     * Returns an error when the transport can't be used, else a warning, or null (#2563). A fixed port isn't 0, and a
     * socket on an Auto port needs a port which LSP4IJ chooses, which the command takes as
     * {@value UserDefinedTransport#PORT_MACRO}, or which the debug adapter prints, which the log pattern finds as
     * {@value UserDefinedTransport#PORT_MACRO} when the client waits for it: otherwise there is no port to connect to.
     * A command which takes {@value UserDefinedTransport#PORT_MACRO} with the standard input and output, which give no
     * port, is a warning, which doesn't block OK or Apply, as for a language server: the command may give the text to
     * a shell of its own.
     *
     * @return the error of the transport, else its warning, or null if there is neither.
     */
    public @Nullable ValidationInfo validateTransport() {
        if (transportFields == null || commandLine == null) {
            return null;
        }
        var error = transportFields.validate();
        if (error != null) {
            return error;
        }
        var transport = transportFields.getTransport();
        String command = commandLine.getText();
        if (transport.mode() != UserDefinedTransport.Mode.STDIO && transport.port() == 0
                // an empty command has nothing to take the port
                && !command.isBlank() && !command.contains(UserDefinedTransport.PORT_MACRO)
                && !UserDefinedDebugAdapterServerDefinition.readyPatternTakesPort(
                debugServerWaitStrategyPanel.getConnectTimeout(), debugServerWaitStrategyPanel.getTrace())) {
            return new ValidationInfo(DAPBundle.message("dap.settings.editor.server.validation.socket.port.macro",
                    UserDefinedTransport.PORT_MACRO), commandLine);
        }
        if (transport.mode() == UserDefinedTransport.Mode.STDIO && command.contains(UserDefinedTransport.PORT_MACRO)) {
            return new ValidationInfo(DAPBundle.message("dap.settings.editor.server.validation.stdio.port.macro",
                    UserDefinedTransport.PORT_MACRO), commandLine).asWarning().withOKEnabled();
        }
        return null;
    }

    /**
     * Adds a listener which runs when a field which {@link #validateTransport()} checks changes: the transport, the
     * command, or how the client waits for the debug adapter.
     *
     * @param listener the listener.
     */
    public void addTransportValidationListener(@NotNull Runnable listener) {
        if (transportFields == null || commandLine == null) {
            return;
        }
        transportFields.addChangeListener(listener);
        commandLine.getDocument().addDocumentListener(new DocumentAdapter() {
            @Override
            protected void textChanged(@NotNull DocumentEvent event) {
                listener.run();
            }
        });
        debugServerWaitStrategyPanel.addChangeListener(listener);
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

    public ServerMappingsPanel getMappingsPanel() {
        return mappingsPanel;
    }

    // Mappings settings

    public @NotNull List<ServerMappingSettings> getMappings() {
        return mappingsPanel.getAllMappings();
    }

    public void setMappings(@NotNull List<ServerMappingSettings> serverMappings) {
        mappingsPanel.setMappings(serverMappings);
    }

    // Configuration settings

    public String getWorkingDirectory() {
        return sessionPanel.getWorkingDirectory();
    }

    public void setWorkingDirectory(String workingDirectory) {
        sessionPanel.setWorkingDirectory(workingDirectory);
    }

    public String getFile() {
        return sessionPanel.getFile();
    }

    public void setFile(String file) {
        sessionPanel.setFile(file);
    }

    public String getAttachAddress() {
        return sessionPanel.getAttachAddress();
    }

    public void setAttachAddress(String attachAddress) {
        sessionPanel.setAttachAddress(attachAddress);
    }

    public String getAttachPort() {
        return sessionPanel.getAttachPort();
    }

    public void setAttachPort(String attachPort) {
        sessionPanel.setAttachPort(attachPort);
    }

    /**
     * Returns true if an attach starts the command of the Debug Adapter server, as a launch does, instead of connecting
     * to one which runs at the attach address and port.
     *
     * @return true if an attach starts the command of the Debug Adapter server.
     */
    public boolean isAttachStartServer() {
        return sessionPanel.isAttachStartServer();
    }

    public void setAttachStartServer(boolean attachStartServer) {
        sessionPanel.setAttachStartServer(attachStartServer);
    }

    @NotNull
    public DebugMode getDebugMode() {
        return sessionPanel.getDebugMode();
    }

    public void setDebugMode(@Nullable DebugMode debugMode) {
        sessionPanel.setDebugMode(debugMode);
    }

    /**
     * Returns the id of the debug configuration which the Configuration tab shows, of its debug mode
     * ({@link #getDebugMode()}).
     *
     * @return the id, or an empty string if it shows none.
     */
    public @NotNull String getDebugConfigurationId() {
        return sessionPanel.getEditedConfigurationId();
    }

    /**
     * Shows the debug configuration of the given id, of the debug mode of the Configuration tab
     * ({@link #getDebugMode()}), with its DAP parameters.
     *
     * @param debugConfigurationId the id, or null to keep the shown one.
     */
    public void setDebugConfigurationId(@Nullable String debugConfigurationId) {
        sessionPanel.setEditedConfigurationId(debugConfigurationId);
    }

    /**
     * Returns the DAP parameters which the Configuration tab shows, of its debug mode ({@link #getDebugMode()}).
     *
     * @return the DAP parameters, as they are edited.
     */
    public @NotNull String getDapParameters() {
        return sessionPanel.getEditedParameters();
    }

    /**
     * Shows the given DAP parameters in the Configuration tab, for its debug mode ({@link #getDebugMode()}).
     *
     * @param dapParameters the DAP parameters, or null for none.
     */
    public void setDapParameters(@Nullable String dapParameters) {
        sessionPanel.setEditedParameters(dapParameters);
    }

    /**
     * Returns the id of the launch configuration which the Configuration tab shows.
     *
     * @return the id, or an empty string in the Attach debug mode.
     * @deprecated since 0.31.0, the Configuration tab shows the debug configuration of its debug mode only (#2558): use
     * {@link #getDebugMode()} and {@link #getDebugConfigurationId()}.
     */
    @Deprecated(since = "0.31.0")
    public String getLaunchConfigurationId() {
        return getDebugMode() == DebugMode.LAUNCH ? getDebugConfigurationId() : "";
    }

    /**
     * Shows the launch configuration of the given id in the Configuration tab, in the Launch debug mode only.
     *
     * @param launchConfigurationId the id, or null to keep the shown one.
     * @deprecated since 0.31.0, the Configuration tab shows the debug configuration of its debug mode only (#2558): use
     * {@link #setDebugMode(DebugMode)} and {@link #setDebugConfigurationId(String)}.
     */
    @Deprecated(since = "0.31.0")
    public void setLaunchConfigurationId(@Nullable String launchConfigurationId) {
        if (getDebugMode() == DebugMode.LAUNCH) {
            setDebugConfigurationId(launchConfigurationId);
        }
    }

    /**
     * Returns the DAP parameters of a launch which the Configuration tab shows.
     *
     * @return the DAP parameters, or an empty string in the Attach debug mode.
     * @deprecated since 0.31.0, the Configuration tab shows the DAP parameters of its debug mode only (#2558): use
     * {@link #getDebugMode()} and {@link #getDapParameters()}.
     */
    @Deprecated(since = "0.31.0")
    public String getLaunchConfiguration() {
        return getDebugMode() == DebugMode.LAUNCH ? getDapParameters() : "";
    }

    /**
     * Shows the given DAP parameters of a launch in the Configuration tab, in the Launch debug mode only.
     *
     * @param launchConfiguration the DAP parameters, or null for none.
     * @deprecated since 0.31.0, the Configuration tab shows the DAP parameters of its debug mode only (#2558): use
     * {@link #setDebugMode(DebugMode)} and {@link #setDapParameters(String)}.
     */
    @Deprecated(since = "0.31.0")
    public void setLaunchConfiguration(@Nullable String launchConfiguration) {
        if (getDebugMode() == DebugMode.LAUNCH) {
            setDapParameters(launchConfiguration);
        }
    }

    /**
     * Returns the DAP parameters of an attach which the Configuration tab shows.
     *
     * @return the DAP parameters, or an empty string in the Launch debug mode.
     * @deprecated since 0.31.0, the Configuration tab shows the DAP parameters of its debug mode only (#2558): use
     * {@link #getDebugMode()} and {@link #getDapParameters()}.
     */
    @Deprecated(since = "0.31.0")
    public String getAttachConfiguration() {
        return getDebugMode() == DebugMode.ATTACH ? getDapParameters() : "";
    }

    /**
     * Shows the given DAP parameters of an attach in the Configuration tab, in the Attach debug mode only.
     *
     * @param attachConfiguration the DAP parameters, or null for none.
     * @deprecated since 0.31.0, the Configuration tab shows the DAP parameters of its debug mode only (#2558): use
     * {@link #setDebugMode(DebugMode)} and {@link #setDapParameters(String)}.
     */
    @Deprecated(since = "0.31.0")
    public void setAttachConfiguration(@Nullable String attachConfiguration) {
        if (getDebugMode() == DebugMode.ATTACH) {
            setDapParameters(attachConfiguration);
        }
    }

    /**
     * Returns the id of the attach configuration which the Configuration tab shows.
     *
     * @return the id, or an empty string in the Launch debug mode.
     * @deprecated since 0.31.0, the Configuration tab shows the debug configuration of its debug mode only (#2558): use
     * {@link #getDebugMode()} and {@link #getDebugConfigurationId()}.
     */
    @Deprecated(since = "0.31.0")
    public String getAttachConfigurationId() {
        return getDebugMode() == DebugMode.ATTACH ? getDebugConfigurationId() : "";
    }

    /**
     * Shows the attach configuration of the given id in the Configuration tab, in the Attach debug mode only.
     *
     * @param attachConfigurationId the id, or null to keep the shown one.
     * @deprecated since 0.31.0, the Configuration tab shows the debug configuration of its debug mode only (#2558): use
     * {@link #setDebugMode(DebugMode)} and {@link #setDebugConfigurationId(String)}.
     */
    @Deprecated(since = "0.31.0")
    public void setAttachConfigurationId(@Nullable String attachConfigurationId) {
        if (getDebugMode() == DebugMode.ATTACH) {
            setDebugConfigurationId(attachConfigurationId);
        }
    }

    public List<LaunchConfiguration> getLaunchConfigurations() {
        return sessionPanel.getLaunchConfigurations();
    }

    public Project getProject() {
        return project;
    }

    public ComboBox<ServerTrace> getServerTraceComboBox() {
        return serverTraceComboBox;
    }

    /**
     * Returns the editor of the installer, which Compare with template edits as the user does (#2604).
     *
     * @return the editor of the installer, or null for a debug adapter of a plugin, which has no installer tab.
     */
    public @Nullable JsonTextField getInstallerConfigurationWidget() {
        return installerPanel != null ? installerPanel.getInstallerConfigurationWidget() : null;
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

    /**
     * The content of a tab of fields and of a JSON editor, in a scroll pane. While the tab is at least as high as the
     * minimum height of the content, the content fills the tab, and the JSON editor takes the rest of it and scrolls
     * itself. In a smaller tab, the content scrolls at its minimum height. The JSON editor is so never as high as its
     * text inside the scroll pane, as a plain scroll pane would make it, which breaks its keyboard navigation (#655).
     */
    private static final class FillOrScrollPanel extends BorderLayoutPanel implements Scrollable {

        /**
         * Returns the size which the scroll pane gives the content in a tab which is not high enough for it: its
         * minimum height, and the width it would like.
         */
        @Override
        public Dimension getPreferredSize() {
            return new Dimension(super.getPreferredSize().width, getMinimumSize().height);
        }

        /**
         * Returns the size which the tab would like to have, for the content at the size it would like: the JSON editor
         * as high as its text.
         */
        @Override
        public Dimension getPreferredScrollableViewportSize() {
            return super.getPreferredSize();
        }

        @Override
        public int getScrollableUnitIncrement(Rectangle visibleRect, int orientation, int direction) {
            return JBUIScale.scale(16);
        }

        @Override
        public int getScrollableBlockIncrement(Rectangle visibleRect, int orientation, int direction) {
            return orientation == SwingConstants.VERTICAL ? visibleRect.height : visibleRect.width;
        }

        /**
         * Returns true if the content takes the width of the tab, which is wide enough for it, as the fields of the
         * other tabs do. A narrower tab scrolls it sideways.
         */
        @Override
        public boolean getScrollableTracksViewportWidth() {
            return getParent() instanceof JViewport viewport && viewport.getWidth() >= super.getPreferredSize().width;
        }

        /**
         * Returns true if the content fills the tab, which is at least as high as the minimum height of the content.
         */
        @Override
        public boolean getScrollableTracksViewportHeight() {
            return getParent() instanceof JViewport viewport && viewport.getHeight() >= getMinimumSize().height;
        }
    }
}
