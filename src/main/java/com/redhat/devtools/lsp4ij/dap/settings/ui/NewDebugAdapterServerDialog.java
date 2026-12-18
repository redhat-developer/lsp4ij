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
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.ui.DocumentAdapter;
import com.intellij.ui.HyperlinkLabel;
import com.intellij.util.ui.FormBuilder;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateBase;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.text.JTextComponent;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
        FormBuilder builder = FormBuilder
                .createFormBuilder();

        // Template combo
        createTemplateCombo(builder);
        // Create server name,  command line, mappings, configuration UI
        this.debugAdapterServerPanel = new DebugAdapterServerPanel(builder, null, DebugAdapterServerPanel.EditionMode.NEW_USER_DEFINED, project);
        debugAdapterServerPanel.setServerId("");
        debugAdapterServerPanel.setCommandLineUpdater(new DebugCommandLineUpdater(debugAdapterServerPanel));

        // Add validation
        addValidator(this.debugAdapterServerPanel.getServerNameField());
        addValidator(this.debugAdapterServerPanel.getCommandLineWidget());

        JPanel panel = new JPanel(new BorderLayout());
        panel.add(builder.getPanel(), BorderLayout.CENTER);
        return panel;
    }

    private void createTemplateCombo(FormBuilder builder) {
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEFT));
        // Create "Choose template..." hyperlink
        final var chooseTemplateHyperLink = new HyperlinkLabel(DAPBundle.message("new.debug.adapter.dialog.choose.template"));
        chooseTemplateHyperLink.addHyperlinkListener(e -> openChooseTemplatePopup(chooseTemplateHyperLink));
        panel.add(chooseTemplateHyperLink, BorderLayout.WEST);
        builder.addLabeledComponent(DAPBundle.message("new.debug.adapter.dialog.template"), panel);
    }

    private void openChooseTemplatePopup(@NotNull Component button) {
        var searchTemplatePopupUI = new ChooseDebugServerTemplatePopupUI(this::loadFromTemplate);
        searchTemplatePopupUI.show(button);
    }

    @VisibleForTesting
    void loadFromTemplate(@NotNull DAPTemplate template) {
        // A template which needs a newer LSP4IJ, which would misread it, isn't loaded (#2090)
        String refusal = template.checkMinLsp4ijVersion();
        if (refusal != null) {
            Notifications.Bus.notify(new Notification(LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                    LanguageServerBundle.message("new.server.dialog.template.needs.newer.lsp4ij.title"),
                    refusal, NotificationType.ERROR));
            return;
        }
        // None for DAPTemplate.NONE, which has no id
        templateId = StringUtils.isNotBlank(template.getId()) ? template.getId() : null;
        templateBase = templateId != null ? DAPTemplateBase.of(template) : null;
        // Update name
        var serverName = this.debugAdapterServerPanel.getServerNameField();
        serverName.setText(template.getName() != null ? template.getName() : "");
        // Update server Url
        debugAdapterServerPanel.setServerUrl(template.getUrl());

        // Update command, with the transport which it and the ready pattern of the template give, as for a template
        // without "socket", which no bundled template has: the dialog doesn't take the socket of a template yet (#2563)
        String command = getCommandLine(template);
        this.debugAdapterServerPanel.setTransport(UserDefinedDebugAdapterServerDefinition.inferTransport(command,
                template.getConnectTimeout(), template.getDebugServerReadyPattern()));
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
        super.doOKAction();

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
        createdServer = new UserDefinedDebugAdapterServerDefinition(serverId,
                serverName,
                commandLine,
                mappingsPanel.getLanguageMappings(),
                Streams.concat(mappingsPanel.getFileTypeMappings().stream(),
                                mappingsPanel.getFileNamePatternMappings().stream())
                        .toList());
        createdServer.setUrl(serverUrl);
        createdServer.setUserEnvironmentVariables(userEnvironmentVariables);
        createdServer.setIncludeSystemEnvironmentVariables(includeSystemEnvironmentVariables);
        createdServer.setConnectTimeout(connectTimeout);
        createdServer.setDebugServerReadyPattern(trackTrace);
        createdServer.setTransport(debugAdapterServerPanel.getTransport());
        createdServer.setLaunchConfigurations(launchConfigurations);
        createdServer.setAttachAddress(attachAddress);
        createdServer.setAttachPort(attachPort);
        createdServer.setAttachStartServer(attachStartServer);
        createdServer.setInstallerConfiguration(installerConfiguration);
        createdServer.setTemplateId(templateId);
        createdServer.setTemplateBase(templateBase);
        DebugAdapterManager.getInstance().addDebugAdapterServer(createdServer);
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

    @Nullable
    public UserDefinedDebugAdapterServerDefinition getCreatedServer() {
        return createdServer;
    }
}
