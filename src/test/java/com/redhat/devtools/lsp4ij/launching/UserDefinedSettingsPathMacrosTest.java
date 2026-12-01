/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.launching;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PathMacroManager;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.xmlb.XmlSerializer;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings;
import org.jdom.Element;
import org.jetbrains.annotations.NotNull;

/**
 * The settings of the user-defined language servers and debug adapters keep the path macros of their commands, as
 * {@code $USER_HOME$}, when the application loads them, instead of the application's storage expanding them (#2384).
 */
public class UserDefinedSettingsPathMacrosTest extends BasePlatformTestCase {

    private static final String COMMAND = "\"$USER_HOME$/.lsp4ij/lsp/clangd/clangd_19.1.2/bin/clangd\" --log=verbose";
    private static final String WORKING_DIR = "$USER_HOME$/projects";

    public void testALanguageServerKeepsTheMacrosOfItsCommand() {
        var item = new UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings();
        item.setCommandLine(COMMAND);
        item.setWorkingDir(WORKING_DIR);
        var state = newState(UserDefinedLanguageServerSettings.MyState.class);
        state.myState.put("clangd", item);

        var settings = new UserDefinedLanguageServerSettings();
        settings.loadState(loadAsTheApplication("UserDefinedLanguageServerSettingsState", state, UserDefinedLanguageServerSettings.MyState.class));

        var loadedItem = settings.getUserDefinedLanguageServerSettings("clangd");
        assertEquals(COMMAND, loadedItem.getCommandLine());
        assertEquals(WORKING_DIR, loadedItem.getWorkingDir());
    }

    public void testADebugAdapterKeepsTheMacrosOfItsCommand() {
        var item = new UserDefinedDebugAdapterServerSettings.ItemSettings();
        item.setCommandLine(COMMAND);
        var state = newState(UserDefinedDebugAdapterServerSettings.MyState.class);
        state.myState.put("codelldb", item);

        var settings = new UserDefinedDebugAdapterServerSettings();
        settings.loadState(loadAsTheApplication("debugAdapterServerSettingsState", state, UserDefinedDebugAdapterServerSettings.MyState.class));

        assertEquals(COMMAND, settings.getSettings("codelldb").getCommandLine());
    }

    public void testACommandWithAnAbsolutePathInTheHomeShowsAsTheStorageSavesIt() {
        String home = PathMacroManager.getInstance(ApplicationManager.getApplication()).expandPath("$USER_HOME$");
        var item = new UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings();
        item.setCommandLine("node " + home + "/server.js --stdio");
        var state = newState(UserDefinedLanguageServerSettings.MyState.class);
        state.myState.put("typed", item);

        var settings = new UserDefinedLanguageServerSettings();
        settings.loadState(loadAsTheApplication("UserDefinedLanguageServerSettingsState", state, UserDefinedLanguageServerSettings.MyState.class));

        assertEquals("node $USER_HOME$/server.js --stdio", settings.getUserDefinedLanguageServerSettings("typed").getCommandLine());
    }

    public void testSettingsWithoutACommandLoad() {
        var state = newState(UserDefinedLanguageServerSettings.MyState.class);
        state.myState.put("empty", new UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings());

        var settings = new UserDefinedLanguageServerSettings();
        settings.loadState(loadAsTheApplication("UserDefinedLanguageServerSettingsState", state, UserDefinedLanguageServerSettings.MyState.class));

        assertNull(settings.getUserDefinedLanguageServerSettings("empty").getCommandLine());
    }

    /**
     * Returns an empty state of the given type, as the application creates it.
     */
    private static <T> @NotNull T newState(@NotNull Class<T> type) {
        return XmlSerializer.deserialize(new Element("component"), type);
    }

    /**
     * Returns the given state once the application has saved it under the given component name and loaded it again:
     * the storage of the application collapses the paths of a component into its path macros when it saves it, and
     * expands its path macros when it loads it.
     */
    private static <T> @NotNull T loadAsTheApplication(@NotNull String componentName, @NotNull Object state, @NotNull Class<T> type) {
        var macros = PathMacroManager.getInstance(ApplicationManager.getApplication());
        var component = XmlSerializer.serialize(state);
        component.setName("component");
        component.setAttribute("name", componentName);
        var file = new Element("application").addContent(component);
        macros.collapsePaths(file);
        macros.expandPaths(file);
        return XmlSerializer.deserialize(file.getChild("component"), type);
    }
}
