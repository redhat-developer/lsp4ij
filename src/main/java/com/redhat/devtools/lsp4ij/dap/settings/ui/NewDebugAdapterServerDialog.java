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
package com.redhat.devtools.lsp4ij.dap.settings.ui;

import com.google.common.collect.Streams;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.fileChooser.FileChooser;
import com.intellij.openapi.fileChooser.FileChooserDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.DocumentAdapter;
import com.intellij.ui.HyperlinkLabel;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateBase;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateManager;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.project.PortableCommand;
import com.redhat.devtools.lsp4ij.project.ProjectDebugAdapterModel;
import com.redhat.devtools.lsp4ij.project.ProjectDebugAdapters;
import com.redhat.devtools.lsp4ij.project.ServerStoreChoice;
import com.redhat.devtools.lsp4ij.project.StoredInRow;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import com.redhat.devtools.lsp4ij.ui.FormPanelBuilder;
import com.redhat.devtools.lsp4ij.ui.IdeFileChoosers;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.annotations.VisibleForTesting;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.text.JTextComponent;
import java.awt.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.redhat.devtools.lsp4ij.LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID;

/**
 * New Debug Adapter Server dialog.
 */
public class NewDebugAdapterServerDialog extends DialogWrapper {

    private final Project project;

    private DebugAdapterServerPanel debugAdapterServerPanel;
    private UserDefinedDebugAdapterServerDefinition createdServer;
    // The id of the template which the fields were loaded from, which the created debug adapter keeps (#2604)
    private @Nullable String templateId;
    // The values of that template, as it has them now, whatever the user changes in the dialog: a later update from the
    // template merges what the template changed since with what the user changed (#2604)
    private @Nullable DAPTemplateBase templateBase;
    // Where the debug adapter is stored: in the settings of the IDE, or in the project, which shares it (#2588)
    private ServerStoreChoice storeChoice;
    // Why the last OK couldn't store the debug adapter in the project, which the dialog tells among the problems of its
    // fields, which its validation would otherwise replace, until the user changes the name or the choice; null if none
    private @Nullable String storeFailure;
    // What LSP4IJ couldn't use in the template which the fields were loaded from, as a socket mode which it doesn't
    // know, which the dialog tells as warnings, as the dialog of a new language server does
    private @NotNull List<String> templateProblems = List.of();

    public NewDebugAdapterServerDialog(@Nullable Project project) {
        super(project);
        this.project = project;
        super.setTitle(DAPBundle.message("new.debug.adapter.dialog.title"));
        init();
        initValidation();
    }

    private static String getCommandLine(DAPTemplate entry) {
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
        FormPanelBuilder builder = new FormPanelBuilder();

        // Template combo
        createTemplateCombo(builder);
        storeChoice = new ServerStoreChoice(project, false);
        builder.addLabeledComponent(ServerStoreChoice.getLabel(), storeChoice.getComponent());
        // Create server name,  command line, mappings, configuration UI
        this.debugAdapterServerPanel = new DebugAdapterServerPanel(builder, null, DebugAdapterServerPanel.EditionMode.NEW_USER_DEFINED, project);
        debugAdapterServerPanel.setServerId("");
        debugAdapterServerPanel.setCommandLineUpdater(new DebugCommandLineUpdater(debugAdapterServerPanel));

        // Add validation
        addValidator(this.debugAdapterServerPanel.getServerNameField());
        // The name of the folder of the debug adapter in the project, which the choice shows, follows its name
        this.debugAdapterServerPanel.getServerNameField().getDocument().addDocumentListener(new DocumentAdapter() {
            @Override
            protected void textChanged(@NotNull DocumentEvent e) {
                storeChoice.setName(debugAdapterServerPanel.getServerNameField().getText());
                storeFailure = null;
            }
        });
        storeChoice.addChoiceListener(() -> storeFailure = null);
        addValidator(this.debugAdapterServerPanel.getCommandLineWidget());

        JPanel panel = new JPanel(new BorderLayout());
        panel.add(builder.getPanel(), BorderLayout.CENTER);
        return panel;
    }

    private void createTemplateCombo(FormPanelBuilder builder) {
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEFT));
        // Create "Choose template..." hyperlink
        final var chooseTemplateHyperLink = new HyperlinkLabel(DAPBundle.message("new.debug.adapter.dialog.choose.template"));
        chooseTemplateHyperLink.addHyperlinkListener(e -> openChooseTemplatePopup(chooseTemplateHyperLink));
        panel.add(chooseTemplateHyperLink);
        // or
        panel.add(new JLabel(DAPBundle.message("dap.settings.editor.server.factory.or")));
        // Create "Import template..." hyperlink, as the dialog of a new language server has
        final var importTemplateHyperLink = new HyperlinkLabel(DAPBundle.message("new.debug.adapter.dialog.import.template"));
        importTemplateHyperLink.addHyperlinkListener(e -> importTemplate(importTemplateHyperLink));
        panel.add(importTemplateHyperLink);
        builder.addLabeledComponent(DAPBundle.message("new.debug.adapter.dialog.template"), panel);
    }

    private void importTemplate(@Nullable Component parentComponent) {
        var template = importTemplate(chooseTemplateFolder(project), parentComponent, project);
        if (template != null) {
            loadImportedTemplate(template);
        }
    }

    /**
     * Fills the fields of the dialog from the given imported template, with a name which no other user-defined debug
     * adapter has.
     *
     * @param template the imported template.
     * @return false if the template needs a newer LSP4IJ, and wasn't loaded, else true.
     */
    @VisibleForTesting
    boolean loadImportedTemplate(@NotNull DAPTemplate template) {
        if (!tryLoadFromTemplate(template)) {
            return false;
        }
        String uniqueName = allocateUniqueServerName(project, template.getName());
        if (!uniqueName.isEmpty()) {
            debugAdapterServerPanel.getServerNameField().setText(uniqueName);
        }
        return true;
    }

    /**
     * Prompts the user to choose a folder of a debug adapter template, with {@code template.json} and the
     * {@code launch*.json} and {@code attach*.json} files.
     *
     * @param project the project, or null.
     * @return the chosen folder, or null if cancelled.
     */
    @ApiStatus.Internal
    public static @Nullable VirtualFile chooseTemplateFolder(@Nullable Project project) {
        return FileChooser.chooseFile(createTemplateFolderDescriptor(), project, null);
    }

    /**
     * Returns the descriptor of the chooser of a template folder: a single folder, in IntelliJ's own chooser, as for a
     * language server ({@link IdeFileChoosers#templateFolder}), rather than the native dialog of macOS and Windows,
     * which doesn't show the description.
     *
     * @return the descriptor.
     */
    @VisibleForTesting
    static @NotNull FileChooserDescriptor createTemplateFolderDescriptor() {
        return IdeFileChoosers.templateFolder(DAPBundle.message("new.debug.adapter.dialog.import.template.title"),
                DAPBundle.message("new.debug.adapter.dialog.import.template.description"));
    }

    /**
     * Imports a debug adapter template from the given folder, returning null quietly when {@code templateFolder} is
     * null (chooser cancelled), and showing an error dialog parented to {@code parentComponent}, and a notification,
     * if the import fails, which say why, as for a template which needs a newer LSP4IJ, or a file of the folder which
     * isn't valid, which they name.
     *
     * @param templateFolder  the folder of the template, or null.
     * @param parentComponent the component which the error dialog is parented to, or null.
     * @param project         the project, or null.
     * @return the template, or null if none was chosen or it couldn't be imported.
     */
    @ApiStatus.Internal
    public static @Nullable DAPTemplate importTemplate(@Nullable VirtualFile templateFolder,
                                                       @Nullable Component parentComponent,
                                                       @Nullable Project project) {
        if (templateFolder == null) {
            return null;
        }
        try {
            return DAPTemplateManager.getInstance().importServerTemplate(templateFolder);
        } catch (IOException ex) {
            showImportError(ex.getLocalizedMessage(), parentComponent, project);
        }
        return null;
    }

    private static void showImportError(@Nullable String message,
                                        @Nullable Component parentComponent,
                                        @Nullable Project project) {
        String title = DAPBundle.message("new.debug.adapter.dialog.import.template.error.title");
        String effectiveMessage = StringUtils.isNotBlank(message)
                ? message
                : DAPBundle.message("new.debug.adapter.dialog.import.template.error.description");
        Notifications.Bus.notify(
                new Notification(LSP4IJ_GENERAL_NOTIFICATIONS_ID, title, effectiveMessage, NotificationType.ERROR),
                project);
        if (parentComponent != null && parentComponent.isShowing()) {
            Messages.showErrorDialog(parentComponent, effectiveMessage, title);
        } else {
            Messages.showErrorDialog(project, effectiveMessage, title);
        }
    }

    /**
     * Lets the user choose the folder of a debug adapter template, and returns the New Debug Adapter Server dialog
     * filled from it, with a name which no other user-defined debug adapter has, which the user confirms before the
     * debug adapter is created.
     *
     * @param project         the project, or null.
     * @param parentComponent the component which an error dialog is parented to, or null.
     * @return the dialog, not shown yet, or null if no folder was chosen or the template couldn't be imported.
     */
    @ApiStatus.Internal
    public static @Nullable NewDebugAdapterServerDialog chooseAndCreateImportedDialog(@Nullable Project project,
                                                                                      @Nullable Component parentComponent) {
        return createImportedDialog(project, chooseTemplateFolder(project), parentComponent);
    }

    /**
     * Returns the New Debug Adapter Server dialog filled from the debug adapter template of the given folder, with a
     * name which no other user-defined debug adapter has ({@link #chooseAndCreateImportedDialog}).
     *
     * @param project         the project, or null.
     * @param templateFolder  the folder of the template, or null.
     * @param parentComponent the component which an error dialog is parented to, or null.
     * @return the dialog, not shown yet, or null if no folder was given or the template couldn't be imported.
     */
    @ApiStatus.Internal
    public static @Nullable NewDebugAdapterServerDialog createImportedDialog(@Nullable Project project,
                                                                             @Nullable VirtualFile templateFolder,
                                                                             @Nullable Component parentComponent) {
        DAPTemplate template = importTemplate(templateFolder, parentComponent, project);
        if (template == null) {
            return null;
        }
        var dialog = new NewDebugAdapterServerDialog(project);
        if (!dialog.loadImportedTemplate(template)) {
            Disposer.dispose(dialog.getDisposable());
            return null;
        }
        return dialog;
    }

    /**
     * Returns the given name, or, if a user-defined debug adapter of the IDE or of the project has it already, the name
     * followed by the first number from 2 which none has, as {@code "Go Delve (2)"}.
     *
     * @param project  the project, whose shared debug adapters are taken too, or null.
     * @param baseName the name of the template, or null.
     * @return the name, or an empty string for a blank one.
     */
    @VisibleForTesting
    static @NotNull String allocateUniqueServerName(@Nullable Project project, @Nullable String baseName) {
        String trimmed = baseName != null ? baseName.trim() : "";
        if (trimmed.isEmpty()) {
            return "";
        }
        Set<String> existingNames = new HashSet<>();
        for (var debugAdapter : DebugAdapterManager.getInstance().getDebugAdapterServers()) {
            if (debugAdapter instanceof UserDefinedDebugAdapterServerDefinition) {
                existingNames.add(debugAdapter.getDisplayName());
            }
        }
        // And those which the project shares in .lsp4ij/dap (#2588), which the settings list too, as for a language
        // server
        if (project != null && !project.isDisposed()) {
            for (var debugAdapter : ProjectDebugAdapters.getSnapshot(project).getDebugAdapterServers()) {
                existingNames.add(debugAdapter.getDisplayName());
            }
        }
        if (!existingNames.contains(trimmed)) {
            return trimmed;
        }
        int suffix = 2;
        String candidate;
        do {
            candidate = trimmed + " (" + suffix + ")";
            suffix++;
        } while (existingNames.contains(candidate));
        return candidate;
    }

    private void openChooseTemplatePopup(@NotNull Component button) {
        var searchTemplatePopupUI = new ChooseDebugServerTemplatePopupUI(this::loadFromTemplate);
        searchTemplatePopupUI.show(button);
    }

    @VisibleForTesting
    void loadFromTemplate(@NotNull DAPTemplate template) {
        tryLoadFromTemplate(template);
    }

    /**
     * Fills the fields of the dialog from the given template.
     *
     * @param template the template.
     * @return false if the template needs a newer LSP4IJ, and wasn't loaded, else true.
     */
    @VisibleForTesting
    boolean tryLoadFromTemplate(@NotNull DAPTemplate template) {
        // A template which needs a newer LSP4IJ, which would misread it, isn't loaded (#2090)
        String refusal = template.checkMinLsp4ijVersion();
        if (refusal != null) {
            Notifications.Bus.notify(new Notification(LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                    LanguageServerBundle.message("new.server.dialog.template.needs.newer.lsp4ij.title"),
                    refusal, NotificationType.ERROR));
            return false;
        }
        // None for DAPTemplate.NONE, which has no id
        templateId = StringUtils.isNotBlank(template.getId()) ? template.getId() : null;
        templateBase = templateId != null ? DAPTemplateBase.of(template) : null;
        if (templateId == null) {
            // The template whose installer it has, as the settings of the IDE give a debug adapter stored without a
            // template id as they load it: an imported debug adapter, as an export of one made from a template, is
            // linked to that template at once, rather than after the next start of the IDE (#2858)
            templateId = DAPTemplateManager.findTemplateIdOfInstaller(template.getInstallerConfiguration());
        }
        // Before the name, whose change validates the fields again
        templateProblems = template.getProblems();
        // Update name
        var serverName = this.debugAdapterServerPanel.getServerNameField();
        serverName.setText(template.getName() != null ? template.getName() : "");
        // Update server Url
        debugAdapterServerPanel.setServerUrl(template.getUrl());

        // Update command, with the transport which the "socket" of the template gives, as the folder of a debug adapter
        // of a project has it, and without one, which no bundled template has, the transport which the command and the
        // ready pattern give (#2563)
        String command = getCommandLine(template);
        this.debugAdapterServerPanel.setTransport(template.getTransport() != null
                ? template.getTransport()
                : UserDefinedDebugAdapterServerDefinition.inferTransport(command, template.getConnectTimeout(),
                template.getDebugServerReadyPattern()));
        this.debugAdapterServerPanel.setCommandLine(command);
        this.debugAdapterServerPanel.setEnvData(template.getEnvData());

        // Update wait for trace
        this.debugAdapterServerPanel.getDebugServerWaitStrategyPanel().update(null,
                template.getConnectTimeout(),
                template.getDebugServerReadyPattern());

        // Update mappings
        var mappingsPanel = this.debugAdapterServerPanel.getMappingsPanel();
        List<ServerMappingSettings> mappings = new ArrayList<>(template.getLanguageMappings());
        mappings.addAll(template.getFileTypeMappings());
        mappingsPanel.setMappings(mappings);

        // Update launch/attach configuration
        debugAdapterServerPanel.refreshLaunchConfigurations(template.getLaunchConfigurations());

        // Attach (JSON path (ex:$port))
        debugAdapterServerPanel.setAttachAddress(StringUtils.isNotBlank(template.getAttachAddress()) ? template.getAttachAddress() : "");
        debugAdapterServerPanel.setAttachPort(StringUtils.isNotBlank(template.getAttachPort()) ? template.getAttachPort() : "");
        debugAdapterServerPanel.setAttachStartServer(template.isAttachStartServer());

        // Update installer
        debugAdapterServerPanel.setInstallerConfiguration(template.getInstallerConfiguration());
        return true;
    }

    @Override
    public JComponent getPreferredFocusedComponent() {
        return this.debugAdapterServerPanel.getServerNameField();
    }

    @Override
    protected @NotNull List<ValidationInfo> doValidateAll() {
        List<ValidationInfo> validations = new ArrayList<>();
        addValidationInfo(validateServerName(), validations);
        addValidationInfo(debugAdapterServerPanel.validateTransport(), validations);
        // What LSP4IJ couldn't use in the template, without blocking OK
        templateProblems.forEach(problem -> validations.add(new ValidationInfo(problem).asWarning().withOKEnabled()));
        if (storeChoice.isProjectChosen()) {
            // As the trust may have changed since the dialog opened
            String unavailable = ServerStoreChoice.whyNotIn(project);
            if (unavailable != null) {
                validations.add(new ValidationInfo(unavailable));
            }
        }
        if (storeFailure != null) {
            // OK tries again, as once the user saved a file of the folder
            validations.add(new ValidationInfo(storeFailure).withOKEnabled());
        }
        return validations;
    }

    private void addValidationInfo(ValidationInfo validationInfo, List<ValidationInfo> validations) {
        if (validationInfo == null) {
            return;
        }
        validations.add((validationInfo));
    }

    private ValidationInfo validateServerName() {
        var serverName = this.debugAdapterServerPanel.getServerNameField();
        if (serverName.getText().isBlank()) {
            String errorMessage = DAPBundle.message("new.debug.adapter.dialog.validation.serverName.must.be.set");
            return new ValidationInfo(errorMessage, serverName);
        }
        return null;
    }


    @Override
    protected Action @NotNull [] createActions() {
        return new Action[]{getOKAction(), getCancelAction()};
    }


    @Override
    protected void doOKAction() {
        if (storeChoice.isProjectChosen()) {
            // The dialog stays open if the folder can't be written, with what the user typed
            if (createInProject()) {
                super.doOKAction();
            }
            return;
        }
        super.doOKAction();
        createdServer = createDefinition();
        DebugAdapterManager.getInstance().addDebugAdapterServer(createdServer);
    }

    /**
     * Creates the debug adapter in the project, which shares it in {@code .lsp4ij/dap}, as the user chose: its folder is
     * written, and it is registered. A project which can no longer store it, as one which isn't trusted any more, or a
     * folder which can't be written, is told in the dialog. The user chooses first how its command names its program,
     * if it has a path of this machine.
     *
     * @return true if the debug adapter was created.
     */
    private boolean createInProject() {
        String unavailable = ServerStoreChoice.whyNotIn(project);
        if (project == null || unavailable != null) {
            // Which the validation of the fields tells too, as long as it holds
            setErrorText(unavailable);
            return false;
        }
        var projectAdapters = ProjectDebugAdapters.getInstance(project);
        // The environment belongs to this machine, which the project doesn't share: its workspace keeps it (#2815)
        var environment = debugAdapterServerPanel.getEnvData();
        var definition = createDefinition();
        var builder = ProjectDebugAdapterModel.of(definition).toBuilder();
        if (!PortableCommand.ask(project, definition.getDisplayName(), definition.getCommandLine(), environment,
                builder::command)) {
            return false;
        }
        var model = builder.build();
        ProjectDebugAdapters.CreateResult result;
        try {
            result = projectAdapters.create(model, environment);
        } catch (RuntimeException e) {
            // Registered, as a listener cancelled what it does, which goes on up: the debug adapter stays, with its
            // folder, and the dialog closes, as another OK would create another one
            var created = projectAdapters.getDebugAdapterServer(model.id());
            if (created != null) {
                createdServer = created;
                super.doOKAction();
            }
            throw e;
        }
        if (result.failure() != null) {
            storeFailure = LanguageServerBundle.message("new.server.dialog.store.in.project.failed",
                    result.failure().reason(StoredInRow.folderText(project, result.folder())));
            setErrorText(storeFailure);
            return false;
        }
        createdServer = result.definition();
        return true;
    }

    /**
     * Returns the debug adapter which the fields of the dialog describe, with a new id.
     */
    private @NotNull UserDefinedDebugAdapterServerDefinition createDefinition() {
        String serverId = UUID.randomUUID().toString();
        // Register language server and mappings definition
        String serverName = this.debugAdapterServerPanel.getServerName();
        String serverUrl = this.debugAdapterServerPanel.getServerUrl();
        Map<String, String> userEnvironmentVariables = this.debugAdapterServerPanel.getEnvData().getEnvs();
        boolean includeSystemEnvironmentVariables = this.debugAdapterServerPanel.getEnvData().isPassParentEnvs();
        String commandLine = this.debugAdapterServerPanel.getCommandLine();
        int connectTimeout = this.debugAdapterServerPanel.getDebugServerWaitStrategyPanel().getConnectTimeout();
        String trackTrace = this.debugAdapterServerPanel.getDebugServerWaitStrategyPanel().getTrace();
        var launchConfigurations = this.debugAdapterServerPanel.getLaunchConfigurations();
        var mappingsPanel = debugAdapterServerPanel.getMappingsPanel();
        String attachAddress = debugAdapterServerPanel.getAttachAddress();
        String attachPort = debugAdapterServerPanel.getAttachPort();
        boolean attachStartServer = debugAdapterServerPanel.isAttachStartServer();
        String installerConfiguration = debugAdapterServerPanel.getInstallerConfiguration();
        var definition = new UserDefinedDebugAdapterServerDefinition(serverId,
                serverName,
                commandLine,
                mappingsPanel.getLanguageMappings(),
                Streams.concat(mappingsPanel.getFileTypeMappings().stream(),
                                mappingsPanel.getFileNamePatternMappings().stream())
                        .toList());
        definition.setUrl(serverUrl);
        definition.setUserEnvironmentVariables(userEnvironmentVariables);
        definition.setIncludeSystemEnvironmentVariables(includeSystemEnvironmentVariables);
        definition.setConnectTimeout(connectTimeout);
        definition.setDebugServerReadyPattern(trackTrace);
        definition.setTransport(debugAdapterServerPanel.getTransport());
        definition.setLaunchConfigurations(launchConfigurations);
        definition.setAttachAddress(attachAddress);
        definition.setAttachPort(attachPort);
        definition.setAttachStartServer(attachStartServer);
        definition.setInstallerConfiguration(installerConfiguration);
        definition.setTemplateId(templateId);
        definition.setTemplateBase(templateBase);
        return definition;
    }

    private void addValidator(JTextComponent textComponent) {
        textComponent.getDocument().addDocumentListener(new DocumentAdapter() {
            @Override
            protected void textChanged(@NotNull DocumentEvent e) {
                NewDebugAdapterServerDialog.super.initValidation();
            }
        });
    }

    @Override
    protected void dispose() {
        this.debugAdapterServerPanel.dispose();
        super.dispose();
    }

    @VisibleForTesting
    @NotNull DebugAdapterServerPanel getDebugAdapterServerPanel() {
        return debugAdapterServerPanel;
    }

    @Nullable
    public UserDefinedDebugAdapterServerDefinition getCreatedServer() {
        return createdServer;
    }

    @TestOnly
    @NotNull ServerStoreChoice getStoreChoice() {
        return storeChoice;
    }
}
