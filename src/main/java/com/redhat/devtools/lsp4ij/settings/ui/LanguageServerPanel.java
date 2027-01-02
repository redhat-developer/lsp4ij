/*******************************************************************************
 * Copyright (c) 2024 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.settings.ui;

import com.intellij.execution.configuration.EnvironmentVariablesComponent;
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.ide.BrowserUtil;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.TextBrowseFolderListener;
import com.intellij.openapi.ui.TextFieldWithBrowseButton;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.ui.ContextHelpLabel;
import com.intellij.ui.DocumentAdapter;
import com.intellij.ui.HyperlinkLabel;
import com.intellij.ui.PortField;
import com.intellij.ui.ScrollPaneFactory;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBRadioButton;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTabbedPane;
import com.intellij.ui.components.JBTextField;
import com.intellij.ui.components.fields.ExtendableTextField;
import com.intellij.ui.dsl.listCellRenderer.BuilderKt;
import com.intellij.ui.scale.JBUIScale;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.NamedColorUtil;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.ui.components.BorderLayoutPanel;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.features.workspaceFolder.ConfigurableWorkspaceFolderStrategy;
import com.redhat.devtools.lsp4ij.features.workspaceFolder.WorkspaceFolderStrategy;
import com.redhat.devtools.lsp4ij.installation.CommandLineUpdater;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.installation.updates.InstalledReleases;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.project.LanguageServerFolderReader;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import com.redhat.devtools.lsp4ij.server.definition.launching.TransportSupport;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedInput;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.settings.ErrorReportingKind;
import com.redhat.devtools.lsp4ij.settings.ProjectLanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.VSCodeSettings;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import com.redhat.devtools.lsp4ij.settings.UIConfiguration;
import com.redhat.devtools.lsp4ij.settings.jsonSchema.LSPClientConfigurationJsonSchemaFileProvider;
import com.redhat.devtools.lsp4ij.ui.FormPanelBuilder;
import com.redhat.devtools.lsp4ij.ui.IdeFileChoosers;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.PropertyKey;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.redhat.devtools.lsp4ij.LanguageServerBundle.BUNDLE;
import static com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils.resolveCommandLine;

/**
 * Language server panel which show information about language server in several tabs:
 *
 * <ul>
 *     <li>Server tab</li>
 *     <li>Mappings tab</li>
 *     <li>Configuration tab which hosts Server / Client configuration tabs</li>
 *     <li>Debug tab</li>
 * </ul>
 */
public class LanguageServerPanel implements Disposable {

    private static final int COMMAND_LENGTH_MAX = 140;
    private static final String ALL_PROJECTS_CARD = "allProjects";
    private static final String THIS_PROJECT_CARD = "thisProject";

    private final Project project;
    private final ComboBox<ErrorReportingKind> errorReportingKindCombo = new ComboBox<>(new DefaultComboBoxModel<>(ErrorReportingKind.values()));
    private final ComboBox<ServerTrace> serverTraceComboBox = new ComboBox<>(new DefaultComboBoxModel<>(ServerTrace.values()));
    private final PortField debugPortField = new PortField();
    private final JBCheckBox debugSuspendCheckBox = new JBCheckBox(LanguageServerBundle.message("language.server.debug.suspend"));
    private final boolean canExecuteInstaller;
    private final WorkspaceFolderStrategy workspaceFolderStrategy;
    private final JBCheckBox expandConfigurationCheckBox = new JBCheckBox(LanguageServerBundle.message("language.server.configuration.expand"));
    private HyperlinkLabel editJsonSchemaAction;
    private JBTextField serverName;
    private @Nullable EnvironmentVariablesComponent environmentVariables;
    // the fields of a language server which LSP4IJ starts, hidden for one which runs already
    private final List<JComponent> startedServerFields = new ArrayList<>();
    private CommandLineWidget commandLine;
    private JLabel previewCommandLabel;
    // The inputs of the command, shown only for a language server which has some, and which LSP4IJ starts (#2368)
    private @Nullable InputsTablePanel inputsPanel;
    private final List<JComponent> inputFields = new ArrayList<>();
    private TextFieldWithBrowseButton workingDir;
    private JBTextField workingDirTextField;
    private @Nullable TransportFields transportFields;
    private @NotNull List<TransportSupport> supportedTransports = List.of();
    // Set while the panel shows a transport, or the transports of a template, itself: only a change of the transport
    // that the user makes swaps its argument in the command
    private boolean showingTransport;
    private ServerMappingsPanel mappingsPanel;
    private @Nullable SchemaBackedJsonTextField configurationWidget;
    // The configuration of the project, merged over that of all projects, shown in place of it when chosen
    private @Nullable SchemaBackedJsonTextField projectConfigurationWidget;
    private String configurationSchemaContent;
    private JsonTextField initializationOptionsWidget;
    private JsonTextField experimentalWidget;
    private @Nullable JsonTextField clientConfigurationWidget;
    private @Nullable InstallerPanel installerPanel;
    private @Nullable String serverUrl;
    private HyperlinkLabel serverUrlHyperlink;
    private WorkspaceFoldersPanel workspaceFoldersPanel;
    // The workspace folder configuration without the Workspace Folders tab: the one of the template in the New Language
    // Server dialog, which has no such tab
    private @Nullable String workspaceFolderStrategyConfiguration;
    private final List<Runnable> validationListeners = new ArrayList<>();
    // Tells that .vscode/settings.json has settings for the language server; null where it isn't shown
    private @Nullable VSCodeSettingsHint vsCodeSettingsHint;
    // Puts the panels of the forms of the tabs into the tabs, once their rows are added: the Kotlin UI DSL lays out a
    // form when its panel is created (#2798); null once they are put, when a tab can no longer be added
    private @Nullable List<Runnable> tabPanels = new ArrayList<>();
    // Whether another language server has the given name, trimmed, which the name field refuses (#2770)
    private @NotNull Predicate<String> nameTaken = name -> false;

    @ApiStatus.Internal
    public LanguageServerPanel(@NotNull FormPanelBuilder builder,
                               @Nullable JComponent description,
                               @NotNull UIConfiguration uiConfiguration,
                               boolean canExecuteInstaller,
                               @Nullable Project project) {
        this(builder, description, uiConfiguration, canExecuteInstaller, null, project);
    }

    @ApiStatus.Internal
    public LanguageServerPanel(@NotNull FormPanelBuilder builder,
                               @Nullable JComponent description,
                               @NotNull UIConfiguration uiConfiguration,
                               boolean canExecuteInstaller,
                               @Nullable WorkspaceFolderStrategy workspaceFolderStrategy,
                               @Nullable Project project) {
        this.canExecuteInstaller = canExecuteInstaller;
        this.workspaceFolderStrategy = workspaceFolderStrategy;
        this.project = project;
        createUI(builder, description, uiConfiguration);
    }

    /**
     * Returns the hint about {@code .vscode/settings.json} of the Configuration tab, or null if it has none.
     */
    @ApiStatus.Internal
    public @Nullable VSCodeSettingsHint getVSCodeSettingsHint() {
        return vsCodeSettingsHint;
    }

    private @NotNull List<Runnable> tabPanels() {
        if (tabPanels == null) {
            throw new IllegalStateException("The panels of the tabs are made: a tab added now would stay empty");
        }
        return tabPanels;
    }

    private FormPanelBuilder addTab(@NotNull JBTabbedPane tabbedPane,
                                    @NotNull String tabTitle) {
        return addTab(tabbedPane, tabTitle, true);
    }

    @NotNull
    private FormPanelBuilder addTab(@NotNull JBTabbedPane tabbedPane,
                                    @NotNull String tabTitle, boolean addToTop) {
        FormPanelBuilder builder = new FormPanelBuilder();
        var tabPanel = new BorderLayoutPanel();
        if (addToTop) {
            tabPanels().add(() -> tabPanel.addToTop(builder.getPanel()));
            // A tab of fields scrolls when they don't fit, at a large font or in a small LSP console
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
     * Update preview command label with expanded macro response if needed, and with the values of the inputs of the
     * command: an optional input which is empty is left out with its argument, and a required one which is empty shows
     * as {@code ${input:id}}.
     *
     * @see <a href="https://www.jetbrains.com/help/idea/built-in-macros.html">Built In Macro</a>
     */
    private void updatePreviewCommand() {
        if (commandLine == null || previewCommandLabel == null) {
            return;
        }
        String text = commandLine.getText();
        String preview = resolveCommandLine(CommandUtils.withInputs(text, getInputs(), getInputValues()), project);
        if (preview.equals(text)) {
            previewCommandLabel.setToolTipText("");
            previewCommandLabel.setText("");
        } else {
            previewCommandLabel.setToolTipText(preview);
            String shortPreview = preview.length() > COMMAND_LENGTH_MAX ? preview.substring(0, COMMAND_LENGTH_MAX) + "..." : preview;
            previewCommandLabel.setText(shortPreview);
        }
    }

    /**
     * Update preview working directory label with expanded macro response if needed.
     *
     * @param workingDir         the working directory field which could contains macro syntax.
     * @param previewLabel       the preview label.
     * @param project            the project.
     * @see <a href="https://www.jetbrains.com/help/idea/built-in-macros.html">Built In Macro</a>
     */
    private static void updatePreviewWorkingDir(@NotNull TextFieldWithBrowseButton workingDir,
                                                @NotNull JLabel previewLabel,
                                                @NotNull Project project) {
        Color foreground = previewLabel.getForeground();
        workingDir.getTextField().getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                updateLabel(previewLabel);
            }

            private void updateLabel(JLabel previewLabel) {
                String text = workingDir.getText();
                if (text.isBlank()) {
                    previewLabel.setToolTipText("");
                    previewLabel.setText("");
                    return;
                }
                String preview = resolveCommandLine(text, project);
                // The language server can't start in a directory which doesn't exist. It is told, not refused: the
                // directory can still come, as one which the installer creates when the language server starts
                boolean missing = isMissingDirectory(preview);
                previewLabel.setForeground(missing ? NamedColorUtil.getErrorForeground() : foreground);
                if (preview.equals(text) && !missing) {
                    previewLabel.setToolTipText("");
                    previewLabel.setText("");
                } else {
                    previewLabel.setToolTipText(preview);
                    String shortPreview = preview.length() > COMMAND_LENGTH_MAX ? preview.substring(0, COMMAND_LENGTH_MAX) + "..." : preview;
                    previewLabel.setText(missing
                            ? LanguageServerBundle.message("language.server.workingDir.missing", shortPreview)
                            : shortPreview);
                }
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                updateLabel(previewLabel);
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                updateLabel(previewLabel);
            }
        });
    }

    /**
     * Returns true if the given working directory, with its macros resolved, is an absolute path where no directory
     * is. A relative path, which the language server's process resolves against the IDE's, or text that isn't a
     * path, is not checked.
     */
    private static boolean isMissingDirectory(@NotNull String directory) {
        try {
            Path path = Path.of(directory);
            return path.isAbsolute() && !Files.isDirectory(path);
        } catch (InvalidPathException e) {
            return false;
        }
    }

    private static JLabel createLabelForComponent(@NotNull @NlsContexts.Label String labelText, @NotNull JComponent component) {
        JLabel label = new JLabel(UIUtil.replaceMnemonicAmpersand(labelText));
        label.setLabelFor(component);
        return label;
    }

    /**
     * Creates the label below the given field which shows its value resolved, as the command with its macros and
     * inputs: shortened with an ellipsis to the width of the form, with the whole value in its tooltip, rather than
     * widening the form. The scroll pane of a tab lays its fields out at their preferred width, so the label has none of
     * its own (#2766).
     */
    private static @NotNull JLabel createPreviewLabelForComponent(@NotNull JComponent component) {
        JLabel label = new JLabel() {
            @Override
            public Dimension getPreferredSize() {
                return new Dimension(0, super.getPreferredSize().height);
            }

            @Override
            public Dimension getMinimumSize() {
                return getPreferredSize();
            }
        };
        label.setLabelFor(component);
        return label;
    }

    private void createUI(@NotNull FormPanelBuilder builder,
                          @Nullable JComponent description,
                          @NotNull UIConfiguration uiConfiguration) {
        JBTabbedPane tabbedPane = new JBTabbedPane();
        builder.addComponentFillVertically(tabbedPane).withoutGapAbove();

        // Server tab
        addServerTab(tabbedPane, description, uiConfiguration);
        // Mappings tab
        addMappingsTab(tabbedPane, uiConfiguration);

        // Configuration tab to fill LSP Configuration + LSP Initialize Options
        addConfigurationTab(tabbedPane, uiConfiguration);

        // Workspace Folders tab
        addWorkspaceFoldersTab(tabbedPane, uiConfiguration);

        // Installer tab to fill installer of the LSP server
        addInstallerTab(tabbedPane, uiConfiguration);

        // Debug tab
        addDebugTab(tabbedPane, uiConfiguration);
        tabPanels().forEach(Runnable::run);
        tabPanels = null;

        // The Workspace Folders tab decides where a language server without a working directory runs
        updateWorkingDirEmptyText();
        tabbedPane.addChangeListener(e -> updateWorkingDirEmptyText());
    }

    private void addServerTab(@NotNull JBTabbedPane tabbedPane,
                              @Nullable JComponent description,
                              @NotNull UIConfiguration uiConfiguration) {
        FormPanelBuilder serverTab = addTab(tabbedPane, LanguageServerBundle.message("language.server.tab.server"));
        createServerUrl(serverTab);
        if (description != null) {
            serverTab.addComponent(description).withoutGapAbove();
        }
        if (uiConfiguration.isShowServerName()) {
            // Server name
            createServerNameField(serverTab);
        }
        if (uiConfiguration.isShowCommandLine()) {
            // Standard input and output, or a socket, first: it decides which of the other fields are used
            createTransportFields(serverTab);
            if (uiConfiguration.isShowEnvironmentVariables()) {
                environmentVariables = new EnvironmentVariablesComponent();
                environmentVariables.getComponent().getTextField().getDocument().addDocumentListener(createValidationDocumentListener());
                environmentVariables.addChangeListener(e -> notifyValidationListeners());
                serverTab.addComponent(environmentVariables);
                startedServerFields.add(environmentVariables);
            }
            // Command line
            createCommandLineField(serverTab);
            // The inputs of the command
            createInputsField(serverTab);
            // Working directory
            createWorkingDirField(serverTab);
            updateCommandFields();
        }
    }

    private void createServerUrl(@NotNull FormPanelBuilder serverTab) {
        // Add hidden server url
        serverUrlHyperlink = new HyperlinkLabel();
        serverUrlHyperlink.setTextWithHyperlink(LanguageServerBundle.message("language.server.url", ""));
        serverUrlHyperlink.setVisible(false);
        serverTab.addComponent(serverUrlHyperlink).withoutGapAbove();
    }

    private void addMappingsTab(@NotNull JBTabbedPane tabbedPane,
                                @NotNull UIConfiguration configuration) {
        FormPanelBuilder mappingsTab = addTab(tabbedPane, LanguageServerBundle.message("language.server.tab.mappings"), false);
        this.mappingsPanel = new ServerMappingsPanel(mappingsTab, configuration.isServerMappingsEditable());
    }

    private void addConfigurationTab(@NotNull JBTabbedPane tabbedPane,
                                     @NotNull UIConfiguration configuration) {

        boolean showServerConfiguration = configuration.isShowServerConfiguration();
        boolean showServerInitializationOptions = configuration.isShowServerInitializationOptions();
        boolean showServerExperimental = configuration.isShowServerExperimental();
        boolean showServerTab = showServerConfiguration || showServerInitializationOptions || showServerExperimental;
        boolean showClientConfiguration = configuration.isShowClientConfiguration();

        if (!showServerTab && !showClientConfiguration) {
            // Don't show Configuration tab
            return;
        }

        FormPanelBuilder configurationTab = addTab(tabbedPane, LanguageServerBundle.message("language.server.tab.configuration"), false);

        JBTabbedPane configurationTabbedPane = new JBTabbedPane();
        configurationTab.addComponentFillVertically(configurationTabbedPane).withoutGapAbove();

        if (showServerTab) {
            FormPanelBuilder serverConfigurationTab = addTab(configurationTabbedPane, LanguageServerBundle.message("language.server.tab.configuration.server"), false);
            if (showServerConfiguration) {
                createConfigurationField(serverConfigurationTab, configuration.isShowProjectConfiguration(),
                        configuration.isShowVSCodeSettings());
            }
            if (showServerInitializationOptions) {
                createInitializationOptionsTabField(serverConfigurationTab);
            }
            if (showServerExperimental) {
                createExperimentalTabField(serverConfigurationTab);
            }
        }

        if (showClientConfiguration) {
            FormPanelBuilder clientConfigurationTab = addTab(configurationTabbedPane, LanguageServerBundle.message("language.server.tab.configuration.client"), false);
            createClientConfigurationField(clientConfigurationTab);
        }
    }

    private void addInstallerTab(@NotNull JBTabbedPane tabbedPane, @NotNull UIConfiguration uiConfiguration) {
        if (!uiConfiguration.isShowInstaller()) {
            return;
        }
        FormPanelBuilder installerTab = addTab(tabbedPane, LanguageServerBundle.message("language.server.tab.installer"), false);
        this.installerPanel = new InstallerPanel(installerTab, canExecuteInstaller,
                ServerInstallerDescriptor.ServerKind.LANGUAGE_SERVER, project);
        Disposer.register(this, installerPanel);
    }

    public void setCommandLineUpdater(@Nullable CommandLineUpdater commandLineUpdater) {
        if (installerPanel != null) {
            this.installerPanel.setCommandLineUpdater(commandLineUpdater);
        }
    }

    /**
     * Sets the language server whose installer the Installer tab runs, which shows when a newer release of what it
     * downloaded is available (#2835).
     *
     * @param languageServerId the id of the language server.
     */
    @ApiStatus.Internal
    public void setInstalledLanguageServer(@NotNull String languageServerId) {
        if (installerPanel != null) {
            installerPanel.setInstalledServerKey(InstalledReleases.languageServerKey(languageServerId));
        }
    }

    public void addPreInstallAction(@NotNull Runnable action) {
        if (installerPanel != null) {
            this.installerPanel.addPreInstallAction(action);
        }
    }

    public void addPostInstallAction(@NotNull Runnable action) {
        if (installerPanel != null) {
            this.installerPanel.addPostInstallAction(action);
        }
    }

    private void addWorkspaceFoldersTab(@NotNull JBTabbedPane tabbedPane, @NotNull UIConfiguration uiConfiguration) {
        if (!uiConfiguration.isShowWorkspaceFolders()) {
            return;
        }
        workspaceFoldersPanel = new WorkspaceFoldersPanel(project, workspaceFolderStrategy);
        workspaceFoldersPanel.addConfigurationListener(this::notifyValidationListeners);
        Disposer.register(this, workspaceFoldersPanel);
        JScrollPane scrollPane = new JBScrollPane(workspaceFoldersPanel);
        tabbedPane.addTab(LanguageServerBundle.message("language.server.tab.workspaceFolders"), scrollPane);
    }

    @Nullable
    public WorkspaceFoldersPanel getWorkspaceFoldersPanel() {
        return workspaceFoldersPanel;
    }

    private void addDebugTab(@NotNull JBTabbedPane tabbedPane,
                             @NotNull UIConfiguration configuration) {
        if (!configuration.isShowDebug()) {
            return;
        }
        FormPanelBuilder debugTab = addTab(tabbedPane, LanguageServerBundle.message("language.server.tab.debug"));

        // Error reporting kind
        createErrorReportingCombo(debugTab);

        // Server trace
        debugTab.addLabeledComponent(LanguageServerBundle.message("language.server.trace"), serverTraceComboBox);

        if (configuration.isShowDebugPortAndSuspend()) {
            // Debug port + suspend
            debugTab
                    .addLabeledComponent(LanguageServerBundle.message("language.server.debug.port"), debugPortField)
                    .addComponent(debugSuspendCheckBox);
        }
    }

    private void createErrorReportingCombo(@NotNull FormPanelBuilder builder) {

        errorReportingKindCombo.setRenderer(BuilderKt.textListCellRenderer(value -> {
            String text = LanguageServerBundle.message("language.server.error.reporting.none");
            if (value != null) {
                switch (value) {
                    case as_notification ->
                            text = LanguageServerBundle.message("language.server.error.reporting.as_notification");
                    case in_log -> text = LanguageServerBundle.message("language.server.error.reporting.in_log");
                }
            }
            return text;
        }));

        var helpLabel = ContextHelpLabel.createWithLink("",
                LanguageServerBundle.message("language.server.error.reporting.context.help.tooltip"),
                LanguageServerBundle.message("language.server.error.reporting.context.help.link"),
                () -> {
                    BrowserUtil.browse("https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#responseMessage");
                });

        JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEFT));
        panel.add(errorReportingKindCombo);
        panel.add(helpLabel);

        builder.addLabeledComponent(LanguageServerBundle.message("language.server.error.reporting"), panel).withoutGapAbove();
    }

    private void createServerNameField(@NotNull FormPanelBuilder builder) {
        serverName = new JBTextField();
        serverName.getDocument().addDocumentListener(createValidationDocumentListener());
        builder.addLabeledComponent(LanguageServerBundle.message("language.server.serverName"), serverName);
    }

    private void createCommandLineField(@NotNull FormPanelBuilder builder) {
        commandLine = new CommandLineWidget();
        commandLine.getDocument().addDocumentListener(createValidationDocumentListener());
        JBScrollPane scrollPane = new JBScrollPane(commandLine);
        scrollPane.setMinimumSize(new Dimension(JBUIScale.scale(600), JBUIScale.scale(100)));
        // As wide as that, whatever the length of the command, which wraps: the form isn't wider with a long one (#2766)
        scrollPane.setPreferredSize(scrollPane.getMinimumSize());
        previewCommandLabel = createPreviewLabelForComponent(scrollPane);
        commandLine.getDocument().addDocumentListener(new DocumentAdapter() {
            @Override
            protected void textChanged(@NotNull DocumentEvent e) {
                updatePreviewCommand();
            }
        });
        var commandLabel = new JBLabel(LanguageServerBundle.message("language.server.command"));
        builder.addLabeledComponent(commandLabel, scrollPane, true);
        builder.addComponent(previewCommandLabel).withoutGapAbove();
        startedServerFields.addAll(List.of(commandLabel, scrollPane, previewCommandLabel));
    }

    private void createInputsField(@NotNull FormPanelBuilder builder) {
        inputsPanel = new InputsTablePanel();
        inputsPanel.addChangeListener(() -> {
            updatePreviewCommand();
            notifyValidationListeners();
        });
        var inputsLabel = new JBLabel(LanguageServerBundle.message("language.server.inputs"));
        builder.addLabeledComponent(inputsLabel, inputsPanel, true);
        inputFields.addAll(List.of(inputsLabel, inputsPanel));
    }

    private void createWorkingDirField(@NotNull FormPanelBuilder builder) {
        // The text field which TextFieldWithBrowseButton creates itself, kept for its placeholder
        workingDirTextField = new ExtendableTextField(10);
        workingDir = new TextFieldWithBrowseButton(workingDirTextField);
        // IntelliJ's own chooser, as the Working directory of a DAP run configuration has it (#2771)
        workingDir.addBrowseFolderListener(new TextBrowseFolderListener(
                IdeFileChoosers.inIdeChooser(FileChooserDescriptorFactory.createSingleFolderDescriptor()), project));
        JLabel previewWorkingDirLabel = createPreviewLabelForComponent(workingDir);
        updatePreviewWorkingDir(workingDir, previewWorkingDirLabel, project);
        var workingDirLabel = new JBLabel(LanguageServerBundle.message("language.server.workingDir"));
        builder.addLabeledComponent(workingDirLabel, workingDir);
        builder.addComponent(previewWorkingDirLabel).withoutGapAbove();
        startedServerFields.addAll(List.of(workingDirLabel, workingDir, previewWorkingDirLabel));
    }

    /**
     * Shows in the empty working directory field where the language server runs without one: with several instances,
     * the root of each instance, and otherwise the project's directory.
     */
    private void updateWorkingDirEmptyText() {
        if (workingDirTextField == null) {
            return;
        }
        workingDirTextField.getEmptyText().setText(LanguageServerBundle.message(hasServerInstances()
                ? "language.server.workingDir.emptyText.instances"
                : "language.server.workingDir.emptyText"));
        workingDirTextField.repaint();
    }

    private void createTransportFields(@NotNull FormPanelBuilder builder) {
        transportFields = new TransportFields();
        transportFields.addTo(builder);
        transportFields.addChangeListener(this::updateCommandFields);
        transportFields.addChangeListener(this::notifyValidationListeners);
        transportFields.getHostField().getDocument().addDocumentListener(createValidationDocumentListener());
    }

    /**
     * Shows the environment variables, the command line and the working directory only for a language server which
     * LSP4IJ starts. Hidden, they keep what was typed.
     */
    private void updateCommandFields() {
        boolean startsLanguageServer = getTransport().startsLanguageServer();
        startedServerFields.forEach(field -> field.setVisible(startsLanguageServer));
        updateInputFields();
        if (!startedServerFields.isEmpty() && startedServerFields.get(0).getParent() instanceof JComponent form) {
            form.revalidate();
            form.repaint();
        }
        swapTransportArgument();
    }

    /**
     * Shows the inputs of the command only for a language server which has some, and which LSP4IJ starts.
     */
    private void updateInputFields() {
        boolean showsInputs = getTransport().startsLanguageServer() && !getInputs().isEmpty();
        inputFields.forEach(field -> field.setVisible(showsInputs));
    }

    /**
     * Swaps the argument of a transport in the command for that of the transport which the user has just chosen, as
     * the template lists them, such as {@code --stdio} for {@code --socket=${port}}. The arguments are matched as
     * whole words, and the one which comes last in the command is replaced. A command which has none of the template's
     * arguments stays as it is, and so does the command when the panel shows a transport itself, as when it loads a
     * template or saved settings.
     */
    private void swapTransportArgument() {
        if (showingTransport || commandLine == null || supportedTransports.isEmpty()) {
            return;
        }
        String argument = getTransportArgument(getTransport().mode());
        if (argument == null) {
            // As for a language server which runs already, whose command isn't used
            return;
        }
        String command = commandLine.getText();
        // The occurrence which ends last, and of those which end there, the longest: an argument is never taken for a
        // shorter one which it contains
        String present = null;
        int start = -1;
        int end = -1;
        for (TransportSupport support : supportedTransports) {
            String candidate = support.argument();
            if (candidate == null || candidate.isBlank()) {
                continue;
            }
            Matcher matcher = Pattern.compile("(?<=^|\\s)" + Pattern.quote(candidate) + "(?=\\s|$)").matcher(command);
            while (matcher.find()) {
                if (matcher.end() > end || matcher.end() == end && matcher.start() < start) {
                    present = candidate;
                    start = matcher.start();
                    end = matcher.end();
                }
            }
        }
        if (present != null && !present.equals(argument)) {
            commandLine.setText(command.substring(0, start) + argument + command.substring(end));
        }
    }

    private @Nullable String getTransportArgument(@NotNull UserDefinedTransport.Mode mode) {
        return supportedTransports.stream()
                .filter(t -> t.mode() == mode)
                .findFirst()
                .map(TransportSupport::argument)
                .orElse(null);
    }

    private void createConfigurationField(@NotNull FormPanelBuilder builder,
                                          boolean showProjectConfiguration,
                                          boolean showVSCodeSettings) {
        // Create the hyperlink "Edit JSON Schema" / "Associate with JSON Schema".
        editJsonSchemaAction = new HyperlinkLabel(LanguageServerBundle.message("language.server.configuration.json.schema.associate"));
        JPanel headerPanel = new JPanel(new FlowLayout(FlowLayout.LEFT));
        headerPanel.add(expandConfigurationCheckBox);
        headerPanel.add(editJsonSchemaAction);

        builder.addLabeledComponent(LanguageServerBundle.message("language.server.configuration"), headerPanel);
        editJsonSchemaAction.addHyperlinkListener(e -> {
            var dialog = new EditJsonSchemaDialog(project, configurationSchemaContent);
            dialog.show();
            if (dialog.isOK()) {
                // Associate the Server / Configuration editor with the new JSON content
                this.setConfigurationSchemaContent(dialog.getJsonSchemaContent());
            }
        });

        // Create the Server / Configuration Json editor
        configurationWidget = new SchemaBackedJsonTextField(project);
        if (!showProjectConfiguration) {
            builder.addComponentFillVertically(configurationWidget).withoutGapAbove();
            return;
        }
        createProjectConfigurationField(builder, configurationWidget, showVSCodeSettings);
    }

    /**
     * Adds the editor of the configuration of the project in the place of the editor of the configuration of all
     * projects, with a choice above them which shows the one or the other: both take the room which the configuration
     * has, and the expanding and the JSON Schema above them apply to both.
     */
    private void createProjectConfigurationField(@NotNull FormPanelBuilder builder,
                                                 @NotNull SchemaBackedJsonTextField allProjectsWidget,
                                                 boolean showVSCodeSettings) {
        projectConfigurationWidget = new SchemaBackedJsonTextField(project);
        var cards = new CardLayout();
        var editors = new JPanel(cards);
        editors.add(allProjectsWidget, ALL_PROJECTS_CARD);
        editors.add(projectConfigurationWidget, THIS_PROJECT_CARD);

        var allProjects = new JBRadioButton(LanguageServerBundle.message("language.server.configuration.scope.all.projects"), true);
        var thisProject = new JBRadioButton(LanguageServerBundle.message("language.server.configuration.scope.this.project"));
        var scope = new ButtonGroup();
        scope.add(allProjects);
        scope.add(thisProject);
        var hint = new JBLabel();
        hint.setFont(JBUI.Fonts.smallFont());
        hint.setForeground(UIUtil.getContextHelpForeground());
        // Shortened with an ellipsis in a narrow LSP console, rather than widening it
        hint.setMinimumSize(JBUI.emptySize());
        // With "This project", how the configuration of the project is merged, and with "All projects", that this
        // project has one of its own, which the language servers of this project get over the one shown
        Runnable updateHint = () -> {
            String hintText = thisProject.isSelected()
                    ? LanguageServerBundle.message("language.server.configuration.scope.this.project.hint")
                    : ProjectLanguageServerSettings.hasJsonValue(projectConfigurationWidget.getText())
                    ? LanguageServerBundle.message("language.server.configuration.scope.all.projects.overridden")
                    : null;
            hint.setText(hintText);
            hint.setToolTipText(hintText);
            hint.setVisible(hintText != null);
        };
        updateHint.run();
        thisProject.addItemListener(e -> {
            cards.show(editors, thisProject.isSelected() ? THIS_PROJECT_CARD : ALL_PROJECTS_CARD);
            updateHint.run();
        });
        projectConfigurationWidget.addDocumentListener(new com.intellij.openapi.editor.event.DocumentListener() {
            @Override
            public void documentChanged(@NotNull com.intellij.openapi.editor.event.DocumentEvent event) {
                updateHint.run();
            }
        });

        var choices = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        choices.add(allProjects);
        choices.add(Box.createHorizontalStrut(JBUI.scale(20)));
        choices.add(thisProject);
        var scopePanel = new JPanel(new BorderLayout(JBUI.scale(20), 0));
        scopePanel.add(choices, BorderLayout.WEST);
        scopePanel.add(hint, BorderLayout.CENTER);
        builder.addComponent(scopePanel);
        if (showVSCodeSettings && project != null) {
            var vsCodeSettings = VSCodeSettings.getInstance(project);
            var newHint = new VSCodeSettingsHint(vsCodeSettings::openFile, vsCodeSettings::setUsed);
            thisProject.addItemListener(e -> newHint.setThisProject(thisProject.isSelected()));
            vsCodeSettingsHint = newHint;
            builder.addComponent(vsCodeSettingsHint);
        }
        builder.addComponentFillVertically(editors).withoutGapAbove();
    }

    private void createInitializationOptionsTabField(@NotNull FormPanelBuilder builder) {
        initializationOptionsWidget = new JsonTextField(project);
        builder.addLabeledComponentFillVertically(LanguageServerBundle.message("language.server.initializationOptions"), initializationOptionsWidget);
    }

    private void createExperimentalTabField(@NotNull FormPanelBuilder builder) {
        experimentalWidget = new JsonTextField(project);
        builder.addLabeledComponentFillVertically(LanguageServerBundle.message("language.server.experimental"), experimentalWidget);
    }

    private void createClientConfigurationField(@NotNull FormPanelBuilder builder) {
        clientConfigurationWidget = new JsonTextField(project);
        clientConfigurationWidget.setJsonFilename(LSPClientConfigurationJsonSchemaFileProvider.CLIENT_SETTINGS_JSON_FILE_NAME);
        builder.addLabeledComponentFillVertically(LanguageServerBundle.message("language.server.configuration"), clientConfigurationWidget);
    }

    public JBTextField getServerName() {
        return serverName;
    }

    public @Nullable Map<String, String> getUserEnvironmentVariables() {
        return environmentVariables != null ? environmentVariables.getEnvs() : null;
    }

    public boolean isIncludeSystemEnvironmentVariables() {
        return environmentVariables != null && environmentVariables.getEnvData().isPassParentEnvs();
    }

    public void setEnvData(@Nullable EnvironmentVariablesData envData) {
        if (environmentVariables != null && envData != null) {
            environmentVariables.setEnvData(envData);
        }
    }

    public @Nullable EnvironmentVariablesData getEnvData() {
        return environmentVariables != null ? environmentVariables.getEnvData() : null;
    }

    public @Nullable CommandLineWidget getCommandLineWidget() {
        return commandLine;
    }

    public @Nullable String getCommandLine() {
        return commandLine != null ? commandLine.getText() : null;
    }

    public void setCommandLine(@Nullable String commandLine) {
        if (this.commandLine == null) {
            return;
        }
        this.commandLine.setText(commandLine != null ? commandLine : "");
    }

    /**
     * Returns the inputs of the command, which it takes as {@code ${input:id}}. It may be called from any thread.
     *
     * @return the inputs of the command, empty if it has none.
     */
    public @NotNull List<UserDefinedInput> getInputs() {
        return inputsPanel != null ? inputsPanel.getInputs() : List.of();
    }

    /**
     * Returns the values of the inputs of the command, by their id, without those which are empty.
     *
     * @return the values of the inputs which have one, by their id.
     */
    public @NotNull Map<String, String> getInputValues() {
        return inputsPanel != null ? inputsPanel.getValues() : Map.of();
    }

    /**
     * Shows the inputs of the command, with their values, below the command.
     *
     * @param inputs the inputs of the command.
     * @param values the values of the inputs, by their id.
     */
    public void setInputs(@NotNull List<UserDefinedInput> inputs, @NotNull Map<String, String> values) {
        if (inputsPanel == null) {
            return;
        }
        inputsPanel.setInputs(inputs, values);
        updateInputFields();
        if (inputsPanel.getParent() instanceof JComponent form) {
            form.revalidate();
            form.repaint();
        }
    }

    /**
     * Sets the value of an input of the command, as an installer does.
     *
     * @param id    the id of the input.
     * @param value the value of the input.
     * @return true if the command has an input of that id, and false otherwise.
     */
    public boolean setInputValue(@NotNull String id, @NotNull String value) {
        return inputsPanel != null && inputsPanel.setValue(id, value);
    }

    public @Nullable String getWorkingDir() {
        return workingDir != null ? workingDir.getText() : null;
    }

    public void setWorkingDir(@Nullable String workingDir) {
        if (this.workingDir == null) {
            return;
        }
        this.workingDir.setText(workingDir != null ? workingDir : "");
    }

    /**
     * Shows what the template of the language server says of its transports.
     *
     * @param supportedTransports the transports which the template lists, empty if it lists none.
     */
    public void setSupportedTransports(@NotNull List<TransportSupport> supportedTransports) {
        this.supportedTransports = List.copyOf(supportedTransports);
        if (transportFields != null) {
            showingTransport = true;
            try {
                transportFields.setSupportedTransports(supportedTransports);
            } finally {
                showingTransport = false;
            }
        }
    }

    /**
     * Returns how LSP4IJ talks to the language server, as the server tab shows it.
     *
     * @return how LSP4IJ talks to the language server.
     */
    public @NotNull UserDefinedTransport getTransport() {
        return transportFields != null ? transportFields.getTransport() : UserDefinedTransport.STDIO;
    }

    /**
     * Shows how LSP4IJ talks to the language server in the server tab.
     *
     * @param transport how LSP4IJ talks to the language server.
     */
    public void setTransport(@NotNull UserDefinedTransport transport) {
        if (transportFields != null) {
            showingTransport = true;
            try {
                transportFields.setTransport(transport);
            } finally {
                showingTransport = false;
            }
        }
    }

    public ServerMappingsPanel getMappingsPanel() {
        return mappingsPanel;
    }

    public @Nullable String getConfigurationContent() {
        return configurationWidget != null ? configurationWidget.getText() : null;
    }

    public void setConfigurationContent(@Nullable String configurationContent) {
        if (configurationWidget == null) {
            return;
        }
        configurationWidget.setText(configurationContent != null ? configurationContent : "");
        configurationWidget.setCaretPosition(0);
    }

    /**
     * Returns the configuration of the language server for the project, as its editor shows it.
     *
     * @return the configuration of the project, empty if it has none, or null if the panel doesn't show it.
     */
    public @Nullable String getProjectConfigurationContent() {
        return projectConfigurationWidget != null ? projectConfigurationWidget.getText() : null;
    }

    /**
     * Shows the configuration of the language server for the project in its editor, if the panel shows it.
     *
     * @param projectConfigurationContent the configuration of the project, or null if it has none.
     */
    public void setProjectConfigurationContent(@Nullable String projectConfigurationContent) {
        if (projectConfigurationWidget == null) {
            return;
        }
        projectConfigurationWidget.setText(projectConfigurationContent != null ? projectConfigurationContent : "");
        projectConfigurationWidget.setCaretPosition(0);
    }

    public boolean isExpandConfiguration() {
        return expandConfigurationCheckBox.isSelected();
    }

    public void setExpandConfiguration(boolean expandConfiguration) {
        expandConfigurationCheckBox.setSelected(expandConfiguration);
    }

    public @Nullable String getConfigurationSchemaContent() {
        return configurationSchemaContent;
    }

    public void setConfigurationSchemaContent(@Nullable String configurationSchemaContent) {
        this.configurationSchemaContent = configurationSchemaContent;
        if (configurationWidget == null) {
            return;
        }
        if (configurationSchemaContent != null && StringUtils.isNotBlank(configurationSchemaContent)) {
            configurationWidget.associateWithJsonSchema(configurationSchemaContent);
            if (projectConfigurationWidget != null) {
                projectConfigurationWidget.associateWithJsonSchema(configurationSchemaContent);
            }
            editJsonSchemaAction.setHyperlinkText(LanguageServerBundle.message("language.server.configuration.json.schema.edit"));
        } else {
            configurationWidget.resetJsonSchema();
            if (projectConfigurationWidget != null) {
                projectConfigurationWidget.resetJsonSchema();
            }
            editJsonSchemaAction.setHyperlinkText(LanguageServerBundle.message("language.server.configuration.json.schema.associate"));
        }
    }

    /**
     * Returns the editor of the configuration of all projects, which Compare with template edits as the user does
     * (#2604).
     *
     * @return the editor of the configuration, or null if the panel doesn't show it.
     */
    public @Nullable JsonTextField getConfigurationWidget() {
        return configurationWidget;
    }

    /**
     * Returns the editor of the initialization options, which Compare with template edits as the user does (#2604).
     *
     * @return the editor of the initialization options, or null if the panel doesn't show it.
     */
    public @Nullable JsonTextField getInitializationOptionsWidget() {
        return initializationOptionsWidget;
    }

    /**
     * Returns the editor of the client configuration, which Compare with template edits as the user does (#2604).
     *
     * @return the editor of the client configuration, or null if the panel doesn't show it.
     */
    public @Nullable JsonTextField getClientConfigurationWidget() {
        return clientConfigurationWidget;
    }

    /**
     * Returns the editor of the installer, which Compare with template edits as the user does (#2604).
     *
     * @return the editor of the installer, or null if the panel doesn't show it.
     */
    public @Nullable JsonTextField getInstallerConfigurationWidget() {
        return installerPanel != null ? installerPanel.getInstallerConfigurationWidget() : null;
    }

    public @Nullable String getInitializationOptionsContent() {
        return initializationOptionsWidget != null ? initializationOptionsWidget.getText() : null;
    }

    public void setInitializationOptionsContent(@Nullable String initializationOptionsContent) {
        if (initializationOptionsWidget == null) {
            return;
        }
        initializationOptionsWidget.setText(initializationOptionsContent != null ? initializationOptionsContent : "");
        initializationOptionsWidget.setCaretPosition(0);
    }

    public @Nullable String getExperimentalContent() {
        return experimentalWidget != null ? experimentalWidget.getText() : null;
    }

    public void setExperimentalContent(@Nullable String experimentalContent) {
        if (experimentalWidget == null) {
            return;
        }
        experimentalWidget.setText(experimentalContent != null ? experimentalContent : "");
        experimentalWidget.setCaretPosition(0);
    }

    public @Nullable String getClientConfigurationContent() {
        return clientConfigurationWidget != null ? clientConfigurationWidget.getText() : null;
    }

    public void setClientConfigurationContent(@Nullable String clientConfigurationContent) {
        if (clientConfigurationWidget == null) {
            return;
        }
        clientConfigurationWidget.setText(clientConfigurationContent != null ? clientConfigurationContent : "");
        clientConfigurationWidget.setCaretPosition(0);
    }

    public @Nullable String getInstallerConfigurationContent() {
        return installerPanel != null ? installerPanel.getInstallerConfigurationWidget().getText() : null;
    }

    public void setInstallerConfigurationContent(@Nullable String installerConfigurationContent) {
        if (installerPanel == null) {
            return;
        }
        var installerConfigurationWidget = installerPanel.getInstallerConfigurationWidget();
        installerConfigurationWidget.setText(installerConfigurationContent != null ? installerConfigurationContent : "");
        installerConfigurationWidget.setCaretPosition(0);
    }

    public void setWorkspaceFolderStrategyConfiguration(@Nullable String workspaceFolderStrategyConfiguration) {
        if (workspaceFoldersPanel == null) {
            // As the tab would hold it, so that the settings of the language server show it unchanged
            this.workspaceFolderStrategyConfiguration = WorkspaceFoldersPanel.toJsonConfiguration(workspaceFolderStrategyConfiguration);
            notifyValidationListeners();
        } else {
            workspaceFoldersPanel.setJsonConfiguration(workspaceFolderStrategyConfiguration);
        }
        updateWorkingDirEmptyText();
    }

    /**
     * Returns the workspace folder configuration: the JSON of the Workspace Folders tab, or without the tab, the
     * configuration which was set, as the tab would hold it.
     *
     * @return the workspace folder configuration, or null if there is none.
     */
    public @Nullable String getWorkspaceFolderStrategyConfiguration() {
        return workspaceFoldersPanel != null ? workspaceFoldersPanel.getJsonConfiguration() : workspaceFolderStrategyConfiguration;
    }

    /**
     * Returns an error for each JSON field whose content is not valid JSON, in tab order.
     *
     * <p>The content is parsed with the lenient Gson parser which reads it when the language server uses it,
     * so what that parser accepts (comments before or in the value for instance) stays valid, and so does an empty
     * field. Nothing may follow the value, not even a comment, which that parser refuses there, but after a
     * {@code null}, which it doesn't check: comments may follow a null, and nothing else, as the conflict markers of a
     * merge, which the folder of a language server which a project shares would be refused for.</p>
     *
     * @return an error for each JSON field whose content is not valid JSON.
     */
    public @NotNull List<ValidationInfo> validateJsonFields() {
        List<ValidationInfo> errors = new ArrayList<>();
        // The language server reads these four once their variables, such as $PROJECT_DIR$, are expanded
        addJsonError("language.server.validation.json.configuration", getConfigurationContent(), true, errors);
        int errorCount = errors.size();
        addJsonError("language.server.validation.json.projectConfiguration", getProjectConfigurationContent(), true, errors);
        if (errors.size() == errorCount && ProjectLanguageServerSettings.isNotAJsonObject(getProjectConfigurationContent())) {
            // Merged key by key over the configuration of all projects. Comments alone are no configuration
            errors.add(new ValidationInfo(LanguageServerBundle.message("language.server.validation.json.projectConfiguration.object")));
        }
        addJsonError("language.server.validation.json.initializationOptions",
                getInitializationOptionsContent(),
                true,
                errors);
        addJsonError("language.server.validation.json.experimental", getExperimentalContent(), true, errors);
        addJsonError("language.server.validation.json.clientConfiguration",
                getClientConfigurationContent(),
                false,
                errors);
        addJsonError("language.server.validation.json.installer", getInstallerConfigurationContent(), false, errors);
        addJsonError("language.server.validation.json.workspaceFolders",
                workspaceFoldersPanel != null ? workspaceFoldersPanel.getJsonConfiguration() : null,
                false,
                errors);
        return errors;
    }

    /**
     * Sets whether another language server has a name, which the name field then refuses: two language servers of the
     * same name can't be told apart, neither in the settings nor in the LSP Consoles (#2770). By default, none has.
     *
     * @param nameTaken whether another language server has the given name, trimmed.
     */
    public void setNameTaken(@NotNull Predicate<String> nameTaken) {
        this.nameTaken = nameTaken;
    }

    /**
     * Adds a listener which runs when a field checked by {@link #validateFields()} changes.
     *
     * @param listener the listener.
     */
    public void addValidationListener(@NotNull Runnable listener) {
        validationListeners.add(listener);
    }

    private void notifyValidationListeners() {
        validationListeners.forEach(Runnable::run);
    }

    private @NotNull DocumentListener createValidationDocumentListener() {
        return new DocumentAdapter() {
            @Override
            protected void textChanged(@NotNull DocumentEvent e) {
                notifyValidationListeners();
            }
        };
    }

    /**
     * Returns every problem of the fields this panel shows, each on its field: an empty server name, no command for a
     * language server which LSP4IJ starts, an empty required input of the command, a port which can't be used, and
     * content which isn't valid JSON. A socket for a language server whose template lists only the standard input and
     * output is a warning, and so is the standard input and output for one whose template lists only socket modes. A
     * name which another language server has, as {@link #setNameTaken(Predicate)} tells, is an error. The New Language
     * Server dialog and the settings page both check with it.
     *
     * @return every problem of the shown fields, empty if there is none.
     */
    public @NotNull List<ValidationInfo> validateFields() {
        List<ValidationInfo> problems = new ArrayList<>();
        if (serverName != null && serverName.getText().isBlank()) {
            problems.add(new ValidationInfo(
                    LanguageServerBundle.message("new.language.server.dialog.validation.serverName.must.be.set"), serverName));
        } else if (serverName != null && nameTaken.test(serverName.getText().trim())) {
            // As the settings page refuses it as the name of a language server (#2770)
            problems.add(new ValidationInfo(LanguageServerBundle.messageHtmlBody(
                    "new.language.server.dialog.validation.serverName.taken", serverName.getText().trim()), serverName));
        }
        // A language server which runs already is not started, so it needs no command
        if (commandLine != null && commandLine.getText().isBlank() && getTransport().startsLanguageServer()) {
            problems.add(new ValidationInfo(
                    LanguageServerBundle.message("new.language.server.dialog.validation.commandLine.must.be.set"), commandLine));
        }
        var environmentProblem = validateEnvironmentVariables();
        if (environmentProblem != null) {
            problems.add(environmentProblem);
        }
        problems.addAll(validateInputs());
        var transportProblem = validateTransport();
        if (transportProblem != null) {
            problems.add(transportProblem);
        }
        // Also next to an error of the transport, which it may explain, as when the template's command has no ${port}
        var templateWarning = transportFields != null ? transportFields.validateForTemplate() : null;
        if (templateWarning != null) {
            problems.add(templateWarning);
        }
        problems.addAll(validateJsonFields());
        return problems;
    }

    /**
     * Returns a problem when an environment variable isn't written as {@code NAME=value}. IntelliJ's field drops such
     * an entry without a word, and its text without any {@code =} entirely. A language server which runs already
     * hides the field, as LSP4IJ doesn't start it, so its environment variables are not checked.
     *
     * @return the problem of the environment variables, or null if each is written as {@code NAME=value} or isn't used.
     */
    public @Nullable ValidationInfo validateEnvironmentVariables() {
        if (environmentVariables == null || !getTransport().startsLanguageServer()) {
            return null;
        }
        var field = environmentVariables.getComponent();
        String text = field.getText();
        // Split as EnvVariablesTable.parseEnvsFromText does: by lines, or else by the semicolons that aren't escaped
        return Arrays.stream(text.split(text.contains("\n") ? "\n" : "(?<!\\\\);"))
                .map(String::trim)
                .filter(entry -> !entry.isEmpty() && !isNameAndValue(entry))
                .findFirst()
                .map(entry -> new ValidationInfo(
                        LanguageServerBundle.messageHtmlBody("language.server.validation.environment.variable", entry), field))
                .orElse(null);
    }

    /**
     * Returns whether the entry has a name before its first {@code =} which isn't escaped, as IntelliJ's field reads it.
     */
    private static boolean isNameAndValue(@NotNull String entry) {
        int equals = entry.indexOf('=');
        while (equals > 0 && entry.charAt(equals - 1) == '\\') {
            equals = entry.indexOf('=', equals + 1);
        }
        return equals > 0;
    }

    /**
     * Returns an error for each required input which the command takes and which is empty, on the table of the inputs,
     * unless the installer of the language server sets it: the language server couldn't start. A language server which
     * runs already doesn't use its command, so its inputs are not checked.
     *
     * @return an error for each required input which the command takes and which is empty, in the order of the table.
     */
    public @NotNull List<ValidationInfo> validateInputs() {
        if (inputsPanel == null || commandLine == null || !getTransport().startsLanguageServer()) {
            return List.of();
        }
        Set<String> taken = CommandUtils.getInputReferences(commandLine.getText());
        Map<String, String> values = inputsPanel.getValues();
        return inputsPanel.getInputs().stream()
                .filter(input -> !input.optional() && !input.filledByInstaller() && taken.contains(input.id())
                        && CommandUtils.isEmptyInputValue(values.get(input.id())))
                .map(input -> new ValidationInfo(
                        LanguageServerBundle.message("language.server.validation.input.empty", input.description()),
                        inputsPanel.getTable()))
                .toList();
    }

    /**
     * Returns an error when the transport can't be used: a language server which runs already needs its port, a fixed
     * port isn't 0, and the command of a language server on a port which LSP4IJ chooses takes it as
     * {@value UserDefinedTransport#PORT_MACRO}, or the language server never learns it. Else it returns a warning when
     * the command takes {@value UserDefinedTransport#PORT_MACRO} with stdio, which gives no port: the language server
     * gets the text as it is. It is a warning, which doesn't block OK or Apply, as the command may give the text to a
     * shell of its own, as in {@code sh -c '…'}.
     *
     * @return the error of the transport, else its warning, or null if there is neither.
     */
    public @Nullable ValidationInfo validateTransport() {
        if (transportFields == null) {
            return null;
        }
        var error = transportFields.validate();
        if (error != null) {
            return error;
        }
        var transport = transportFields.getTransport();
        if (transport.mode() != UserDefinedTransport.Mode.STDIO && transport.startsLanguageServer() && transport.port() == 0
                // an empty command has an error of its own
                && commandLine != null && !commandLine.getText().isBlank()
                && !commandLine.getText().contains(UserDefinedTransport.PORT_MACRO)) {
            return new ValidationInfo(LanguageServerBundle.message("language.server.validation.socket.port.macro",
                    UserDefinedTransport.PORT_MACRO), commandLine);
        }
        var instancesError = hasServerInstances() ? transportFields.validateForServerInstances() : null;
        if (instancesError != null) {
            return instancesError;
        }
        if (transport.mode() == UserDefinedTransport.Mode.STDIO
                && commandLine != null && commandLine.getText().contains(UserDefinedTransport.PORT_MACRO)) {
            return new ValidationInfo(LanguageServerBundle.message("language.server.validation.stdio.port.macro",
                    UserDefinedTransport.PORT_MACRO), commandLine).asWarning().withOKEnabled();
        }
        return null;
    }

    /**
     * Returns true if the workspace folder configuration asks for several language server instances.
     */
    private boolean hasServerInstances() {
        var configuration = getWorkspaceFolderStrategyConfiguration();
        if (configuration == null) {
            return false;
        }
        var strategy = new ConfigurableWorkspaceFolderStrategy();
        try {
            strategy.configure(configuration);
        } catch (RuntimeException e) {
            // A value of the wrong type, which the JSON editor marks, gives no instances
            return false;
        }
        return strategy.hasServerInstances();
    }

    private void addJsonError(@NotNull @PropertyKey(resourceBundle = BUNDLE) String fieldKey,
                              @Nullable String content,
                              boolean expanded,
                              @NotNull List<ValidationInfo> errors) {
        if (StringUtils.isBlank(content)) {
            return;
        }
        String reason = jsonError(content);
        if (reason == null && expanded && content.contains("$")) {
            // A value can be valid JSON only until its variables are expanded, as with a Windows path in a string
            String expandedReason = jsonError(resolveCommandLine(content, project));
            if (expandedReason != null) {
                reason = LanguageServerBundle.message("language.server.validation.json.expanded", expandedReason);
            }
        }
        if (reason != null) {
            String message = LanguageServerBundle.message("language.server.validation.json.invalid",
                    LanguageServerBundle.message(fieldKey),
                    reason);
            // No component: an error bound to a field only shows on the tab of that field,
            // and the new language server dialog opens on the Server tab
            errors.add(new ValidationInfo(message));
        }
    }

    /**
     * Returns why the content is not valid JSON, or null if it is: as the folder of a language server which a project
     * shares checks its files (#2588), so that a field accepts what the folder can keep, and nothing which it would be
     * refused for once exported to it, as a {@code null} with conflict markers after it, which Gson's parser accepts.
     */
    private static @Nullable String jsonError(@NotNull String content) {
        return LanguageServerFolderReader.jsonError(content);
    }

    public JBCheckBox getDebugSuspendCheckBox() {
        return debugSuspendCheckBox;
    }

    public PortField getDebugPortField() {
        return debugPortField;
    }

    public ComboBox<ServerTrace> getServerTraceComboBox() {
        return serverTraceComboBox;
    }

    public ComboBox<ErrorReportingKind> getErrorReportingKindCombo() {
        return errorReportingKindCombo;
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

    @Override
    public void dispose() {
        if (configurationWidget != null) {
            // Only release the schema provider slot; the virtual file is
            // about to be garbage-collected, so renaming it is unnecessary
            // and would call LSPIJUtils.getFile() which requires a
            // non-blocking read action that cannot run on the EDT.
            configurationWidget.releaseJsonSchemaIndex();
        }
        if (projectConfigurationWidget != null) {
            projectConfigurationWidget.releaseJsonSchemaIndex();
        }
        // InstallerPanel and WorkspaceFoldersPanel are automatically disposed via Disposer.register
    }

}
