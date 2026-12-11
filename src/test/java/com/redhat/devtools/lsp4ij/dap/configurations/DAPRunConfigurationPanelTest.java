/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.configurations;

import com.intellij.execution.RunManager;
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.ide.nls.NlsMessages;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.HyperlinkLabel;
import com.intellij.ui.components.JBList;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.client.LaunchUtils;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions.DebugAdapterField;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.settings.ui.JsonTextField;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jdom.Element;
import org.jetbrains.annotations.NotNull;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JEditorPane;
import javax.swing.JLabel;
import javax.swing.JRadioButton;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.ListCellRenderer;
import javax.swing.text.BadLocationException;
import java.awt.Component;
import java.io.InputStream;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * The editor of a DAP run configuration is one page which refers to a debug adapter of the settings (#2556): choosing
 * a debug adapter stores only its id, the ids of its first debug configurations and whether an attach starts it, and
 * saving a run configuration stores no setting of its debug adapter, so that a later change of the debug adapter
 * reaches it. Choosing one with debug configurations for one debug mode only selects that debug mode. The DAP
 * parameters of its debug configuration are shown read only, with {@code ${file}} and {@code ${workspaceFolder}} filled
 * in, and "Edit DAP parameters" gives it its own copy. A hint names the settings of the debug adapter which it
 * overrides with its own values, and removes them on request.
 */
public class DAPRunConfigurationPanelTest extends BasePlatformTestCase {

    private static final String SERVER_ID = "dap-run-configuration-panel-test";
    private static final String OTHER_SERVER_ID = "dap-run-configuration-panel-test-other";
    private static final String ATTACH_ONLY_SERVER_ID = "dap-run-configuration-panel-test-attach-only";
    private static final String LAUNCH_ONLY_SERVER_ID = "dap-run-configuration-panel-test-launch-only";

    private static final String LAUNCH_ONE = """
            {
              "request": "launch",
              "program": "${file}",
              "cwd": "${workspaceFolder}"
            }""";
    private static final String LAUNCH_TWO = """
            {
              "request": "launch",
              "name": "two"
            }""";
    private static final String ATTACH_ONE = """
            {
              "request": "attach",
              "host": "127.0.0.1",
              "port": 5678
            }""";

    // Absolute on Linux and macOS, and kept as they are on Windows, where a path which starts with a separator names a
    // directory from the root of the current drive
    private static final String WORKING_DIRECTORY = "/project";
    private static final String FILE = "/project/src/main.py";

    private static final String FIXTURE = "/dap/run-configuration-0.30.3.xml";
    private static final String FIXTURE_SERVER_ID = "5c1e2bd2-6f5e-4bb4-9e83-0b1e1d6d6a10";

    private UserDefinedDebugAdapterServerDefinition server;
    private UserDefinedDebugAdapterServerDefinition otherServer;
    private DAPSettingsEditor editor;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        server = new UserDefinedDebugAdapterServerDefinition(SERVER_ID, "Panel test", "dlv dap", List.of(),
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.py"), null)));
        server.setLaunchConfigurations(List.of(
                new LaunchConfiguration("launch_one", "Launch one", LAUNCH_ONE, DebugMode.LAUNCH),
                new LaunchConfiguration("launch_two", "Launch two", LAUNCH_TWO, DebugMode.LAUNCH),
                new LaunchConfiguration("attach_one", "Attach one", ATTACH_ONE, DebugMode.ATTACH)));
        server.setAttachAddress("$host");
        server.setAttachPort("$port");
        server.setAttachStartServer(true);
        server.setUrl("https://example.org/panel-test");
        server.setConnectTimeout(1000);
        server.setUserEnvironmentVariables(Map.of("PANEL_TEST", "1"));
        server.setInstallerConfiguration("{\"name\": \"Panel test\"}");
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(server);
        // Without debug configurations of its own, as one created without a template
        otherServer = new UserDefinedDebugAdapterServerDefinition(OTHER_SERVER_ID, "Panel test without configurations",
                "node server.js", List.of(), List.of());
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(otherServer);
        editor = createEditor(getProject());
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(server);
            DebugAdapterManager.getInstance().removeDebugAdapterServer(otherServer);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    // Debug adapter

    public void testChoosingADebugAdapterStoresOnlyWhatRefersToIt() throws Exception {
        var configuration = create();
        editor.resetFrom(configuration);

        chooseDebugAdapter("Panel test");
        editor.applyTo(configuration);

        Element stored = store(configuration);
        // The name names it if it is removed later, and isn't an own value of its name
        assertEquals(Set.of("referenceFormat", "serverId", "lastKnownServerName", "launchConfigurationId",
                "attachConfigurationId", "attachStartServer"), optionNames(stored));
        assertEquals("Panel test", configuration.getOptions().getLastKnownServerName());
        assertEmpty("no environment variables", envs(stored));
        assertEquals(SERVER_ID, configuration.getServerId());
        assertEquals("launch_one", configuration.getLaunchConfigurationId());
        assertEquals("attach_one", configuration.getAttachConfigurationId());
        assertTrue(configuration.isAttachStartServer());
        assertEquals(EnumSet.noneOf(DebugAdapterField.class), configuration.getOwnDebugAdapterFields());
    }

    public void testChoosingADebugAdapterWithoutDebugConfigurationsRefersToTheDefaultOnes() throws Exception {
        var configuration = create();
        editor.resetFrom(configuration);

        chooseDebugAdapter("Panel test without configurations");
        editor.applyTo(configuration);

        assertEquals(OTHER_SERVER_ID, configuration.getServerId());
        assertEquals("default_launch", configuration.getLaunchConfigurationId());
        assertEquals("default_attach", configuration.getAttachConfigurationId());
        assertFalse(configuration.isAttachStartServer());
    }

    public void testSavingANewRunConfigurationStoresNothing() throws Exception {
        var configuration = create();

        editor.resetFrom(configuration);
        editor.applyTo(configuration);

        assertEquals("only that it refers to a debug adapter", Set.of("referenceFormat"),
                optionNames(store(configuration)));
    }

    public void testSavingARunConfigurationAgainStoresNoSettingOfItsDebugAdapter() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setLaunchConfigurationId("launch_one");
        configuration.setFile(FILE);

        for (int round = 1; round <= 3; round++) {
            // A new editor for each opening, as the IDE creates one each time the dialog opens
            var roundEditor = createEditor(getProject());
            roundEditor.resetFrom(configuration);
            roundEditor.applyTo(configuration);

            assertEquals("after round " + round, Set.of("referenceFormat", "serverId", "launchConfigurationId", "file"),
                    optionNames(store(configuration)));
            assertEquals("after round " + round, EnumSet.noneOf(DebugAdapterField.class),
                    configuration.getOwnDebugAdapterFields());
        }
    }

    public void testARunConfigurationOf0303IsStoredAgainAsItWas() throws Exception {
        // Its debug adapter is no longer in the settings: the editor keeps it, and all of its own values
        var configuration = load();
        Element before = store(configuration);

        editor.resetFrom(configuration);
        editor.applyTo(configuration);

        assertEquals(JDOMUtil.write(before), JDOMUtil.write(store(configuration)));
        // By the name which it copied, and its id
        assertEquals(DAPBundle.message("dap.settings.editor.server.missing",
                DAPBundle.message("dap.settings.editor.server.nameAndId", "VSCode JS Debug", FIXTURE_SERVER_ID)),
                selectedDebugAdapter());
    }

    public void testADebugAdapterWhichIsNotFoundIsShownAndKept() throws Exception {
        var configuration = create();
        configuration.setServerId("a-debug-adapter-which-was-removed");

        editor.resetFrom(configuration);
        assertEquals(DAPBundle.message("dap.settings.editor.server.missing", "a-debug-adapter-which-was-removed"),
                selectedDebugAdapter());
        editor.applyTo(configuration);

        assertEquals("a-debug-adapter-which-was-removed", configuration.getServerId());
    }

    public void testThereIsNoEntryForNone() throws Exception {
        var configuration = create();
        // As the editor of an older LSP4IJ stored it for no debug adapter
        configuration.setServerId(UserDefinedDebugAdapterServerDefinition.NONE.getId());

        editor.resetFrom(configuration);

        assertDoesntContain(debugAdapterEntries(), UserDefinedDebugAdapterServerDefinition.NONE.getDisplayName());
        assertContainsElements(debugAdapterEntries(), "Panel test", "Panel test without configurations");
        assertNull("no debug adapter is selected", debugAdapterCombo().getSelectedItem());
        editor.applyTo(configuration);
        assertEquals(UserDefinedDebugAdapterServerDefinition.NONE.getId(), configuration.getServerId());
    }

    public void testEditOpensTheDebugAdapterOfAProjectOnly() throws Exception {
        var configuration = create();
        editor.resetFrom(configuration);
        assertFalse("nothing to edit without a debug adapter", button("dap.settings.editor.server.edit").isEnabled());

        chooseDebugAdapter("Panel test");
        assertTrue(button("dap.settings.editor.server.edit").isEnabled());
    }

    public void testEditIsDisabledInTheTemplatesOfRunConfigurations() throws Exception {
        // The default project has the templates, and the settings have no page of debug adapters for it
        Project defaultProject = ProjectManager.getInstance().getDefaultProject();
        editor = createEditor(defaultProject);
        var template = (DAPRunConfiguration) DAPConfigurationType.getInstance().getConfigurationFactories()[0]
                .createTemplateConfiguration(defaultProject);
        template.setServerId(SERVER_ID);

        editor.resetFrom(template);

        assertEquals("Panel test", selectedDebugAdapter());
        assertFalse(button("dap.settings.editor.server.edit").isEnabled());
    }

    public void testALaterChangeOfTheDebugAdapterIsShown() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setLaunchConfigurationId("launch_two");
        editor.resetFrom(configuration);
        assertEquals(LAUNCH_TWO, parameters(DebugMode.LAUNCH).getText());

        // As the settings page applies a change of the debug adapter, which tells the listeners
        String changed = LAUNCH_TWO.replace("two", "changed");
        DebugAdapterManager.getInstance().updateServerDefinition(new DebugAdapterManager.UpdateDebugAdapterServerRequest(
                server, server.getName(), server.getUrl(), server.getUserEnvironmentVariables(),
                server.isIncludeSystemEnvironmentVariables(), server.getCommandLine(), server.getConnectTimeout(),
                server.getDebugServerReadyPattern(), server.getLanguageMappings(), server.getFileTypeMappings(),
                List.of(new LaunchConfiguration("launch_two", "Launch two", changed, DebugMode.LAUNCH)),
                "debug.example.org", "4711", true, server.getInstallerConfiguration()), true);

        assertEquals(changed, parameters(DebugMode.LAUNCH).getText());
        assertEquals("debug.example.org", attachField("dap.settings.editor.configuration.attach.address.field")
                .getEmptyText().getText());
        assertEquals("4711", attachField("dap.settings.editor.configuration.attach.port.field").getEmptyText().getText());
        editor.applyTo(configuration);
        assertEquals("the run configuration still refers to it", "", configuration.getOptions().getOwnLaunchConfiguration());
    }

    // Debug mode of the chosen debug adapter

    public void testChoosingADebugAdapterWhichOnlyAttachesSelectsAttach() throws Exception {
        addToTheSettings(debugAdapter(ATTACH_ONLY_SERVER_ID, "Attach only",
                new LaunchConfiguration("attach_only", "Attach only", ATTACH_ONE, DebugMode.ATTACH)), false);
        var configuration = create();
        editor.resetFrom(configuration);
        assertEquals(DebugMode.LAUNCH, shownDebugMode());

        chooseDebugAdapter("Attach only");

        assertEquals(DebugMode.ATTACH, shownDebugMode());
        assertTrue("the attach card is shown", isShown(parameters(DebugMode.ATTACH)));
        assertEquals(ATTACH_ONE, parameters(DebugMode.ATTACH).getText());
        editor.applyTo(configuration);
        assertEquals(DebugMode.ATTACH, configuration.getDebugMode());
    }

    public void testChoosingADebugAdapterWhichOnlyLaunchesSelectsLaunch() throws Exception {
        addToTheSettings(debugAdapter(LAUNCH_ONLY_SERVER_ID, "Launch only",
                new LaunchConfiguration("launch_only", "Launch only", LAUNCH_ONE, DebugMode.LAUNCH)), false);
        var configuration = create();
        configuration.setDebugMode(DebugMode.ATTACH);
        editor.resetFrom(configuration);
        assertEquals(DebugMode.ATTACH, shownDebugMode());

        chooseDebugAdapter("Launch only");

        assertEquals(DebugMode.LAUNCH, shownDebugMode());
        assertTrue("the launch card is shown", isShown(parameters(DebugMode.LAUNCH)));
        editor.applyTo(configuration);
        assertEquals(DebugMode.LAUNCH, configuration.getDebugMode());
    }

    public void testChoosingADebugAdapterWithBothOrNoDebugConfigurationsKeepsTheDebugMode() throws Exception {
        for (String name : List.of("Panel test", "Panel test without configurations")) {
            for (DebugMode debugMode : DebugMode.values()) {
                var configuration = create();
                configuration.setDebugMode(debugMode);
                editor.resetFrom(configuration);

                chooseDebugAdapter(name);

                assertEquals(name, debugMode, shownDebugMode());
                editor.applyTo(configuration);
                assertEquals(name, debugMode, configuration.getDebugMode());
            }
        }
    }

    public void testARunConfigurationOfADebugAdapterWhichOnlyAttachesKeepsItsStoredDebugMode() throws Exception {
        addToTheSettings(debugAdapter(ATTACH_ONLY_SERVER_ID, "Attach only",
                new LaunchConfiguration("attach_only", "Attach only", ATTACH_ONE, DebugMode.ATTACH)), false);
        var configuration = create();
        configuration.setServerId(ATTACH_ONLY_SERVER_ID);
        configuration.setDebugMode(DebugMode.LAUNCH);

        // Shown as it is stored, which isn't a choice of the user
        editor.resetFrom(configuration);

        assertEquals("Attach only", selectedDebugAdapter());
        assertEquals(DebugMode.LAUNCH, shownDebugMode());
        editor.applyTo(configuration);
        assertEquals(DebugMode.LAUNCH, configuration.getDebugMode());
    }

    public void testADebugAdapterWhichOnlyAttachesSelectsAttachWhenNewChoosesIt() throws Exception {
        var configuration = create();
        editor.resetFrom(configuration);

        // As the dialog of New… adds it to the settings, which show it in the drop-down at once: not chosen yet
        addToTheSettings(debugAdapter(ATTACH_ONLY_SERVER_ID, "Attach only",
                new LaunchConfiguration("attach_only", "Attach only", ATTACH_ONE, DebugMode.ATTACH)), true);
        assertContainsElements(debugAdapterEntries(), "Attach only");
        assertEquals(DebugMode.LAUNCH, shownDebugMode());

        // New… then chooses it, as the user does
        chooseDebugAdapter("Attach only");

        assertEquals(DebugMode.ATTACH, shownDebugMode());
    }

    // Own values of the settings of the debug adapter

    public void testTheHintNamesTheSettingsWhichTheRunConfigurationOverrides() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        // As a plugin sets them in a preset
        configuration.setCommand("python -m debugpy.adapter");
        configuration.setServerMappings(List.of(ServerMappingSettings.createLanguageMappingSettings("Python", null)));

        editor.resetFrom(configuration);

        String fields = NlsMessages.formatAndList(List.of(DAPBundle.message("dap.settings.editor.override.command"),
                DAPBundle.message("dap.settings.editor.override.mappings")));
        assertEquals(normalize(DAPBundle.message("dap.settings.editor.override.hint", fields)), hintText());
        assertTrue(useTheDebugAdaptersSettings().isVisible());
    }

    public void testUsingTheSettingsOfTheDebugAdapterRemovesTheOwnValues() throws Exception {
        var configuration = load();
        assertEquals(EnumSet.allOf(DebugAdapterField.class), configuration.getOwnDebugAdapterFields());
        // Its debug adapter is in the settings again
        var fixtureServer = new UserDefinedDebugAdapterServerDefinition(FIXTURE_SERVER_ID, "VSCode JS Debug",
                "node dapDebugServer.js ${port}", List.of(), List.of());
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(fixtureServer);
        try {
            editor.resetFrom(configuration);
            assertTrue(isShown(overrideHint()));

            useTheDebugAdaptersSettings().doClick();
            assertFalse(isShown(overrideHint()));
            editor.applyTo(configuration);

            assertEquals(EnumSet.noneOf(DebugAdapterField.class), configuration.getOwnDebugAdapterFields());
            // It uses those of its debug adapter, its wait too: no longer a copy, as it is stored
            assertFalse(configuration.getOptions().isCopyOfDebugAdapter());
            Element stored = store(configuration);
            assertContainsElements(optionNames(stored), "referenceFormat");
            assertDoesntContain(optionNames(stored), "command", "serverMappings", "serverName", "serverUrl",
                    "debugServerWaitStrategy", "debugServerReadyPattern", "connectTimeout", "installerConfiguration");
            assertEmpty("no environment variables", envs(stored));
            assertEquals(EnvironmentVariablesData.DEFAULT, configuration.getOwnEnvData());
            // What belongs to its debug session stays
            assertContainsElements(optionNames(stored), "serverId", "file", "workingDirectory", "launchConfiguration",
                    "attachAddress", "attachPort", "serverTrace");
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(fixtureServer);
        }
    }

    public void testChoosingAnotherDebugAdapterDropsTheOwnValuesMeantForThePreviousOne() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        // As a preset of a plugin, or a copy which an older LSP4IJ took, for the debug adapter which it refers to
        configuration.setCommand("python -m debugpy.adapter");
        configuration.setEnvData(EnvironmentVariablesData.create(Map.of("OWN", "1"), true));
        configuration.setServerMappings(List.of(ServerMappingSettings.createLanguageMappingSettings("Python", null)));
        configuration.setServerName("Own name");
        // What belongs to its debug session
        configuration.setLaunchConfiguration("{\"request\": \"launch\", \"own\": true}");
        configuration.setAttachAddress("debug.example.org");
        configuration.setAttachPort("4711");
        editor.resetFrom(configuration);
        assertTrue(isShown(overrideHint()));

        chooseDebugAdapter("Panel test without configurations");

        assertFalse("the own values are dropped", isShown(overrideHint()));
        editor.applyTo(configuration);
        assertEquals(OTHER_SERVER_ID, configuration.getServerId());
        assertEquals(EnumSet.noneOf(DebugAdapterField.class), configuration.getOwnDebugAdapterFields());
        assertEquals(EnvironmentVariablesData.DEFAULT, configuration.getOwnEnvData());
        assertEquals("node server.js", configuration.getOptions().resolveCommand());
        // Its own DAP parameters, and its own address and port of an attach, stay
        assertEquals("{\"request\": \"launch\", \"own\": true}", configuration.getOptions().getOwnLaunchConfiguration());
        assertEquals("debug.example.org", configuration.getOptions().getOwnAttachAddress());
        assertEquals("4711", configuration.getOptions().getOwnAttachPort());
    }

    public void testChoosingTheSameDebugAdapterAgainKeepsTheOwnValues() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setCommand("python -m debugpy.adapter");
        editor.resetFrom(configuration);

        chooseDebugAdapter("Panel test without configurations");
        chooseDebugAdapter("Panel test");

        assertTrue("the hint is shown again", isShown(overrideHint()));
        editor.applyTo(configuration);
        assertEquals(EnumSet.of(DebugAdapterField.COMMAND), configuration.getOwnDebugAdapterFields());
    }

    public void testChoosingItsDebugAdapterAgainRestoresWhatTheRunConfigurationChoseForIt() throws Exception {
        addToTheSettings(debugAdapter(LAUNCH_ONLY_SERVER_ID, "Launch only",
                new LaunchConfiguration("launch_only", "Launch only", LAUNCH_ONE, DebugMode.LAUNCH)), false);
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.setLaunchConfigurationId("launch_two");
        configuration.setAttachConfigurationId("attach_one");
        configuration.setAttachStartServer(false);
        editor.resetFrom(configuration);

        // Another one, whose defaults it takes, and its own again
        chooseDebugAdapter("Launch only");
        assertEquals(DebugMode.LAUNCH, shownDebugMode());
        chooseDebugAdapter("Panel test");

        assertEquals(DebugMode.ATTACH, shownDebugMode());
        editor.applyTo(configuration);
        assertEquals(SERVER_ID, configuration.getServerId());
        assertEquals(DebugMode.ATTACH, configuration.getDebugMode());
        assertEquals("launch_two", configuration.getLaunchConfigurationId());
        assertEquals("attach_one", configuration.getAttachConfigurationId());
        assertFalse("not the default of the debug adapter", configuration.isAttachStartServer());

        // Another one which it didn't refer to gets the defaults of that one
        editor.resetFrom(configuration);
        chooseDebugAdapter("Launch only");
        editor.applyTo(configuration);
        assertEquals("launch_only", configuration.getLaunchConfigurationId());
    }

    public void testWithoutADebugAdapterTheHintSaysThatItRunsWithItsOwnValues() throws Exception {
        var configuration = create();
        configuration.setCommand("node dapDebugServer.js ${port}");

        editor.resetFrom(configuration);

        assertEquals(normalize(DAPBundle.message("dap.settings.editor.override.hint.noDebugAdapter",
                DAPBundle.message("dap.settings.editor.override.command"))), hintText());
        assertFalse("nothing else to run with", useTheDebugAdaptersSettings().isVisible());
    }

    public void testARunConfigurationWithoutOwnValuesShowsNoHint() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);

        editor.resetFrom(configuration);

        assertFalse(isShown(overrideHint()));
    }

    // DAP parameters

    public void testTheDapParametersOfTheDebugConfigurationAreShownReadOnlyAndFilledIn() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setWorkingDirectory(WORKING_DIRECTORY);
        configuration.setFile(FILE);

        editor.resetFrom(configuration);

        var launch = parameters(DebugMode.LAUNCH);
        assertTrue("read only", launch.isViewer());
        assertEquals(LAUNCH_ONE.replace("${file}", FILE).replace("${workspaceFolder}", WORKING_DIRECTORY),
                launch.getText());
        assertTrue(isShown(link(DebugMode.LAUNCH, "dap.settings.editor.configuration.parameters.edit")));
        assertFalse(isShown(link(DebugMode.LAUNCH, "dap.settings.editor.configuration.parameters.reset")));
    }

    public void testWithoutAFileTheVariableOfTheFileStays() throws Exception {
        // The run then takes the file of the selected editor
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setWorkingDirectory(WORKING_DIRECTORY);

        editor.resetFrom(configuration);

        assertEquals(LAUNCH_ONE.replace("${workspaceFolder}", WORKING_DIRECTORY), parameters(DebugMode.LAUNCH).getText());
    }

    public void testTheFilledInValuesFollowTheFileAsItIsEdited() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setWorkingDirectory(WORKING_DIRECTORY);
        editor.resetFrom(configuration);

        fileField().setText(FILE);

        assertEquals(LAUNCH_ONE.replace("${file}", FILE).replace("${workspaceFolder}", WORKING_DIRECTORY),
                parameters(DebugMode.LAUNCH).getText());
    }

    public void testEditDapParametersGivesTheRunConfigurationItsOwnCopy() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setFile(FILE);
        editor.resetFrom(configuration);

        link(DebugMode.LAUNCH, "dap.settings.editor.configuration.parameters.edit").doClick();

        var launch = parameters(DebugMode.LAUNCH);
        assertFalse("editable", launch.isViewer());
        assertEquals("as the debug configuration writes them", LAUNCH_ONE, launch.getText());
        assertTrue(isShown(link(DebugMode.LAUNCH, "dap.settings.editor.configuration.parameters.reset")));
        assertFalse(isShown(link(DebugMode.LAUNCH, "dap.settings.editor.configuration.parameters.edit")));
        assertFalse("the debug configuration isn't used", debugConfigurationCombo(DebugMode.LAUNCH).isEnabled());
        editor.applyTo(configuration);
        assertEquals(LAUNCH_ONE, configuration.getOptions().getOwnLaunchConfiguration());
        assertEquals("the attach still refers to its debug configuration", "",
                configuration.getOptions().getOwnAttachConfiguration());
    }

    public void testResetToTheDebugConfigurationRemovesTheOwnCopy() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setLaunchConfiguration("{\"request\": \"launch\", \"own\": true}");
        editor.resetFrom(configuration);
        assertEquals("{\"request\": \"launch\", \"own\": true}", parameters(DebugMode.LAUNCH).getText());
        assertFalse(parameters(DebugMode.LAUNCH).isViewer());

        link(DebugMode.LAUNCH, "dap.settings.editor.configuration.parameters.reset").doClick();

        assertTrue(parameters(DebugMode.LAUNCH).isViewer());
        // Without a working directory, the run takes the project's directory
        assertEquals(LAUNCH_ONE.replace("${workspaceFolder}", LaunchUtils.getWorkspaceFolder(null, getProject())),
                parameters(DebugMode.LAUNCH).getText());
        editor.applyTo(configuration);
        assertEquals("", configuration.getOptions().getOwnLaunchConfiguration());
        assertDoesntContain(optionNames(store(configuration)), "launchConfiguration");
    }

    public void testChoosingAnotherDebugConfigurationShowsItsDapParameters() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        editor.resetFrom(configuration);
        var combo = debugConfigurationCombo(DebugMode.LAUNCH);
        assertEquals("the first one, for a run configuration which names none", "launch_one",
                ((LaunchConfiguration) combo.getSelectedItem()).getId());

        combo.setSelectedIndex(1);

        assertEquals(LAUNCH_TWO, parameters(DebugMode.LAUNCH).getText());
        editor.applyTo(configuration);
        assertEquals("launch_two", configuration.getLaunchConfigurationId());
        assertEquals("", configuration.getOptions().getOwnLaunchConfiguration());
    }

    public void testTheAttachModeShowsTheDapParametersOfTheAttachConfiguration() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        editor.resetFrom(configuration);

        debugModeButton("dap.settings.editor.configuration.debug.mode.attach").doClick();

        assertTrue(parameters(DebugMode.ATTACH).isViewer());
        assertEquals(ATTACH_ONE, parameters(DebugMode.ATTACH).getText());
        editor.applyTo(configuration);
        assertEquals(DebugMode.ATTACH, configuration.getDebugMode());
    }

    public void testADebugAdapterWithoutPredefinedConfigurationsShowsTheHintAndTheDefaultParameters() throws Exception {
        var configuration = create();
        configuration.setServerId(OTHER_SERVER_ID);
        configuration.setLaunchConfigurationId("default_launch");

        editor.resetFrom(configuration);

        assertFalse("no drop-down without predefined configurations", debugConfigurationCombo(DebugMode.LAUNCH).isVisible());
        assertTrue(parameters(DebugMode.LAUNCH).getText().contains("\"request\": \"launch\""));
        editor.applyTo(configuration);
        assertEquals("default_launch", configuration.getLaunchConfigurationId());
    }

    public void testTheHintOfADebugAdapterWithoutPredefinedConfigurationsSaysThatTheDefaultParametersAreUsed()
            throws Exception {
        // Not the one of the settings, which says what a run configuration uses, which shows them read only
        var configuration = create();
        configuration.setServerId(OTHER_SERVER_ID);
        editor.resetFrom(configuration);

        assertEquals(withoutMarkup(DAPBundle.message(
                        "dap.settings.editor.configuration.launch.none.runConfiguration", "")),
                predefinedConfigurationsHint(DebugMode.LAUNCH));
        debugModeButton("dap.settings.editor.configuration.debug.mode.attach").doClick();
        assertEquals(withoutMarkup(DAPBundle.message(
                        "dap.settings.editor.configuration.attach.none.runConfiguration", "")),
                predefinedConfigurationsHint(DebugMode.ATTACH));
        assertFalse(predefinedConfigurationsHint(DebugMode.ATTACH).contains("a run configuration uses"));
    }

    // Attach

    public void testTheEmptyAddressAndPortShowThoseOfTheDebugAdapter() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setDebugMode(DebugMode.ATTACH);

        editor.resetFrom(configuration);

        var address = attachField("dap.settings.editor.configuration.attach.address.field");
        var port = attachField("dap.settings.editor.configuration.attach.port.field");
        assertEquals("", address.getText());
        assertEquals("$host", address.getEmptyText().getText());
        assertEquals("$port", port.getEmptyText().getText());
        // The previews resolve the references of the debug adapter in the DAP parameters which the run sends
        assertEquals(List.of("127.0.0.1", "5678"), attachPreviews());
        // The tooltips still say what the fields take (#2582)
        assertEquals(DAPBundle.message("dap.settings.editor.configuration.attach.address.tooltip"), address.getToolTipText());
        editor.applyTo(configuration);
        assertEquals("", configuration.getOptions().getOwnAttachAddress());
        assertEquals("$host", configuration.getAttachAddress());
    }

    public void testTheEmptyAddressOfACopyWhichIsNotConvertedShowsWhereItConnects() throws Exception {
        // A copy which an older LSP4IJ stored without an address connects to the loopback addresses, not to the address
        // of its debug adapter, until it is converted
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.getOptions().setCopyOfDebugAdapter();

        editor.resetFrom(configuration);

        var address = attachField("dap.settings.editor.configuration.attach.address.field");
        assertEquals("localhost", address.getEmptyText().getText());
        var port = attachField("dap.settings.editor.configuration.attach.port.field");
        assertEquals("$port", port.getEmptyText().getText());
        // Once it uses the settings of its debug adapter, as it does once it is applied, the address of its debug
        // adapter
        useTheDebugAdaptersSettings().doClick();
        assertEquals("$host", address.getEmptyText().getText());
        editor.applyTo(configuration);
        assertEquals("$host", configuration.getAttachAddress());
    }

    public void testATypedAddressAndPortAreStoredAsOwnValues() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        editor.resetFrom(configuration);

        attachField("dap.settings.editor.configuration.attach.address.field").setText("debug.example.org");
        attachField("dap.settings.editor.configuration.attach.port.field").setText("4711");
        editor.applyTo(configuration);

        assertEquals("debug.example.org", configuration.getOptions().getOwnAttachAddress());
        assertEquals("4711", configuration.getOptions().getOwnAttachPort());
    }

    // Page

    public void testTheEditorIsOnePageWithoutTheSettingsOfTheDebugAdapter() {
        var component = editor.getComponent();

        assertEmpty("no tabs", UIUtil.findComponentsOfType(component, JTabbedPane.class));
        // The command, the environment variables, the mappings and the installer are those of the debug adapter
        var labels = UIUtil.findComponentsOfType(component, JLabel.class).stream().map(JLabel::getText).toList();
        assertDoesntContain(labels, DAPBundle.message("dap.settings.editor.server.command.field"),
                DAPBundle.message("dap.settings.editor.server.connecting.strategy.label"),
                DAPBundle.message("dap.settings.editor.mappings.title"));
        assertContainsElements(labels, DAPBundle.message("dap.settings.editor.server.field"),
                DAPBundle.message("dap.settings.editor.configuration.debug.mode"),
                DAPBundle.message("dap.settings.editor.server.serverTrace.field"));
    }

    // Helpers

    private @NotNull DAPSettingsEditor createEditor(@NotNull Project project) {
        var created = new DAPSettingsEditor(project);
        Disposer.register(getTestRootDisposable(), created);
        return created;
    }

    private @NotNull DAPRunConfiguration create() {
        var factory = DAPConfigurationType.getInstance().getConfigurationFactories()[0];
        return (DAPRunConfiguration) RunManager.getInstance(getProject()).createConfiguration("test", factory).getConfiguration();
    }

    /**
     * Loads a run configuration which LSP4IJ 0.30.3 stored, with its copy of its debug adapter.
     */
    private @NotNull DAPRunConfiguration load() throws Exception {
        var configuration = (DAPRunConfiguration) DAPConfigurationType.getInstance().getConfigurationFactories()[0]
                .createTemplateConfiguration(getProject());
        try (InputStream stream = DAPRunConfigurationPanelTest.class.getResourceAsStream(FIXTURE)) {
            assertNotNull("The fixture " + FIXTURE + " is on the class path", stream);
            configuration.readExternal(JDOMUtil.load(stream));
        }
        // The platform reads stored options into new ones, which 0.30.3 stored without referenceFormat
        assertTrue("it reads as a copy of its debug adapter", configuration.getOptions().isCopyOfDebugAdapter());
        return configuration;
    }

    /**
     * Returns a user-defined debug adapter with the given debug configurations.
     */
    private static @NotNull UserDefinedDebugAdapterServerDefinition debugAdapter(
            @NotNull String id,
            @NotNull String name,
            @NotNull LaunchConfiguration... configurations) {
        var debugAdapter = new UserDefinedDebugAdapterServerDefinition(id, name, "dlv dap", List.of(), List.of());
        debugAdapter.setLaunchConfigurations(List.of(configurations));
        return debugAdapter;
    }

    /**
     * Adds the given debug adapter to the settings until the end of the test, telling the listeners of the settings, as
     * the editor, if notify is true.
     */
    private void addToTheSettings(@NotNull UserDefinedDebugAdapterServerDefinition debugAdapter, boolean notify) {
        var manager = DebugAdapterManager.getInstance();
        if (notify) {
            manager.addDebugAdapterServer(debugAdapter);
        } else {
            manager.addDebugAdapterServerWithoutNotification(debugAdapter);
        }
        Disposer.register(getTestRootDisposable(), () -> manager.removeDebugAdapterServer(debugAdapter));
    }

    private static @NotNull Element store(@NotNull DAPRunConfiguration configuration) {
        var element = new Element("configuration");
        configuration.writeExternal(element);
        return element;
    }

    private static @NotNull List<Element> envs(@NotNull Element stored) {
        var envs = stored.getChild("envs");
        return envs != null ? envs.getChildren() : List.of();
    }

    private static @NotNull Set<String> optionNames(@NotNull Element stored) {
        return stored.getChildren("option").stream()
                .map(option -> option.getAttributeValue("name"))
                .collect(Collectors.toSet());
    }

    /**
     * Returns the field of the editor which the label of the given key labels.
     */
    private @NotNull JComponent labeled(@NotNull String labelKey) {
        String text = DAPBundle.message(labelKey);
        return UIUtil.findComponentsOfType(editor.getComponent(), JLabel.class).stream()
                .filter(label -> text.equals(label.getText()) && label.getLabelFor() instanceof JComponent)
                .map(label -> (JComponent) label.getLabelFor())
                .findFirst()
                .orElseThrow(() -> new AssertionError("No field labeled " + text));
    }

    private @NotNull JComboBox<?> debugAdapterCombo() {
        return (JComboBox<?>) labeled("dap.settings.editor.server.field");
    }

    @SuppressWarnings("unchecked")
    private @NotNull String render(@NotNull Object entry) {
        var renderer = (ListCellRenderer<Object>) debugAdapterCombo().getRenderer();
        var rendered = renderer.getListCellRendererComponent(new JBList<>(), entry, 0, false, false);
        return ((JLabel) rendered).getText();
    }

    private @NotNull List<String> debugAdapterEntries() {
        var combo = debugAdapterCombo();
        return IntStream.range(0, combo.getItemCount()).mapToObj(i -> render(combo.getItemAt(i))).toList();
    }

    private @NotNull String selectedDebugAdapter() {
        var selected = debugAdapterCombo().getSelectedItem();
        assertNotNull("a debug adapter is selected", selected);
        return render(selected);
    }

    /**
     * Chooses the debug adapter of the given name, as the user does.
     */
    private void chooseDebugAdapter(@NotNull String name) {
        var combo = debugAdapterCombo();
        var entry = IntStream.range(0, combo.getItemCount())
                .mapToObj(combo::getItemAt)
                .filter(candidate -> name.equals(render(candidate)))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No debug adapter " + name));
        combo.setSelectedItem(entry);
    }

    private @NotNull JButton button(@NotNull String key) {
        String text = DAPBundle.message(key);
        return UIUtil.findComponentsOfType(editor.getComponent(), JButton.class).stream()
                .filter(button -> text.equals(button.getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No button " + text));
    }

    private @NotNull JRadioButton debugModeButton(@NotNull String key) {
        String text = DAPBundle.message(key);
        return UIUtil.findComponentsOfType(editor.getComponent(), JRadioButton.class).stream()
                .filter(button -> text.equals(button.getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No radio button " + text));
    }

    /**
     * Returns the debug mode which the radio buttons show.
     */
    private @NotNull DebugMode shownDebugMode() {
        boolean attach = debugModeButton("dap.settings.editor.configuration.debug.mode.attach").isSelected();
        assertEquals("one debug mode is selected", !attach,
                debugModeButton("dap.settings.editor.configuration.debug.mode.launch").isSelected());
        return attach ? DebugMode.ATTACH : DebugMode.LAUNCH;
    }

    private @NotNull JTextField fileField() {
        return UIUtil.findComponentOfType(labeled("dap.settings.editor.configuration.file.field"), JTextField.class);
    }

    private @NotNull JsonTextField parameters(@NotNull DebugMode debugMode) {
        return (JsonTextField) labeled(debugMode == DebugMode.ATTACH
                ? "dap.settings.editor.configuration.attach.parameters.field"
                : "dap.settings.editor.configuration.launch.parameters.field");
    }

    private @NotNull JComboBox<?> debugConfigurationCombo(@NotNull DebugMode debugMode) {
        return (JComboBox<?>) labeled(debugMode == DebugMode.ATTACH
                ? "dap.settings.editor.configuration.attach.use"
                : "dap.settings.editor.configuration.launch.use");
    }

    /**
     * Returns the link of the given key in the card of the given debug mode.
     */
    private @NotNull HyperlinkLabel link(@NotNull DebugMode debugMode, @NotNull String key) {
        var card = (JComponent) parameters(debugMode).getParent();
        String text = DAPBundle.message(key);
        return UIUtil.findComponentsOfType(card, HyperlinkLabel.class).stream()
                .filter(link -> text.equals(link.getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No link " + text));
    }

    private @NotNull HyperlinkLabel useTheDebugAdaptersSettings() {
        String text = DAPBundle.message("dap.settings.editor.override.use");
        return UIUtil.findComponentsOfType(editor.getComponent(), HyperlinkLabel.class).stream()
                .filter(link -> text.equals(link.getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No link " + text));
    }

    /**
     * Returns the hint which names the settings of the debug adapter which the run configuration overrides: the parent
     * of the panel of its link.
     */
    private @NotNull JComponent overrideHint() {
        return (JComponent) useTheDebugAdaptersSettings().getParent().getParent();
    }

    /**
     * Returns the text of the hint, without its markup.
     */
    private @NotNull String hintText() {
        assertTrue("the hint is shown", isShown(overrideHint()));
        return UIUtil.findComponentsOfType(overrideHint(), JEditorPane.class).stream()
                .map(DAPRunConfigurationPanelTest::textOf)
                .collect(Collectors.joining());
    }

    /**
     * Returns the hint of the card of the given debug mode which says that the debug adapter has no predefined debug
     * configurations for it, without its markup, as it is shown.
     */
    private @NotNull String predefinedConfigurationsHint(@NotNull DebugMode debugMode) {
        var card = (JComponent) parameters(debugMode).getParent();
        var hints = UIUtil.findComponentsOfType(card, JEditorPane.class).stream()
                .filter(this::isShown)
                .map(DAPRunConfigurationPanelTest::textOf)
                .filter(text -> text.contains("no predefined"))
                .toList();
        assertEquals("one hint is shown in the card of " + debugMode, 1, hints.size());
        return hints.get(0);
    }

    private static @NotNull String withoutMarkup(@NotNull String html) {
        return normalize(html.replaceAll("<[^>]+>", ""));
    }

    private static @NotNull String textOf(@NotNull JEditorPane pane) {
        try {
            var document = pane.getDocument();
            return normalize(document.getText(0, document.getLength()));
        } catch (BadLocationException e) {
            throw new AssertionError(e);
        }
    }

    private static @NotNull String normalize(@NotNull String text) {
        return text.replaceAll("\\s+", " ").trim();
    }

    /**
     * Returns whether the given component is shown with the editor: it and its parents up to the editor are visible.
     */
    private boolean isShown(@NotNull JComponent component) {
        for (Component current = component; current != null && current != editor.getComponent();
             current = current.getParent()) {
            if (!current.isVisible()) {
                return false;
            }
        }
        return true;
    }

    private @NotNull JBTextField attachField(@NotNull String labelKey) {
        return UIUtil.findComponentOfType(labeled(labelKey), JBTextField.class);
    }

    /**
     * Returns the previews of the address and the port, in this order: the label next to each field.
     */
    private @NotNull List<String> attachPreviews() {
        return List.of(preview("dap.settings.editor.configuration.attach.address.field"),
                preview("dap.settings.editor.configuration.attach.port.field"));
    }

    private @NotNull String preview(@NotNull String labelKey) {
        return UIUtil.findComponentsOfType(labeled(labelKey), JLabel.class).get(0).getText();
    }
}
