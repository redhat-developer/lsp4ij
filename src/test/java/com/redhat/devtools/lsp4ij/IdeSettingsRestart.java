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
package com.redhat.devtools.lsp4ij;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PathMacroManager;
import com.intellij.openapi.project.Project;
import com.intellij.util.xmlb.XmlSerializer;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerSettings;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.GlobalLanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettings;
import org.jdom.Element;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * What the IDE has of a user-defined language server once it exits and starts again: the storage of the application
 * collapses the paths of the settings into their path macros when it saves them, and expands the path macros when it
 * loads them, as the {@code $USER_HOME$} of the installer of a template, of which the settings collapse back only some
 * values as they load, and the IDE registers the language server from them as it starts.
 */
public final class IdeSettingsRestart {

    private IdeSettingsRestart() {
    }

    /**
     * Returns the given state once the storage of the application has saved it under the given component name and
     * loaded it again.
     *
     * @param componentName the name of the component, as its {@code @State} gives it.
     * @param state         the state of the component.
     * @param type          the type of the state.
     * @return the state which the component loads.
     */
    public static <T> @NotNull T saveAndLoad(@NotNull String componentName, @NotNull Object state, @NotNull Class<T> type) {
        var macros = PathMacroManager.getInstance(ApplicationManager.getApplication());
        var component = XmlSerializer.serialize(state);
        component.setName("component");
        component.setAttribute("name", componentName);
        var file = new Element("application").addContent(component);
        macros.collapsePaths(file);
        macros.expandPaths(file);
        return XmlSerializer.deserialize(file.getChild("component"), type);
    }

    /**
     * Registers the given language server of the IDE again, in its place, as the IDE registers it when it starts
     * again: from its settings and its configurations of all projects once the storage of the application saved and
     * loaded them.
     *
     * @param project the project which the registry tells.
     * @param server  a user-defined language server of the IDE.
     * @return the language server which the IDE has once it started again.
     */
    public static @NotNull UserDefinedLanguageServerDefinition restart(@NotNull Project project,
                                                                       @NotNull UserDefinedLanguageServerDefinition server) {
        String serverId = server.getId();
        var state = XmlSerializer.deserialize(new Element("component"), UserDefinedLanguageServerSettings.MyState.class);
        state.myState.put(serverId, Objects.requireNonNull(
                UserDefinedLanguageServerSettings.getInstance().getUserDefinedLanguageServerSettings(serverId),
                "the settings of the language server"));
        var settings = new UserDefinedLanguageServerSettings();
        settings.loadState(saveAndLoad("UserDefinedLanguageServerSettingsState", state,
                UserDefinedLanguageServerSettings.MyState.class));
        var item = settings.getUserDefinedLanguageServerSettings(serverId);

        var configurationsState = XmlSerializer.deserialize(new Element("component"), LanguageServerSettings.MyState.class);
        var stored = GlobalLanguageServerSettings.getInstance().getLanguageServerSettings(serverId);
        if (stored != null) {
            configurationsState.myState.put(serverId, stored);
        }
        var configurations = saveAndLoad("LanguageServerSettingsState", configurationsState,
                LanguageServerSettings.MyState.class).myState.get(serverId);

        var registry = LanguageServersRegistry.getInstance();
        registry.removeServerDefinition(project, server);
        var globalState = Objects.requireNonNull(GlobalLanguageServerSettings.getInstance().getState());
        if (configurations != null) {
            globalState.myState.put(serverId, configurations);
        }
        var restarted = LanguageServersRegistry.createUserDefinedServerDefinition(serverId, item, configurations);
        registry.addServerDefinition(project, restarted, item.getMappings());
        return restarted;
    }
}
