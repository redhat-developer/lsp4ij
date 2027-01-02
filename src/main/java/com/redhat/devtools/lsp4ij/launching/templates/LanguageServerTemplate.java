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
package com.redhat.devtools.lsp4ij.launching.templates;

import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.internal.PluginUtils;
import com.redhat.devtools.lsp4ij.server.definition.launching.TransportSupport;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedInput;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.templates.ServerTemplate;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Set;

/**
 * A language server template.
 */
public class LanguageServerTemplate extends ServerTemplate {

    public static final LanguageServerTemplate NEW_TEMPLATE = new LanguageServerTemplate() {
        @Override
        public String getName() {
            return LanguageServerBundle.message("new.language.server.dialog.import.template.selection");
        }
    };

    public static final String INITIALIZATION_OPTIONS_FILE_NAME = "initializationOptions.json";
    public static final String EXPERIMENTAL_FILE_NAME = "experimental.json";
    public static final String SETTINGS_FILE_NAME = "settings.json";
    public static final String SETTINGS_SCHEMA_FILE_NAME = "settings.schema.json";
    public static final String CLIENT_SETTINGS_FILE_NAME = "clientSettings.json";
    public static final String WORKSPACE_FOLDER_SETTINGS_FILE_NAME = "workspaceFolderSettings.json";
    /**
     * The icon of the language server, an SVG image (#3081).
     */
    @ApiStatus.Internal
    public static final String ICON_FILE_NAME = "icon.svg";
    /**
     * The icon of the language server as a PNG image, which a template which is imported may have instead.
     */
    @ApiStatus.Internal
    public static final String PNG_ICON_FILE_NAME = "icon.png";
    public static final String README_FILE_NAME = "README.md";

    public static final String DISABLE_PROMOTION_FOR = "disablePromotionFor";
    public static final String PROMOTABLE_JSON_PROPERTY = "promotable";
    public static final String PROGRAM_ARGS_JSON_PROPERTY = "programArgs";
    public static final String EXPAND_CONFIGURATION_JSON_PROPERTY = "expandConfiguration";
    public static final String TRANSPORTS_JSON_PROPERTY = "transports";
    public static final String TRANSPORT_MODE_JSON_PROPERTY = "mode";
    public static final String TRANSPORT_ARGUMENT_JSON_PROPERTY = "argument";
    public static final String INPUTS_JSON_PROPERTY = "inputs";
    public static final String INPUT_ID_JSON_PROPERTY = "id";
    public static final String INPUT_DESCRIPTION_JSON_PROPERTY = "description";
    public static final String INPUT_OPTIONAL_JSON_PROPERTY = "optional";
    public static final String INPUT_FILLED_BY_JSON_PROPERTY = "filledBy";

    private String description;
    private @Nullable String icon;

    private String configuration;
    private boolean expandConfiguration;
    private String configurationSchema;
    private String initializationOptions;
    private String experimental;
    private String clientConfiguration;
    private String workspaceFolderConfiguration;

    private Set<String> disablePromotionFor;
    private boolean promotable = true;
    private @NotNull UserDefinedTransport transport = UserDefinedTransport.STDIO;
    private @NotNull List<TransportSupport> supportedTransports = List.of();
    private @NotNull List<UserDefinedInput> inputs = List.of();
    private Boolean promotableWithTheInstalledPlugins;

    /**
     * Returns how LSP4IJ talks to the language server: over the standard input and output of its process, unless the
     * template has a "socket".
     *
     * @return how LSP4IJ talks to the language server.
     */
    public @NotNull UserDefinedTransport getTransport() {
        return transport;
    }

    public void setTransport(@NotNull UserDefinedTransport transport) {
        this.transport = transport;
    }

    /**
     * Returns the transports which the language server supports, as the "transports" of the template list them, and
     * none if the template doesn't say.
     *
     * @return the transports which the language server supports, empty if the template doesn't say.
     */
    public @NotNull List<TransportSupport> getSupportedTransports() {
        return supportedTransports;
    }

    public void setSupportedTransports(@NotNull List<TransportSupport> supportedTransports) {
        this.supportedTransports = List.copyOf(supportedTransports);
    }

    /**
     * Returns the inputs of the command, as the "inputs" of the template declare them: the values which the user, or
     * the installer, fills in, and which the command takes as {@code ${input:id}} (#2368).
     *
     * @return the inputs of the command, empty if the template declares none.
     */
    public @NotNull List<UserDefinedInput> getInputs() {
        return inputs;
    }

    public void setInputs(@NotNull List<UserDefinedInput> inputs) {
        this.inputs = List.copyOf(inputs);
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    /**
     * Returns the icon of the language server, as its {@code icon.svg} has it, or null if the template has none.
     *
     * @return the text of an SVG image, or null.
     */
    @ApiStatus.Internal
    public @Nullable String getIcon() {
        return icon;
    }

    @ApiStatus.Internal
    public void setIcon(@Nullable String icon) {
        this.icon = icon;
    }

    public String getConfiguration() {
        return configuration;
    }

    public void setConfiguration(String configuration) {
        this.configuration = configuration;
    }

    public boolean isExpandConfiguration() {
        return expandConfiguration;
    }

    public void setExpandConfiguration(boolean expandConfiguration) {
        this.expandConfiguration = expandConfiguration;
    }

    public String getConfigurationSchema() {
        return configurationSchema;
    }

    public void setConfigurationSchema(String configurationSchema) {
        this.configurationSchema = configurationSchema;
    }

    public String getInitializationOptions() {
        return initializationOptions;
    }

    public void setInitializationOptions(String initializationOptions) {
        this.initializationOptions = initializationOptions;
    }

    public String getExperimental() {
        return experimental;
    }

    public void setExperimental(String experimental) {
        this.experimental = experimental;
    }

    public String getClientConfiguration() {
        return clientConfiguration;
    }

    public void setClientConfiguration(String clientConfiguration) {
        this.clientConfiguration = clientConfiguration;
    }

    public String getWorkspaceFolderConfiguration() {
        return workspaceFolderConfiguration;
    }

    public void setWorkspaceFolderConfiguration(String workspaceFolderConfiguration) {
        this.workspaceFolderConfiguration = workspaceFolderConfiguration;
    }

    public void setDisablePromotionFor(Set<String> disablePromotionFor) {
        this.disablePromotionFor = disablePromotionFor;
    }

    public Set<String> getDisablePromotionFor() {
        return disablePromotionFor;
    }

    /**
     * Sets whether the banner which suggests templates for a file may suggest this one, as the {@code promotable} of
     * the template says: {@code false} for a template that the dialog still lists but that LSP4IJ no longer recommends,
     * as the one of a discontinued language server.
     *
     * @param promotable {@code false} so that the banner never suggests the template.
     */
    public void setPromotable(boolean promotable) {
        this.promotable = promotable;
    }

    /**
     * Determines whether this language server template is eligible for promotion.
     * <p>
     * Promotion is disabled if the template says {@code "promotable": false}, or if any of the plugins listed in
     * {@code disablePromotionFor} are currently installed in the IDE. This prevents redundant or conflicting LSP
     * suggestions when native IntelliJ plugins are present.
     * </p>
     *
     * @return {@code true} if the template should be promoted; {@code false} otherwise.
     */
    public boolean isPromotable() {
        if (!promotable) {
            return false;
        }
        if (promotableWithTheInstalledPlugins != null) {
            return promotableWithTheInstalledPlugins;
        }
        if (disablePromotionFor == null || disablePromotionFor.isEmpty()) {
            return true;
        }
        promotableWithTheInstalledPlugins = computePromotable();
        return promotableWithTheInstalledPlugins;
    }

    private boolean computePromotable() {
        for (var pluginId : disablePromotionFor) {
            if (isPluginInstalled(pluginId)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isPluginInstalled(String pluginIdString) {
        return PluginUtils.isPluginInstalled(pluginIdString);
    }
}
