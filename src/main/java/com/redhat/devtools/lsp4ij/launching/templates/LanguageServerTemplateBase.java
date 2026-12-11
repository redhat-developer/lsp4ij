/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.launching.templates;

import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import com.redhat.devtools.lsp4ij.templates.ServerTemplateBase;
import org.jetbrains.annotations.NotNull;

import java.util.Map;

/**
 * The base of a user-defined language server: the values of the template which it was created from, which a later
 * update from the template merges with the user's changes (#2589), and the version of the template (#2604). Of the
 * template, it has the client configuration, the configuration and its JSON Schema, the initialization options, the
 * installer and the mappings: the command, the working directory and the environment variables have the user's own
 * paths, which no update changes.
 */
public class LanguageServerTemplateBase extends ServerTemplateBase {

    private String clientConfiguration;
    private String configuration;
    private String configurationSchema;
    private String initializationOptions;

    /**
     * Returns the base of a language server created from the given template, with the values which the template has
     * now.
     *
     * @param template the template which the language server is created from.
     * @return the base of the language server.
     */
    public static @NotNull LanguageServerTemplateBase of(@NotNull LanguageServerTemplate template) {
        var base = new LanguageServerTemplateBase();
        base.clientConfiguration = template.getClientConfiguration();
        base.configuration = template.getConfiguration();
        base.configurationSchema = template.getConfigurationSchema();
        base.initializationOptions = template.getInitializationOptions();
        base.setFrom(template);
        return base;
    }

    @Override
    public void collapsePathMacros() {
        super.collapsePathMacros();
        clientConfiguration = CommandUtils.collapsePathMacros(clientConfiguration);
        configuration = CommandUtils.collapsePathMacros(configuration);
        configurationSchema = CommandUtils.collapsePathMacros(configurationSchema);
        initializationOptions = CommandUtils.collapsePathMacros(initializationOptions);
    }

    @Override
    protected @NotNull Map<String, String> getHashedValues() {
        var values = super.getHashedValues();
        values.put("clientConfiguration", nonNull(clientConfiguration));
        values.put("configuration", nonNull(configuration));
        values.put("configurationSchema", nonNull(configurationSchema));
        values.put("initializationOptions", nonNull(initializationOptions));
        return values;
    }

    public String getClientConfiguration() {
        return clientConfiguration;
    }

    public void setClientConfiguration(String clientConfiguration) {
        this.clientConfiguration = clientConfiguration;
    }

    public String getConfiguration() {
        return configuration;
    }

    public void setConfiguration(String configuration) {
        this.configuration = configuration;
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
}
