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
package com.redhat.devtools.lsp4ij.launching.ui;

import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileChooser.FileChooser;
import com.intellij.openapi.fileChooser.FileChooserDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.DocumentAdapter;
import com.intellij.ui.HyperlinkLabel;
import com.intellij.util.ui.FormBuilder;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.installation.CommandLineUpdater;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.settings.UIConfiguration;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateBase;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import com.redhat.devtools.lsp4ij.server.definition.launching.TransportSupport;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.settings.ui.LanguageServerPanel;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.text.JTextComponent;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.io.IOException;
import java.util.*;
import java.util.List;

import static com.redhat.devtools.lsp4ij.LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID;

/**
 * New language server dialog.
 */
public class NewLanguageServerDialog extends DialogWrapper {

    private final Project project;

    private LanguageServerPanel languageServerPanel;
    private LanguageServerTemplate currentTemplate = null;
    // The values of the loaded template, as they were before the user changed anything in the dialog, which a server
    // created from it stores for a later update from the template (#2604)
    private @Nullable LanguageServerTemplateBase templateBase;
    // what LSP4IJ couldn't use in the loaded template
    private List<String> templateProblems = List.of();
    // Opens the instructions of the template, its README.md: one instance, which DialogWrapper finds again
    private final Action helpAction = new AbstractAction() {
        @Override
        public void actionPerformed(ActionEvent e) {
            if (hasInstructions()) {
                ShowInstructionDialog dialog = new ShowInstructionDialog(currentTemplate, project);
                dialog.show();
            }
        }
    };
    // The help button, which DialogWrapper creates for the help action on the left of the dialog
    private @Nullable JButton helpButton;
    private @Nullable UserDefinedLanguageServerDefinition createdDefinition;

    public NewLanguageServerDialog(@NotNull Project project) {
        super(project);
        this.project = project;
        super.setTitle(LanguageServerBundle.message("new.language.server.dialog.title"));
        init();
        initValidation();
        updateHelpButton();
    }

    private static String getCommandLine(LanguageServerTemplate entry) {
        StringBuilder command = new StringBuilder();
        if (entry.getProgramArgs() != null) {
            if (!command.isEmpty()) {
                command.append(' ');
            }
            command.append(entry.getProgramArgs());
        }
        return command.toString();
    }

    @Override
    protected @Nullable JComponent createCenterPanel() {
        FormBuilder builder = FormBuilder
                .createFormBuilder();

        // Template combo
        createTemplatePanel(builder);
        // Create server name,  command line, mappings, configuration UI
        this.languageServerPanel = new LanguageServerPanel(builder, null, createUIConfiguration(), false, project);
        Disposer.register(getDisposable(), languageServerPanel);
        languageServerPanel.setCommandLineUpdater(new CommandLineUpdater() {
            @Override
            public String getCommandLine() {
                return languageServerPanel.getCommandLine();
            }

            @Override
            public void setCommandLine(String commandLine) {
                ApplicationManager.getApplication().invokeLater(() -> setInstalledCommandLine(commandLine));
            }

            @Override
            public boolean setInput(@NotNull String id, @NotNull String value) {
                return setInstalledInput(id, value);
            }
        });

        // Add validation
        addValidator(this.languageServerPanel.getServerName());
        var commandLine = this.languageServerPanel.getCommandLineWidget();
        if (commandLine != null) {
            addValidator(commandLine);
        }
        // A value of an input, which is in a table, not a text field
        this.languageServerPanel.addValidationListener(super::initValidation);

        JPanel panel = new JPanel(new BorderLayout());
        panel.add(builder.getPanel(), BorderLayout.CENTER);
        panel.setPreferredSize(new Dimension(300, 500));
        return panel;
    }

    /**
     * Sets the command which an installer gives the language server, and the transport to use with it: the installer's
     * command is written for the standard input and output, unless it takes the port, or the template says that the
     * language server talks LSP only over a socket.
     *
     * @param commandLine the command which the installer sets.
     */
    void setInstalledCommandLine(@Nullable String commandLine) {
        languageServerPanel.setCommandLine(commandLine);
        var supportedTransports = currentTemplate != null ? currentTemplate.getSupportedTransports() : List.<TransportSupport>of();
        languageServerPanel.setTransport(languageServerPanel.getTransport().forInstalledCommand(commandLine, supportedTransports));
    }

    /**
     * Sets the value of an input of the command, as an installer does with its {@code setInput} task, and leaves the
     * command as it is (#2368). The installer runs off the event dispatch thread, so the value shows a moment later;
     * whether the command has the input is known at once, from the inputs of the template, which the installer can't
     * change.
     *
     * @param id    the id of the input.
     * @param value the value of the input.
     * @return true if the command has an input of that id, and false otherwise.
     */
    boolean setInstalledInput(@NotNull String id, @NotNull String value) {
        if (languageServerPanel.getInputs().stream().noneMatch(input -> input.id().equals(id))) {
            return false;
        }
        ApplicationManager.getApplication().invokeLater(() -> languageServerPanel.setInputValue(id, value));
        return true;
    }

    private UIConfiguration createUIConfiguration() {
        UIConfiguration configuration = new UIConfiguration();

        // Server tab configuration
        configuration.setShowServerName(true);
        configuration.setShowCommandLine(true);

        // Mappings tab configuration
        configuration.setServerMappingsEditable(true);

        // Configuration tab configuration
        configuration.setShowServerConfiguration(true);
        configuration.setShowServerInitializationOptions(true);
        configuration.setShowServerExperimental(true);
        configuration.setShowClientConfiguration(true);

        // Debug tab configuration
        configuration.setShowDebug(false);

        // Installer tab configuration
        configuration.setShowInstaller(true);

        return configuration;
    }

    private void createTemplatePanel(@NotNull FormBuilder builder) {
        JPanel templatePanel = new JPanel(new FlowLayout(FlowLayout.LEFT));
        // Create "Choose template..." hyperlink
        final var selectTemplateHyperLink =  new HyperlinkLabel(LanguageServerBundle.message("new.language.server.dialog.choose.template"));
        selectTemplateHyperLink.addHyperlinkListener(e -> {
            openChooseTemplatePopup(selectTemplateHyperLink);
        });
        templatePanel.add(selectTemplateHyperLink);
        // or
        templatePanel.add(new JLabel(DAPBundle.message("dap.settings.editor.server.factory.or")));
        // Create "Import template..." hyperlink
        final var importTemplateHyperLink =  new HyperlinkLabel(LanguageServerBundle.message("new.language.server.dialog.import.template"));
        importTemplateHyperLink.addHyperlinkListener(e -> {
            importTemplate(importTemplateHyperLink);
        });
        templatePanel.add(importTemplateHyperLink);
        builder.addLabeledComponent(LanguageServerBundle.message("new.language.server.dialog.template"), templatePanel);
    }

    private void openChooseTemplatePopup(@NotNull Component button) {
        var searchTemplatePopupUI = new ChooseLanguageServerTemplatePopupUI(this::loadFromTemplate);
        searchTemplatePopupUI.show(button);
    }

    private void importTemplate(@Nullable Component parentComponent) {
        var template = chooseAndImportTemplate(project, parentComponent);
        if (template != null) {
            loadFromTemplate(template);
        }
    }

    /**
     * Prompts the user to choose an extracted template folder containing {@code template.json}.
     *
     * @param project the project, or null.
     * @return the chosen template folder, or null if cancelled.
     */
    @ApiStatus.Internal
    public static @Nullable VirtualFile chooseTemplateFolder(@Nullable Project project) {
        FileChooserDescriptor fileChooserDescriptor = new FileChooserDescriptor(false, true,
                false, false, false, false);
        fileChooserDescriptor.setTitle(LanguageServerBundle.message("new.language.server.dialog.export.template.title"));
        fileChooserDescriptor.setDescription(LanguageServerBundle.message("new.language.server.dialog.export.template.description"));
        return FileChooser.chooseFile(fileChooserDescriptor, project, null);
    }

    /**
     * Prompts the user to choose a template folder and imports it using {@link LanguageServerTemplateManager},
     * displaying an error dialog parented to {@code parentComponent} if import fails.
     */
    @ApiStatus.Internal
    public static @Nullable LanguageServerTemplate chooseAndImportTemplate(@Nullable Project project,
                                                                           @Nullable Component parentComponent) {
        VirtualFile virtualFile = chooseTemplateFolder(project);
        return importTemplate(virtualFile, parentComponent, project);
    }

    /**
     * Imports a template from the given folder, returning null quietly when {@code virtualFile} is null (chooser
     * cancelled) and displaying an error dialog parented to {@code parentComponent} if import fails.
     */
    @ApiStatus.Internal
    public static @Nullable LanguageServerTemplate importTemplate(
            @Nullable VirtualFile virtualFile,
            @Nullable Component parentComponent,
            @Nullable Project project) {
        if (virtualFile == null) {
            return null;
        }
        try {
            LanguageServerTemplate template = LanguageServerTemplateManager.getInstance().importServerTemplate(virtualFile);
            if (template == null) {
                showImportError(LanguageServerBundle.message("new.language.server.dialog.import.template.error.description"),
                        parentComponent, project);
                return null;
            }
            return template;
        } catch (IOException ex) {
            showImportError(ex.getLocalizedMessage(), parentComponent, project);
        }
        return null;
    }

    private static void showImportError(@Nullable String message,
                                        @Nullable Component parentComponent,
                                        @Nullable Project project) {
        String title = LanguageServerBundle.message("new.language.server.dialog.import.template.error.title");
        String effectiveMessage = StringUtils.isNotBlank(message)
                ? message
                : LanguageServerBundle.message("new.language.server.dialog.import.template.error.description");
        Notifications.Bus.notify(
                new Notification(LSP4IJ_GENERAL_NOTIFICATIONS_ID, title, effectiveMessage, NotificationType.ERROR),
                project);
        if (parentComponent != null && parentComponent.isShowing()) {
            Messages.showErrorDialog(parentComponent, effectiveMessage, title);
        } else {
            Messages.showErrorDialog(project, effectiveMessage, title);
        }
    }

    @Override
    protected @NotNull Action getHelpAction() {
        return helpAction;
    }

    /**
     * Returns true if the current template has instructions, the content of its README.md.
     */
    private boolean hasInstructions() {
        return currentTemplate != null && StringUtils.isNotBlank(currentTemplate.getDescription());
    }

    @Override
    protected @NotNull JButton createHelpButton(@NotNull Insets insets) {
        helpButton = super.createHelpButton(insets);
        return helpButton;
    }

    /**
     * Returns the help button: the one that DialogWrapper creates on the left of the dialog, or else the button of the
     * help action among the others.
     */
    private @Nullable JButton getHelpButton() {
        return helpButton != null ? helpButton : getButton(helpAction);
    }

    /**
     * Shows the help button, which opens the instructions of the template, only for a template which has some.
     */
    private void updateHelpButton() {
        JButton button = getHelpButton();
        if (button != null) {
            button.setVisible(hasInstructions());
        }
    }

    /**
     * Returns true if the help button, which opens the instructions of the template, shows.
     */
    @TestOnly
    boolean isHelpButtonVisible() {
        JButton button = getHelpButton();
        return button != null && button.isVisible();
    }

    public void loadFromTemplate(@NotNull LanguageServerTemplate template) {
        tryLoadFromTemplate(template);
    }

    /**
     * Returns the mappings which the dialog shows, as the language server would get them.
     *
     * @return the mappings, languages first.
     */
    @ApiStatus.Internal
    public @NotNull List<ServerMappingSettings> getMappings() {
        return languageServerPanel.getMappingsPanel().getAllMappings();
    }

    /**
     * Replaces the mappings which the dialog shows, as those which a template gave.
     *
     * @param mappings the mappings.
     */
    @ApiStatus.Internal
    public void setMappings(@NotNull List<ServerMappingSettings> mappings) {
        languageServerPanel.getMappingsPanel().setMappings(mappings);
    }

    @ApiStatus.Internal
    public boolean tryLoadFromTemplate(@NotNull LanguageServerTemplate template) {
        // A template which needs a newer LSP4IJ, which would misread it, isn't loaded (#2090)
        String refusal = template.checkMinLsp4ijVersion();
        if (refusal != null) {
            Messages.showErrorDialog(project,
                    refusal,
                    LanguageServerBundle.message("new.server.dialog.template.needs.newer.lsp4ij.title"));
            return false;
        }
        this.currentTemplate = template;
        templateBase = template != LanguageServerTemplate.NEW_TEMPLATE ? LanguageServerTemplateBase.of(template) : null;
        // Update name
        var serverName = this.languageServerPanel.getServerName();
        serverName.setText(template.getName() != null ? template.getName() : "");

        // Update server Url
        languageServerPanel.setServerUrl(template.getUrl());

        // Update command
        String command = getCommandLine(template);
        languageServerPanel.setCommandLine(command);
        languageServerPanel.setWorkingDir(template.getWorkingDir());
        languageServerPanel.setEnvData(template.getEnvData());
        languageServerPanel.setTransport(getTransport(template));
        languageServerPanel.setSupportedTransports(template.getSupportedTransports());
        languageServerPanel.setInputs(template.getInputs(), Map.of());
        templateProblems = template.getProblems();

        // Update mappings
        var mappingsPanel = this.languageServerPanel.getMappingsPanel();
        mappingsPanel.refreshMappings(template);

        // Update server configuration + expand
        languageServerPanel.setConfigurationContent(template.getConfiguration());
        this.languageServerPanel.setExpandConfiguration(template.isExpandConfiguration());

        // Update server configuration JSON Schema
        this.languageServerPanel.setConfigurationSchemaContent(template.getConfigurationSchema());

        // Update initialization options
        this.languageServerPanel.setInitializationOptionsContent(template.getInitializationOptions());

        // Update experimental
        this.languageServerPanel.setExperimentalContent(template.getExperimental());

        // Update client configuration
        this.languageServerPanel.setClientConfigurationContent(template.getClientConfiguration());

        // Update installer configuration
        this.languageServerPanel.setInstallerConfigurationContent(template.getInstallerConfiguration());

        // Update workspace folder configuration
        this.languageServerPanel.setWorkspaceFolderStrategyConfiguration(template.getWorkspaceFolderConfiguration());

        updateHelpButton();
        return true;
    }

    @ApiStatus.Internal
    public void setServerName(@NotNull String serverName) {
        this.languageServerPanel.getServerName().setText(serverName);
    }

    @ApiStatus.Internal
    public @Nullable UserDefinedLanguageServerDefinition getCreatedDefinition() {
        return createdDefinition;
    }

    /**
     * Returns the transport which a language server created from the template starts with: the template's socket, and
     * without one, for a language server which the template says talks LSP only over a socket, the first socket mode
     * which it lists, on a port which LSP4IJ chooses, or which the user gives for a language server which runs already.
     */
    private static @NotNull UserDefinedTransport getTransport(@NotNull LanguageServerTemplate template) {
        var transport = template.getTransport();
        var supportedTransports = template.getSupportedTransports();
        if (transport.mode() != UserDefinedTransport.Mode.STDIO
                || !TransportSupport.talksOnlyOverASocket(supportedTransports)) {
            return transport;
        }
        return new UserDefinedTransport(supportedTransports.get(0).mode(), null, 0);
    }

    @Override
    public JComponent getPreferredFocusedComponent() {
        return this.languageServerPanel.getServerName();
    }

    @Override
    protected @NotNull List<ValidationInfo> doValidateAll() {
        var problems = languageServerPanel.validateFields();
        // A field shows its problem only as an outline, with the message on hover, so the messages are also listed
        // below the fields, where the dialog shows the problems of no field
        var listed = new ArrayList<>(problems);
        problems.stream()
                .filter(problem -> problem.component != null)
                .map(problem -> problem.warning
                        ? new ValidationInfo(problem.message).asWarning().withOKEnabled()
                        : new ValidationInfo(problem.message))
                .forEach(listed::add);
        // What LSP4IJ couldn't use in the template is told below the fields too, without blocking OK
        templateProblems.forEach(problem -> listed.add(new ValidationInfo(problem).asWarning().withOKEnabled()));
        return listed;
    }

    @Override
    protected Action @NotNull [] createActions() {
        return new Action[]{getOKAction(), getCancelAction(), getHelpAction()};
    }


    @Override
    protected void doOKAction() {
        super.doOKAction();

        String serverId = UUID.randomUUID().toString();
        List<ServerMappingSettings> mappingSettings = this.languageServerPanel.getMappingsPanel().getAllMappings();

        // Register language server and mappings definition
        String templateId = currentTemplate != null && currentTemplate != LanguageServerTemplate.NEW_TEMPLATE ? currentTemplate.getId() : null;
        String serverName = this.languageServerPanel.getServerName().getText();
        String serverUrl = this.languageServerPanel.getServerUrl();
        String commandLine = this.languageServerPanel.getCommandLine();
        Map<String, String> userEnvironmentVariables = this.languageServerPanel.getUserEnvironmentVariables();
        boolean includeSystemEnvironmentVariables = this.languageServerPanel.isIncludeSystemEnvironmentVariables();
        String configuration = this.languageServerPanel.getConfigurationContent();
        boolean expandConfiguration = this.languageServerPanel.isExpandConfiguration();
        String configurationSchema = this.languageServerPanel.getConfigurationSchemaContent();
        String initializationOptions = this.languageServerPanel.getInitializationOptionsContent();
        String experimental = this.languageServerPanel.getExperimentalContent();
        String clientConfiguration = this.languageServerPanel.getClientConfigurationContent();
        String installerConfiguration = this.languageServerPanel.getInstallerConfigurationContent();
        String workspaceFolderStrategyConfiguration = this.languageServerPanel.getWorkspaceFolderStrategyConfiguration();
        String workingDir = this.languageServerPanel.getWorkingDir();

        UserDefinedLanguageServerDefinition definition = new UserDefinedLanguageServerDefinition(serverId,
                templateId,
                serverName,
                serverUrl,
                "",
                commandLine != null ? commandLine : "",
                workingDir,
                userEnvironmentVariables != null ? userEnvironmentVariables : Collections.emptyMap(),
                includeSystemEnvironmentVariables,
                configuration,
                expandConfiguration,
                configurationSchema,
                initializationOptions,
                experimental,
                clientConfiguration,
                installerConfiguration,
                workspaceFolderStrategyConfiguration != null ? workspaceFolderStrategyConfiguration : "");
        definition.setUrl(this.languageServerPanel.getServerUrl());
        definition.setTransport(this.languageServerPanel.getTransport());
        definition.setInputs(this.languageServerPanel.getInputs());
        definition.setInputValues(this.languageServerPanel.getInputValues());
        this.createdDefinition = definition;
        // The values of the template, as it had them when it was loaded, whatever the user changed in the dialog: a
        // later update from the template merges what the template changed since with what the user changed (#2604)
        definition.setTemplateBase(templateId != null ? templateBase : null);
        LanguageServersRegistry.getInstance().addServerDefinition(project, definition, mappingSettings);
    }

    private void addValidator(JTextComponent textComponent) {
        textComponent.getDocument().addDocumentListener(new DocumentAdapter() {
            @Override
            protected void textChanged(@NotNull DocumentEvent e) {
                NewLanguageServerDialog.super.initValidation();
            }
        });
    }

    @Override
    protected void dispose() {
        this.languageServerPanel.dispose();
        super.dispose();
    }

}
