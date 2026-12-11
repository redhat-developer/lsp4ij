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
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.xmlb.SkipDefaultsSerializationFilter;
import com.intellij.util.xmlb.XmlSerializer;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateBase;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateBase;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedInput;
import org.jdom.Element;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Map;

/**
 * The settings of the user-defined language servers and debug adapters keep the path macros of their commands, as
 * {@code $USER_HOME$}, when the application loads them, instead of the application's storage expanding them (#2384),
 * and so do the values of the inputs of the command of a language server (#2368), and the values of the template which
 * a server was created from (#2604).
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

    public void testALanguageServerKeepsItsInputsAndTheMacrosOfTheirValues() {
        // A value which an installer gave, and one which the user typed with an absolute path in the home (#2368)
        String home = PathMacroManager.getInstance(ApplicationManager.getApplication()).expandPath("$USER_HOME$");
        var inputs = List.of(new UserDefinedInput("installpath", "Path to the camel-lsp-server JAR", false, true),
                new UserDefinedInput("definitions", "Path to globalTypes.d.luau", true, false));
        var item = new UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings();
        item.setCommandLine("java -jar ${input:installpath} --definitions=${input:definitions}");
        item.setInputs(UserDefinedInputSettings.toInputSettings(inputs));
        item.setInputValues(Map.of("installpath", "$USER_HOME$/.lsp4ij/lsp/camel-lsp-server/camel-lsp-server.jar",
                "definitions", home + "/luau/globalTypes.d.luau"));
        var state = newState(UserDefinedLanguageServerSettings.MyState.class);
        state.myState.put("camel", item);

        var settings = new UserDefinedLanguageServerSettings();
        settings.loadState(loadAsTheApplication("UserDefinedLanguageServerSettingsState", state, UserDefinedLanguageServerSettings.MyState.class));

        var loadedItem = settings.getUserDefinedLanguageServerSettings("camel");
        assertEquals(inputs, UserDefinedInputSettings.toInputs(loadedItem.getInputs()));
        assertEquals(Map.of("installpath", "$USER_HOME$/.lsp4ij/lsp/camel-lsp-server/camel-lsp-server.jar",
                "definitions", "$USER_HOME$/luau/globalTypes.d.luau"), loadedItem.getInputValues());
    }

    public void testALanguageServerWithoutInputsIsSavedAsBefore() {
        var before = new UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings();
        before.setCommandLine(COMMAND);
        var item = new UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings();
        item.setCommandLine(COMMAND);
        // as the New Language Server dialog and the settings page give a language server without inputs
        item.setInputs(UserDefinedInputSettings.toInputSettings(List.of()));
        item.setInputValues(Map.of());

        // Without the values which are the defaults, as the storage of the application saves the settings
        String saved = JDOMUtil.write(XmlSerializer.serialize(item, new SkipDefaultsSerializationFilter()));
        assertEquals(JDOMUtil.write(XmlSerializer.serialize(before, new SkipDefaultsSerializationFilter())), saved);
        assertFalse(saved, saved.contains("input"));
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

    public void testTheBaseOfALanguageServerKeepsTheMacrosOfItsTemplate() {
        // As the installer of a template which installs into the home, and a configuration which refers to it (#2604)
        var template = new LanguageServerTemplate();
        template.setId("clangd");
        template.setInstallerConfiguration("{\"properties\": {\"serverDist\": \"$USER_HOME$/.lsp4ij/lsp/clangd\"}}");
        template.setConfiguration("{\"clangd.path\": \"$USER_HOME$/.lsp4ij/lsp/clangd/bin/clangd\"}");
        template.setClientConfiguration("{}");
        var base = LanguageServerTemplateBase.of(template);
        var item = new UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings();
        item.setCommandLine(COMMAND);
        item.setTemplateBase(base);
        var state = newState(UserDefinedLanguageServerSettings.MyState.class);
        state.myState.put("clangd", item);

        var settings = new UserDefinedLanguageServerSettings();
        settings.loadState(loadAsTheApplication("UserDefinedLanguageServerSettingsState", state,
                UserDefinedLanguageServerSettings.MyState.class));

        var loaded = settings.getUserDefinedLanguageServerSettings("clangd").getTemplateBase();
        assertNotNull(loaded);
        assertEquals(template.getInstallerConfiguration(), loaded.getInstallerConfiguration());
        assertEquals(template.getConfiguration(), loaded.getConfiguration());
        assertEquals(base.getTemplateVersion(), loaded.getTemplateVersion());
    }

    public void testTheBaseOfADebugAdapterKeepsTheMacrosOfItsTemplate() {
        var template = new DAPTemplate();
        template.setId("codelldb");
        template.setInstallerConfiguration("{\"properties\": {\"serverDist\": \"$USER_HOME$/.lsp4ij/dap/codelldb\"}}");
        template.setLaunchConfigurations(List.of(new LaunchConfiguration("launch.json", "Launch",
                "{\"sourceMap\": {\"/rustc\": \"$USER_HOME$/.rustup\"}}", DebugMode.LAUNCH)));
        var item = new UserDefinedDebugAdapterServerSettings.ItemSettings();
        item.setCommandLine(COMMAND);
        item.setTemplateBase(DAPTemplateBase.of(template));
        var state = newState(UserDefinedDebugAdapterServerSettings.MyState.class);
        state.myState.put("codelldb", item);

        var settings = new UserDefinedDebugAdapterServerSettings();
        settings.loadState(loadAsTheApplication("debugAdapterServerSettingsState", state,
                UserDefinedDebugAdapterServerSettings.MyState.class));

        var loaded = settings.getSettings("codelldb").getTemplateBase();
        assertNotNull(loaded);
        assertEquals(template.getInstallerConfiguration(), loaded.getInstallerConfiguration());
        assertEquals("{\"sourceMap\": {\"/rustc\": \"$USER_HOME$/.rustup\"}}",
                loaded.getLaunchConfigurations().get(0).getContent());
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
