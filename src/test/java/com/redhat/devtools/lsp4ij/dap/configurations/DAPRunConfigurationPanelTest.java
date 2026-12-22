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

import com.intellij.diff.util.DiffUserDataKeys;
import com.intellij.execution.RunManager;
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.ide.nls.NlsMessages;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.PlatformTestUtil;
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
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory;
import com.redhat.devtools.lsp4ij.dap.settings.ui.NewDebugAdapterServerDialogs;
import com.redhat.devtools.lsp4ij.server.definition.ServerMapping;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import com.redhat.devtools.lsp4ij.settings.ServerReferenceChoices;
import com.redhat.devtools.lsp4ij.settings.ui.CommandLineWidget;
import com.redhat.devtools.lsp4ij.settings.ui.JsonTextField;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import com.redhat.devtools.lsp4ij.templates.ServerTemplate;
import org.jdom.Element;
import org.jetbrains.annotations.NotNull;

import javax.swing.JButton;
import javax.swing.JCheckBox;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * The editor of a DAP run configuration is one page which refers to a debug adapter of the settings (#2556): choosing
 * a debug adapter stores only its id, the id of its first debug configuration of the debug mode and whether an attach
 * starts it, and saving a run configuration stores no setting of its debug adapter, so that a later change of the debug
 * adapter reaches it. Choosing one with debug configurations for one debug mode only selects that debug mode. The DAP
 * parameters of its debug configuration are shown read only, with {@code ${file}} and {@code ${workspaceFolder}} filled
 * in, and "Edit DAP parameters" gives it its own copy. A hint names the settings of the debug adapter which it
 * overrides with its own values, and removes them on request. The command which the run starts the debug adapter with
 * is shown read only when the run starts it, with a hint when it has none (#2634). A shared run configuration in
 * another IDE shows the debug adapter which stands in for its own, and keeps the id which it stores; choosing one of
 * several which match keeps it in the workspace (#2587). The run configuration stores one debug configuration, of its
 * debug mode, and its own DAP parameters once (#2559): switching the debug mode refers to the first debug
 * configuration of the new one, and drops the own DAP parameters, which were meant for the other one.
 */
public class DAPRunConfigurationPanelTest extends BasePlatformTestCase {

    private static final String SERVER_ID = "dap-run-configuration-panel-test";
    private static final String OTHER_SERVER_ID = "dap-run-configuration-panel-test-other";
    private static final String ATTACH_ONLY_SERVER_ID = "dap-run-configuration-panel-test-attach-only";
    private static final String LAUNCH_ONLY_SERVER_ID = "dap-run-configuration-panel-test-launch-only";
    private static final String NO_COMMAND_SERVER_ID = "dap-run-configuration-panel-test-no-command";
    private static final String MACROS_SERVER_ID = "dap-run-configuration-panel-test-macros";
    private static final String PLUGIN_SERVER_ID = "dap-run-configuration-panel-test-plugin";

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

    // The id of a user-defined debug adapter of another IDE, which a shared run configuration stores (#2587)
    private static final String OTHER_IDE_ID = "4d3c2b1a-0f9e-4d8c-b7a6-5f4e3d2c1b0a";

    private UserDefinedDebugAdapterServerDefinition server;
    private UserDefinedDebugAdapterServerDefinition otherServer;
    private DAPFragmentedEditorFixture editor;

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
            // The choices of the user, which the workspace of the project of the tests keeps
            ServerReferenceChoices.getInstance(getProject()).loadState(new ServerReferenceChoices.ChoicesState());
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
        // The debug configuration of the debug mode only (#2559)
        assertEquals(Set.of("referenceFormat", "serverId", "lastKnownServerName", "launchConfigurationId",
                "attachStartServer"), optionNames(stored));
        assertEquals("Panel test", configuration.getOptions().getLastKnownServerName());
        assertEmpty("no environment variables", envs(stored));
        assertEquals(SERVER_ID, configuration.getServerId());
        assertEquals("launch_one", configuration.getDebugConfigurationId());
        assertTrue(configuration.isAttachStartServer());
        assertEquals(EnumSet.noneOf(DebugAdapterField.class), configuration.getOwnDebugAdapterFields());
    }

    public void testChoosingADebugAdapterStoresItsTemplate() throws Exception {
        server.setTemplateId("go-delve");
        var configuration = create();
        editor.resetFrom(configuration);

        chooseDebugAdapter("Panel test");
        editor.applyTo(configuration);

        // Which finds it in another IDE (#2587), and isn't an own value
        assertEquals("go-delve", configuration.getOptions().getServerTemplateId());
        assertContainsElements(optionNames(store(configuration)), "serverTemplateId");
        assertEquals(EnumSet.noneOf(DebugAdapterField.class), configuration.getOwnDebugAdapterFields());
    }

    public void testChoosingADebugAdapterWithoutDebugConfigurationsRefersToTheDefaultOnes() throws Exception {
        var configuration = create();
        editor.resetFrom(configuration);

        chooseDebugAdapter("Panel test without configurations");
        editor.applyTo(configuration);

        assertEquals(OTHER_SERVER_ID, configuration.getServerId());
        assertEquals("default_launch", configuration.getDebugConfigurationId());
        assertDoesntContain(optionNames(store(configuration)), "attachConfigurationId");
        assertFalse(configuration.isAttachStartServer());
    }

    public void testImportCreatesADebugAdapterFromATemplateFolderWhichTheRunConfigurationThenUses() throws Exception {
        Path dir = Files.createTempDirectory("lsp4ij-dap-run-configuration-import");
        try {
            Files.writeString(dir.resolve(ServerTemplate.TEMPLATE_FILE_NAME), """
                    {"id": "run-configuration-dap", "name": "Imported for the run configuration",
                     "launch": {"default": "imported-dap"}}""");
            VfsRootAccess.allowRootAccess(getTestRootDisposable(), dir.toAbsolutePath().toString());
            var folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dir);
            assertNotNull(folder);
            var configuration = create();
            editor.resetFrom(configuration);
            var chosen = NewDebugAdapterServerDialogs.chooseFolder(folder, getTestRootDisposable());
            var dialogs = NewDebugAdapterServerDialogs.confirmNextDialog(getTestRootDisposable(), dialog -> {
            });

            button("dap.settings.editor.server.import").doClick();

            assertEquals(1, chosen.size());
            assertEquals(1, dialogs.size());
            var created = dialogs.get(0).getCreatedServer();
            assertNotNull(created);
            try {
                var selected = debugAdapterCombo().getSelectedItem();
                assertNotNull(selected);
                assertEquals("Imported for the run configuration", render(selected));
                editor.applyTo(configuration);
                assertEquals(created.getId(), configuration.getServerId());
            } finally {
                DebugAdapterManager.getInstance().removeDebugAdapterServer(created);
            }
        } finally {
            FileUtil.delete(dir.toFile());
        }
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
        configuration.setDebugConfigurationId("launch_one");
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

    public void testTheDebugAdapterWhichStandsInForTheOneOfAnotherIdeIsShownAndTheFileKept() throws Exception {
        server.setTemplateId("go-delve");
        var configuration = sharedByAnotherIde();
        Element before = store(configuration);

        editor.resetFrom(configuration);
        assertEquals("Panel test", selectedDebugAdapter());
        assertTrue(button("dap.settings.editor.server.edit").isEnabled());
        editor.applyTo(configuration);

        assertEquals(JDOMUtil.write(before), JDOMUtil.write(store(configuration)));
    }

    public void testChoosingOneOfTheDebugAdaptersWhichMatchKeepsItInTheWorkspace() throws Exception {
        server.setTemplateId("go-delve");
        var second = debugAdapter("5e4d3c2b-1a0f-4e9d-8c7b-6a5f4e3d2c1b", "Panel test (2)",
                new LaunchConfiguration("launch_one", "Launch one", LAUNCH_ONE, DebugMode.LAUNCH));
        second.setTemplateId("go-delve");
        addToTheSettings(second, false);
        var configuration = sharedByAnotherIde();
        Element before = store(configuration);
        String ambiguous = DAPBundle.message("dap.settings.editor.server.ambiguous",
                DAPBundle.message("dap.settings.editor.server.nameAndId", "Go Delve", OTHER_IDE_ID));

        editor.resetFrom(configuration);
        assertEquals(ambiguous, selectedDebugAdapter());
        chooseDebugAdapter("Panel test (2)");
        editor.applyTo(configuration);

        assertEquals(second.getId(), ServerReferenceChoices.getInstance(getProject())
                .getChosenId(ServerReferenceChoices.Kind.DEBUG_ADAPTER, OTHER_IDE_ID));
        assertSame(second, configuration.getOptions().getDebugAdapterServer());
        assertEquals("the shared file is unchanged", JDOMUtil.write(before), JDOMUtil.write(store(configuration)));
        // Once the drop-down is refreshed, it has no entry for the debug adapter of the other IDE
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertEquals("Panel test (2)", selectedDebugAdapter());
        assertDoesntContain(debugAdapterEntries(), ambiguous);
    }

    public void testChoosingADebugAdapterWhichDoesNotMatchRefersToIt() throws Exception {
        server.setTemplateId("go-delve");
        var configuration = sharedByAnotherIde();
        editor.resetFrom(configuration);

        chooseDebugAdapter("Panel test without configurations");
        editor.applyTo(configuration);

        assertEquals(OTHER_SERVER_ID, configuration.getServerId());
        assertEquals("Panel test without configurations", configuration.getOptions().getLastKnownServerName());
        assertNull("it has no template", configuration.getOptions().getServerTemplateId());
        assertNull(ServerReferenceChoices.getInstance(getProject())
                .getChosenId(ServerReferenceChoices.Kind.DEBUG_ADAPTER, OTHER_IDE_ID));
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
        configuration.setDebugConfigurationId("launch_two");
        editor.resetFrom(configuration);
        assertEquals(LAUNCH_TWO, parameters().getText());

        // As the settings page applies a change of the debug adapter, which tells the listeners
        String changed = LAUNCH_TWO.replace("two", "changed");
        DebugAdapterManager.getInstance().updateServerDefinition(new DebugAdapterManager.UpdateDebugAdapterServerRequest(
                server, server.getName(), server.getUrl(), server.getUserEnvironmentVariables(),
                server.isIncludeSystemEnvironmentVariables(), server.getCommandLine(), server.getConnectTimeout(),
                server.getDebugServerReadyPattern(), server.getLanguageMappings(), server.getFileTypeMappings(),
                List.of(new LaunchConfiguration("launch_two", "Launch two", changed, DebugMode.LAUNCH)),
                "debug.example.org", "4711", true, server.getInstallerConfiguration()), true);

        assertEquals(changed, parameters().getText());
        assertEquals("debug.example.org", attachField("dap.settings.editor.configuration.attach.address.field")
                .getEmptyText().getText());
        assertEquals("4711", attachField("dap.settings.editor.configuration.attach.port.field").getEmptyText().getText());
        editor.applyTo(configuration);
        assertEquals("the run configuration still refers to it", "", configuration.getOptions().getOwnDapParameters());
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
        assertEquals(ATTACH_ONE, parameters().getText());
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
        assertEquals("launch_only", ((LaunchConfiguration) debugConfigurationCombo().getSelectedItem()).getId());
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
        configuration.setDapParameters("{\"request\": \"launch\", \"own\": true}");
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
        assertEquals("{\"request\": \"launch\", \"own\": true}", configuration.getOptions().getOwnDapParameters());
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
        configuration.setDebugConfigurationId("attach_one");
        configuration.setDapParameters("{\"request\": \"attach\", \"own\": true}");
        configuration.setAttachStartServer(false);
        editor.resetFrom(configuration);

        // Another one, whose defaults it takes, which switches to Launch and drops the own DAP parameters of the
        // attach, and its own again
        chooseDebugAdapter("Launch only");
        assertEquals(DebugMode.LAUNCH, shownDebugMode());
        assertTrue("the debug configuration is shown", parameters().isViewer());
        chooseDebugAdapter("Panel test");

        assertEquals(DebugMode.ATTACH, shownDebugMode());
        assertEquals("{\"request\": \"attach\", \"own\": true}", parameters().getText());
        assertFalse(parameters().isViewer());
        editor.applyTo(configuration);
        assertEquals(SERVER_ID, configuration.getServerId());
        assertEquals(DebugMode.ATTACH, configuration.getDebugMode());
        assertEquals("attach_one", configuration.getDebugConfigurationId());
        assertEquals("{\"request\": \"attach\", \"own\": true}", configuration.getOptions().getOwnDapParameters());
        assertFalse("not the default of the debug adapter", configuration.isAttachStartServer());

        // Another one which it didn't refer to gets the defaults of that one
        editor.resetFrom(configuration);
        chooseDebugAdapter("Launch only");
        editor.applyTo(configuration);
        assertEquals(DebugMode.LAUNCH, configuration.getDebugMode());
        assertEquals("launch_only", configuration.getDebugConfigurationId());
    }

    public void testChoosingItsDebugAdapterAgainKeepsTheOwnDapParametersEditedMeanwhile() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setDebugConfigurationId("launch_two");
        configuration.setDapParameters("{\"request\": \"launch\", \"own\": true}");
        editor.resetFrom(configuration);

        // Another one in the same debug mode, which keeps the own DAP parameters, which the user edits there
        chooseDebugAdapter("Panel test without configurations");
        assertEquals(DebugMode.LAUNCH, shownDebugMode());
        parameters().setText("{\"request\": \"launch\", \"edited\": true}");
        chooseDebugAdapter("Panel test");

        assertEquals("{\"request\": \"launch\", \"edited\": true}", parameters().getText());
        editor.applyTo(configuration);
        assertEquals("launch_two", configuration.getDebugConfigurationId());
        assertEquals("{\"request\": \"launch\", \"edited\": true}", configuration.getOptions().getOwnDapParameters());
    }

    public void testChoosingItsDebugAdapterAgainKeepsTheEditedDapParametersOfTheDebugModeWhichItLeaves()
            throws Exception {
        addToTheSettings(debugAdapter(LAUNCH_ONLY_SERVER_ID, "Launch only",
                new LaunchConfiguration("launch_only", "Launch only", LAUNCH_ONE, DebugMode.LAUNCH)), false);
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setDebugConfigurationId("launch_two");
        configuration.setDapParameters("{\"request\": \"launch\", \"own\": true}");
        editor.resetFrom(configuration);
        parameters().setText("{\"request\": \"launch\", \"edited\": true}");
        debugModeButton("dap.settings.editor.configuration.debug.mode.attach").doClick();

        // Another one, which launches only, and switches to Launch, and its own again, which brings back Attach
        chooseDebugAdapter("Launch only");
        assertEquals(DebugMode.LAUNCH, shownDebugMode());
        chooseDebugAdapter("Panel test");
        assertEquals(DebugMode.ATTACH, shownDebugMode());
        debugModeButton("dap.settings.editor.configuration.debug.mode.launch").doClick();

        assertFalse("its own copy is back", parameters().isViewer());
        assertEquals("{\"request\": \"launch\", \"edited\": true}", parameters().getText());
        editor.applyTo(configuration);
        assertEquals("{\"request\": \"launch\", \"edited\": true}", configuration.getOptions().getOwnDapParameters());
    }

    public void testChoosingItsDebugAdapterAgainKeepsTheOwnDapParametersOfItsDebugModeEditedWithAnotherOne()
            throws Exception {
        addToTheSettings(debugAdapter("dap-run-configuration-panel-test-both-modes", "Both modes",
                new LaunchConfiguration("launch_both", "Launch both", LAUNCH_ONE, DebugMode.LAUNCH),
                new LaunchConfiguration("attach_both", "Attach both", ATTACH_ONE, DebugMode.ATTACH)), false);
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.setDebugConfigurationId("attach_one");
        configuration.setDapParameters("{\"request\": \"attach\", \"own\": true}");
        editor.resetFrom(configuration);

        // Another one, with which the user edits the own DAP parameters of Attach, and then switches to Launch
        chooseDebugAdapter("Both modes");
        assertEquals(DebugMode.ATTACH, shownDebugMode());
        parameters().setText("{\"request\": \"attach\", \"edited\": true}");
        debugModeButton("dap.settings.editor.configuration.debug.mode.launch").doClick();
        chooseDebugAdapter("Panel test");

        // Back in Attach, with the edited ones, not those which it had before
        assertEquals(DebugMode.ATTACH, shownDebugMode());
        assertEquals("{\"request\": \"attach\", \"edited\": true}", parameters().getText());
        editor.applyTo(configuration);
        assertEquals("attach_one", configuration.getDebugConfigurationId());
        assertEquals("{\"request\": \"attach\", \"edited\": true}", configuration.getOptions().getOwnDapParameters());
    }

    public void testASwitchOfTheDebugModeAfterTheChoiceOfAnotherDebugAdapterRefersToItsFirstDebugConfiguration()
            throws Exception {
        // With debug configurations of the same ids, which are others
        addToTheSettings(debugAdapter("dap-run-configuration-panel-test-same-ids", "Same ids",
                new LaunchConfiguration("launch_one", "Launch one", LAUNCH_TWO, DebugMode.LAUNCH),
                new LaunchConfiguration("launch_two", "Launch two", LAUNCH_ONE, DebugMode.LAUNCH),
                new LaunchConfiguration("attach_one", "Attach one", ATTACH_ONE, DebugMode.ATTACH)), false);
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setDebugConfigurationId("launch_two");
        editor.resetFrom(configuration);
        debugModeButton("dap.settings.editor.configuration.debug.mode.attach").doClick();

        chooseDebugAdapter("Same ids");
        debugModeButton("dap.settings.editor.configuration.debug.mode.launch").doClick();

        assertEquals("launch_one", ((LaunchConfiguration) debugConfigurationCombo().getSelectedItem()).getId());

        // A switch which stays with the debug adapter brings its debug configuration back
        debugConfigurationCombo().setSelectedIndex(1);
        debugModeButton("dap.settings.editor.configuration.debug.mode.attach").doClick();
        debugModeButton("dap.settings.editor.configuration.debug.mode.launch").doClick();
        assertEquals("launch_two", ((LaunchConfiguration) debugConfigurationCombo().getSelectedItem()).getId());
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

    // Show differences (#2622)

    public void testShowDifferencesComparesWhatTheRunConfigurationRunsWithToItsDebugAdapter() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setCommand("dlv-0.30 dap");
        configuration.setEnvData(EnvironmentVariablesData.create(Map.of("PANEL_TEST", "2"), true));

        editor.resetFrom(configuration);
        assertTrue(isShown(showDifferences()));
        var differences = editor.getPanel().getDifferences();

        assertNotNull(differences);
        // Its own command and environment variables, and the wait and the mappings of its debug adapter, which it has
        // no own values of
        assertEquals(text("dlv-0.30 dap", "PANEL_TEST=2", "1000 ms", "*.py"), differences.runConfiguration());
        assertEquals(text("dlv dap", "PANEL_TEST=1", "1000 ms", "*.py"), differences.debugAdapter());
        String newName = DAPBundle.message("dap.migration.debugAdapter.copy.name", server.getDisplayName(),
                configuration.getName());
        assertEquals(DAPBundle.message("dap.settings.editor.override.compare.conversion.new", newName),
                differences.conversion());
        var request = DAPOwnValuesComparison.createRequest(getProject(), differences);
        assertSize(1, Objects.requireNonNull(request.getUserData(DiffUserDataKeys.NOTIFICATION_PROVIDERS)));
        // Nothing changes: the conversion only told what the link does
        assertNull(DebugAdapterManager.getInstance().getDebugAdapterServers().stream()
                .filter(debugAdapter -> newName.equals(debugAdapter.getDisplayName()))
                .findFirst()
                .orElse(null));
        assertTrue(isShown(overrideHint()));
        editor.applyTo(configuration);
        assertEquals(EnumSet.of(DebugAdapterField.COMMAND, DebugAdapterField.ENVIRONMENT_VARIABLES),
                configuration.getOwnDebugAdapterFields());
        assertEquals(SERVER_ID, configuration.getServerId());
    }

    public void testShowDifferencesSaysThatMoveKeepsADebugAdapterWithTheValuesWhichTheRunConfigurationRunsWith()
            throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        // The command of its debug adapter, as one which an earlier LSP4IJ copied, which didn't change since
        configuration.setCommand("dlv dap");

        editor.resetFrom(configuration);
        var differences = editor.getPanel().getDifferences();

        assertNotNull(differences);
        assertEquals(differences.debugAdapter(), differences.runConfiguration());
        assertEquals(DAPBundle.message("dap.settings.editor.override.compare.conversion.same",
                server.getDisplayName()), differences.conversion());
    }

    public void testShowDifferencesSaysWhichDebugAdapterOfTheSettingsMoveUses() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setDebugConfigurationId("launch_one");
        configuration.setCommand("dlv-0.30 dap");
        // A debug adapter of the settings with the values which the run configuration runs with, and its debug session
        var equal = new UserDefinedDebugAdapterServerDefinition("4f1c9b0e-2d7a-4e55-9c1b-6a3e8d2f7b10",
                "Panel test 0.30", "dlv-0.30 dap", List.of(), server.getFileTypeMappings());
        equal.setLaunchConfigurations(server.getLaunchConfigurations());
        equal.setAttachAddress(server.getAttachAddress());
        equal.setAttachPort(server.getAttachPort());
        equal.setConnectTimeout(server.getConnectTimeout());
        equal.setUserEnvironmentVariables(server.getUserEnvironmentVariables());
        equal.setInstallerConfiguration(server.getInstallerConfiguration());
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(equal);
        try {
            editor.resetFrom(configuration);
            var differences = editor.getPanel().getDifferences();

            assertNotNull(differences);
            assertEquals(DAPBundle.message("dap.settings.editor.override.compare.conversion.other",
                    equal.getDisplayName()), differences.conversion());
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(equal);
        }
    }

    public void testShowDifferencesIsOfferedOnlyForValuesWhichARunUsesWithAUserDefinedDebugAdapter() throws Exception {
        var withUrlOnly = create();
        withUrlOnly.setServerId(SERVER_ID);
        withUrlOnly.setServerUrl("https://example.org/own");
        editor.resetFrom(withUrlOnly);
        assertTrue(isShown(overrideHint()));
        assertFalse("a URL of its own, which a run doesn't use, has nothing to compare", showDifferences().isVisible());

        var withoutDebugAdapter = create();
        withoutDebugAdapter.setCommand("node dapDebugServer.js ${port}");
        editor.resetFrom(withoutDebugAdapter);
        assertTrue(isShown(overrideHint()));
        assertFalse("no debug adapter to compare with", showDifferences().isVisible());
        assertNull(editor.getPanel().getDifferences());
    }

    // DAP parameters

    public void testTheDapParametersOfTheDebugConfigurationAreShownReadOnlyAndFilledIn() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setWorkingDirectory(WORKING_DIRECTORY);
        configuration.setFile(FILE);

        editor.resetFrom(configuration);
        // Which the editor shows once the user adds them, without DAP parameters of the run configuration's own (#2557)
        editor.toggle(DAPBundle.message("dap.settings.editor.fragment.parameters"));

        var launch = parameters();
        assertTrue("read only", launch.isViewer());
        assertEquals(LAUNCH_ONE.replace("${file}", FILE).replace("${workspaceFolder}", WORKING_DIRECTORY),
                launch.getText());
        assertTrue(isShown(link("dap.settings.editor.configuration.parameters.edit")));
        assertFalse(isShown(link("dap.settings.editor.configuration.parameters.reset.named", "Launch one", "Panel test")));
    }

    public void testWithoutAFileTheVariableOfTheFileStays() throws Exception {
        // The run then takes the file of the selected editor
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setWorkingDirectory(WORKING_DIRECTORY);

        editor.resetFrom(configuration);

        assertEquals(LAUNCH_ONE.replace("${workspaceFolder}", WORKING_DIRECTORY), parameters().getText());
    }

    public void testTheFilledInValuesFollowTheFileAsItIsEdited() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setWorkingDirectory(WORKING_DIRECTORY);
        editor.resetFrom(configuration);

        fileField().setText(FILE);

        assertEquals(LAUNCH_ONE.replace("${file}", FILE).replace("${workspaceFolder}", WORKING_DIRECTORY),
                parameters().getText());
    }

    public void testEditDapParametersGivesTheRunConfigurationItsOwnCopy() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setFile(FILE);
        editor.resetFrom(configuration);
        // Which the editor shows once the user adds them, without DAP parameters of the run configuration's own (#2557)
        editor.toggle(DAPBundle.message("dap.settings.editor.fragment.parameters"));

        link("dap.settings.editor.configuration.parameters.edit").doClick();

        var launch = parameters();
        assertFalse("editable", launch.isViewer());
        assertEquals("as the debug configuration writes them", LAUNCH_ONE, launch.getText());
        assertTrue(isShown(link("dap.settings.editor.configuration.parameters.reset.named", "Launch one", "Panel test")));
        assertFalse(isShown(link("dap.settings.editor.configuration.parameters.edit")));
        assertFalse("the debug configuration isn't used", debugConfigurationCombo().isEnabled());
        editor.applyTo(configuration);
        assertEquals(LAUNCH_ONE, configuration.getOptions().getOwnDapParameters());
        assertEquals("of the debug mode only", "", configuration.getOptions().getOwnDapParameters(DebugMode.ATTACH));
    }

    public void testResetToTheDebugConfigurationRemovesTheOwnCopy() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setDapParameters("{\"request\": \"launch\", \"own\": true}");
        editor.resetFrom(configuration);
        assertEquals("{\"request\": \"launch\", \"own\": true}", parameters().getText());
        assertFalse(parameters().isViewer());

        link("dap.settings.editor.configuration.parameters.reset.named", "Launch one", "Panel test").doClick();

        assertTrue(parameters().isViewer());
        // Without a working directory, the run takes the project's directory
        assertEquals(LAUNCH_ONE.replace("${workspaceFolder}", LaunchUtils.getWorkspaceFolder(null, getProject())),
                parameters().getText());
        editor.applyTo(configuration);
        assertEquals("", configuration.getOptions().getOwnDapParameters());
        assertDoesntContain(optionNames(store(configuration)), "launchConfiguration");
    }

    public void testChoosingAnotherDebugConfigurationShowsItsDapParameters() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        editor.resetFrom(configuration);
        var combo = debugConfigurationCombo();
        assertEquals("the first one, for a run configuration which names none", "launch_one",
                ((LaunchConfiguration) combo.getSelectedItem()).getId());

        combo.setSelectedIndex(1);

        assertEquals(LAUNCH_TWO, parameters().getText());
        editor.applyTo(configuration);
        assertEquals("launch_two", configuration.getDebugConfigurationId());
        assertEquals("", configuration.getOptions().getOwnDapParameters());
    }

    public void testTheAttachModeShowsTheDapParametersOfTheAttachConfiguration() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        editor.resetFrom(configuration);

        debugModeButton("dap.settings.editor.configuration.debug.mode.attach").doClick();

        assertTrue(parameters().isViewer());
        assertEquals(ATTACH_ONE, parameters().getText());
        editor.applyTo(configuration);
        assertEquals(DebugMode.ATTACH, configuration.getDebugMode());
    }

    public void testADebugAdapterWithoutPredefinedConfigurationsShowsTheHintAndTheDefaultParameters() throws Exception {
        var configuration = create();
        configuration.setServerId(OTHER_SERVER_ID);
        configuration.setDebugConfigurationId("default_launch");

        editor.resetFrom(configuration);

        assertFalse("no drop-down without predefined configurations", debugConfigurationCombo().isVisible());
        assertTrue(parameters().getText().contains("\"request\": \"launch\""));
        editor.applyTo(configuration);
        assertEquals("default_launch", configuration.getDebugConfigurationId());
    }

    public void testTheHintOfADebugAdapterWithoutPredefinedConfigurationsSaysThatTheDefaultParametersAreUsed()
            throws Exception {
        // Not the one of the settings, which says what a run configuration uses, which shows them read only
        var configuration = create();
        configuration.setServerId(OTHER_SERVER_ID);
        editor.resetFrom(configuration);

        assertEquals(withoutMarkup(DAPBundle.message(
                        "dap.settings.editor.configuration.launch.none.runConfiguration", "")),
                predefinedConfigurationsHint());
        debugModeButton("dap.settings.editor.configuration.debug.mode.attach").doClick();
        assertEquals(withoutMarkup(DAPBundle.message(
                        "dap.settings.editor.configuration.attach.none.runConfiguration", "")),
                predefinedConfigurationsHint());
        assertFalse(predefinedConfigurationsHint().contains("a run configuration uses"));
    }

    public void testTheDebugConfigurationAndItsDapParametersAreShownOnce() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        editor.resetFrom(configuration);

        // One form for both debug modes (#2558)
        assertEquals(1, UIUtil.findComponentsOfType(editor.getComponent(), JsonTextField.class).size());
        assertEquals(1, UIUtil.findComponentsOfType(editor.getComponent(), JComboBox.class).stream()
                .filter(combo -> combo.getItemCount() > 0 && combo.getItemAt(0) instanceof LaunchConfiguration)
                .count());
        debugModeButton("dap.settings.editor.configuration.debug.mode.attach").doClick();
        assertEquals(List.of("attach_one"), debugConfigurationIds());
        debugModeButton("dap.settings.editor.configuration.debug.mode.launch").doClick();
        assertEquals(List.of("launch_one", "launch_two"), debugConfigurationIds());
    }

    public void testSwitchingTheDebugModeRefersToTheFirstDebugConfigurationOfTheNewOne() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setDebugConfigurationId("launch_two");
        configuration.setDapParameters("{\"request\": \"launch\", \"own\": true}");
        editor.resetFrom(configuration);
        assertFalse("its own copy is edited", parameters().isViewer());

        debugModeButton("dap.settings.editor.configuration.debug.mode.attach").doClick();

        // As for a new run configuration: the own copy was meant for a launch (#2559)
        assertEquals("attach_one", ((LaunchConfiguration) debugConfigurationCombo().getSelectedItem()).getId());
        assertTrue(parameters().isViewer());
        assertEquals(ATTACH_ONE, parameters().getText());
        editor.applyTo(configuration);

        assertEquals(DebugMode.ATTACH, configuration.getDebugMode());
        assertEquals("attach_one", configuration.getDebugConfigurationId());
        assertEquals("", configuration.getOptions().getOwnDapParameters());
        assertDoesntContain(optionNames(store(configuration)), "launchConfigurationId", "launchConfiguration",
                "attachConfiguration");
    }

    public void testSwitchingTheDebugModeBackBeforeItIsAppliedBringsBackWhatItHad() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setDebugConfigurationId("launch_two");
        configuration.setDapParameters("{\"request\": \"launch\", \"own\": true}");
        editor.resetFrom(configuration);
        // Edited, as the user does
        parameters().setText("{\"request\": \"launch\", \"edited\": true}");

        debugModeButton("dap.settings.editor.configuration.debug.mode.attach").doClick();
        assertTrue("the attach configuration", parameters().isViewer());
        debugModeButton("dap.settings.editor.configuration.debug.mode.launch").doClick();

        // Not lost: the issue of #2559 asks that edited DAP parameters aren't dropped silently
        assertEquals("launch_two", ((LaunchConfiguration) debugConfigurationCombo().getSelectedItem()).getId());
        assertFalse("its own copy is back", parameters().isViewer());
        assertEquals("{\"request\": \"launch\", \"edited\": true}", parameters().getText());
        editor.applyTo(configuration);
        assertEquals(DebugMode.LAUNCH, configuration.getDebugMode());
        assertEquals("launch_two", configuration.getDebugConfigurationId());
        assertEquals("{\"request\": \"launch\", \"edited\": true}",
                configuration.getOptions().getOwnDapParameters());

        // Shown again, it has only what it stores
        editor.resetFrom(configuration);
        debugModeButton("dap.settings.editor.configuration.debug.mode.attach").doClick();
        editor.applyTo(configuration);
        editor.resetFrom(configuration);
        debugModeButton("dap.settings.editor.configuration.debug.mode.launch").doClick();
        assertEquals("launch_one", ((LaunchConfiguration) debugConfigurationCombo().getSelectedItem()).getId());
        assertTrue("its launch was dropped when it was applied in Attach", parameters().isViewer());
    }

    public void testAnEmptyIdOfADebugConfigurationIsStoredAgainAsItWas() throws Exception {
        // As an LSP4IJ before 0.31.0 wrote a blank id
        var option = new Element("option").setAttribute("name", "launchConfigurationId").setAttribute("value", "");
        var written = create();
        written.setServerId(SERVER_ID);
        Element stored = store(written).addContent(option);
        var configuration = create();
        configuration.readExternal(stored);
        Element before = store(configuration);
        assertContainsElements(optionNames(before), "launchConfigurationId");

        editor.resetFrom(configuration);
        editor.applyTo(configuration);

        assertEquals(JDOMUtil.write(before), JDOMUtil.write(store(configuration)));
    }

    public void testARunConfigurationStoresTheDebugConfigurationOfItsDebugModeOnly() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        editor.resetFrom(configuration);

        debugModeButton("dap.settings.editor.configuration.debug.mode.attach").doClick();
        link("dap.settings.editor.configuration.parameters.edit").doClick();
        editor.applyTo(configuration);

        assertEquals(DebugMode.ATTACH, configuration.getDebugMode());
        assertEquals("attach_one", configuration.getDebugConfigurationId());
        assertEquals(ATTACH_ONE, configuration.getDapParameters());
        Element stored = store(configuration);
        assertContainsElements(optionNames(stored), "attachConfigurationId", "attachConfiguration");
        assertDoesntContain(optionNames(stored), "launchConfigurationId", "launchConfiguration");
    }

    public void testARunConfigurationStoredWithBothDebugConfigurationsShowsTheOneOfItsDebugMode() throws Exception {
        // As an LSP4IJ before 0.31.0, or a nightly build of 0.31.0, stored it
        var configuration = storedWithBoth(DebugMode.ATTACH);

        editor.resetFrom(configuration);

        assertEquals(DebugMode.ATTACH, shownDebugMode());
        assertEquals("{\"request\": \"attach\", \"own\": true}", parameters().getText());
        assertFalse(parameters().isViewer());
    }

    public void testSavingARunConfigurationStoredWithBothDebugConfigurationsAgainKeepsThem() throws Exception {
        // Neither its debug mode nor its debug adapter changed: it is stored as it was, as one of a shared file which
        // others use with an earlier LSP4IJ
        var configuration = storedWithBoth(DebugMode.LAUNCH);
        Element before = store(configuration);

        editor.resetFrom(configuration);
        editor.applyTo(configuration);

        assertEquals(JDOMUtil.write(before), JDOMUtil.write(store(configuration)));
    }

    public void testChangingTheDebugModeDropsTheDebugConfigurationOfTheOtherOne() throws Exception {
        var configuration = storedWithBoth(DebugMode.LAUNCH);
        editor.resetFrom(configuration);

        debugModeButton("dap.settings.editor.configuration.debug.mode.attach").doClick();
        editor.applyTo(configuration);

        // The first attach configuration, and no own DAP parameters, rather than those which it stored for an attach
        assertEquals("attach_one", configuration.getDebugConfigurationId());
        assertEquals("", configuration.getOptions().getOwnDapParameters());
        assertEquals("", configuration.getOptions().getDebugConfigurationId(DebugMode.LAUNCH));
        assertEquals("", configuration.getOptions().getOwnDapParameters(DebugMode.LAUNCH));
        assertDoesntContain(optionNames(store(configuration)), "launchConfigurationId", "launchConfiguration",
                "attachConfiguration");
    }

    public void testChoosingAnotherDebugAdapterDropsTheDebugConfigurationOfTheOtherDebugMode() throws Exception {
        var configuration = storedWithBoth(DebugMode.LAUNCH);
        editor.resetFrom(configuration);

        chooseDebugAdapter("Panel test without configurations");
        editor.applyTo(configuration);

        assertEquals("default_launch", configuration.getDebugConfigurationId());
        assertEquals("its own DAP parameters of the debug mode stay", "{\"request\": \"launch\", \"own\": true}",
                configuration.getOptions().getOwnDapParameters());
        assertEquals("", configuration.getOptions().getDebugConfigurationId(DebugMode.ATTACH));
        assertEquals("", configuration.getOptions().getOwnDapParameters(DebugMode.ATTACH));
    }

    public void testChoosingADebugAdapterWhichOnlyAttachesDropsTheOwnDapParametersOfALaunch() throws Exception {
        addToTheSettings(debugAdapter(ATTACH_ONLY_SERVER_ID, "Attach only",
                new LaunchConfiguration("attach_only", "Attach only", ATTACH_ONE, DebugMode.ATTACH)), false);
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setDapParameters("{\"request\": \"launch\", \"own\": true}");
        editor.resetFrom(configuration);

        chooseDebugAdapter("Attach only");

        assertEquals(DebugMode.ATTACH, shownDebugMode());
        assertTrue("the debug configuration is shown", parameters().isViewer());
        assertEquals(ATTACH_ONE, parameters().getText());
        editor.applyTo(configuration);
        assertEquals("attach_only", configuration.getDebugConfigurationId());
        assertEquals("", configuration.getOptions().getOwnDapParameters());
        assertEquals("", configuration.getOptions().getOwnDapParameters(DebugMode.LAUNCH));
    }

    public void testTheDropDownIsTheDebugConfigurationWhichTheRunConfigurationUses() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        editor.resetFrom(configuration);
        String tooltip = DAPBundle.message("dap.settings.editor.configuration.debugConfiguration.tooltip");

        // One label for both debug modes, and a tooltip which says what it is (#2562)
        for (String button : List.of("dap.settings.editor.configuration.debug.mode.attach",
                "dap.settings.editor.configuration.debug.mode.launch")) {
            debugModeButton(button).doClick();
            var combo = debugConfigurationCombo();
            assertTrue(combo.isVisible());
            assertEquals(tooltip, combo.getToolTipText());
        }
        var label = UIUtil.findComponentsOfType(editor.getComponent(), JLabel.class).stream()
                .filter(candidate -> candidate.getLabelFor() == debugConfigurationCombo())
                .findFirst()
                .orElseThrow();
        assertEquals("Debug configuration:", label.getText());
        assertEquals(tooltip, label.getToolTipText());
        assertTrue(tooltip.contains("Edit DAP parameters"));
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
        assertEquals(DAPBundle.messageHtml("dap.settings.editor.configuration.attach.address.tooltip"), address.getToolTipText());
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

    // Command which starts the debug adapter

    public void testALaunchShowsTheCommandOfTheDebugAdapterReadOnly() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);

        editor.resetFrom(configuration);

        assertEquals(DebugMode.LAUNCH, shownDebugMode());
        assertTrue(isShown(commandField()));
        assertEquals("dlv dap", commandField().getText());
        assertFalse("read only", commandField().isEditable());
        assertEquals(DAPBundle.message("dap.settings.editor.server.command.readOnly.tooltip"),
                commandField().getToolTipText());
        assertFalse("it has a command", isShown(noCommandHint()));
        editor.applyTo(configuration);
        assertEquals("the run configuration stores no command", "", configuration.getOptions().getOwnCommand());
    }

    public void testTheOwnCommandOfTheRunConfigurationIsShownInsteadOfTheOneOfTheDebugAdapter() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        // As a plugin sets it in a preset
        configuration.setCommand("python -m debugpy.adapter");

        editor.resetFrom(configuration);
        assertEquals("python -m debugpy.adapter", commandField().getText());
        assertEquals(DAPBundle.message("dap.settings.editor.server.command.own.tooltip"),
                commandField().getToolTipText());

        // Once it uses the settings of its debug adapter, as it does once it is applied, the command of its debug
        // adapter
        useTheDebugAdaptersSettings().doClick();
        assertEquals("dlv dap", commandField().getText());
    }

    public void testWithoutADebugAdapterTheOwnCommandIsShown() throws Exception {
        var configuration = create();
        configuration.setCommand("node dapDebugServer.js ${port}");

        editor.resetFrom(configuration);

        assertTrue("the run starts it", isShown(commandField()));
        // As it is written: the run fills in ${port}
        assertEquals("node dapDebugServer.js ${port}", commandField().getText());
    }

    public void testWithoutADebugAdapterOrAnOwnCommandTheCommandIsHidden() throws Exception {
        // The hints of the debug configurations say what the run uses, and its check that it has no debug adapter
        editor.resetFrom(create());

        assertFalse(isShown(commandField()));
        assertFalse(isShown(noCommandHint()));
    }

    public void testAnAttachWhichStartsNoDebugAdapterHidesTheCommand() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.setAttachStartServer(false);

        editor.resetFrom(configuration);
        assertFalse("it connects to a debug adapter which runs", isShown(commandField()));

        attachStartServerCheckBox().doClick();
        assertTrue("it starts the debug adapter", isShown(commandField()));
        assertEquals("dlv dap", commandField().getText());
        attachStartServerCheckBox().doClick();
        assertFalse(isShown(commandField()));

        debugModeButton("dap.settings.editor.configuration.debug.mode.launch").doClick();
        assertTrue("a launch starts it", isShown(commandField()));
    }

    public void testThePortOfAnAttachWhichConnectsToARunningDebugAdapterSaysWhatItIs() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.setAttachStartServer(false);
        var hint = label(DAPBundle.message("dap.settings.editor.configuration.attach.port.hint"));

        editor.resetFrom(configuration);
        assertTrue("as the attach port of a language server says (#2563)", isShown(hint));
        assertTrue(hint.isEnabled());

        attachStartServerCheckBox().doClick();
        assertTrue("shown, as the Port, which the form doesn't move", isShown(hint));
        assertFalse("disabled, as the Port: no debug adapter runs, the run starts it", hint.isEnabled());
        attachStartServerCheckBox().doClick();
        assertTrue(hint.isEnabled());

        debugModeButton("dap.settings.editor.configuration.debug.mode.launch").doClick();
        assertTrue("shown, as the Port, which the form doesn't move (#2558)", isShown(hint));
        assertFalse("disabled, as the Port: a launch has no port to connect to", hint.isEnabled());
    }

    public void testAnAttachWhichStartsTheDebugAdapterShowsTheCommand() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.setAttachStartServer(true);

        editor.resetFrom(configuration);

        assertTrue(isShown(commandField()));
        assertEquals("dlv dap", commandField().getText());
    }

    public void testADebugAdapterWithoutACommandShowsAHintWithALinkToItsSettings() throws Exception {
        addToTheSettings(new UserDefinedDebugAdapterServerDefinition(NO_COMMAND_SERVER_ID, "Without command", "",
                List.of(), List.of()), false);
        var configuration = create();
        configuration.setServerId(NO_COMMAND_SERVER_ID);
        configuration.setAttachStartServer(false);

        editor.resetFrom(configuration);

        assertTrue(isShown(commandField()));
        assertEquals("", commandField().getText());
        assertEquals(DAPBundle.message("dap.settings.editor.server.command.none.emptyText"),
                commandField().getEmptyText().getText());
        assertEquals(normalize(DAPBundle.message("dap.settings.editor.server.command.none")), noCommandHintText());
        // Which opens the settings of the debug adapter, as Edit… does
        assertTrue(isShown(enterCommandLink()));
        assertTrue(button("dap.settings.editor.server.edit").isEnabled());

        // An attach which starts no debug adapter needs none
        debugModeButton("dap.settings.editor.configuration.debug.mode.attach").doClick();
        assertFalse(isShown(noCommandHint()));
    }

    public void testTheLinkToTheSettingsIsHiddenInTheTemplatesOfRunConfigurations() throws Exception {
        // As Edit…: the default project has the templates, and the settings have no page of debug adapters for it
        addToTheSettings(new UserDefinedDebugAdapterServerDefinition(NO_COMMAND_SERVER_ID, "Without command", "",
                List.of(), List.of()), false);
        Project defaultProject = ProjectManager.getInstance().getDefaultProject();
        editor = createEditor(defaultProject);
        var template = (DAPRunConfiguration) DAPConfigurationType.getInstance().getConfigurationFactories()[0]
                .createTemplateConfiguration(defaultProject);
        template.setServerId(NO_COMMAND_SERVER_ID);

        editor.resetFrom(template);

        assertTrue(isShown(noCommandHint()));
        assertFalse(isShown(enterCommandLink()));
    }

    public void testADebugAdapterWhichAPluginBringsShowsNoCommandWithoutOne() throws Exception {
        // Its plugin starts it as its descriptor does, which the editor doesn't know
        var pluginDebugAdapter = new DebugAdapterServerDefinition(PLUGIN_SERVER_ID, "Of a plugin") {

            @Override
            protected @NotNull DebugAdapterDescriptorFactory createFactory() {
                return new DebugAdapterDescriptorFactory() {
                };
            }

            @Override
            protected List<ServerMapping> getServerMappings() {
                return List.of();
            }
        };
        var manager = DebugAdapterManager.getInstance();
        manager.addDebugAdapterServerWithoutNotification(pluginDebugAdapter);
        Disposer.register(getTestRootDisposable(), () -> manager.removeDebugAdapterServer(pluginDebugAdapter));
        var configuration = create();
        configuration.setServerId(PLUGIN_SERVER_ID);

        editor.resetFrom(configuration);

        assertFalse(isShown(commandField()));
        assertFalse(isShown(noCommandHint()));
    }

    public void testChoosingAnotherDebugAdapterShowsItsCommand() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        // Meant for the debug adapter which it refers to, and dropped when another one is chosen
        configuration.setCommand("python -m debugpy.adapter");
        editor.resetFrom(configuration);
        assertEquals("python -m debugpy.adapter", commandField().getText());

        chooseDebugAdapter("Panel test without configurations");

        assertEquals("node server.js", commandField().getText());
        assertEquals(DAPBundle.message("dap.settings.editor.server.command.readOnly.tooltip"),
                commandField().getToolTipText());
    }

    public void testALaterChangeOfTheCommandOfTheDebugAdapterIsShown() throws Exception {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        editor.resetFrom(configuration);

        // As the settings page, or an installer, changes the command of the debug adapter, which tells the listeners
        var request = new DebugAdapterManager.UpdateDebugAdapterServerRequest(server, server.getName(), server.getUrl(),
                server.getUserEnvironmentVariables(), server.isIncludeSystemEnvironmentVariables(), "dlv dap --log",
                server.getConnectTimeout(), server.getDebugServerReadyPattern(), server.getLanguageMappings(),
                server.getFileTypeMappings(), server.getLaunchConfigurations(), server.getAttachAddress(),
                server.getAttachPort(), server.isAttachStartServer(), server.getInstallerConfiguration());
        DebugAdapterManager.getInstance().updateServerDefinition(request, true);

        assertEquals("dlv dap --log", commandField().getText());
    }

    public void testTheMacrosOfTheCommandAreExpandedBelowIt() throws Exception {
        String command = "$USER_HOME$/bin/adapter --port ${port}";
        addToTheSettings(new UserDefinedDebugAdapterServerDefinition(MACROS_SERVER_ID, "With macros", command,
                List.of(), List.of()), false);
        var configuration = create();
        configuration.setServerId(MACROS_SERVER_ID);

        editor.resetFrom(configuration);

        // The field shows it as it is written, and the label below it as the run expands it, as the Server tab does
        assertEquals(command, commandField().getText());
        String expanded = CommandUtils.resolveCommandLine(command, getProject());
        assertFalse("$USER_HOME$ is expanded: " + expanded, expanded.contains("$USER_HOME$"));
        assertTrue(isShown(label(expanded)));
    }

    // Page

    public void testTheEditorIsOnePageWithoutTheSettingsOfTheDebugAdapter() {
        var component = editor.getComponent();

        assertEmpty("no tabs", UIUtil.findComponentsOfType(component, JTabbedPane.class));
        // The command, the environment variables, the mappings and the installer are those of the debug adapter: the
        // command is shown read only (#2634), not edited
        assertEmpty("no command to edit", UIUtil.findComponentsOfType(component, CommandLineWidget.class));
        var labels = UIUtil.findComponentsOfType(component, JLabel.class).stream().map(JLabel::getText).toList();
        assertDoesntContain(labels, DAPBundle.message("dap.settings.editor.server.connecting.strategy.label"),
                DAPBundle.message("dap.settings.editor.mappings.title"));
        assertContainsElements(labels, DAPBundle.message("dap.settings.editor.server.field"),
                DAPBundle.message("dap.settings.editor.configuration.debug.mode"),
                DAPBundle.message("dap.settings.editor.server.serverTrace.field"));
    }

    // Helpers

    /**
     * Returns a run configuration which another IDE stored in a shared file, whose debug adapter, created from the Go
     * Delve template, has another id in this IDE.
     */
    private @NotNull DAPRunConfiguration sharedByAnotherIde() {
        var configuration = create();
        configuration.setServerId(OTHER_IDE_ID);
        configuration.getOptions().setLastKnownServerName("Go Delve");
        configuration.getOptions().setServerTemplateId("go-delve");
        configuration.setLaunchConfigurationId("launch_one");
        return configuration;
    }

    private @NotNull DAPFragmentedEditorFixture createEditor(@NotNull Project project) {
        var created = new DAPFragmentedEditorFixture(project, getTestRootDisposable());
        return created;
    }

    private @NotNull DAPRunConfiguration create() {
        var factory = DAPConfigurationType.getInstance().getConfigurationFactories()[0];
        return (DAPRunConfiguration) RunManager.getInstance(getProject()).createConfiguration("test", factory).getConfiguration();
    }

    /**
     * Returns a run configuration of the debug adapter of the settings in the given debug mode, with the debug
     * configurations and own DAP parameters of both debug modes, as an LSP4IJ before 0.31.0, or a nightly build of
     * 0.31.0, stored them, through the setters of a launch and of an attach, which plugins still call.
     */
    private @NotNull DAPRunConfiguration storedWithBoth(@NotNull DebugMode debugMode) {
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setDebugMode(debugMode);
        configuration.getOptions().setStoredByANightlyBuild();
        configuration.setLaunchConfigurationId("launch_two");
        configuration.setLaunchConfiguration("{\"request\": \"launch\", \"own\": true}");
        configuration.setAttachConfigurationId("attach_one");
        configuration.setAttachConfiguration("{\"request\": \"attach\", \"own\": true}");
        return configuration;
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
        return renderedText(rendered);
    }

    /**
     * Returns the text which a renderer of a list shows: the one of its label, or of the labels of the row of the UI
     * DSL's renderer, which a screen reader reads too.
     */
    static @NotNull String renderedText(@NotNull Component rendered) {
        if (rendered instanceof JLabel label) {
            return label.getText();
        }
        var labels = UIUtil.findComponentsOfType((JComponent) rendered, JLabel.class);
        return !labels.isEmpty()
                ? labels.stream().map(JLabel::getText).collect(Collectors.joining())
                : rendered.getAccessibleContext().getAccessibleName();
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

    /**
     * Returns the one editor of the DAP parameters, of the debug mode which the form shows (#2558).
     */
    private @NotNull JsonTextField parameters() {
        return (JsonTextField) labeled("dap.settings.editor.configuration.parameters.field");
    }

    /**
     * Returns the one drop-down of the debug configurations.
     */
    private @NotNull JComboBox<?> debugConfigurationCombo() {
        return (JComboBox<?>) labeled("dap.settings.editor.configuration.debugConfiguration.field");
    }

    /**
     * Returns the ids of the debug configurations which the drop-down offers.
     */
    private @NotNull List<String> debugConfigurationIds() {
        var combo = debugConfigurationCombo();
        return IntStream.range(0, combo.getItemCount())
                .mapToObj(i -> ((LaunchConfiguration) combo.getItemAt(i)).getId())
                .toList();
    }

    /**
     * Returns the link of the given key under the DAP parameters.
     */
    private @NotNull HyperlinkLabel link(@NotNull String key, Object @NotNull ... params) {
        String text = DAPBundle.message(key, params);
        var links = UIUtil.findComponentsOfType(editor.getComponent(), HyperlinkLabel.class).stream()
                .filter(link -> text.equals(link.getText()))
                .toList();
        assertEquals("one link " + text, 1, links.size());
        return links.get(0);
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
    private @NotNull HyperlinkLabel showDifferences() {
        String text = DAPBundle.message("dap.settings.editor.override.compare");
        return UIUtil.findComponentsOfType(editor.getComponent(), HyperlinkLabel.class).stream()
                .filter(link -> text.equals(link.getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No link " + text));
    }

    /**
     * Returns the values which Show differences shows of a run configuration or a debug adapter with the given
     * command, environment variable, connect timeout and file name pattern, and the environment of the IDE.
     */
    private static @NotNull String text(@NotNull String command, @NotNull String variable, @NotNull String wait,
                                        @NotNull String pattern) {
        return String.join("\n",
                DAPBundle.message("dap.settings.editor.server.command.field"),
                "    " + command,
                "",
                DAPBundle.message("dap.settings.editor.override.compare.environmentVariables"),
                "    " + variable,
                "    " + DAPBundle.message("dap.settings.editor.override.compare.environmentVariables.ide"),
                "",
                DAPBundle.message("dap.settings.editor.override.compare.debugServerWait"),
                "    " + wait,
                "",
                DAPBundle.message("dap.settings.editor.override.compare.mappings"),
                "    " + DAPBundle.message("dap.settings.editor.override.compare.mapping",
                        DAPBundle.message("dap.settings.editor.mappings.fileNamePattern"), pattern)) + "\n";
    }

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
     * Returns the hint which says that the debug adapter has no predefined debug configurations for the debug mode
     * which the form shows, without its markup, as it is shown.
     */
    private @NotNull String predefinedConfigurationsHint() {
        var hints = UIUtil.findComponentsOfType(editor.getComponent(), JEditorPane.class).stream()
                .filter(this::isShown)
                .map(DAPRunConfigurationPanelTest::textOf)
                .filter(text -> text.contains("no predefined"))
                .toList();
        assertEquals("one hint is shown", 1, hints.size());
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

    /**
     * Returns the field which shows the command which the run starts the debug adapter with.
     */
    private @NotNull JBTextField commandField() {
        return (JBTextField) labeled("dap.settings.editor.server.command.field");
    }

    private @NotNull HyperlinkLabel enterCommandLink() {
        String text = DAPBundle.message("dap.settings.editor.server.command.none.edit");
        return UIUtil.findComponentsOfType(editor.getComponent(), HyperlinkLabel.class).stream()
                .filter(link -> text.equals(link.getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No link " + text));
    }

    /**
     * Returns the hint which says that the debug adapter has no command: the parent of the panel of its link.
     */
    private @NotNull JComponent noCommandHint() {
        return (JComponent) enterCommandLink().getParent().getParent();
    }

    /**
     * Returns the text of the hint which says that the debug adapter has no command, as it is shown, without its
     * markup.
     */
    private @NotNull String noCommandHintText() {
        assertTrue("the hint is shown", isShown(noCommandHint()));
        return UIUtil.findComponentsOfType(noCommandHint(), JEditorPane.class).stream()
                .filter(this::isShown)
                .map(DAPRunConfigurationPanelTest::textOf)
                .collect(Collectors.joining());
    }

    private @NotNull JCheckBox attachStartServerCheckBox() {
        String text = DAPBundle.message("dap.settings.editor.configuration.attach.startServer.field");
        return UIUtil.findComponentsOfType(editor.getComponent(), JCheckBox.class).stream()
                .filter(checkBox -> text.equals(checkBox.getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No check box " + text));
    }

    private @NotNull JLabel label(@NotNull String text) {
        return UIUtil.findComponentsOfType(editor.getComponent(), JLabel.class).stream()
                .filter(label -> text.equals(label.getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No label " + text));
    }
}
