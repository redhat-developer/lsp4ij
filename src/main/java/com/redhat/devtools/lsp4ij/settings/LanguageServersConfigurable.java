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
package com.redhat.devtools.lsp4ij.settings;

import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.options.SearchableConfigurable;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.settings.DebugAdapterServerListConfigurable;
import com.redhat.devtools.lsp4ij.settings.runtimes.RuntimesConfigurable;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;

import javax.swing.JComponent;
import java.awt.event.ActionListener;

/**
 * The settings page {@code Language Servers (LSP4IJ)}, which has only links: to the pages below it, and to the one of
 * the debug adapters, which is below {@code Debugger} (#3012). It keeps the id which the page of the list of the
 * language servers had, so that a page which another plugin adds below it stays there.
 */
@ApiStatus.Internal
public class LanguageServersConfigurable implements SearchableConfigurable, Configurable.NoScroll {

    @NonNls
    static final String ID = "LanguageServers";

    private final Project project;

    public LanguageServersConfigurable(@NotNull Project project) {
        this.project = project;
    }

    @Override
    public @NotNull @NonNls String getId() {
        return ID;
    }

    @Override
    public @NlsContexts.ConfigurableName String getDisplayName() {
        return LanguageServerBundle.message("language.servers");
    }

    @Override
    public @NotNull JComponent createComponent() {
        var form = FormBuilder.createFormBuilder();
        addLink(form, LanguageServerBundle.message("language.servers.servers"),
                LanguageServerBundle.message("language.servers.servers.description"),
                LanguageServerListConfigurable.ID, LanguageServerListConfigurable.class);
        addLink(form, LanguageServerBundle.message("runtimes.title"),
                LanguageServerBundle.message("runtimes.description"),
                RuntimesConfigurable.ID, RuntimesConfigurable.class);
        addLink(form, DAPBundle.message("debug.adapter"),
                LanguageServerBundle.message("language.servers.debug.adapters.description"),
                DebugAdapterServerListConfigurable.ID, DebugAdapterServerListConfigurable.class);
        return form.addComponentFillVertically(JBUI.Panels.simplePanel(), 0).getPanel();
    }

    private void addLink(@NotNull FormBuilder form,
                         @NotNull String text,
                         @NotNull String description,
                         @NotNull String id,
                         @NotNull Class<? extends Configurable> type) {
        var link = new ActionLink(text, (ActionListener) e ->
                SettingsPages.open((ActionLink) e.getSource(), project, id, type));
        link.getAccessibleContext().setAccessibleDescription(description);
        var comment = new JBLabel(description, UIUtil.ComponentStyle.SMALL, UIUtil.FontColor.BRIGHTER);
        // The form scales the gaps
        form.addComponent(link, 12).addComponent(comment, 2);
    }

    @Override
    public boolean isModified() {
        return false;
    }

    @Override
    public void apply() {
        // Only links
    }
}
