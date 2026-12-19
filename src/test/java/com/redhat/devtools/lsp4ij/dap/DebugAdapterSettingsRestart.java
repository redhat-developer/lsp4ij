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
package com.redhat.devtools.lsp4ij.dap;

import com.intellij.util.xmlb.XmlSerializer;
import com.redhat.devtools.lsp4ij.IdeSettingsRestart;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings;
import org.jdom.Element;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * What the IDE has of a user-defined debug adapter once it exits and starts again, as {@link IdeSettingsRestart} for a
 * language server: the storage of the application saves its settings and loads them again, which expands their path
 * macros, and the IDE registers the debug adapter from them as it starts.
 */
public final class DebugAdapterSettingsRestart {

    private DebugAdapterSettingsRestart() {
    }

    /**
     * Registers the given debug adapter of the IDE again, in its place, as the IDE registers it when it starts again:
     * from its settings once the storage of the application saved and loaded them.
     *
     * @param adapter a user-defined debug adapter of the IDE.
     * @return the debug adapter which the IDE has once it started again.
     */
    public static @NotNull UserDefinedDebugAdapterServerDefinition restart(
            @NotNull UserDefinedDebugAdapterServerDefinition adapter) {
        String serverId = adapter.getId();
        var state = XmlSerializer.deserialize(new Element("component"), UserDefinedDebugAdapterServerSettings.MyState.class);
        state.myState.put(serverId, Objects.requireNonNull(
                UserDefinedDebugAdapterServerSettings.getInstance().getSettings(serverId),
                "the settings of the debug adapter"));
        var settings = new UserDefinedDebugAdapterServerSettings();
        settings.loadState(IdeSettingsRestart.saveAndLoad("debugAdapterServerSettingsState", state,
                UserDefinedDebugAdapterServerSettings.MyState.class));
        var manager = DebugAdapterManager.getInstance();
        manager.removeDebugAdapterServer(adapter);
        var restarted = DebugAdapterManager.createUserDefinedServerDefinition(
                Objects.requireNonNull(settings.getSettings(serverId), "the loaded settings of the debug adapter"));
        manager.addDebugAdapterServer(restarted);
        return restarted;
    }
}
