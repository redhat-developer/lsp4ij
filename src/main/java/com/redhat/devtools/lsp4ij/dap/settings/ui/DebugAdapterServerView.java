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

import com.google.common.collect.Streams;
import com.intellij.diff.requests.SimpleDiffRequest;
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComponentValidator;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.ui.IdeBorderFactory;
import com.intellij.ui.components.ActionLink;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.JBUI;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.settings.ui.DescriptionPanel;
import com.redhat.devtools.lsp4ij.settings.ui.ServerMappingsPanel;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateManager;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterStore;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import com.redhat.devtools.lsp4ij.templates.TemplateComparison;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import javax.swing.*;
import javax.swing.border.TitledBorder;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * UI view to define a Debug Adapter Server.
 */
public class DebugAdapterServerView implements Disposable {

    private final DebugAdapterServerNameProvider debugAdapterServerNameProvider;
    private final boolean isUserDefined;
    private final Project project;

    public interface DebugAdapterServerNameProvider {
        String getDisplayName();
    }

    private final JPanel myMainPanel;
    private final @NotNull DebugAdapterServerDefinition debugAdapterServer;

    private DebugAdapterServerPanel debugAdapterServerPanel;

    private ServerMappingsPanel mappingPanel;

    // Compare with template, for a user-defined debug adapter created from a template (#2604), or null
    private @Nullable ActionLink compareWithTemplateLink;

    // The field which shows the problem of the transport, or null (#2563)
    private @Nullable JComponent transportProblemComponent;

    public DebugAdapterServerView(@NotNull DebugAdapterServerDefinition debugAdapterServer,
                                  @Nullable DebugAdapterServerView.DebugAdapterServerNameProvider dapDescriptorFactoryNameProvider,
                                  @NotNull Project project) {
        this.project = project;
        this.debugAdapterServer = debugAdapterServer;
        this.debugAdapterServerNameProvider = dapDescriptorFactoryNameProvider;
        isUserDefined = debugAdapterServer instanceof UserDefinedDebugAdapterServerDefinition;
        JComponent descriptionPanel = DescriptionPanel.create(debugAdapterServer.getDescription());
        JPanel settingsPanel = createSettings(descriptionPanel, isUserDefined);
        if (!isUserDefined) {
            TitledBorder title = IdeBorderFactory.createTitledBorder(debugAdapterServer.getDisplayName());
            settingsPanel.setBorder(title);
        }
        JPanel wrapper = JBUI.Panels.simplePanel(settingsPanel);
        wrapper.setBorder(JBUI.Borders.emptyLeft(10));
        this.myMainPanel = wrapper;
    }

    /**
     * Returns true if there are some modification in the UI fields and false otherwise.
     *
     * @return true if there are some modification in the UI fields and false otherwise.
     */
    public boolean isModified() {
        String descriptorFactoryId = debugAdapterServer.getId();
        if (isUserDefined) {
            UserDefinedDebugAdapterServerSettings.ItemSettings settings = UserDefinedDebugAdapterStore.of(debugAdapterServer).getItemSettings(descriptorFactoryId);
            if (settings == null) {
                return true;
            }
            return !(isEquals(getDisplayName(), settings.getServerName())
                    && isEquals(this.getCommandLine(), settings.getCommandLine())
                    && Objects.equals(this.getEnvData().getEnvs(), settings.getUserEnvironmentVariables())
                    && this.getEnvData().isPassParentEnvs() == settings.isIncludeSystemEnvironmentVariables()
                    && this.getConnectTimeout() == settings.getConnectTimeout()
                    && isEquals(this.getDebugServerReadyPattern(), settings.getDebugServerReadyPattern())
                    && isEquals(this.getAttachAddress(), settings.getAttachAddress())
                    && isEquals(this.getAttachPort(), settings.getAttachPort())
                    && this.isAttachStartServer() == settings.isAttachStartServer()
                    && this.getTransport().equals(settings.getTransport())
                    && Objects.equals(this.getMappings(), settings.getMappings())
                    && isEquals(this.getInstallerConfiguration(), settings.getInstallerConfiguration()));
        }
        return false;
    }

    static boolean isEquals(String s1, String s2) {
        // the comparison between null and "" should return true
        s1 = s1 == null ? "" : s1;
        s2 = s2 == null ? "" : s2;
        return Objects.equals(s1, s2);
    }

    /**
     * Update the UI from the registered language server definition + settings.
     */
    public void reset() {
        String debugAdapterServerId = debugAdapterServer.getId();

        if (isUserDefined) {
            // User defined language server
            UserDefinedDebugAdapterServerSettings.ItemSettings settings = UserDefinedDebugAdapterStore.of(debugAdapterServer).getItemSettings(debugAdapterServerId);
            if (settings != null) {
                this.setTransport(settings.getTransport());
                this.setCommandLine(settings.getCommandLine());
                this.setServerUrl(settings.getServerUrl());
                this.setEnvData(EnvironmentVariablesData.create(
                        settings.getUserEnvironmentVariables(),
                        settings.isIncludeSystemEnvironmentVariables()));
                this.debugAdapterServerPanel.getDebugServerWaitStrategyPanel()
                        .update(null, settings.getConnectTimeout(), settings.getDebugServerReadyPattern());
                this.setAttachAddress(settings.getAttachAddress());
                this.setAttachPort(settings.getAttachPort());
                this.setAttachStartServer(settings.isAttachStartServer());
                
                mappingPanel.setMappings(settings.getMappings());

                this.setInstallerConfiguration(settings.getInstallerConfiguration());
            }
        } else {
            // A debug adapter that a plugin brings: its mappings from the extension points, which the tab shows read only
            mappingPanel.setMappings(debugAdapterServer.getMappingSettings());
        }
        debugAdapterServerPanel.setServerId(debugAdapterServerId);
    }

    /**
     * Checks the fields which {@link #apply()} saves, as the settings page does before it applies them.
     *
     * @throws ConfigurationException if the transport can't be used (#2563): the settings page then saves nothing.
     */
    public void checkFields() throws ConfigurationException {
        var transportProblem = debugAdapterServerPanel.validateTransport();
        if (transportProblem != null && !transportProblem.warning) {
            // The message of a ValidationInfo is HTML, as ComponentValidator shows it
            throw new ConfigurationException(transportProblem.message).withHtmlMessage();
        }
    }

    /**
     * Update the proper debug adapter server from the UI fields.
     */
    public void apply() {
        if (debugAdapterServer instanceof UserDefinedDebugAdapterServerDefinition userDefinedServer) {
            // Update the server definition, and its settings, without firing events
            var serverChangedEvent = DebugAdapterManager.getInstance()
                    .updateServerDefinition(
                            new DebugAdapterManager.UpdateDebugAdapterServerRequest(
                                    userDefinedServer,
                                    getDisplayName(),
                                    getServerUrl(),
                                    getEnvData().getEnvs(),
                                    getEnvData().isPassParentEnvs(),
                                    getCommandLine(),
                                    getConnectTimeout(),
                                    getDebugServerReadyPattern(),
                                    getLanguageMappings(),
                                    getFileTypeMappings(),
                                    getLaunchConfigurations(),
                                    getAttachAddress(),
                                    getAttachPort(),
                                    isAttachStartServer(),
                                    getInstallerConfiguration(),
                                    getTransport()),
                            false);
            if (serverChangedEvent != null) {
                // Server definition has changed, fire the event
                DebugAdapterManager.getInstance().handleChangeEvent(serverChangedEvent);
            }
        }
    }

    private String getDisplayName() {
        return debugAdapterServerNameProvider != null ? debugAdapterServerNameProvider.getDisplayName() : debugAdapterServer.getDisplayName();
    }

    private JPanel createSettings(JComponent description, boolean launchingServerDefinition) {
        FormBuilder builder = FormBuilder
                .createFormBuilder()
                .setFormLeftIndent(10);
        if (debugAdapterServer instanceof UserDefinedDebugAdapterServerDefinition userDefined
                && userDefined.getTemplateId() != null) {
            // Above the tabs, as it compares the values of several of them
            compareWithTemplateLink = TemplateComparison.createLink(userDefined.getTemplateId(), findTemplate(),
                    DAPBundle.message("dap.settings.compare.with.template.tooltip"), this::compareWithTemplate);
            JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            row.add(compareWithTemplateLink);
            builder.addComponent(row);
        }
        this.debugAdapterServerPanel = new DebugAdapterServerPanel(builder,
                description,
                launchingServerDefinition ? DebugAdapterServerPanel.EditionMode.EDIT_USER_DEFINED :
                        DebugAdapterServerPanel.EditionMode.EDIT_EXTENSION, project);
        this.mappingPanel = debugAdapterServerPanel.getMappingsPanel();
        if (debugAdapterServer instanceof UserDefinedDebugAdapterServerDefinition def) {
            debugAdapterServerPanel.setCommandLineUpdater(new UICommandLineUpdater(def));
            debugAdapterServerPanel.addTransportValidationListener(this::updateTransportValidation);
        }
        return builder.getPanel();
    }

    /**
     * Shows the problem of the transport, an error or a warning, on its field through {@link ComponentValidator}, and
     * clears the one which no longer applies (#2563).
     */
    private void updateTransportValidation() {
        ValidationInfo problem = debugAdapterServerPanel.validateTransport();
        JComponent component = problem != null ? problem.component : null;
        if (transportProblemComponent != null && transportProblemComponent != component) {
            ComponentValidator.getInstance(transportProblemComponent).ifPresent(validator -> validator.updateInfo(null));
        }
        if (component != null) {
            ComponentValidator.getInstance(component)
                    .orElseGet(() -> new ComponentValidator(this).installOn(component))
                    .updateInfo(problem);
        }
        transportProblemComponent = component;
    }


    /**
     * Returns the template which the user-defined debug adapter was created from.
     *
     * @return the template, or null for a debug adapter created without a template, or from one which LSP4IJ doesn't
     * have.
     */
    private @Nullable DAPTemplate findTemplate() {
        String templateId = debugAdapterServer instanceof UserDefinedDebugAdapterServerDefinition userDefined
                ? userDefined.getTemplateId()
                : null;
        return templateId != null ? DAPTemplateManager.getInstance().findTemplateById(templateId) : null;
    }

    /**
     * Shows the values of the debug adapter, as the page has them, against those of its template, in the diff viewer.
     */
    private void compareWithTemplate() {
        var template = findTemplate();
        if (template != null && compareWithTemplateLink != null) {
            TemplateComparison.show(project, compareWithTemplateLink, template, getDisplayName(),
                    createTemplateDiffRequests(template));
        }
    }

    /**
     * Returns the diff requests of Compare with template, in the order of the tabs of the page: one for each part of
     * the debug adapter which differs from its template. The diff viewer edits the installer through its editor on the
     * page: what the user takes over changes the page, which Apply saves. The mappings, which tables edit, and the debug
     * configurations, which the page shows but doesn't keep changes of, are shown read only, each debug configuration
     * by the name of its file in the template.
     *
     * @param template the template which the debug adapter was created from.
     * @return the diff requests of the parts which differ.
     */
    @VisibleForTesting
    @NotNull List<SimpleDiffRequest> createTemplateDiffRequests(@NotNull DAPTemplate template) {
        List<TemplateComparison.Part> parts = new ArrayList<>();
        parts.add(TemplateComparison.Part.readOnly(project,
                LanguageServerBundle.message("template.compare.part.mappings"),
                ServerMappingSettings.toTemplateJson(template.getAllMappings()),
                ServerMappingSettings.toTemplateJson(getMappings())));
        Map<String, LaunchConfiguration> templateConfigurations = byId(template.getLaunchConfigurations());
        Map<String, LaunchConfiguration> serverConfigurations = byId(getLaunchConfigurations());
        Set<String> ids = new LinkedHashSet<>(templateConfigurations.keySet());
        ids.addAll(serverConfigurations.keySet());
        for (String id : ids) {
            var templateConfiguration = templateConfigurations.get(id);
            var serverConfiguration = serverConfigurations.get(id);
            String name = (templateConfiguration != null ? templateConfiguration : serverConfiguration).getName();
            parts.add(TemplateComparison.Part.readOnly(project,
                    DAPBundle.message("dap.settings.compare.with.template.debugConfiguration", name, id),
                    templateConfiguration != null ? templateConfiguration.getContent() : null,
                    serverConfiguration != null ? serverConfiguration.getContent() : null));
        }
        var installer = debugAdapterServerPanel.getInstallerConfigurationWidget();
        if (installer != null) {
            parts.add(TemplateComparison.Part.edited(project,
                    LanguageServerBundle.message("template.compare.part.installer"),
                    template.getInstallerConfiguration(), installer));
        }
        return TemplateComparison.createRequests(project, template, getDisplayName(),
                DAPBundle.message("dap.settings.compare.with.template.server", getDisplayName()), parts);
    }

    /**
     * Returns the given debug configurations by their ids, in their order.
     */
    private static @NotNull Map<String, LaunchConfiguration> byId(@Nullable List<LaunchConfiguration> configurations) {
        Map<String, LaunchConfiguration> byId = new LinkedHashMap<>();
        if (configurations != null) {
            configurations.forEach(configuration ->
                    byId.putIfAbsent(Objects.requireNonNullElse(configuration.getId(), ""), configuration));
        }
        return byId;
    }

    public void setEnvData(@Nullable EnvironmentVariablesData envData) {
        debugAdapterServerPanel.setEnvData(envData);
    }

    public @NotNull EnvironmentVariablesData getEnvData() {
        return debugAdapterServerPanel.getEnvData();
    }

    public JComponent getComponent() {
        return myMainPanel;
    }

    public String getCommandLine() {
        return debugAdapterServerPanel.getCommandLine();
    }

    public void setCommandLine(String commandLine) {
        debugAdapterServerPanel.setCommandLine(commandLine);
    }

    public String getServerUrl() {
        return debugAdapterServerPanel.getServerUrl();
    }

    /**
     * Returns how LSP4IJ talks to the debug adapter, as the Server tab shows it (#2563).
     *
     * @return the transport.
     */
    public @NotNull UserDefinedTransport getTransport() {
        return debugAdapterServerPanel.getTransport();
    }

    public void setTransport(@NotNull UserDefinedTransport transport) {
        debugAdapterServerPanel.setTransport(transport);
    }

    /**
     * Returns the problem of the transport, an error or a warning, as the Server tab shows it, or null.
     *
     * @return the problem of the transport, or null.
     */
    public @Nullable ValidationInfo validateTransport() {
        return debugAdapterServerPanel.validateTransport();
    }

    public void setServerUrl(String serverUrl) {
        debugAdapterServerPanel.setServerUrl(serverUrl);
    }

    public int getConnectTimeout() {
        return debugAdapterServerPanel.getDebugServerWaitStrategyPanel().getConnectTimeout();
    }

    public String getDebugServerReadyPattern() {
        return debugAdapterServerPanel.getDebugServerWaitStrategyPanel().getTrace();
    }

    public String getAttachAddress() {
        return debugAdapterServerPanel.getAttachAddress();
    }

    public void setAttachAddress(String attachAddress) {
        debugAdapterServerPanel.setAttachAddress(attachAddress);
    }

    public String getAttachPort() {
        return debugAdapterServerPanel.getAttachPort();
    }

    public void setAttachPort(String attachPort) {
        debugAdapterServerPanel.setAttachPort(attachPort);
    }

    public boolean isAttachStartServer() {
        return debugAdapterServerPanel.isAttachStartServer();
    }

    public void setAttachStartServer(boolean attachStartServer) {
        debugAdapterServerPanel.setAttachStartServer(attachStartServer);
    }
    
    public ServerTrace getServerTrace() {
        return (ServerTrace) debugAdapterServerPanel.getServerTraceComboBox().getSelectedItem();
    }

    public void setServerTrace(ServerTrace serverTrace) {
        debugAdapterServerPanel.getServerTraceComboBox().setSelectedItem(serverTrace);
    }

    public void setLanguageMappings(@NotNull List<ServerMappingSettings> mappings) {
        mappingPanel.setLanguageMappings(mappings);
    }

    public void setFileTypeMappings(@NotNull List<ServerMappingSettings> mappings) {
        mappingPanel.setFileTypeMappings(mappings);
    }

    public void setFileNamePatternMappings(List<ServerMappingSettings> mappings) {
        mappingPanel.setFileNamePatternMappings(mappings);
    }

    public List<ServerMappingSettings> getLanguageMappings() {
        return mappingPanel.getLanguageMappings();
    }

    public List<ServerMappingSettings> getFileTypeMappings() {
        return Streams.concat(mappingPanel.getFileTypeMappings().stream(),
                        mappingPanel.getFileNamePatternMappings().stream())
                .toList();
    }

    public List<ServerMappingSettings> getMappings() {
        return Streams.concat(mappingPanel.getLanguageMappings().stream(),
                        mappingPanel.getFileTypeMappings().stream(),
                        mappingPanel.getFileNamePatternMappings().stream())
                .toList();
    }


    public String getInstallerConfiguration() {
        return debugAdapterServerPanel.getInstallerConfiguration();
    }

    public void setInstallerConfiguration(String installerConfiguration) {
        debugAdapterServerPanel.setInstallerConfiguration(installerConfiguration);
    }

    @Override
    public void dispose() {
        debugAdapterServerPanel.dispose();
    }

    public @Nullable List<LaunchConfiguration> getLaunchConfigurations() {
        return debugAdapterServerPanel.getLaunchConfigurations();
    }

}
