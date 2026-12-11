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
package com.redhat.devtools.lsp4ij.dap.descriptors.templates;

import com.intellij.util.xmlb.annotations.XCollection;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import com.redhat.devtools.lsp4ij.templates.ServerTemplateBase;
import org.jetbrains.annotations.NotNull;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The base of a user-defined debug adapter: the values of the template which it was created from, which a later
 * update from the template merges with the user's changes (#2589), and the version of the template (#2604). Of the
 * template, it has the debug configurations, the installer and the mappings: the command and the environment
 * variables have the user's own paths, which no update changes.
 */
public class DAPTemplateBase extends ServerTemplateBase {

    @XCollection(elementTypes = LaunchConfiguration.class)
    private List<LaunchConfiguration> launchConfigurations;

    /**
     * Returns the base of a debug adapter created from the given template, with the values which the template has now.
     *
     * @param template the template which the debug adapter is created from.
     * @return the base of the debug adapter.
     */
    public static @NotNull DAPTemplateBase of(@NotNull DAPTemplate template) {
        var base = new DAPTemplateBase();
        // Copies, as a debug configuration can be changed
        base.launchConfigurations = Objects.requireNonNullElse(template.getLaunchConfigurations(),
                        List.<LaunchConfiguration>of())
                .stream()
                .map(configuration -> new LaunchConfiguration(configuration.getId(), configuration.getName(),
                        configuration.getContent(), configuration.getType()))
                .toList();
        base.setFrom(template);
        return base;
    }

    @Override
    public void collapsePathMacros() {
        super.collapsePathMacros();
        getLaunchConfigurations().forEach(configuration ->
                configuration.setContent(CommandUtils.collapsePathMacros(configuration.getContent())));
    }

    @Override
    protected @NotNull Map<String, String> getHashedValues() {
        var values = super.getHashedValues();
        // Each debug configuration by its id, the name of its file in the template
        getLaunchConfigurations().forEach(configuration -> values.put("debugConfiguration/" + configuration.getId(),
                configuration.getType() + "\0" + configuration.getName() + "\0" + configuration.getContent()));
        return values;
    }

    /**
     * Returns the debug configurations of the template, each with the name of its file in the template as its id.
     *
     * @return the debug configurations of the template.
     */
    public @NotNull List<LaunchConfiguration> getLaunchConfigurations() {
        return launchConfigurations != null ? launchConfigurations : Collections.emptyList();
    }

    public void setLaunchConfigurations(List<LaunchConfiguration> launchConfigurations) {
        this.launchConfigurations = launchConfigurations;
    }
}
