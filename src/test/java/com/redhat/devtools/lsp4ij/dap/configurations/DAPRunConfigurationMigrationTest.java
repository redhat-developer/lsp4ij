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
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.execution.configurations.ConfigurationFactory;
import com.intellij.execution.configurations.ConfigurationTypeBase;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.impl.RunManagerImpl;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.icons.AllIcons;
import com.intellij.ide.nls.NlsMessages;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.components.BaseState;
import com.intellij.openapi.components.PathMacroManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.openapi.util.NotNullLazyValue;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.LoggedErrorProcessor;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.HyperlinkLabel;
import com.intellij.ui.components.JBList;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LSPNotificationConstants;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.DebugServerWaitStrategy;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions.DebugAdapterField;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions.DebugServerWait;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory;
import com.redhat.devtools.lsp4ij.dap.descriptors.DefaultDebugAdapterDescriptor;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateManager;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings;
import com.redhat.devtools.lsp4ij.server.definition.ServerMapping;
import com.redhat.devtools.lsp4ij.settings.ServerReferenceChoices;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.eclipse.lsp4j.debug.ExceptionBreakpointsFilter;
import org.jdom.Element;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JEditorPane;
import javax.swing.JLabel;
import javax.swing.JRadioButton;
import javax.swing.ListCellRenderer;
import javax.swing.text.BadLocationException;
import java.awt.Component;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * The DAP run configurations which an LSP4IJ before 0.31.0 stored with a copy of their debug adapter are migrated once
 * (#2556): a copy which equals the debug adapter is dropped, one which differs becomes a debug adapter of the settings,
 * which the run configuration then refers to, and so does the command of a run configuration without a debug adapter.
 * Those of plugins, those whose debug adapter is a plugin's, and the shared ones are left as they are, and the editor
 * of a shared one, or of one without a debug adapter, converts it on request.
 */
public class DAPRunConfigurationMigrationTest extends BasePlatformTestCase {

    private static final String SERVER_ID = "5c1e2bd2-6f5e-4bb4-9e83-0b1e1d6d6a10";
    private static final String SERVER_NAME = "VSCode JS Debug";
    private static final String COMMAND = "node $USER_HOME$/.lsp4ij/dap/js-debug/src/dapDebugServer.js ${port} 127.0.0.1";
    private static final String OTHER_COMMAND = "node $USER_HOME$/.lsp4ij/dap/js-debug-1.100/src/dapDebugServer.js ${port}";
    private static final String READY_PATTERN = "Debug server listening at (.*):([0-9]+)";
    private static final String URL = "https://github.com/microsoft/vscode-js-debug";
    private static final String INSTALLER = "{\"name\": \"VSCode JS Debug\"}";
    private static final String LAUNCH = """
            {"type": "pwa-node", "request": "launch", "program": "${file}"}""";
    private static final String ATTACH = """
            {"type": "pwa-node", "request": "attach", "port": 9229}""";
    private static final String FILE = "/project/src/index.js";

    private static final String FIXTURE = "/dap/run-configuration-0.30.3.xml";

    private Set<String> debugAdaptersBefore;
    private UserDefinedDebugAdapterServerDefinition server;
    private final List<RunnerAndConfigurationSettings> added = new ArrayList<>();

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        debugAdaptersBefore = DebugAdapterManager.getInstance().getDebugAdapterServers().stream()
                .map(DebugAdapterServerDefinition::getId)
                .collect(Collectors.toSet());
        server = new UserDefinedDebugAdapterServerDefinition(SERVER_ID, SERVER_NAME, COMMAND,
                new ArrayList<>(List.of(languageMapping())),
                new ArrayList<>(List.of(fileTypeMapping(), patternMapping())));
        server.setUserEnvironmentVariables(Map.of("NODE_OPTIONS", "--max-old-space-size=4096"));
        server.setDebugServerReadyPattern(READY_PATTERN);
        server.setUrl(URL);
        server.setInstallerConfiguration(INSTALLER);
        server.setLaunchConfigurations(List.of(
                new LaunchConfiguration("launch_js", "Launch JavaScript file", LAUNCH, DebugMode.LAUNCH),
                new LaunchConfiguration("attach_js", "Attach to Node.js", ATTACH, DebugMode.ATTACH)));
        server.setAttachAddress("localhost");
        server.setAttachPort("$port");
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(server);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            // A migration which a test started is over, and doesn't migrate the run configurations of the next tests,
            // which share the project
            DAPRunConfigurationMigration.getInstance(getProject()).reset();
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            var runManager = RunManager.getInstance(getProject());
            added.forEach(runManager::removeConfiguration);
            // The debug adapters of the test, and those which the migrations created
            DebugAdapterManager.getInstance().getDebugAdapterServers().stream()
                    .filter(debugAdapter -> !debugAdaptersBefore.contains(debugAdapter.getId()))
                    .toList()
                    .forEach(DebugAdapterManager.getInstance()::removeDebugAdapterServer);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    // A copy which equals its debug adapter

    public void testACopyWhichEqualsItsDebugAdapterIsDropped() {
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        // As the storage of the workspace expands the path macros of the command which it reads
        String expanded = PathMacroManager.getInstance(getProject()).expandPath(COMMAND);
        assertFalse("the command has the path of the user's home: " + expanded, expanded.contains("$USER_HOME$"));
        configuration.setCommand(expanded);

        assertEmpty(migrate(settings));

        // The debug configuration of its debug mode only (#2559)
        assertEquals(Set.of("referenceFormat", "serverId", "lastKnownServerName", "file", "launchConfigurationId"),
                optionNames(store(configuration)));
        assertEmpty("no environment variables", envs(store(configuration)));
        assertEquals(SERVER_ID, configuration.getServerId());
        assertEquals(EnumSet.noneOf(DebugAdapterField.class), configuration.getOwnDebugAdapterFields());
        assertEquals(SERVER_ID + " is the only debug adapter of the test", 1, createdDebugAdapters().size());
    }

    public void testANameUrlOrInstallerOfItsOwnAloneDropsTheCopy() {
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        configuration.setServerName("My JS Debug");
        configuration.setServerUrl("https://example.org/other");
        configuration.getOptions().setOwnInstallerConfiguration("{\"name\": \"other\"}");

        assertEmpty(migrate(settings));

        assertEquals(SERVER_ID, configuration.getServerId());
        assertEquals(EnumSet.noneOf(DebugAdapterField.class), configuration.getOwnDebugAdapterFields());
        assertEquals(1, createdDebugAdapters().size());
    }

    // A copy which differs from its debug adapter

    public void testACopyWhichDiffersRefersToACopyOfItsDebugAdapterWithItsValues() {
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        configuration.setCommand(OTHER_COMMAND);
        configuration.setEnvData(EnvironmentVariablesData.create(Map.of("DEBUG", "1"), false));
        configuration.setDebugServerWaitStrategy(DebugServerWaitStrategy.TIMEOUT);
        configuration.setConnectTimeout(2000);
        configuration.setDebugServerReadyPattern("");
        configuration.setServerMappings(List.of(patternMapping()));
        // A debug adapter of that name is there already
        var sameName = new UserDefinedDebugAdapterServerDefinition("same-name", SERVER_NAME + " (index.js)", "",
                List.of(), List.of());
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(sameName);

        var created = migrate(settings);

        var copy = assertOneCreated(created, SERVER_NAME + " (index.js) (2)", "index.js");
        assertEquals(copy.getId(), configuration.getServerId());
        // Which Debug from a file chooses for a file which no other debug adapter matches (#2610), and the settings say
        // so, which tell a debug adapter which LSP4IJ 0.31.0 stored without it otherwise (#2731)
        assertTrue(copy.isCreatedByMigration());
        assertFalse(copy.isCreatedFromRunConfigurationWithoutDebugAdapter());
        assertEquals(Boolean.FALSE, UserDefinedDebugAdapterServerSettings.getInstance().getSettings(copy.getId())
                .getCreatedFromRunConfigurationWithoutDebugAdapter());
        assertEquals(EnumSet.noneOf(DebugAdapterField.class), configuration.getOwnDebugAdapterFields());
        // The debug configuration of its debug mode only (#2559)
        assertEquals(Set.of("referenceFormat", "serverId", "lastKnownServerName", "file", "launchConfigurationId"),
                optionNames(store(configuration)));
        // The values of the run configuration
        assertEquals(OTHER_COMMAND, copy.getCommandLine());
        assertEquals(Map.of("DEBUG", "1"), copy.getUserEnvironmentVariables());
        assertFalse(copy.isIncludeSystemEnvironmentVariables());
        assertEquals(2000, copy.getConnectTimeout());
        assertEquals("", copy.getDebugServerReadyPattern());
        // The mappings which the run used: its own, and those of its debug adapter, which its own add to
        assertEquals(List.of(languageMapping()), copy.getLanguageMappings());
        assertEquals(List.of(fileTypeMapping(), patternMapping()), copy.getFileTypeMappings());
        // The others of its debug adapter
        assertEquals(URL, copy.getUrl());
        assertEquals(INSTALLER, copy.getInstallerConfiguration());
        assertEquals("localhost", copy.getAttachAddress());
        assertEquals("$port", copy.getAttachPort());
        assertEquals(List.of("launch_js", "attach_js"),
                copy.getLaunchConfigurations().stream().map(LaunchConfiguration::getId).toList());
        assertEquals(List.of(LAUNCH, ATTACH),
                copy.getLaunchConfigurations().stream().map(LaunchConfiguration::getContent).toList());
        assertNotSame("a copy of the debug configurations", server.getLaunchConfigurations().get(0),
                copy.getLaunchConfigurations().get(0));
        // In the settings, which store it
        var stored = UserDefinedDebugAdapterServerSettings.getInstance().getSettings(copy.getId());
        assertNotNull("the settings store the copy", stored);
        assertEquals(OTHER_COMMAND, stored.getCommandLine());
        assertEquals(List.of(languageMapping(), fileTypeMapping(), patternMapping()), stored.getMappings());
        // Which Debug from a file chooses only for a file which no other debug adapter matches (#2610)
        assertTrue(copy.isCreatedByMigration());
        assertTrue("the settings store that the migration created it", stored.isCreatedByMigration());
        assertFalse(server.isCreatedByMigration());
        // Its debug adapter stays as it was
        assertEquals(COMMAND, server.getCommandLine());
    }

    public void testTheCopyOfADebugAdapterCreatedFromATemplateIsCreatedFromItToo() {
        server.setTemplateId("vscode-js-debug");
        var settings = createSettings("index.js");
        copyOfServer(settings).setCommand(OTHER_COMMAND);

        var copy = assertOneCreated(migrate(settings), SERVER_NAME + " (index.js)", "index.js");

        assertEquals("vscode-js-debug", copy.getTemplateId());
        var stored = UserDefinedDebugAdapterServerSettings.getInstance().getSettings(copy.getId());
        assertNotNull(stored);
        assertEquals("the settings store it", "vscode-js-debug", stored.getTemplateId());
        // Which finds it in another IDE (#2587)
        assertEquals("vscode-js-debug", configuration(settings).getOptions().getServerTemplateId());
    }

    public void testAConvertedRunConfigurationStoresTheTemplateOfItsDebugAdapter() {
        server.setTemplateId("vscode-js-debug");
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);

        assertEmpty(migrate(settings));

        assertTheCopyIsDropped(configuration);
        // Which finds its debug adapter in another IDE (#2587), and isn't an own value
        assertEquals("vscode-js-debug", configuration.getOptions().getServerTemplateId());
        assertEquals(Set.of("referenceFormat", "serverId", "lastKnownServerName", "serverTemplateId", "file",
                        "launchConfigurationId"),
                optionNames(store(configuration)));
    }

    public void testRunConfigurationsWithTheSameCopyUseTheSameDebugAdapter() {
        var first = createSettings("first.js");
        copyOfServer(first).setCommand(OTHER_COMMAND);
        var second = createSettings("second.js");
        copyOfServer(second).setCommand(OTHER_COMMAND);

        var created = migrate(first, second);

        var copy = assertOneCreated(created, SERVER_NAME + " (first.js)", "first.js", "second.js");
        assertEquals(copy.getId(), configuration(first).getServerId());
        assertEquals(copy.getId(), configuration(second).getServerId());

        // And a later one too, which creates nothing
        var third = createSettings("third.js");
        copyOfServer(third).setCommand(OTHER_COMMAND);
        assertEmpty(migrate(third));
        assertEquals(copy.getId(), configuration(third).getServerId());
    }

    // Without a debug adapter

    public void testACommandWithoutADebugAdapterGetsADebugAdapterMadeFromItsValues() {
        var settings = createSettings("main.txt");
        var configuration = configuration(settings);
        configuration.setCommand(COMMAND);
        configuration.setServerName(SERVER_NAME);
        configuration.setServerUrl(URL);
        configuration.getOptions().setOwnInstallerConfiguration(INSTALLER);
        configuration.setServerMappings(List.of(languageMapping(), fileTypeMapping(), patternMapping()));
        configuration.setDebugServerWaitStrategy(DebugServerWaitStrategy.TRACE);
        configuration.setDebugServerReadyPattern(READY_PATTERN);
        // Its own DAP parameters, with no id, and those of an attach, with the id of the default attach configuration,
        // which an LSP4IJ before 0.31.0 stored too
        configuration.setLaunchConfiguration(LAUNCH);
        configuration.setAttachConfigurationId("default_attach");
        configuration.setAttachConfiguration(ATTACH);
        configuration.setFile(FILE);

        var created = migrate(settings);

        var debugAdapter = assertOneCreated(created, SERVER_NAME + " (2)", "main.txt");
        assertEquals(debugAdapter.getId(), configuration.getServerId());
        // Which Debug from a file doesn't choose, as its command may be one for this run configuration only (#2731)
        assertTrue(debugAdapter.isCreatedByMigration());
        assertTrue(UserDefinedDebugAdapterServerSettings.getInstance().getSettings(debugAdapter.getId())
                .isCreatedByMigration());
        assertTrue(debugAdapter.isCreatedFromRunConfigurationWithoutDebugAdapter());
        assertEquals(Boolean.TRUE, UserDefinedDebugAdapterServerSettings.getInstance()
                .getSettings(debugAdapter.getId()).getCreatedFromRunConfigurationWithoutDebugAdapter());
        assertEquals(COMMAND, debugAdapter.getCommandLine());
        assertEquals(URL, debugAdapter.getUrl());
        assertNull("not its own installer, which a run without a debug adapter never ran",
                debugAdapter.getInstallerConfiguration());
        assertNull("its own installer names no template", debugAdapter.getTemplateId());
        assertEquals(DebugServerWaitStrategy.TRACE, debugAdapter.getDebugServerWaitStrategy());
        assertEquals(READY_PATTERN, debugAdapter.getDebugServerReadyPattern());
        assertTrue(debugAdapter.isIncludeSystemEnvironmentVariables());
        // Split as the settings page splits them
        assertEquals(List.of(languageMapping()), debugAdapter.getLanguageMappings());
        assertEquals(List.of(fileTypeMapping(), patternMapping()), debugAdapter.getFileTypeMappings());
        // Its DAP parameters of its debug mode, which the run sent, are the debug configuration of the debug adapter,
        // which it refers to: those of the other debug mode, which it never sent, are dropped (#2559)
        assertEquals(List.of("launch"),
                debugAdapter.getLaunchConfigurations().stream().map(LaunchConfiguration::getId).toList());
        assertEquals(List.of(LAUNCH),
                debugAdapter.getLaunchConfigurations().stream().map(LaunchConfiguration::getContent).toList());
        assertEquals("pwa-node has no name: the run configuration's", "main.txt",
                debugAdapter.getLaunchConfigurations().get(0).getName());
        assertEquals("launch", configuration.getDebugConfigurationId());
        assertEquals("", configuration.getOptions().getOwnDapParameters());
        assertEquals(LAUNCH, configuration.getDapParameters());
        assertEquals("its own installer stays as it was stored, which no run uses", INSTALLER,
                configuration.getOptions().getOwnInstallerConfiguration());
        assertEquals(Set.of("referenceFormat", "serverId", "lastKnownServerName", "file", "launchConfigurationId",
                        "installerConfiguration"),
                optionNames(store(configuration)));
    }

    public void testADebugAdapterMadeFromItsValuesIsCreatedFromTheTemplateWhichItsInstallerNames() {
        // The bundled templates are read from the jar of LSP4IJ in the test sandbox, outside the roots that a test may
        // read
        String templates = PathManager.getResourceRoot(DAPTemplateManager.class, "/templates/dap");
        assertNotNull(templates);
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), templates);
        var settings = createSettings("main.js");
        var configuration = configuration(settings);
        configuration.setCommand(COMMAND);
        // As an LSP4IJ before 0.31.0 copied the installer of the VSCode JS Debug template
        configuration.getOptions().setOwnInstallerConfiguration("""
                {"id": "vscode-js-debug", "name": "VSCode JS Debug"}""");

        var debugAdapter = assertOneCreated(migrate(settings), "main.js", "main.js");

        assertEquals("vscode-js-debug", debugAdapter.getTemplateId());
        assertNull("still not its own installer", debugAdapter.getInstallerConfiguration());
    }

    public void testAMissingUserDefinedDebugAdapterIsMadeAgainFromTheCommand() {
        var settings = createSettings("index.js");
        var configuration = configuration(settings);
        String missingId = "0b4f5c8e-1d2a-4e3b-9c7d-6a5f4e3d2c1b";
        configuration.setServerId(missingId);
        configuration.setCommand(OTHER_COMMAND);

        var created = migrate(settings);

        var debugAdapter = assertOneCreated(created, "index.js", "index.js");
        assertEquals(debugAdapter.getId(), configuration.getServerId());
        assertFalse(missingId.equals(debugAdapter.getId()));
        assertEquals(OTHER_COMMAND, debugAdapter.getCommandLine());
    }

    public void testARemovedDebugAdapterIsMadeAgainFromTheValuesThoughOneOfItsNameStandsInForIt() {
        // The exception breakpoint filters of the sessions of the debug adapter of the test, which the run
        // configuration never ran with
        var filterSettings = UserDefinedDebugAdapterServerSettings.getInstance();
        filterSettings.setFilterSettings(SERVER_ID, new UserDefinedDebugAdapterServerSettings.FilterItemSettings());
        String debugAdapterId = null;
        try {
            // A copy of 0.30 whose debug adapter was removed, and which has the name of the debug adapter of the test
            // as its own
            var settings = createSettings("index.js");
            copyOfServer(settings).setServerId("0b4f5c8e-1d2a-4e3b-9c7d-6a5f4e3d2c1b");
            configuration(settings).setCommand(OTHER_COMMAND);

            var debugAdapter = assertMadeFromItsValues(settings, SERVER_NAME + " (2)");
            debugAdapterId = debugAdapter.getId();

            assertNull("not the exception breakpoint filters of the one which stands in for it",
                    filterSettings.getFilterSettings(debugAdapterId));
        } finally {
            filterSettings.removeSettings(SERVER_ID);
            if (debugAdapterId != null) {
                filterSettings.removeSettings(debugAdapterId);
            }
        }
    }

    public void testARemovedDebugAdapterIsMadeAgainFromTheValuesThoughOneOfItsTemplateStandsInForIt() {
        server.setTemplateId("vscode-js-debug");
        // A copy whose debug adapter was removed, of another name than the debug adapter of the test, with the template
        // of that one, which a copy of 0.30 doesn't store, but which the migration doesn't follow either
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        configuration.setServerId("0b4f5c8e-1d2a-4e3b-9c7d-6a5f4e3d2c1b");
        configuration.setCommand(OTHER_COMMAND);
        configuration.setServerName("My JS Debug");
        configuration.getOptions().setServerTemplateId("vscode-js-debug");

        var debugAdapter = assertMadeFromItsValues(settings, "My JS Debug");

        assertNull("not the template of the one which stands in for it", debugAdapter.getTemplateId());
    }

    public void testAMissingDebugAdapterOfAPluginIsKeptWithTheOwnValues() {
        var settings = createSettings("index.js");
        var configuration = configuration(settings);
        configuration.setServerId("com.example.plugin.debugAdapter");
        configuration.setCommand(OTHER_COMMAND);
        String before = JDOMUtil.write(store(configuration));

        assertEmpty(migrate(settings));

        assertKeptAsACopy(before, configuration);
    }

    public void testWithoutACommandARunConfigurationWithoutADebugAdapterIsKept() {
        var settings = createSettings("index.js");
        var configuration = configuration(settings);
        configuration.setServerName(SERVER_NAME);
        String before = JDOMUtil.write(store(configuration));

        assertEmpty(migrate(settings));

        assertKeptAsACopy(before, configuration);
    }

    // Left as they are

    public void testTheOwnValuesOverADebugAdapterOfAPluginAreKept() {
        var pluginServer = new PluginDebugAdapter();
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(pluginServer);
        var settings = createSettings("index.js");
        var configuration = configuration(settings);
        configuration.setServerId(pluginServer.getId());
        // As a preset of the plugin sets it
        configuration.setCommand(OTHER_COMMAND);
        String before = JDOMUtil.write(store(configuration));

        assertEmpty(migrate(settings));

        assertKeptAsACopy(before, configuration);
    }

    public void testASharedRunConfigurationIsKept() {
        var settings = createSettings("index.js");
        copyOfServer(settings).setCommand(OTHER_COMMAND);
        settings.storeInDotIdeaFolder();
        String before = JDOMUtil.write(store(configuration(settings)));

        assertEmpty(migrate(settings));

        assertEquals(before, JDOMUtil.write(store(configuration(settings))));
    }

    public void testASharedRunConfigurationOfAnotherIdeIsKeptThoughItsTemplateFindsADebugAdapter() {
        // In this IDE, the debug adapter of the run configuration has another id (#2587)
        server.setTemplateId("vscode-js-debug");
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        configuration.setServerId("0e1d2c3b-4a59-4687-9e8f-7a6b5c4d3e2f");
        configuration.getOptions().setServerTemplateId("vscode-js-debug");
        settings.storeInDotIdeaFolder();
        String before = JDOMUtil.write(store(configuration));
        assertSame(server, configuration.getOptions().getDebugAdapterServer());

        assertEmpty(migrate(settings));

        assertEquals(before, JDOMUtil.write(store(configuration)));
    }

    public void testARunConfigurationOfAPluginIsKept() {
        var factory = DAPConfigurationType.getInstance().getConfigurationFactories()[0];
        var subclass = new PluginRunConfiguration(getProject(), factory);
        copyOf(subclass).setCommand(OTHER_COMMAND);
        var ofPluginType = (DAPRunConfiguration) new PluginConfigurationType().getConfigurationFactories()[0]
                .createTemplateConfiguration(getProject());
        copyOf(ofPluginType).setCommand(OTHER_COMMAND);
        // As a plugin which an older LSP4IJ stored, which the migration would convert if it were of LSP4IJ itself
        subclass.getOptions().setCopyOfDebugAdapter();
        ofPluginType.getOptions().setCopyOfDebugAdapter();
        var runManager = RunManager.getInstance(getProject());
        String subclassBefore = JDOMUtil.write(store(subclass));
        String ofPluginTypeBefore = JDOMUtil.write(store(ofPluginType));

        assertEmpty(migrate(runManager.createConfiguration(subclass, factory),
                runManager.createConfiguration(ofPluginType, ofPluginType.getFactory())));

        assertEquals(subclassBefore, JDOMUtil.write(store(subclass)));
        assertEquals(ofPluginTypeBefore, JDOMUtil.write(store(ofPluginType)));
        assertTrue(subclass.getOptions().isCopyOfDebugAdapter());
        assertTrue(ofPluginType.getOptions().isCopyOfDebugAdapter());
    }

    public void testATemplateWhichTheMigrationLeavesAsItIsGivesNewRunConfigurationsWhichAreNoCopies() {
        var pluginServer = new PluginDebugAdapter();
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(pluginServer);
        var runManager = RunManager.getInstance(getProject());
        var factory = DAPConfigurationType.getInstance().getConfigurationFactories()[0];
        var templateSettings = runManager.getConfigurationTemplate(factory);
        var template = (DAPRunConfiguration) templateSettings.getConfiguration();
        try {
            // As an older LSP4IJ stored them: without a debug adapter and a command, and with the debug adapter of a
            // plugin, which the migration leaves as they are
            for (String serverId : new String[]{"", pluginServer.getId()}) {
                template.setServerId(serverId);
                template.setCommand(serverId.isEmpty() ? "" : OTHER_COMMAND);
                template.getOptions().setCopyOfDebugAdapter();

                assertEmpty(migrate(templateSettings));

                assertFalse("the template is marked, for " + serverId, template.getOptions().isCopyOfDebugAdapter());
                assertEquals("its own values stay, for " + serverId, serverId.isEmpty()
                                ? EnumSet.noneOf(DebugAdapterField.class)
                                : EnumSet.of(DebugAdapterField.COMMAND),
                        template.getOwnDebugAdapterFields());
                var created = configuration(createNewSettings("from-template.js"));
                assertFalse("made from the template, for " + serverId, created.getOptions().isCopyOfDebugAdapter());
                assertEquals(template.getOwnDebugAdapterFields(), created.getOwnDebugAdapterFields());
                assertEquals(!serverId.isEmpty(), created.getOptions().hasDebugAdapterId());
            }
        } finally {
            // As a template which no test changed, which the run configurations of the next tests are made from
            ((DAPRunConfiguration) factory.createTemplateConfiguration(getProject())).copyTo(template);
        }
    }

    public void testASecondMigrationChangesNothing() {
        var settings = createSettings("index.js");
        copyOfServer(settings).setCommand(OTHER_COMMAND);
        var other = createSettings("other.js");
        copyOfServer(other);
        assertSize(1, migrate(settings, other));
        String before = JDOMUtil.write(store(configuration(settings)));
        String otherBefore = JDOMUtil.write(store(configuration(other)));
        int debugAdapters = DebugAdapterManager.getInstance().getDebugAdapterServers().size();

        assertEmpty(migrate(settings, other));

        assertEquals(before, JDOMUtil.write(store(configuration(settings))));
        assertEquals(otherBefore, JDOMUtil.write(store(configuration(other))));
        assertEquals(debugAdapters, DebugAdapterManager.getInstance().getDebugAdapterServers().size());
    }

    // DAP parameters, address and port of an attach

    public void testDapParametersWhichAreTheSameJsonAreDroppedAndOthersKept() {
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        // The same members in another order and layout
        configuration.setDapParameters("""
                {
                  "program": "${file}",
                  "request": "launch",
                  "type": "pwa-node"
                }""");
        var attachSettings = createSettings("attach.js");
        var attachConfiguration = copyOfServer(attachSettings);
        attachConfiguration.setDebugMode(DebugMode.ATTACH);
        String attach = """
                {"type": "pwa-node", "request": "attach", "port": 9230}""";
        attachConfiguration.setDapParameters(attach);

        migrate(settings, attachSettings);

        assertEquals("", configuration.getOptions().getOwnDapParameters());
        assertEquals(attach, attachConfiguration.getOptions().getOwnDapParameters());
    }

    public void testDapParametersWhichAreNotJsonAreComparedAsText() {
        assertTrue(DAPRunConfigurationMigration.isSameJson("{ not json\n }", "{ not  json }"));
        assertFalse(DAPRunConfigurationMigration.isSameJson("{ not json }", "{ not json, really }"));
        assertTrue(DAPRunConfigurationMigration.isSameJson("{\"port\": 9229}", "{\"port\":9229.0}"));
    }

    public void testANumberWhichABigDecimalCannotHoldIsComparedAsItIsWritten() {
        assertTrue(DAPRunConfigurationMigration.isSameJson("{\"n\": 1e2147483648}", "{\"n\":1e2147483648}"));
        assertFalse(DAPRunConfigurationMigration.isSameJson("{\"n\": 1e2147483648}", "{\"n\": 1}"));
    }

    public void testAnAddressAndPortOfAnAttachWhichAreThoseOfTheDebugAdapterAreDropped() {
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        configuration.setAttachAddress("localhost");
        configuration.setAttachPort("9230");

        migrate(settings);

        assertEquals("", configuration.getOptions().getOwnAttachAddress());
        assertEquals("9230", configuration.getOptions().getOwnAttachPort());
    }

    public void testAnAddressAndPortOfAnAttachAreComparedAsTheyAreWritten() {
        // The run takes the port as it is written: with a space, it is no number
        server.setAttachPort(" 9229");
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        configuration.setAttachPort("9229");

        migrate(settings);

        assertEquals(SERVER_ID, configuration.getServerId());
        assertEquals("9229", configuration.getOptions().getOwnAttachPort());
        assertEquals("9229", configuration.getOptions().resolveAttachPort());
    }

    public void testDapParametersWithAVariableWrittenWithAnEscapeAreKept() {
        // The same JSON, but the run fills ${file} in the text as it is written, and sends the one whose dollar sign
        // is written with an escape as it is
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        String escaped = """
                {"type": "pwa-node", "request": "launch", "program": "\\u0024{file}"}""";
        configuration.setDapParameters(escaped);

        migrate(settings);

        assertEquals(escaped, configuration.getOptions().getOwnDapParameters());
        assertTrue(DAPRunConfigurationMigration.isSameJson(escaped, LAUNCH));
        assertFalse(DAPRunConfigurationMigration.isSameParameters(escaped, LAUNCH));
        assertTrue(DAPRunConfigurationMigration.isSameParameters(LAUNCH.replace(" ", ""), LAUNCH));
    }

    public void testDapParametersWithAVariableWhoseNameIsWrittenWithAnEscapeAreKept() {
        // The same JSON, but the run fills ${file} only where it is written as such, and sends the other one as it is
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        String escaped = """
                {"type": "pwa-node", "request": "launch", "program": "${fil\\u0065}"}""";
        configuration.setDapParameters(escaped);

        migrate(settings);

        assertEquals(escaped, configuration.getOptions().getOwnDapParameters());
        assertTrue(DAPRunConfigurationMigration.isSameJson(escaped, LAUNCH));
        assertFalse(DAPRunConfigurationMigration.isSameParameters(escaped, LAUNCH));
        // The same variables, each written the same, in another layout and order of members
        assertTrue(DAPRunConfigurationMigration.isSameParameters("""
                {"cwd": "${workspaceFolder}", "program": "${file}"}""", """
                {
                  "program": "${file}",
                  "cwd": "${workspaceFolder}"
                }"""));
        assertFalse(DAPRunConfigurationMigration.isSameParameters("""
                {"cwd": "${workspaceFolder}", "program": "${file}"}""", """
                {"cwd": "${file}", "program": "${workspaceFolder}"}"""));
    }

    public void testACopyWithoutAnAddressKeepsConnectingToTheLoopbackAddresses() {
        // As an older LSP4IJ ran it: without an address of its own, at the loopback addresses, and not at the address
        // which its debug adapter has since
        server.setAttachAddress("debug.example.org");
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);

        assertEmpty(migrate(settings));

        assertEquals(SERVER_ID, configuration.getServerId());
        assertEquals("localhost", configuration.getOptions().getOwnAttachAddress());
        assertEquals("localhost", configuration.getOptions().resolveAttachAddress());
    }

    public void testACopyWithTheAddressOfItsDebugAdapterKeepsNoAddressOfItsOwn() {
        server.setAttachAddress("debug.example.org");
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        configuration.setAttachAddress("debug.example.org");

        migrate(settings);

        assertEquals("", configuration.getOptions().getOwnAttachAddress());
        assertEquals("debug.example.org", configuration.getOptions().resolveAttachAddress());
    }

    // A run configuration of LSP4IJ 0.30.3

    public void testARunConfigurationOf0303WhoseCopyEqualsItsDebugAdapterKeepsOnlyItsDebugSession() throws Exception {
        server.setLaunchConfigurations(List.of(
                new LaunchConfiguration("launch_js", "Launch JavaScript file", """
                        {"type": "pwa-node", "name": "Launch JavaScript file", "request": "launch",
                         "program": "${file}", "cwd": "${workspaceFolder}"}""", DebugMode.LAUNCH),
                new LaunchConfiguration("attach_js", "Attach to Node.js", """
                        {"type": "pwa-node", "name": "Attach to Node.js", "request": "attach", "port": 9229}""",
                        DebugMode.ATTACH)));
        server.setInstallerConfiguration("{\"name\": \"VSCode JS Debug\"}");
        var settings = addToRunManager(load());
        var notifications = collectNotifications();

        assertEmpty(migrate(settings));

        // As the workspace stores it at its next save
        Element stored = storedByRunManager("index.js");
        // The debug configuration of its debug mode only (#2559)
        assertEquals(Set.of("referenceFormat", "serverId", "lastKnownServerName", "file", "workingDirectory",
                "launchConfigurationId", "serverTrace"), optionNames(stored));
        assertEmpty("no environment variables", envs(stored));
        assertEquals(SERVER_ID, configuration(settings).getServerId());
        assertEmpty("nothing created, nothing to tell", notifications);
    }

    public void testARunConfigurationOf0303WhoseDebugAdapterChangedSinceRefersToACopy() throws Exception {
        // An installer updated the command of the debug adapter since
        server.setCommandLine(OTHER_COMMAND);
        var settings = addToRunManager(load());
        var notifications = collectNotifications();

        var created = migrate(settings);

        var copy = assertOneCreated(created, SERVER_NAME + " (index.js)", "index.js");
        assertEquals(COMMAND, copy.getCommandLine());
        Element stored = storedByRunManager("index.js");
        assertEquals(copy.getId(), stored.getChildren("option").stream()
                .filter(option -> "serverId".equals(option.getAttributeValue("name")))
                .map(option -> option.getAttributeValue("value"))
                .findFirst()
                .orElse(null));
        // Its DAP parameters differ from those of the debug configuration of the copy: they stay its own, those of its
        // debug mode only, which the run sent (#2559)
        assertContainsElements(optionNames(stored), "launchConfiguration");
        assertDoesntContain(optionNames(stored), "attachConfigurationId", "attachConfiguration");
        assertDoesntContain(optionNames(stored), "command", "serverMappings", "serverName", "serverUrl",
                "debugServerWaitStrategy", "debugServerReadyPattern", "installerConfiguration", "attachAddress",
                "attachPort");
        assertEmpty("no environment variables", envs(stored));
        assertSize(1, notifications);
    }

    // The notification

    public void testOneNotificationListsTheCreatedDebugAdapters() {
        var notifications = collectNotifications();
        var copied = createSettings("first.js");
        copyOfServer(copied).setCommand(OTHER_COMMAND);
        var sameCopy = createSettings("second.js");
        copyOfServer(sameCopy).setCommand(OTHER_COMMAND);
        var withoutDebugAdapter = createSettings("main.py");
        configuration(withoutDebugAdapter).setCommand("python -m debugpy.adapter");
        var equal = createSettings("equal.js");
        copyOfServer(equal);

        migrate(copied, sameCopy, withoutDebugAdapter, equal);

        assertSize(1, notifications);
        var notification = notifications.get(0);
        assertEquals(DAPBundle.message("dap.migration.notification.title"), notification.getTitle());
        assertEquals(DAPBundle.message("dap.migration.notification.content",
                DAPBundle.message("dap.migration.notification.created",
                        DAPBundle.message("dap.migration.notification.item", SERVER_NAME + " (first.js)",
                                NlsMessages.formatAndList(List.of("first.js", "second.js")))
                                + DAPBundle.message("dap.migration.notification.item", "main.py", "main.py"))),
                notification.getContent());
        assertEquals(NotificationType.INFORMATION, notification.getType());
        assertEquals(List.of(DAPBundle.message("dap.migration.notification.open")),
                notification.getActions().stream().map(action -> action.getTemplateText()).toList());
    }

    public void testNoNotificationWhenNothingIsCreated() {
        var notifications = collectNotifications();
        var equal = createSettings("equal.js");
        copyOfServer(equal);

        migrate(equal);

        assertEmpty(notifications);
    }

    // When the migration runs

    public void testTheTemplateAndTheRunConfigurationsOfTheProjectAreMigratedOnceItIsOpen() throws Exception {
        var runManager = RunManager.getInstance(getProject());
        var factory = DAPConfigurationType.getInstance().getConfigurationFactories()[0];
        var template = (DAPRunConfiguration) runManager.getConfigurationTemplate(factory).getConfiguration();
        try {
            // A copy which equals its debug adapter, as an older LSP4IJ stored it
            copyOf(template);
            template.getOptions().setCopyOfDebugAdapter();
            var settings = addToRunManager(createSettings("index.js"));
            copyOfServer(settings).setCommand(OTHER_COMMAND);

            DAPRunConfigurationMigration.getInstance(getProject()).migrateAllLater();

            PlatformTestUtil.waitWithEventsDispatching("the template must be migrated",
                    () -> template.getOwnDebugAdapterFields().isEmpty(), 10);
            PlatformTestUtil.waitWithEventsDispatching("the run configuration must be migrated",
                    () -> configuration(settings).getOwnDebugAdapterFields().isEmpty(), 10);
            assertEquals(SERVER_ID, template.getServerId());
            assertFalse("it refers to a copy", SERVER_ID.equals(configuration(settings).getServerId()));
        } finally {
            // As a template which no test changed, which the run configurations of the next tests are made from
            ((DAPRunConfiguration) factory.createTemplateConfiguration(getProject())).copyTo(template);
        }
    }

    public void testARunConfigurationAddedLaterIsMigrated() {
        // The migration of the run configurations of the project, once it is open, is over
        var before = addToRunManager(createSettings("before.js"));
        copyOfServer(before);
        DAPRunConfigurationMigration.getInstance(getProject()).migrateAllLater();
        PlatformTestUtil.waitWithEventsDispatching("the run configurations of the project must be migrated",
                () -> configuration(before).getOwnDebugAdapterFields().isEmpty(), 10);
        var settings = createSettings("index.js");
        copyOfServer(settings).setCommand(OTHER_COMMAND);

        addToRunManager(settings);

        PlatformTestUtil.waitWithEventsDispatching("the run configuration which was added must be migrated",
                () -> configuration(settings).getOwnDebugAdapterFields().isEmpty(), 10);
        var debugAdapter = DebugAdapterManager.getInstance().getDebugAdapterServerById(
                configuration(settings).getServerId());
        assertNotNull(debugAdapter);
        assertEquals(SERVER_NAME + " (index.js)", debugAdapter.getDisplayName());
    }

    // The debug configuration of the debug mode, stored once (#2559)

    public void testAConvertedCopyKeepsTheDebugConfigurationOfItsDebugModeOnly() {
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.setAttachConfiguration("{\"type\": \"pwa-node\", \"request\": \"attach\", \"port\": 9230}");
        configuration.setLaunchConfiguration("{\"type\": \"pwa-node\", \"request\": \"launch\", \"own\": true}");

        migrate(settings);

        assertTheCopyIsDropped(configuration);
        assertEquals("attach_js", configuration.getDebugConfigurationId());
        assertEquals("{\"type\": \"pwa-node\", \"request\": \"attach\", \"port\": 9230}",
                configuration.getOptions().getOwnDapParameters());
        assertEquals("", configuration.getOptions().getDebugConfigurationId(DebugMode.LAUNCH));
        assertEquals("", configuration.getOptions().getOwnDapParameters(DebugMode.LAUNCH));
        assertFalse(configuration.getOptions().mayStoreBothDebugConfigurations());
    }

    public void testAnEqualDebugAdapterWithOtherDebugConfigurationsOfTheOtherDebugModeIsUsed() {
        // The same command, environment, wait and mappings, and the same attach configuration, which an attach sends:
        // its launch configuration, which the attach never sent, doesn't keep it from being used
        var equal = equalDebugAdapter("other-launch", "Other launch");
        equal.setLaunchConfigurations(List.of(
                new LaunchConfiguration("launch_js", "Launch JavaScript file", LAUNCH.replace("${file}", "main.js"),
                        DebugMode.LAUNCH),
                new LaunchConfiguration("attach_js", "Attach to Node.js", ATTACH, DebugMode.ATTACH)));
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.setCommand(OTHER_COMMAND);

        var result = migrateAll(settings);

        assertEmpty("no debug adapter is created", result.created().keySet());
        assertEquals(List.of("index.js"), result.reused().get(equal));
        assertEquals(equal.getId(), configuration.getServerId());
        assertEquals("", configuration.getOptions().getDebugConfigurationId(DebugMode.LAUNCH));
    }

    public void testARunConfigurationOfADevelopmentBuildKeepsTheDebugConfigurationOfItsDebugModeOnly() {
        // As a nightly build of 0.31.0 stored it: it refers to its debug adapter, with own values on purpose,
        // which stay, and with the debug configurations of both debug modes
        var settings = createNewSettings("index.js");
        var configuration = configuration(settings);
        configuration.getOptions().setStoredByANightlyBuild();
        configuration.setServerId(SERVER_ID);
        configuration.setCommand(COMMAND);
        configuration.setLaunchConfigurationId("launch_js");
        configuration.setLaunchConfiguration("{\"request\": \"launch\", \"own\": true}");
        configuration.setAttachConfigurationId("attach_js");
        configuration.setAttachConfiguration("{\"request\": \"attach\", \"own\": true}");
        var notifications = collectNotifications();

        assertEmpty(migrate(settings));

        assertEquals("launch_js", configuration.getDebugConfigurationId());
        assertEquals("{\"request\": \"launch\", \"own\": true}", configuration.getDapParameters());
        assertEquals("", configuration.getOptions().getDebugConfigurationId(DebugMode.ATTACH));
        assertEquals("", configuration.getOptions().getOwnDapParameters(DebugMode.ATTACH));
        assertFalse(configuration.getOptions().mayStoreBothDebugConfigurations());
        assertEquals("its own values stay", EnumSet.of(DebugAdapterField.COMMAND),
                configuration.getOwnDebugAdapterFields());
        assertEmpty("nothing to tell", notifications);
    }

    public void testASharedRunConfigurationKeepsBothDebugConfigurations() {
        // Others may use the file with an earlier LSP4IJ
        var settings = createNewSettings("index.js");
        var configuration = configuration(settings);
        configuration.getOptions().setStoredByANightlyBuild();
        configuration.setServerId(SERVER_ID);
        configuration.setLaunchConfigurationId("launch_js");
        configuration.setAttachConfigurationId("attach_js");
        settings.storeInDotIdeaFolder();
        String before = JDOMUtil.write(store(configuration));

        assertEmpty(migrate(settings));

        assertEquals(before, JDOMUtil.write(store(configuration)));
        // It runs with the one of its debug mode
        assertEquals("launch_js", configuration.getDebugConfigurationId());
    }

    public void testACopyWhichIsLeftAsItIsKeepsBothDebugConfigurations() {
        var pluginServer = new PluginDebugAdapter();
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(pluginServer);
        var settings = createSettings("index.js");
        var configuration = configuration(settings);
        configuration.setServerId(pluginServer.getId());
        configuration.setCommand(OTHER_COMMAND);
        configuration.setLaunchConfigurationId("plugin_launch");
        configuration.setAttachConfigurationId("plugin_attach");
        String before = JDOMUtil.write(store(configuration));

        assertEmpty(migrate(settings));

        assertKeptAsACopy(before, configuration);
    }

    // The editor

    public void testTheEditorOfASharedRunConfigurationSaysWhyAndConvertsIt() throws Exception {
        var settings = createSettings("index.js");
        var configuration = configuration(settings);
        configuration.setServerId(SERVER_ID);
        configuration.setFile(FILE);
        configuration.setLaunchConfigurationId("launch_js");
        configuration.setAttachConfigurationId("attach_js");
        configuration.setCommand(OTHER_COMMAND);
        settings.storeInDotIdeaFolder();
        addToRunManager(settings);
        var editor = createEditor();

        editor.resetFrom(configuration);

        // A copy without a wait of its own, which runs without the one of its debug adapter
        assertEquals(normalize(DAPBundle.message("dap.settings.editor.override.hint.shared",
                DAPBundle.message("dap.settings.editor.override.hint",
                        DAPBundle.message("dap.settings.editor.override.command"))
                        + " " + DAPBundle.message("dap.settings.editor.override.hint.copy"))), hintText(editor));
        assertTrue(link(editor, "dap.settings.editor.override.use").isVisible());

        link(editor, "dap.settings.editor.override.convert").doClick();
        editor.applyTo(configuration);

        var copy = DebugAdapterManager.getInstance().getDebugAdapterServerById(configuration.getServerId());
        assertInstanceOf(copy, UserDefinedDebugAdapterServerDefinition.class);
        assertEquals(SERVER_NAME + " (index.js)", copy.getDisplayName());
        assertEquals(OTHER_COMMAND, ((UserDefinedDebugAdapterServerDefinition) copy).getCommandLine());
        // The user asked for it: Debug from a file chooses it as any other, as one which New… creates (#2610)
        assertFalse(((UserDefinedDebugAdapterServerDefinition) copy).isCreatedByMigration());
        assertFalse(UserDefinedDebugAdapterServerSettings.getInstance().getSettings(copy.getId())
                .isCreatedByMigration());
        assertEquals(SERVER_NAME + " (index.js)", selectedDebugAdapter(editor));
        assertEquals(EnumSet.noneOf(DebugAdapterField.class), configuration.getOwnDebugAdapterFields());
        // Converted, it keeps the debug configuration of its debug mode only (#2559)
        assertEquals(Set.of("referenceFormat", "serverId", "lastKnownServerName", "file", "launchConfigurationId"),
                optionNames(store(configuration)));
    }

    public void testTheEditorOfACopyWithAWaitOfItsOwnNamesItAsAnOwnValueOnly() throws Exception {
        // It runs with its own wait: what the hint of a copy says doesn't concern it
        var settings = createSettings("index.js");
        var configuration = configuration(settings);
        configuration.setServerId(SERVER_ID);
        configuration.setConnectTimeout(2000);
        var editor = createEditor();

        editor.resetFrom(configuration);

        assertEquals(normalize(DAPBundle.message("dap.settings.editor.override.hint",
                DAPBundle.message("dap.settings.editor.override.debugServerWait"))), hintText(editor));
        assertTrue(link(editor, "dap.settings.editor.override.convert").isVisible());
    }

    public void testConvertingASharedRunConfigurationByHandStoresTheTemplateOfItsDebugAdapter() throws Exception {
        // So that the IDEs of the others who use the file, which don't have the debug adapter of this id, find theirs
        // created from the same template
        server.setTemplateId("vscode-js-debug");
        var settings = createSettings("index.js");
        var configuration = configuration(settings);
        configuration.setServerId(SERVER_ID);
        configuration.setFile(FILE);
        configuration.setLaunchConfigurationId("launch_js");
        configuration.setAttachConfigurationId("attach_js");
        configuration.setCommand(OTHER_COMMAND);
        settings.storeInDotIdeaFolder();
        addToRunManager(settings);
        var editor = createEditor();
        editor.resetFrom(configuration);

        link(editor, "dap.settings.editor.override.convert").doClick();
        editor.applyTo(configuration);

        var copy = (UserDefinedDebugAdapterServerDefinition) DebugAdapterManager.getInstance()
                .getDebugAdapterServerById(configuration.getServerId());
        assertEquals("the copy is created from the template of its debug adapter", "vscode-js-debug",
                copy.getTemplateId());
        assertEquals("vscode-js-debug", configuration.getOptions().getServerTemplateId());
        assertContainsElements(optionNames(store(configuration)), "serverTemplateId", "lastKnownServerName");
    }

    public void testTheEditorOfARunConfigurationWithoutADebugAdapterConvertsIt() throws Exception {
        var settings = createSettings("main.py");
        var configuration = configuration(settings);
        configuration.setCommand("python -m debugpy.adapter");
        configuration.setDapParameters("{\"request\": \"launch\", \"name\": \"Python file\"}");
        var editor = createEditor();

        editor.resetFrom(configuration);

        assertEquals(normalize(DAPBundle.message("dap.settings.editor.override.hint.noDebugAdapter",
                DAPBundle.message("dap.settings.editor.override.command"))), hintText(editor));
        link(editor, "dap.settings.editor.override.convert").doClick();
        editor.applyTo(configuration);

        var created = DebugAdapterManager.getInstance().getDebugAdapterServerById(configuration.getServerId());
        assertInstanceOf(created, UserDefinedDebugAdapterServerDefinition.class);
        assertEquals("main.py", created.getDisplayName());
        // The user asked for it: Debug from a file chooses it as any other (#2610)
        assertFalse(((UserDefinedDebugAdapterServerDefinition) created).isCreatedByMigration());
        assertEquals("python -m debugpy.adapter", ((UserDefinedDebugAdapterServerDefinition) created).getCommandLine());
        assertEquals("Python file",
                ((UserDefinedDebugAdapterServerDefinition) created).getLaunchConfigurations().get(0).getName());
        assertEquals("launch", configuration.getDebugConfigurationId());
        assertEquals("", configuration.getOptions().getOwnDapParameters());
        assertEquals(EnumSet.noneOf(DebugAdapterField.class), configuration.getOwnDebugAdapterFields());
    }

    public void testTheEditorKeepsTheOwnInstallerOfARunConfigurationWithoutADebugAdapter() throws Exception {
        var settings = createSettings("main.py");
        var configuration = configuration(settings);
        configuration.setCommand("python -m debugpy.adapter");
        configuration.getOptions().setOwnInstallerConfiguration(INSTALLER);
        var editor = createEditor();

        editor.resetFrom(configuration);
        link(editor, "dap.settings.editor.override.convert").doClick();
        editor.applyTo(configuration);

        var created = DebugAdapterManager.getInstance().getDebugAdapterServerById(configuration.getServerId());
        assertInstanceOf(created, UserDefinedDebugAdapterServerDefinition.class);
        assertNull("not on the debug adapter, which would run it before each debug session",
                ((UserDefinedDebugAdapterServerDefinition) created).getInstallerConfiguration());
        assertEquals("as the migration keeps it, unused", INSTALLER,
                configuration.getOptions().getOwnInstallerConfiguration());

        // Which "Use the debug adapter's settings" drops
        editor.resetFrom(configuration);
        link(editor, "dap.settings.editor.override.use").doClick();
        editor.applyTo(configuration);
        assertEquals("", configuration.getOptions().getOwnInstallerConfiguration());
    }

    public void testTheEditorOffersNoConversionOverADebugAdapterOfAPlugin() throws Exception {
        var pluginServer = new PluginDebugAdapter();
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(pluginServer);
        var settings = createSettings("index.js");
        var configuration = configuration(settings);
        configuration.setServerId(pluginServer.getId());
        configuration.setCommand(OTHER_COMMAND);
        var editor = createEditor();

        editor.resetFrom(configuration);

        assertEquals(normalize(DAPBundle.message("dap.settings.editor.override.hint",
                DAPBundle.message("dap.settings.editor.override.command"))), hintText(editor));
        assertFalse(link(editor, "dap.settings.editor.override.convert").isVisible());
        assertTrue(link(editor, "dap.settings.editor.override.use").isVisible());
    }

    public void testTheEditorOffersNoConversionForOwnValuesWhichARunDoesNotUse() throws Exception {
        // As the migration leaves a run configuration without a debug adapter: with its own installer, unused
        var converted = createSettings("main.py");
        var convertedConfiguration = configuration(converted);
        convertedConfiguration.setCommand("python -m debugpy.adapter");
        convertedConfiguration.getOptions().setOwnInstallerConfiguration(INSTALLER);
        assertSize(1, migrate(converted));
        assertEquals(EnumSet.of(DebugAdapterField.INSTALLER_CONFIGURATION),
                convertedConfiguration.getOwnDebugAdapterFields());
        // And one with a name and a URL of its own, as a plugin may set them
        var named = createNewSettings("named.js");
        var namedConfiguration = configuration(named);
        namedConfiguration.setServerId(SERVER_ID);
        namedConfiguration.setServerName("Own name");
        namedConfiguration.setServerUrl("https://example.org/own");
        var editor = createEditor();

        editor.resetFrom(convertedConfiguration);

        assertEquals(normalize(DAPBundle.message("dap.settings.editor.override.hint.unusedOnly",
                DAPBundle.message("dap.settings.editor.override.installer"))), hintText(editor));
        assertTrue(link(editor, "dap.settings.editor.override.use").isVisible());
        assertFalse(link(editor, "dap.settings.editor.override.convert").isVisible());

        editor.resetFrom(namedConfiguration);

        assertTrue(link(editor, "dap.settings.editor.override.use").isVisible());
        assertFalse(link(editor, "dap.settings.editor.override.convert").isVisible());
    }

    public void testTheEditorOfASharedCopyWithoutOwnValuesSaysWhyAndConvertsIt() throws Exception {
        // As an older LSP4IJ stored it when the debug adapter waited for nothing: only its id. It runs without the wait
        // which the debug adapter of the test has now
        var settings = createSettings("index.js");
        var configuration = configuration(settings);
        configuration.setServerId(SERVER_ID);
        configuration.setFile(FILE);
        configuration.setLaunchConfigurationId("launch_js");
        configuration.setAttachConfigurationId("attach_js");
        settings.storeInDotIdeaFolder();
        addToRunManager(settings);
        assertEmpty(configuration.getOwnDebugAdapterFields());
        var editor = createEditor();

        editor.resetFrom(configuration);

        assertEquals(normalize(DAPBundle.message("dap.settings.editor.override.hint.shared",
                DAPBundle.message("dap.settings.editor.override.hint.copy"))), hintText(editor));
        assertTrue(link(editor, "dap.settings.editor.override.use").isVisible());
        assertTrue(link(editor, "dap.settings.editor.override.convert").isVisible());

        link(editor, "dap.settings.editor.override.convert").doClick();
        editor.applyTo(configuration);

        assertFalse("it refers to its debug adapter", configuration.getOptions().isCopyOfDebugAdapter());
        assertContainsElements(optionNames(store(configuration)), "referenceFormat");
        var copy = DebugAdapterManager.getInstance().getDebugAdapterServerById(configuration.getServerId());
        assertInstanceOf(copy, UserDefinedDebugAdapterServerDefinition.class);
        assertEquals(SERVER_NAME + " (index.js)", copy.getDisplayName());
        assertEquals("without a wait, as it ran", DebugServerWait.NONE,
                configuration.getOptions().resolveDebugServerWait());
        assertEquals("with the environment variables of its debug adapter, as it ran",
                Map.of("NODE_OPTIONS", "--max-old-space-size=4096"),
                ((UserDefinedDebugAdapterServerDefinition) copy).getUserEnvironmentVariables());
    }

    public void testTheEditorConvertsARunConfigurationOfADebugAdapterOfAPluginWhichIsNotInstalled() throws Exception {
        // The migration leaves it as it is, as the plugin may come back: the user asks for it
        var settings = createSettings("index.js");
        var configuration = configuration(settings);
        configuration.setServerId("com.example.plugin.debugAdapter");
        configuration.setCommand(OTHER_COMMAND);
        var editor = createEditor();
        editor.resetFrom(configuration);

        link(editor, "dap.settings.editor.override.convert").doClick();
        editor.applyTo(configuration);

        var created = DebugAdapterManager.getInstance().getDebugAdapterServerById(configuration.getServerId());
        assertInstanceOf(created, UserDefinedDebugAdapterServerDefinition.class);
        assertEquals(OTHER_COMMAND, ((UserDefinedDebugAdapterServerDefinition) created).getCommandLine());
        assertEquals(EnumSet.noneOf(DebugAdapterField.class), configuration.getOwnDebugAdapterFields());
    }

    public void testTheConvertLinkAddsTheDebugAdapterToTheSettingsOnceTheRunConfigurationIsApplied() throws Exception {
        var settings = createSettings("main.py");
        var configuration = configuration(settings);
        configuration.setCommand("python -m debugpy.adapter");
        var editor = createEditor();
        editor.resetFrom(configuration);
        assertEquals(DAPBundle.message("dap.settings.editor.override.convert.tooltip"),
                link(editor, "dap.settings.editor.override.convert").getToolTipText());

        link(editor, "dap.settings.editor.override.convert").doClick();

        // Shown as new, and neither in the settings nor in the run configuration until it is applied (#2624)
        assertEquals(DAPBundle.message("dap.settings.editor.server.pending", "main.py"), selectedDebugAdapter(editor));
        assertEmpty(debugAdaptersNamed("main.py"));
        assertEquals(EnumSet.of(DebugAdapterField.COMMAND), configuration.getOwnDebugAdapterFields());
        assertFalse(configuration.getOptions().hasDebugAdapterId());
        var edit = button(editor, "dap.settings.editor.server.edit");
        assertFalse("the settings don't have it yet", edit.isEnabled());
        assertEquals(DAPBundle.message("dap.settings.editor.server.edit.tooltip.pending"), edit.getToolTipText());
        // The copy which the dialog checks meanwhile finds it, rather than reporting it as missing
        var checked = (DAPRunConfiguration) configuration.clone();
        editor.applyTo(checked);
        var found = checked.getOptions().getDebugAdapterServer();
        assertNotNull(found);
        assertEquals("main.py", found.getDisplayName());
        checked.checkConfiguration();
        assertEmpty(debugAdaptersNamed("main.py"));

        editor.applyTo(configuration);

        var created = debugAdaptersNamed("main.py");
        assertSize(1, created);
        assertEquals(created.get(0).getId(), configuration.getServerId());
        assertEquals(EnumSet.noneOf(DebugAdapterField.class), configuration.getOwnDebugAdapterFields());
        assertEquals("main.py", selectedDebugAdapter(editor));
        assertTrue(button(editor, "dap.settings.editor.server.edit").isEnabled());

        // Once, also when it is applied again
        editor.applyTo(configuration);
        assertSize(1, debugAdaptersNamed("main.py"));
        assertEquals(created.get(0).getId(), configuration.getServerId());
    }

    public void testCancelAfterTheConvertLinkLeavesTheSettingsAsTheyWere() throws Exception {
        var settings = createSettings("main.py");
        var configuration = configuration(settings);
        configuration.setCommand("python -m debugpy.adapter");
        var editor = createEditor();
        editor.resetFrom(configuration);
        link(editor, "dap.settings.editor.override.convert").doClick();

        // Reset, as the dialog does on Cancel when it shows the run configuration again
        editor.resetFrom(configuration);

        assertEmpty(debugAdaptersNamed("main.py"));
        assertDoesntContain(debugAdapterEntries(editor),
                DAPBundle.message("dap.settings.editor.server.pending", "main.py"));
        assertTrue("it is offered again", link(editor, "dap.settings.editor.override.convert").isVisible());
        editor.applyTo(configuration);
        assertEmpty(debugAdaptersNamed("main.py"));
        assertEquals(EnumSet.of(DebugAdapterField.COMMAND), configuration.getOwnDebugAdapterFields());
        assertFalse(configuration.getOptions().hasDebugAdapterId());

        // Disposed without being applied, as the dialog disposes of it on Cancel
        link(editor, "dap.settings.editor.override.convert").doClick();
        Disposer.dispose(editor);

        assertEmpty(debugAdaptersNamed("main.py"));
        assertEquals(EnumSet.of(DebugAdapterField.COMMAND), configuration.getOwnDebugAdapterFields());
    }

    public void testChoosingAnotherDebugAdapterAfterTheConvertLinkDropsTheNewOne() throws Exception {
        // Without a debug adapter: its own DAP parameters become the debug configuration of the new debug adapter
        String parameters = "{\"request\": \"launch\", \"name\": \"Python file\"}";
        var settings = createSettings("main.py");
        var configuration = configuration(settings);
        configuration.setCommand("python -m debugpy.adapter");
        configuration.setDapParameters(parameters);
        var editor = createEditor();
        editor.resetFrom(configuration);
        link(editor, "dap.settings.editor.override.convert").doClick();
        String pending = DAPBundle.message("dap.settings.editor.server.pending", "main.py");
        assertEquals(pending, selectedDebugAdapter(editor));

        chooseDebugAdapter(editor, SERVER_NAME);

        assertDoesntContain("it can't be chosen again", debugAdapterEntries(editor), pending);
        editor.applyTo(configuration);
        assertEmpty(debugAdaptersNamed("main.py"));
        assertEquals(SERVER_ID, configuration.getServerId());
        assertEquals("its own DAP parameters, which the new debug adapter would have had, stay", parameters,
                configuration.getOptions().getOwnDapParameters());
        assertEquals("its own command was meant for no debug adapter, as without the conversion",
                EnumSet.noneOf(DebugAdapterField.class), configuration.getOwnDebugAdapterFields());
    }

    public void testChoosingAnotherDebugAdapterInTheOtherDebugModeAfterTheConvertLinkKeepsItsOwnDapParameters()
            throws Exception {
        String parameters = "{\"request\": \"launch\", \"program\": \"custom.py\"}";
        var configuration = configuration(createSettings("main.py"));
        configuration.setCommand("python -m debugpy.adapter");
        configuration.setDapParameters(parameters);
        var editor = createEditor();
        editor.resetFrom(configuration);
        link(editor, "dap.settings.editor.override.convert").doClick();

        // In the other debug mode, which leaves the own DAP parameters of Launch, which the conversion gave the new
        // debug adapter, for a switch back
        switchDebugMode(editor, DebugMode.ATTACH);
        chooseDebugAdapter(editor, SERVER_NAME);
        switchDebugMode(editor, DebugMode.LAUNCH);

        editor.applyTo(configuration);
        assertEmpty(debugAdaptersNamed("main.py"));
        assertEquals(SERVER_ID, configuration.getServerId());
        assertEquals(DebugMode.LAUNCH, configuration.getDebugMode());
        assertEquals("its own DAP parameters of Launch, which the new debug adapter would have had, stay", parameters,
                configuration.getOptions().getOwnDapParameters());
    }

    public void testTwoRunConfigurationsWithTheSameCopyConvertedInTheDialogUseOneNewDebugAdapter() throws Exception {
        var first = configuration(createSettings("index.js"));
        copyOf(first).setCommand(OTHER_COMMAND);
        var second = configuration(createSettings("other.js"));
        copyOf(second).setCommand(OTHER_COMMAND);
        var firstEditor = createEditor();
        firstEditor.resetFrom(first);
        var secondEditor = createEditor();
        secondEditor.resetFrom(second);

        link(firstEditor, "dap.settings.editor.override.convert").doClick();
        link(secondEditor, "dap.settings.editor.override.convert").doClick();

        // The second one uses the debug adapter which the first one created, which the settings don't have yet
        String name = SERVER_NAME + " (index.js)";
        String pending = DAPBundle.message("dap.settings.editor.server.pending", name);
        assertEquals(pending, selectedDebugAdapter(firstEditor));
        assertEquals(pending, selectedDebugAdapter(secondEditor));
        // Applied in either order, it is added once
        secondEditor.applyTo(second);
        firstEditor.applyTo(first);
        var created = debugAdaptersNamed(name);
        assertSize(1, created);
        assertEquals(created.get(0).getId(), first.getServerId());
        assertEquals(created.get(0).getId(), second.getServerId());
        assertEmpty(debugAdaptersNamed(SERVER_NAME + " (other.js)"));
    }

    public void testANewDebugAdapterWhichTwoRunConfigurationsUseIsAddedWhenEitherIsApplied() throws Exception {
        var first = configuration(createSettings("index.js"));
        copyOf(first).setCommand(OTHER_COMMAND);
        var second = configuration(createSettings("other.js"));
        copyOf(second).setCommand(OTHER_COMMAND);
        var firstEditor = createEditor();
        firstEditor.resetFrom(first);
        var secondEditor = createEditor();
        secondEditor.resetFrom(second);
        link(firstEditor, "dap.settings.editor.override.convert").doClick();
        link(secondEditor, "dap.settings.editor.override.convert").doClick();

        // The run configuration whose conversion created it is reset, the other one, which uses it too, applied
        firstEditor.resetFrom(first);
        secondEditor.applyTo(second);

        var created = debugAdaptersNamed(SERVER_NAME + " (index.js)");
        assertSize(1, created);
        assertEquals(created.get(0).getId(), second.getServerId());
        assertEquals(SERVER_ID, first.getServerId());
    }

    public void testTwoRunConfigurationsWithoutADebugAdapterConvertedInTheDialogGetNoDebugAdaptersOfTheSameName()
            throws Exception {
        // The same values: one debug adapter, as the migration makes
        var first = configuration(createSettings("first.py"));
        first.setCommand("python -m debugpy.adapter");
        first.setServerName("Debugpy");
        var same = configuration(createSettings("same.py"));
        same.setCommand("python -m debugpy.adapter");
        same.setServerName("Debugpy");
        // Other values with the same name: a debug adapter of another name
        var other = configuration(createSettings("other.py"));
        other.setCommand("python3.12 -m debugpy.adapter");
        other.setServerName("Debugpy");
        var configurations = List.of(first, same, other);
        List<DAPFragmentedEditorFixture> editors = new ArrayList<>();
        for (var configuration : configurations) {
            var editor = createEditor();
            editor.resetFrom(configuration);
            link(editor, "dap.settings.editor.override.convert").doClick();
            editors.add(editor);
        }

        var shown = editors.stream().map(DAPRunConfigurationMigrationTest::selectedDebugAdapter).toList();
        assertEquals(shown.get(0), shown.get(1));
        assertFalse("another name: " + shown, shown.get(0).equals(shown.get(2)));
        for (int index = 0; index < configurations.size(); index++) {
            editors.get(index).applyTo(configurations.get(index));
        }
        var created = createdDebugAdapters().stream()
                .filter(debugAdapter -> debugAdapter.getDisplayName().startsWith("Debugpy"))
                .toList();
        assertSize(2, created);
        assertSize(2, created.stream().map(DebugAdapterServerDefinition::getDisplayName).distinct().toList());
        assertEquals(first.getServerId(), same.getServerId());
        assertFalse(first.getServerId().equals(other.getServerId()));
    }

    public void testACopyOfARunConfigurationWhoseConversionIsNotAppliedAddsTheNewDebugAdapterOnceApplied()
            throws Exception {
        var configuration = configuration(createSettings("main.py"));
        configuration.setCommand("python -m debugpy.adapter");
        var editor = createEditor();
        editor.resetFrom(configuration);
        link(editor, "dap.settings.editor.override.convert").doClick();

        // Copy Configuration: the copy which the editor is applied to becomes a run configuration, with its own editor
        var copy = (DAPRunConfiguration) configuration.clone();
        editor.applyTo(copy);
        var copyEditor = createEditor();
        copyEditor.resetFrom(copy);

        assertEquals(DAPBundle.message("dap.settings.editor.server.pending", "main.py"),
                selectedDebugAdapter(copyEditor));
        assertFalse(button(copyEditor, "dap.settings.editor.server.edit").isEnabled());
        // The run configuration which was copied is reset, as on Cancel of its changes, and the copy applied
        editor.resetFrom(configuration);
        copyEditor.applyTo(copy);
        var created = debugAdaptersNamed("main.py");
        assertSize(1, created);
        assertEquals(created.get(0).getId(), copy.getServerId());
        assertSame(created.get(0), copy.getOptions().getDebugAdapterServer());
        assertFalse(configuration.getOptions().hasDebugAdapterId());

        // Both applied: once
        var other = configuration(createSettings("other.py"));
        other.setCommand("python -m debugpy.adapter2");
        editor.resetFrom(other);
        link(editor, "dap.settings.editor.override.convert").doClick();
        var otherCopy = (DAPRunConfiguration) other.clone();
        editor.applyTo(otherCopy);
        copyEditor.resetFrom(otherCopy);
        copyEditor.applyTo(otherCopy);
        editor.applyTo(other);
        assertSize(1, debugAdaptersNamed("other.py"));
        assertEquals(other.getServerId(), otherCopy.getServerId());
    }

    public void testTheCopyOfARunConfigurationWhoseConversionIsNotAppliedRefersToADebugAdapterOfTheSameNameWhichIsChosen()
            throws Exception {
        var configuration = configuration(createSettings("main.py"));
        configuration.setCommand("python -m debugpy.adapter");
        var editor = createEditor();
        editor.resetFrom(configuration);
        link(editor, "dap.settings.editor.override.convert").doClick();
        var copy = (DAPRunConfiguration) configuration.clone();
        editor.applyTo(copy);
        String pendingId = copy.getServerId();
        // Of the name of the debug adapter which the conversion created, which the settings don't have yet
        var sameName = new UserDefinedDebugAdapterServerDefinition("same-name", "main.py", OTHER_COMMAND,
                new ArrayList<>(), new ArrayList<>());
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(sameName);
        var copyEditor = createEditor();
        copyEditor.resetFrom(copy);
        var choices = ServerReferenceChoices.getInstance(getProject());
        try {
            chooseDebugAdapter(copyEditor, "main.py");
            copyEditor.applyTo(copy);

            // Not one which stands in for the debug adapter which the copy referred to, as for the one of another IDE
            assertEquals(sameName.getId(), copy.getServerId());
            assertSame(sameName, copy.getOptions().getDebugAdapterServer());
            assertNull(choices.getChosenId(ServerReferenceChoices.Kind.DEBUG_ADAPTER, pendingId));
            assertEquals(List.of(sameName), debugAdaptersNamed("main.py"));
        } finally {
            choices.loadState(new ServerReferenceChoices.ChoicesState());
        }
    }

    // One value at a time: each value which the run uses makes a debug adapter of its own

    public void testAnotherValueOfAnEnvironmentVariableMakesADebugAdapterOfItsOwn() {
        var settings = createSettings("index.js");
        copyOfServer(settings).setEnvData(EnvironmentVariablesData.create(
                Map.of("NODE_OPTIONS", "--max-old-space-size=8192"), true));

        var copy = assertOneCreated(migrate(settings), SERVER_NAME + " (index.js)", "index.js");

        assertEquals(Map.of("NODE_OPTIONS", "--max-old-space-size=8192"), copy.getUserEnvironmentVariables());
        assertTrue(copy.isIncludeSystemEnvironmentVariables());
    }

    public void testWithoutTheEnvironmentOfTheIdeMakesADebugAdapterOfItsOwn() {
        var settings = createSettings("index.js");
        copyOfServer(settings).setEnvData(EnvironmentVariablesData.create(
                Map.of("NODE_OPTIONS", "--max-old-space-size=4096"), false));

        var copy = assertOneCreated(migrate(settings), SERVER_NAME + " (index.js)", "index.js");

        assertFalse(copy.isIncludeSystemEnvironmentVariables());
    }

    public void testAConnectTimeoutMakesADebugAdapterOfItsOwn() {
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        configuration.setDebugServerWaitStrategy(DebugServerWaitStrategy.TIMEOUT);
        configuration.setConnectTimeout(2000);

        var copy = assertOneCreated(migrate(settings), SERVER_NAME + " (index.js)", "index.js");

        assertEquals(2000, copy.getConnectTimeout());
        assertEquals("the pattern which TIMEOUT doesn't use isn't kept", "", copy.getDebugServerReadyPattern());
        assertEquals(DebugServerWaitStrategy.TIMEOUT, copy.getDebugServerWaitStrategy());
    }

    public void testAnotherReadyPatternMakesADebugAdapterOfItsOwn() {
        var settings = createSettings("index.js");
        copyOfServer(settings).setDebugServerReadyPattern("Listening on (.*):([0-9]+)");

        var copy = assertOneCreated(migrate(settings), SERVER_NAME + " (index.js)", "index.js");

        assertEquals("Listening on (.*):([0-9]+)", copy.getDebugServerReadyPattern());
        assertEquals(DebugServerWaitStrategy.TRACE, copy.getDebugServerWaitStrategy());
    }

    public void testOneMoreMappingMakesADebugAdapterOfItsOwn() {
        var settings = createSettings("index.js");
        var cjs = ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.cjs"), null);
        copyOfServer(settings).setServerMappings(List.of(languageMapping(), fileTypeMapping(), patternMapping(), cjs));

        var copy = assertOneCreated(migrate(settings), SERVER_NAME + " (index.js)", "index.js");

        assertEquals(List.of(fileTypeMapping(), patternMapping(), cjs), copy.getFileTypeMappings());
    }

    public void testAMappingTwiceInACopyIsTheSameAsOnce() {
        // The run accepts the same files: a copy adds its mappings to those of its debug adapter
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        configuration.setServerMappings(List.of(languageMapping(), fileTypeMapping(), patternMapping(),
                patternMapping()));

        assertEmpty(migrate(settings));

        assertTheCopyIsDropped(configuration);
    }

    // What the run doesn't use doesn't make a debug adapter of its own

    public void testTheMappingsInAnotherOrderAreTheSame() {
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        configuration.setServerMappings(List.of(patternMapping(), fileTypeMapping(), languageMapping()));

        assertEmpty(migrate(settings));

        assertTheCopyIsDropped(configuration);
    }

    public void testTheCommandWithWhiteSpaceAroundItIsTheSame() {
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        configuration.setCommand("  " + COMMAND + " ");

        assertEmpty(migrate(settings));

        assertTheCopyIsDropped(configuration);
    }

    public void testTheCommandWithTheDirectoryOfTheProjectExpandedIsTheSame() {
        server.setCommandLine("node $PROJECT_DIR$/dap/dapDebugServer.js ${port}");
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        // As the storage of the workspace expands the path macros of the command which it reads
        String expanded = PathMacroManager.getInstance(getProject()).expandPath(server.getCommandLine());
        assertFalse("the command has the directory of the project: " + expanded, expanded.contains("$PROJECT_DIR$"));
        configuration.setCommand(expanded);

        assertEmpty(migrate(settings));

        assertTheCopyIsDropped(configuration);
    }

    public void testAReadyPatternLeftWithATimeoutIsNotUsed() {
        // As the editor of an older LSP4IJ stored all three values: TIMEOUT 0 doesn't use the pattern
        server.setConnectTimeout(0);
        server.setDebugServerReadyPattern("");
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        configuration.setDebugServerWaitStrategy(DebugServerWaitStrategy.TIMEOUT);
        configuration.setConnectTimeout(0);
        configuration.setDebugServerReadyPattern(READY_PATTERN);

        assertEmpty(migrate(settings));

        assertTheCopyIsDropped(configuration);
    }

    public void testAMappingOfALanguageWhichIsNotRegisteredIsNotUsed() {
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        configuration.setServerMappings(List.of(languageMapping(), fileTypeMapping(), patternMapping(),
                ServerMappingSettings.createLanguageMappingSettings("NoSuchLanguage2556", null)));

        assertEmpty(migrate(settings));

        assertTheCopyIsDropped(configuration);
    }

    // Another debug adapter of the settings with the same values

    public void testAnEqualDebugAdapterWithOtherDebugConfigurationsOrAttachIsNotUsed() {
        // The same command, environment, wait and mappings as the run configuration, but other DAP parameters for its
        // debug configuration, or another port to attach to
        var otherLaunch = equalDebugAdapter("other-launch", "Other launch");
        otherLaunch.setLaunchConfigurations(List.of(
                new LaunchConfiguration("launch_js", "Launch JavaScript file", LAUNCH.replace("${file}", "main.js"),
                        DebugMode.LAUNCH),
                new LaunchConfiguration("attach_js", "Attach to Node.js", ATTACH, DebugMode.ATTACH)));
        var otherPort = equalDebugAdapter("other-port", "Other port");
        otherPort.setAttachPort("9230");
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        configuration.setCommand(OTHER_COMMAND);

        var copy = assertOneCreated(migrate(settings), SERVER_NAME + " (index.js)", "index.js");

        assertEquals(copy.getId(), configuration.getServerId());
    }

    public void testOfTwoEqualDebugAdaptersTheSameOneIsUsedEachTime() {
        // Added in another order than their names
        var second = equalDebugAdapter("equal-b", "B equal");
        var first = equalDebugAdapter("equal-a", "A equal");
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        configuration.setCommand(OTHER_COMMAND);

        var result = migrateAll(settings);

        assertEmpty(result.created());
        assertEquals("the first one by its name", first.getId(), configuration.getServerId());
        assertEquals(Map.of(first, List.of("index.js")), result.reused());
        assertFalse(second.getId().equals(configuration.getServerId()));
    }

    public void testAnEqualDebugAdapterWhosePortIsWrittenOtherwiseIsNotUsed() {
        // The run takes the port of the debug adapter as it is written: with a space, it is no number
        server.setAttachPort(" 9229");
        equalDebugAdapter("other-port-text", "Other port text").setAttachPort("9229");
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        configuration.setCommand(OTHER_COMMAND);

        var copy = assertOneCreated(migrate(settings), SERVER_NAME + " (index.js)", "index.js");

        assertEquals(copy.getId(), configuration.getServerId());
        assertEquals(" 9229", copy.getAttachPort());
    }

    public void testAnEqualDebugAdapterWithTheAddressOfItsDebugAdapterIsNotUsedForACopyWithoutOne() {
        // The copy connected to the loopback addresses, and not to the address of its debug adapter
        server.setAttachAddress("debug.example.org");
        equalDebugAdapter("other-address", "Other address").setAttachAddress("debug.example.org");
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        configuration.setCommand(OTHER_COMMAND);

        var copy = assertOneCreated(migrate(settings), SERVER_NAME + " (index.js)", "index.js");

        assertEquals(copy.getId(), configuration.getServerId());
        assertEquals("localhost", configuration.getOptions().resolveAttachAddress());
    }

    public void testAnEqualDebugAdapterWithAnotherInstallerIsNotUsed() {
        // Its installer would check and install another debug adapter before each run
        equalDebugAdapter("other-installer", "Other installer").setInstallerConfiguration("{\"name\": \"Other\"}");
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        configuration.setCommand(OTHER_COMMAND);

        var copy = assertOneCreated(migrate(settings), SERVER_NAME + " (index.js)", "index.js");

        assertEquals(copy.getId(), configuration.getServerId());
        assertEquals(INSTALLER, copy.getInstallerConfiguration());
    }

    // A copy runs with its wait also when it has none, but with the environment variables of its debug adapter when it
    // has none, which Debug from a file in an older LSP4IJ didn't copy

    public void testACopyWithoutAWaitWhoseDebugAdapterNowWaitsKeepsRunningWithoutOne() {
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        // Copied when the debug adapter waited for nothing, which waits for a trace now
        configuration.setDebugServerWaitStrategy(DebugServerWaitStrategy.TIMEOUT);
        configuration.setDebugServerReadyPattern("");

        var copy = assertOneCreated(migrate(settings), SERVER_NAME + " (index.js)", "index.js");

        assertEquals(copy.getId(), configuration.getServerId());
        assertEquals(DebugServerWaitStrategy.TIMEOUT, copy.getDebugServerWaitStrategy());
        assertEquals(0, copy.getConnectTimeout());
        assertEquals(DebugServerWait.NONE, configuration.getOptions().resolveDebugServerWait());
    }

    public void testACopyWithoutEnvironmentVariablesGetsThoseOfItsDebugAdapterAndIsDropped() {
        // As Debug from a file stored it, which copied everything else of the debug adapter
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        configuration.setEnvData(EnvironmentVariablesData.DEFAULT);
        var environment = EnvironmentVariablesData.create(Map.of("NODE_OPTIONS", "--max-old-space-size=4096"), true);
        assertEquals("it runs with those of its debug adapter", environment, configuration.resolveEnvData());

        assertEmpty(migrate(settings));

        assertTheCopyIsDropped(configuration);
        assertEquals(environment, configuration.resolveEnvData());
    }

    public void testTheMappingsOfACopyAreItsOwnAndThoseOfItsDebugAdapter() {
        // Copied when the debug adapter had only its file name patterns, which has more mappings now: the run used
        // both, as its copy adds to those of its debug adapter
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        configuration.setServerMappings(List.of(patternMapping()));

        assertEmpty(migrate(settings));

        assertTheCopyIsDropped(configuration);
    }

    public void testAMappingOfACopyWhichItsDebugAdapterHasNotIsKeptWithThoseOfTheDebugAdapter() {
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        var own = ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.cts"), null);
        configuration.setServerMappings(List.of(own));

        var copy = assertOneCreated(migrate(settings), SERVER_NAME + " (index.js)", "index.js");

        assertEquals(copy.getId(), configuration.getServerId());
        assertEquals(List.of(languageMapping()), copy.getLanguageMappings());
        assertEquals(List.of(fileTypeMapping(), patternMapping(), own), copy.getFileTypeMappings());
    }

    public void testACopyWithoutOwnValuesWhoseDebugAdapterWaitsRefersToACopyWithoutAWait() {
        // As an older LSP4IJ stored it when the debug adapter waited for nothing: only its id. The debug adapter of the
        // test waits for a trace now
        var settings = createSettings("index.js");
        var configuration = configuration(settings);
        configuration.setServerId(SERVER_ID);
        assertEmpty(configuration.getOwnDebugAdapterFields());
        assertEquals("it runs without a wait", DebugServerWait.NONE,
                configuration.getOptions().resolveDebugServerWait());

        var copy = assertOneCreated(migrate(settings), SERVER_NAME + " (index.js)", "index.js");

        assertEquals(copy.getId(), configuration.getServerId());
        assertEquals(COMMAND, copy.getCommandLine());
        assertEquals(DebugServerWaitStrategy.TIMEOUT, copy.getDebugServerWaitStrategy());
        assertEquals(0, copy.getConnectTimeout());
        assertEquals("", copy.getDebugServerReadyPattern());
        assertEquals("the environment variables of its debug adapter, which it ran with",
                Map.of("NODE_OPTIONS", "--max-old-space-size=4096"), copy.getUserEnvironmentVariables());
        assertFalse(configuration.getOptions().isCopyOfDebugAdapter());
        assertEquals(DebugServerWait.NONE, configuration.getOptions().resolveDebugServerWait());
    }

    public void testTheExceptionFiltersOfARunConfigurationWithoutADebugAdapterGoToItsNewDebugAdapter() {
        // Stored under the name of the run configuration, the id of the descriptor of its debug sessions
        var filterSettings = UserDefinedDebugAdapterServerSettings.getInstance();
        var uncaught = new ExceptionBreakpointsFilter();
        uncaught.setFilter("uncaught");
        uncaught.setLabel("Uncaught Exceptions");
        uncaught.setDefault_(true);
        var filters = new UserDefinedDebugAdapterServerSettings.FilterItemSettings();
        filters.setExceptionBreakpointsFilters(List.of(uncaught));
        filters.setExceptionBreakpointsFilterConditions(new TreeMap<>(Map.of("uncaught", "error.code == 42")));
        filterSettings.setFilterSettings("filters.js", filters);
        String debugAdapterId = null;
        try {
            var settings = createSettings("filters.js");
            var configuration = configuration(settings);
            configuration.setCommand(OTHER_COMMAND);

            var debugAdapter = assertOneCreated(migrate(settings), "filters.js", "filters.js");
            debugAdapterId = debugAdapter.getId();

            var copied = filterSettings.getFilterSettings(debugAdapterId);
            assertNotNull("the sessions of the debug adapter find the filters", copied);
            assertEquals(List.of("uncaught"),
                    copied.getExceptionBreakpointsFilters().stream().map(ExceptionBreakpointsFilter::getFilter).toList());
            assertEquals(Map.of("uncaught", "error.code == 42"), copied.getExceptionBreakpointsFilterConditions());
            assertNotSame("a copy", uncaught, copied.getExceptionBreakpointsFilters().iterator().next());
            assertSame("a run configuration of the same name in another project has them too", filters,
                    filterSettings.getFilterSettings("filters.js"));
        } finally {
            filterSettings.removeSettings("filters.js");
            if (debugAdapterId != null) {
                filterSettings.removeSettings(debugAdapterId);
            }
        }
    }

    public void testTheOwnExceptionFiltersOfARunConfigurationWithoutADebugAdapterGoToItsNewDebugAdapter() {
        // Its own, which it took when it was read, or which its sessions chose since (#2603), and not those which the
        // settings keep under its name, which a run configuration of the same name in another project chose since
        var filterSettings = UserDefinedDebugAdapterServerSettings.getInstance();
        var underItsName = new UserDefinedDebugAdapterServerSettings.FilterItemSettings();
        var caught = new ExceptionBreakpointsFilter();
        caught.setFilter("caught");
        underItsName.setExceptionBreakpointsFilters(List.of(caught));
        filterSettings.setFilterSettings("own-filters.js", underItsName);
        String debugAdapterId = null;
        try {
            var settings = createSettings("own-filters.js");
            var configuration = configuration(settings);
            configuration.setCommand(OTHER_COMMAND);
            var own = new UserDefinedDebugAdapterServerSettings.FilterItemSettings();
            // Without a label, as a DAP server which gives none stores it: its copy has none either
            var uncaught = new ExceptionBreakpointsFilter();
            uncaught.setFilter("uncaught");
            uncaught.setDefault_(true);
            own.setExceptionBreakpointsFilters(new ArrayList<>(List.of(uncaught)));
            own.setExceptionBreakpointsFilterConditions(new TreeMap<>(Map.of("uncaught", "error.code == 42")));
            configuration.getOptions().setExceptionFilters(own);

            var debugAdapter = assertOneCreated(migrate(settings), "own-filters.js", "own-filters.js");
            debugAdapterId = debugAdapter.getId();

            var copied = filterSettings.getFilterSettings(debugAdapterId);
            assertNotNull("the sessions of the debug adapter find the filters", copied);
            assertEquals(List.of("uncaught"), copied.getExceptionBreakpointsFilters().stream()
                    .map(ExceptionBreakpointsFilter::getFilter).toList());
            assertEquals(Map.of("uncaught", "error.code == 42"), copied.getExceptionBreakpointsFilterConditions());
            assertNotSame("a copy", uncaught, copied.getExceptionBreakpointsFilters().iterator().next());
            assertSame("the run configuration keeps its own, which its sessions use without a debug adapter", own,
                    configuration.getOptions().getExceptionFilters());
            assertSame(underItsName, filterSettings.getFilterSettings("own-filters.js"));
        } finally {
            filterSettings.removeSettings("own-filters.js");
            if (debugAdapterId != null) {
                filterSettings.removeSettings(debugAdapterId);
            }
        }
    }

    public void testTheExceptionFiltersOfItsDebugAdapterGoToTheOneWhichARunConfigurationNowUses() {
        // Stored under the id of the debug adapter of the test, which the debug sessions of its run configurations have
        var filterSettings = UserDefinedDebugAdapterServerSettings.getInstance();
        var filters = new UserDefinedDebugAdapterServerSettings.FilterItemSettings();
        var uncaught = new ExceptionBreakpointsFilter();
        uncaught.setFilter("uncaught");
        uncaught.setLabel("Uncaught Exceptions");
        filters.setExceptionBreakpointsFilters(List.of(uncaught));
        filterSettings.setFilterSettings(SERVER_ID, filters);
        // An equal debug adapter with filters of its own, and one without
        var withFilters = equalDebugAdapter("equal-with-filters", "A equal with filters");
        var ownFilters = new UserDefinedDebugAdapterServerSettings.FilterItemSettings();
        filterSettings.setFilterSettings(withFilters.getId(), ownFilters);
        String copyId = null;
        try {
            // To a copy of its debug adapter
            var toCopy = createSettings("to-copy.js");
            copyOfServer(toCopy).setEnvData(EnvironmentVariablesData.create(Map.of("DEBUG", "1"), true));
            var copy = assertOneCreated(migrate(toCopy), SERVER_NAME + " (to-copy.js)", "to-copy.js");
            copyId = copy.getId();
            var copied = filterSettings.getFilterSettings(copyId);
            assertNotNull("the sessions of the copy find the filters", copied);
            assertEquals(List.of("uncaught"),
                    copied.getExceptionBreakpointsFilters().stream().map(ExceptionBreakpointsFilter::getFilter).toList());
            assertSame("the other run configurations of the debug adapter keep them", filters,
                    filterSettings.getFilterSettings(SERVER_ID));

            // To an equal debug adapter which has filters of its own, which it keeps
            var toEqual = createSettings("to-equal.js");
            copyOfServer(toEqual).setCommand(OTHER_COMMAND);
            assertEmpty(migrate(toEqual));
            assertEquals(withFilters.getId(), configuration(toEqual).getServerId());
            assertSame(ownFilters, filterSettings.getFilterSettings(withFilters.getId()));
        } finally {
            filterSettings.removeSettings(SERVER_ID);
            filterSettings.removeSettings(withFilters.getId());
            if (copyId != null) {
                filterSettings.removeSettings(copyId);
            }
        }
    }

    public void testTheEditorGivesTheExceptionFiltersToTheDebugAdapterOnlyOnceItIsApplied() throws Exception {
        // Stored under the id of the debug adapter of the test, which the debug sessions of its run configurations have
        var filterSettings = UserDefinedDebugAdapterServerSettings.getInstance();
        var filters = new UserDefinedDebugAdapterServerSettings.FilterItemSettings();
        var uncaught = new ExceptionBreakpointsFilter();
        uncaught.setFilter("uncaught");
        uncaught.setLabel("Uncaught Exceptions");
        filters.setExceptionBreakpointsFilters(List.of(uncaught));
        filterSettings.setFilterSettings(SERVER_ID, filters);
        // An equal debug adapter, which other run configurations may use
        var equal = equalDebugAdapter("equal-editor-filters", "Equal for the editor");
        try {
            var settings = createSettings("index.js");
            copyOfServer(settings).setCommand(OTHER_COMMAND);
            settings.storeInDotIdeaFolder();
            addToRunManager(settings);
            var configuration = configuration(settings);
            var editor = createEditor();
            editor.resetFrom(configuration);

            link(editor, "dap.settings.editor.override.convert").doClick();

            // An existing one, which isn't added to the settings
            assertEquals("Equal for the editor", selectedDebugAdapter(editor));
            assertTrue(button(editor, "dap.settings.editor.server.edit").isEnabled());
            assertNull("not while the conversion isn't applied", filterSettings.getFilterSettings(equal.getId()));
            editor.applyTo(configuration);
            assertEquals(equal.getId(), configuration.getServerId());
            var copied = filterSettings.getFilterSettings(equal.getId());
            assertNotNull("the sessions of the debug adapter find the filters", copied);
            assertEquals(List.of("uncaught"), copied.getExceptionBreakpointsFilters().stream()
                    .map(ExceptionBreakpointsFilter::getFilter)
                    .toList());

            // Filters which the debug adapter got meanwhile, as from a debug session of another run configuration, stay
            filterSettings.removeSettings(equal.getId());
            var other = createSettings("other.js");
            copyOfServer(other).setCommand(OTHER_COMMAND);
            other.storeInDotIdeaFolder();
            addToRunManager(other);
            editor.resetFrom(configuration(other));
            link(editor, "dap.settings.editor.override.convert").doClick();
            var meanwhile = new UserDefinedDebugAdapterServerSettings.FilterItemSettings();
            filterSettings.setFilterSettings(equal.getId(), meanwhile);
            editor.applyTo(configuration(other));
            assertSame(meanwhile, filterSettings.getFilterSettings(equal.getId()));
        } finally {
            filterSettings.removeSettings(SERVER_ID);
            filterSettings.removeSettings(equal.getId());
        }
    }

    public void testChoosingItsDebugAdapterAgainAfterMovingItsValuesRestoresWhatItChoseForIt() throws Exception {
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        configuration.setCommand(OTHER_COMMAND);
        configuration.setDebugMode(DebugMode.ATTACH);
        boolean attachStartServer = !server.isAttachStartServer();
        configuration.setAttachStartServer(attachStartServer);
        settings.storeInDotIdeaFolder();
        addToRunManager(settings);
        var editor = createEditor();
        editor.resetFrom(configuration);

        // Its values go to another debug adapter, which the drop-down then shows, and the user chooses its own again
        link(editor, "dap.settings.editor.override.convert").doClick();
        assertFalse("the drop-down shows the debug adapter of its values",
                SERVER_NAME.equals(selectedDebugAdapter(editor)));
        chooseDebugAdapter(editor, SERVER_NAME);
        editor.applyTo(configuration);

        assertEquals(SERVER_ID, configuration.getServerId());
        assertEquals(DebugMode.ATTACH, configuration.getDebugMode());
        assertEquals("not the default of the debug adapter", attachStartServer, configuration.isAttachStartServer());
        // The conversion is dropped, with the debug adapter which it created: the values stay the run configuration's
        assertEmpty(debugAdaptersNamed(SERVER_NAME + " (index.js)"));
        assertEquals(OTHER_COMMAND, configuration.getOptions().getOwnCommand());
        assertEquals(EnumSet.allOf(DebugAdapterField.class), configuration.getOwnDebugAdapterFields());
        assertTrue("it is offered again", link(editor, "dap.settings.editor.override.convert").isVisible());
    }

    public void testACommandOfItsOwnWhichTheInstallerOfItsDebugAdapterDoesNotCheckStaysItsOwn() {
        // As the check of the GDB and go-delve templates runs ${server.command}: it ran the command of the debug
        // adapter before each run, which then started the run configuration's own one
        server.setInstallerConfiguration("""
                {"check": {"exec": {"command": "${server.command}"}}, "run": {"exec": {"command": "install"}}}""");
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        configuration.setCommand(OTHER_COMMAND);

        assertEmpty(migrate(settings));

        assertEquals(SERVER_ID, configuration.getServerId());
        assertEquals(EnumSet.of(DebugAdapterField.COMMAND), configuration.getOwnDebugAdapterFields());
        assertEquals(OTHER_COMMAND, configuration.getOptions().getOwnCommand());
        assertFalse("converted", configuration.getOptions().isCopyOfDebugAdapter());

        // With other values of its own, a copy of its debug adapter has them, with the command of the debug adapter
        var other = createSettings("other.js");
        var otherConfiguration = copyOfServer(other);
        otherConfiguration.setCommand(OTHER_COMMAND);
        otherConfiguration.setEnvData(EnvironmentVariablesData.create(Map.of("DEBUG", "1"), true));

        var copy = assertOneCreated(migrate(other), SERVER_NAME + " (other.js)", "other.js");

        assertEquals(copy.getId(), otherConfiguration.getServerId());
        assertEquals(COMMAND, copy.getCommandLine());
        assertEquals(Map.of("DEBUG", "1"), copy.getUserEnvironmentVariables());
        assertEquals(EnumSet.of(DebugAdapterField.COMMAND), otherConfiguration.getOwnDebugAdapterFields());
        assertEquals(OTHER_COMMAND, otherConfiguration.getOptions().getOwnCommand());
    }

    public void testACommandOfItsOwnGoesToTheDebugAdapterWhenOnlyTheStartOfTheInstallerUsesIt() {
        // The start of the installer gets the command which the run starts, the run configuration's own one, as before
        server.setInstallerConfiguration("""
                {"start": {"checkRuntime": {"command": "\\"${server.command.program}\\" --version"}}}""");
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        configuration.setCommand(OTHER_COMMAND);

        var copy = assertOneCreated(migrate(settings), SERVER_NAME + " (index.js)", "index.js");

        assertEquals(OTHER_COMMAND, copy.getCommandLine());
        assertEquals(EnumSet.noneOf(DebugAdapterField.class), configuration.getOwnDebugAdapterFields());
    }

    public void testAnEqualDebugAdapterWithAnInstallerIsNotUsedForARunConfigurationWithoutADebugAdapter() {
        // Without its installer, the equal debug adapter is used: nothing else tells them apart
        var equal = equalDebugAdapter("equal-installer", "Equal with an installer");
        equal.setInstallerConfiguration(null);
        var reusing = withoutDebugAdapter("reusing.js");
        var result = migrateAll(reusing);
        assertEquals(Map.of(equal, List.of("reusing.js")), result.reused());
        // With it, its installer would check and install a debug adapter before each run, which a run without a debug
        // adapter never did
        equal.setInstallerConfiguration(INSTALLER);
        var settings = withoutDebugAdapter("installer.js");

        var created = assertOneCreated(migrate(settings), "installer.js", "installer.js");

        assertEquals(created.getId(), configuration(settings).getServerId());
        assertNull(created.getInstallerConfiguration());
    }

    public void testAnEqualDebugAdapterWhoseInstallerHasItsTasksInAnotherOrderIsNotUsed() {
        // An installer runs the first task of each object: these two don't run the same tasks
        server.setInstallerConfiguration("{\"run\": {\"exec\": {}, \"download\": {}}}");
        equalDebugAdapter("other-order", "Other order")
                .setInstallerConfiguration("{\"run\": {\"download\": {}, \"exec\": {}}}");
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        configuration.setCommand(OTHER_COMMAND);

        var copy = assertOneCreated(migrate(settings), SERVER_NAME + " (index.js)", "index.js");

        assertEquals(copy.getId(), configuration.getServerId());
    }

    // Only once

    public void testARunConfigurationOfThisLsp4ijIsLeftAsItIs() {
        // An own command which equals the one of its debug adapter, on purpose, so that a change of the debug adapter
        // doesn't reach it
        var settings = createNewSettings("index.js");
        var configuration = configuration(settings);
        configuration.setServerId(SERVER_ID);
        configuration.setCommand(COMMAND);

        assertEmpty(migrateAll(settings).reused());

        assertEquals(EnumSet.of(DebugAdapterField.COMMAND), configuration.getOwnDebugAdapterFields());
    }

    public void testARunConfigurationWhichTheMigrationExaminedIsNotExaminedAgain() {
        var settings = createSettings("index.js");
        copyOfServer(settings);
        migrate(settings);
        var configuration = configuration(settings);
        assertFalse(configuration.getOptions().isCopyOfDebugAdapter());
        // Then given an own command which equals the one of its debug adapter, on purpose
        configuration.setCommand(COMMAND);

        migrate(settings);

        assertEquals(EnumSet.of(DebugAdapterField.COMMAND), configuration.getOwnDebugAdapterFields());
    }

    // What the notification tells

    public void testTheNotificationListsTheRunConfigurationsWhichNowUseAnotherDebugAdapter() {
        var notifications = collectNotifications();
        var equal = equalDebugAdapter("equal-notification", "Equal");
        var settings = createSettings("index.js");
        copyOfServer(settings).setCommand(OTHER_COMMAND);

        migrate(settings);

        assertSize(1, notifications);
        assertEquals(DAPBundle.message("dap.migration.notification.content",
                        DAPBundle.message("dap.migration.notification.reused",
                                DAPBundle.message("dap.migration.notification.item", equal.getDisplayName(), "index.js"))),
                notifications.get(0).getContent());
    }

    public void testTheNotificationEscapesTheNames() {
        var notifications = collectNotifications();
        var settings = createSettings("a<b>&c.js");
        copyOfServer(settings).setCommand(OTHER_COMMAND);

        migrate(settings);

        assertSize(1, notifications);
        assertEquals(DAPBundle.message("dap.migration.notification.content",
                        DAPBundle.message("dap.migration.notification.created",
                                DAPBundle.message("dap.migration.notification.item",
                                        SERVER_NAME + " (a&lt;b&gt;&amp;c.js)", "a&lt;b&gt;&amp;c.js"))),
                notifications.get(0).getContent());
    }

    public void testARunConfigurationWhichCanNotBeConvertedKeepsItsValuesAndTheOthersAreConverted() throws Exception {
        var notifications = collectNotifications();
        var failing = new FailingDebugAdapter();
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(failing);
        var failed = createSettings("failed.js");
        var failedConfiguration = configuration(failed);
        failedConfiguration.setServerId(failing.getId());
        failedConfiguration.setCommand(OTHER_COMMAND);
        var converted = createSettings("converted.js");
        copyOfServer(converted).setCommand(OTHER_COMMAND);

        var result = migrateFailing(failing, failed, converted);

        assertEquals(List.of("failed.js"), result.failed());
        assertEquals("it keeps its own values", EnumSet.of(DebugAdapterField.COMMAND),
                failedConfiguration.getOwnDebugAdapterFields());
        assertEquals(failing.getId(), failedConfiguration.getServerId());
        assertTrue("it is still a copy, which the next migration converts",
                failedConfiguration.getOptions().isCopyOfDebugAdapter());
        var copy = assertOneCreated(result.created(), SERVER_NAME + " (converted.js)", "converted.js");
        assertEquals(copy.getId(), configuration(converted).getServerId());
        assertSize(1, notifications);
        var notification = notifications.get(0);
        assertEquals(NotificationType.WARNING, notification.getType());
        assertEquals(DAPBundle.message("dap.migration.notification.title"), notification.getTitle());
        assertEquals(DAPBundle.message("dap.migration.notification.content",
                        DAPBundle.message("dap.migration.notification.created",
                                DAPBundle.message("dap.migration.notification.item", SERVER_NAME + " (converted.js)",
                                        "converted.js"))
                                + DAPBundle.message("dap.migration.notification.failed", "failed.js")),
                notification.getContent());
    }

    public void testANotificationWhichListsOnlyFailuresSaysSoInItsTitle() {
        // None now uses a debug adapter of the settings, which the usual title and text would say
        var notifications = collectNotifications();
        var failing = new FailingDebugAdapter();
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(failing);
        var failed = createSettings("failed.js");
        var failedConfiguration = configuration(failed);
        failedConfiguration.setServerId(failing.getId());
        failedConfiguration.setCommand(OTHER_COMMAND);

        var result = migrateFailing(failing, failed);

        assertEquals(List.of("failed.js"), result.failed());
        assertSize(1, notifications);
        var notification = notifications.get(0);
        assertEquals(DAPBundle.message("dap.migration.notification.title.failed"), notification.getTitle());
        assertEquals(DAPBundle.message("dap.migration.notification.failed", "failed.js"), notification.getContent());
        assertEquals(NotificationType.WARNING, notification.getType());
    }

    // The log

    public void testTheLogOfAConversionHasNeitherTheCommandNorTheUrlNorTheValuesOfEnvironmentVariables() {
        // Which may hold secrets
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);
        configuration.setCommand(OTHER_COMMAND + " --token command-secret");
        configuration.setServerUrl("https://user:url-secret@example.org/debug-adapter");
        configuration.setEnvData(EnvironmentVariablesData.create(Map.of("API_TOKEN", "environment-secret"), true));

        var conversion = DAPRunConfigurationMigration.convert(configuration, "index.js", false);

        assertNotNull(conversion);
        String ownValues = conversion.ownValues();
        for (String value : List.of(OTHER_COMMAND, "command-secret", "url-secret", "example.org",
                "environment-secret")) {
            assertFalse(value + " in " + ownValues, ownValues.contains(value));
        }
        // Which own values it had, and the names of its environment variables
        assertTrue(ownValues, ownValues.contains("a command"));
        assertTrue(ownValues, ownValues.contains("a URL"));
        assertTrue(ownValues, ownValues.contains("API_TOKEN"));
    }

    // The last known name of the debug adapter

    public void testTheMigrationKeepsTheNameOfTheDebugAdapterWhichNamesItIfItIsRemoved() {
        var settings = createSettings("index.js");
        var configuration = copyOfServer(settings);

        migrate(settings);

        assertEquals(SERVER_NAME, configuration.getOptions().getLastKnownServerName());
        assertEquals("not an own name", "", configuration.getOptions().getOwnServerName());
        DebugAdapterManager.getInstance().removeDebugAdapterServer(server);
        assertEquals(SERVER_NAME + " (" + SERVER_ID + ")",
                configuration.getOptions().getMissingDebugAdapterLabel(SERVER_ID));
    }

    // A temporary run configuration

    public void testATemporaryRunConfigurationAddedLaterIsNotMigrated() {
        // The migration of the run configurations of the project, once it is open, is over
        var before = addToRunManager(createSettings("before.js"));
        copyOfServer(before);
        DAPRunConfigurationMigration.getInstance(getProject()).migrateAllLater();
        PlatformTestUtil.waitWithEventsDispatching("the run configurations of the project must be migrated",
                () -> configuration(before).getOwnDebugAdapterFields().isEmpty(), 10);
        var temporary = createSettings("temporary.js");
        temporary.setTemporary(true);
        copyOfServer(temporary).setCommand(OTHER_COMMAND);
        var kept = createSettings("kept.js");
        copyOfServer(kept).setCommand(OTHER_COMMAND);

        addToRunManager(temporary);
        addToRunManager(kept);

        // The one which is migrated was added after the temporary one
        PlatformTestUtil.waitWithEventsDispatching("the run configuration which was added must be migrated",
                () -> configuration(kept).getOwnDebugAdapterFields().isEmpty(), 10);
        assertEquals(EnumSet.allOf(DebugAdapterField.class), configuration(temporary).getOwnDebugAdapterFields());
        assertEquals(SERVER_ID, configuration(temporary).getServerId());
    }

    public void testATemporaryRunConfigurationWhichTheWorkspaceStoredIsNotMigratedOnceTheProjectIsOpen()
            throws Exception {
        // As a plugin creates one for one run, with the command of that run and no debug adapter, which the workspace
        // stored with the run configurations of the project, as an LSP4IJ before 0.31.0 stored it (#2731)
        var temporary = withCommandOfItsOwn("temporary.js", OTHER_COMMAND);
        temporary.setTemporary(true);
        addToRunManager(temporary);
        assertTrue(temporary.isTemporary());
        String before = JDOMUtil.write(store(configuration(temporary)));
        var permanent = addToRunManager(withCommandOfItsOwn("permanent.js", COMMAND));

        DAPRunConfigurationMigration.getInstance(getProject()).migrateAllLater();

        // The one which is migrated, in the same pass
        PlatformTestUtil.waitWithEventsDispatching("the permanent run configuration must be migrated",
                () -> configuration(permanent).getOwnDebugAdapterFields().isEmpty(), 10);
        assertKeptAsACopy(before, configuration(temporary));
        assertFalse(configuration(temporary).getOptions().hasDebugAdapterId());
        assertEquals("only the permanent one gets a debug adapter", List.of("permanent.js"),
                createdDebugAdapters().stream().map(DebugAdapterServerDefinition::getDisplayName)
                        .filter(name -> !name.equals(SERVER_NAME)).toList());
        assertRunsWithItsOwnCommand(configuration(temporary), OTHER_COMMAND);

        // Nor the next time the project opens
        var migration = DAPRunConfigurationMigration.getInstance(getProject());
        migration.reset();
        var next = addToRunManager(withCommandOfItsOwn("next.js", OTHER_COMMAND + " --next"));
        migration.migrateAllLater();

        PlatformTestUtil.waitWithEventsDispatching("the permanent run configuration must be migrated",
                () -> configuration(next).getOwnDebugAdapterFields().isEmpty(), 10);
        assertKeptAsACopy(before, configuration(temporary));
        assertRunsWithItsOwnCommand(configuration(temporary), OTHER_COMMAND);
    }

    public void testATemporaryRunConfigurationWhichTheWorkspaceStoredIsMigratedOnceItIsSaved() throws Exception {
        var runManager = RunManager.getInstance(getProject());
        // As an LSP4IJ before 0.31.0 stored it, and as this one creates it
        var stored = withCommandOfItsOwn("stored.js", OTHER_COMMAND);
        stored.setTemporary(true);
        addToRunManager(stored);
        var created = createNewSettings("created.js");
        configuration(created).setCommand(OTHER_COMMAND + " --created");
        created.setTemporary(true);
        addToRunManager(created);
        String createdBefore = JDOMUtil.write(store(configuration(created)));
        var permanent = addToRunManager(withCommandOfItsOwn("permanent.js", COMMAND));
        var migration = DAPRunConfigurationMigration.getInstance(getProject());
        migration.migrateAllLater();
        PlatformTestUtil.waitWithEventsDispatching("the permanent run configuration must be migrated",
                () -> configuration(permanent).getOwnDebugAdapterFields().isEmpty(), 10);
        String storedBefore = JDOMUtil.write(store(configuration(stored)));

        // Save Configuration
        runManager.makeStable(stored);
        runManager.makeStable(created);

        // Saving it doesn't add it: it runs as it did until the project opens again
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertFalse(stored.isTemporary());
        assertKeptAsACopy(storedBefore, configuration(stored));

        migration.reset();
        migration.migrateAllLater();

        // Converted as any other run configuration which an LSP4IJ before 0.31.0 stored
        PlatformTestUtil.waitWithEventsDispatching("the saved run configuration must be migrated",
                () -> configuration(stored).getOwnDebugAdapterFields().isEmpty(), 10);
        var debugAdapter = DebugAdapterManager.getInstance().getDebugAdapterServerById(
                configuration(stored).getServerId());
        assertInstanceOf(debugAdapter, UserDefinedDebugAdapterServerDefinition.class);
        assertEquals("stored.js", debugAdapter.getDisplayName());
        assertEquals(OTHER_COMMAND, ((UserDefinedDebugAdapterServerDefinition) debugAdapter).getCommandLine());
        // One which this LSP4IJ created, in the same pass, never is
        assertEquals(createdBefore, JDOMUtil.write(store(configuration(created))));
        assertRunsWithItsOwnCommand(configuration(created), OTHER_COMMAND + " --created");
    }

    // A run configuration which is removed before it is migrated

    public void testARunConfigurationRemovedBeforeItIsMigratedIsNotMigrated() {
        // The migration of the run configurations of the project, once it is open, is over
        var before = addToRunManager(createSettings("before.js"));
        copyOfServer(before);
        DAPRunConfigurationMigration.getInstance(getProject()).migrateAllLater();
        PlatformTestUtil.waitWithEventsDispatching("the run configurations of the project must be migrated",
                () -> configuration(before).getOwnDebugAdapterFields().isEmpty(), 10);
        // Added and removed before the migration runs, as an import may do, without a debug adapter, which would get
        // one in the settings
        var removed = createSettings("removed.js");
        configuration(removed).setCommand(OTHER_COMMAND);
        var kept = createSettings("kept.js");
        copyOfServer(kept).setCommand(OTHER_COMMAND);
        var notifications = collectNotifications();

        addToRunManager(removed);
        RunManager.getInstance(getProject()).removeConfiguration(removed);
        addToRunManager(kept);

        // The one which is migrated was added after the removed one
        PlatformTestUtil.waitWithEventsDispatching("the run configuration which was added must be migrated",
                () -> configuration(kept).getOwnDebugAdapterFields().isEmpty(), 10);
        assertEquals(EnumSet.of(DebugAdapterField.COMMAND), configuration(removed).getOwnDebugAdapterFields());
        assertFalse(configuration(removed).getOptions().hasDebugAdapterId());
        assertEquals("only the copy of the one which was kept", List.of(SERVER_NAME + " (kept.js)"),
                createdDebugAdapters().stream().map(DebugAdapterServerDefinition::getDisplayName)
                        .filter(name -> !name.equals(SERVER_NAME)).toList());
        assertSize(1, notifications);
        assertFalse(notifications.get(0).getContent(), notifications.get(0).getContent().contains("removed.js"));
    }

    // Helpers

    /**
     * Migrates the given run configurations, and returns the debug adapters which the migration created.
     */
    private @NotNull Map<UserDefinedDebugAdapterServerDefinition, List<String>> migrate(
            @NotNull RunnerAndConfigurationSettings... settings) {
        return migrateAll(settings).created();
    }

    private @NotNull DAPRunConfigurationMigration.Result migrateAll(@NotNull RunnerAndConfigurationSettings... settings) {
        return DAPRunConfigurationMigration.getInstance(getProject()).migrate(List.of(settings));
    }

    /**
     * Migrates the given run configurations while the given debug adapter fails, so that the conversion of those which
     * refer to it fails.
     */
    private @NotNull DAPRunConfigurationMigration.Result migrateFailing(
            @NotNull FailingDebugAdapter failing,
            @NotNull RunnerAndConfigurationSettings... settings) {
        List<DAPRunConfigurationMigration.Result> results = new ArrayList<>();
        failing.failing = true;
        try {
            // The error which the migration logs, which would fail the test where its log is the one of the IDE
            LoggedErrorProcessor.executeWith(new LoggedErrorProcessor() {
                @Override
                public @NotNull Set<Action> processError(@NotNull String category, @NotNull String message,
                                                         String @NotNull [] details, @Nullable Throwable t) {
                    return EnumSet.noneOf(Action.class);
                }
            }, () -> results.add(migrateAll(settings)));
        } finally {
            failing.failing = false;
        }
        return results.get(0);
    }

    private static void assertEmpty(@NotNull Map<UserDefinedDebugAdapterServerDefinition, List<String>> created) {
        assertTrue("no debug adapter is created: " + created.keySet(), created.isEmpty());
    }

    private static void assertSize(int size, @NotNull Map<UserDefinedDebugAdapterServerDefinition, List<String>> created) {
        assertSize(size, created.keySet());
    }

    private @NotNull UserDefinedDebugAdapterServerDefinition assertOneCreated(
            @NotNull Map<UserDefinedDebugAdapterServerDefinition, List<String>> created,
            @NotNull String name,
            @NotNull String... runConfigurations) {
        assertSize(1, created.keySet());
        var debugAdapter = created.keySet().iterator().next();
        assertEquals(name, debugAdapter.getDisplayName());
        assertEquals(List.of(runConfigurations), created.get(debugAdapter));
        assertSame("it is in the settings", debugAdapter,
                DebugAdapterManager.getInstance().getDebugAdapterServerById(debugAdapter.getId()));
        return debugAdapter;
    }

    private @NotNull List<DebugAdapterServerDefinition> createdDebugAdapters() {
        return DebugAdapterManager.getInstance().getDebugAdapterServers().stream()
                .filter(debugAdapter -> !debugAdaptersBefore.contains(debugAdapter.getId()))
                .toList();
    }

    /**
     * Returns the debug adapters of the given name which the settings have.
     */
    private @NotNull List<DebugAdapterServerDefinition> debugAdaptersNamed(@NotNull String name) {
        return createdDebugAdapters().stream()
                .filter(debugAdapter -> name.equals(debugAdapter.getDisplayName()))
                .toList();
    }

    /**
     * Creates a run configuration as an LSP4IJ before 0.31.0 stored it, which the migration examines.
     */
    private @NotNull RunnerAndConfigurationSettings createSettings(@NotNull String name) {
        var settings = createNewSettings(name);
        configuration(settings).getOptions().setCopyOfDebugAdapter();
        return settings;
    }

    /**
     * Creates a run configuration as this LSP4IJ does, which the migration leaves as it is.
     */
    private @NotNull RunnerAndConfigurationSettings createNewSettings(@NotNull String name) {
        var factory = DAPConfigurationType.getInstance().getConfigurationFactories()[0];
        return RunManager.getInstance(getProject()).createConfiguration(name, factory);
    }

    private @NotNull RunnerAndConfigurationSettings addToRunManager(@NotNull RunnerAndConfigurationSettings settings) {
        RunManager.getInstance(getProject()).addConfiguration(settings);
        added.add(settings);
        return settings;
    }

    private static @NotNull DAPRunConfiguration configuration(@NotNull RunnerAndConfigurationSettings settings) {
        return (DAPRunConfiguration) settings.getConfiguration();
    }

    /**
     * Gives the run configuration a copy of the debug adapter of the test, as an LSP4IJ before 0.31.0 stored it.
     */
    private static @NotNull DAPRunConfiguration copyOfServer(@NotNull RunnerAndConfigurationSettings settings) {
        return copyOf(configuration(settings));
    }

    /**
     * Asserts that the run configuration, whose copy equals its debug adapter in what the run uses, refers to it
     * without its own values, and that no debug adapter was created.
     */
    private void assertTheCopyIsDropped(@NotNull DAPRunConfiguration configuration) {
        assertEquals(SERVER_ID, configuration.getServerId());
        assertEquals(EnumSet.noneOf(DebugAdapterField.class), configuration.getOwnDebugAdapterFields());
        assertEquals(SERVER_ID + " is the only debug adapter of the test", 1, createdDebugAdapters().size());
    }

    /**
     * Migrates the given run configuration, a copy of 0.30 whose user-defined debug adapter was removed, which has a
     * command of its own, and for which the debug adapter of the test stands in when it runs (#2587). Asserts that the
     * migration makes a debug adapter from its own values, as for a removed debug adapter, and not a copy of the one
     * which stands in for it, with its installer and debug configurations, nor refers to that one.
     */
    private @NotNull UserDefinedDebugAdapterServerDefinition assertMadeFromItsValues(
            @NotNull RunnerAndConfigurationSettings settings,
            @NotNull String name) {
        var configuration = configuration(settings);
        assertSame("the debug adapter of the test stands in for the removed one when it runs", server,
                configuration.getOptions().getDebugAdapterServer());

        var result = migrateAll(settings);

        var debugAdapter = assertOneCreated(result.created(), name, settings.getName());
        assertEmpty("no existing debug adapter is used instead", result.reused().keySet());
        assertEquals(debugAdapter.getId(), configuration.getServerId());
        assertEquals(OTHER_COMMAND, debugAdapter.getCommandLine());
        assertNull("no installer, neither its own nor the one of the debug adapter which stands in for it",
                debugAdapter.getInstallerConfiguration());
        assertNull("no debug configurations of the debug adapter which stands in for it",
                debugAdapter.getLaunchConfigurations());
        assertEquals(COMMAND, server.getCommandLine());
        return debugAdapter;
    }

    /**
     * Adds to the settings a debug adapter with the values of a copy of the debug adapter of the test with
     * {@link #OTHER_COMMAND}, and its debug configurations, attach and installer.
     */
    private static @NotNull UserDefinedDebugAdapterServerDefinition equalDebugAdapter(@NotNull String id,
                                                                                      @NotNull String name) {
        var debugAdapter = new UserDefinedDebugAdapterServerDefinition(id, name, OTHER_COMMAND,
                new ArrayList<>(List.of(languageMapping())),
                new ArrayList<>(List.of(fileTypeMapping(), patternMapping())));
        debugAdapter.setUserEnvironmentVariables(Map.of("NODE_OPTIONS", "--max-old-space-size=4096"));
        debugAdapter.setDebugServerReadyPattern(READY_PATTERN);
        debugAdapter.setLaunchConfigurations(List.of(
                new LaunchConfiguration("launch_js", "Launch JavaScript file", LAUNCH, DebugMode.LAUNCH),
                new LaunchConfiguration("attach_js", "Attach to Node.js", ATTACH, DebugMode.ATTACH)));
        debugAdapter.setAttachAddress("localhost");
        debugAdapter.setAttachPort("$port");
        debugAdapter.setInstallerConfiguration(INSTALLER);
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(debugAdapter);
        return debugAdapter;
    }

    /**
     * Creates a run configuration without a debug adapter, as an older LSP4IJ stored it, whose values are those of
     * {@link #equalDebugAdapter}, with DAP parameters and an address and a port of an attach of its own, which keep its
     * debug session whatever the debug adapter which it then uses.
     */
    private @NotNull RunnerAndConfigurationSettings withoutDebugAdapter(@NotNull String name) {
        var settings = createSettings(name);
        var configuration = configuration(settings);
        configuration.setCommand(OTHER_COMMAND);
        configuration.setEnvData(EnvironmentVariablesData.create(Map.of("NODE_OPTIONS", "--max-old-space-size=4096"),
                true));
        configuration.setDebugServerWaitStrategy(DebugServerWaitStrategy.TRACE);
        configuration.setDebugServerReadyPattern(READY_PATTERN);
        configuration.setServerMappings(List.of(languageMapping(), fileTypeMapping(), patternMapping()));
        configuration.setLaunchConfiguration(LAUNCH);
        configuration.setAttachConfiguration(ATTACH);
        configuration.setAttachAddress("localhost");
        configuration.setAttachPort("9229");
        return settings;
    }

    /**
     * Creates a run configuration without a debug adapter, with a command of its own, as an LSP4IJ before 0.31.0 stored
     * one which a plugin created for one run: its mappings, for its breakpoints, and DAP parameters of its own.
     */
    private @NotNull RunnerAndConfigurationSettings withCommandOfItsOwn(@NotNull String name, @NotNull String command) {
        var settings = createSettings(name);
        var configuration = configuration(settings);
        configuration.setServerId(null);
        configuration.setCommand(command);
        configuration.setServerMappings(List.of(patternMapping()));
        configuration.setDebugMode(DebugMode.LAUNCH);
        // Without ${file}, which the run would need a file for
        configuration.setLaunchConfiguration("""
                {"type": "test", "request": "launch"}""");
        return settings;
    }

    /**
     * Asserts that the run configuration runs without a debug adapter, with its own command.
     */
    private void assertRunsWithItsOwnCommand(@NotNull DAPRunConfiguration configuration, @NotNull String command)
            throws Exception {
        configuration.checkConfiguration();
        var environment = ExecutionEnvironmentBuilder.create(getProject(),
                DefaultDebugExecutor.getDebugExecutorInstance(), configuration).build();
        var state = (DAPCommandLineState) environment.getState();
        assertNotNull(state);
        assertInstanceOf(state.getServerDescriptor(), DefaultDebugAdapterDescriptor.class);
        assertNull("no debug adapter", state.getServerDescriptor().getServerDefinition());
        assertEquals(command, state.getStartCommand());
    }

    private static @NotNull DAPRunConfiguration copyOf(@NotNull DAPRunConfiguration configuration) {
        configuration.setServerId(SERVER_ID);
        configuration.setFile(FILE);
        configuration.setLaunchConfigurationId("launch_js");
        configuration.setAttachConfigurationId("attach_js");
        configuration.setCommand(COMMAND);
        configuration.setEnvData(EnvironmentVariablesData.create(Map.of("NODE_OPTIONS", "--max-old-space-size=4096"),
                true));
        configuration.setDebugServerWaitStrategy(DebugServerWaitStrategy.TRACE);
        configuration.setDebugServerReadyPattern(READY_PATTERN);
        configuration.setServerMappings(List.of(languageMapping(), fileTypeMapping(), patternMapping()));
        configuration.setServerName(SERVER_NAME);
        configuration.setServerUrl(URL);
        configuration.getOptions().setOwnInstallerConfiguration(INSTALLER);
        assertEquals(EnumSet.allOf(DebugAdapterField.class), configuration.getOwnDebugAdapterFields());
        return configuration;
    }

    // A language, a file type and patterns of the test IDE, so that they are in effect
    private static @NotNull ServerMappingSettings languageMapping() {
        return ServerMappingSettings.createLanguageMappingSettings("TEXT", null);
    }

    private static @NotNull ServerMappingSettings fileTypeMapping() {
        return ServerMappingSettings.createFileTypeMappingSettings("PLAIN_TEXT", "plaintext");
    }

    private static @NotNull ServerMappingSettings patternMapping() {
        return ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.js", "*.mjs"), null);
    }

    /**
     * Loads a run configuration which LSP4IJ 0.30.3 stored, with its copy of its debug adapter.
     */
    private @NotNull RunnerAndConfigurationSettings load() throws Exception {
        var settings = createSettings("index.js");
        try (InputStream stream = DAPRunConfigurationMigrationTest.class.getResourceAsStream(FIXTURE)) {
            assertNotNull("The fixture " + FIXTURE + " is on the class path", stream);
            configuration(settings).readExternal(JDOMUtil.load(stream));
        }
        // The copy of the fixture, with the mappings of its debug adapter, which are those of the test
        server.setLanguageMappings(new ArrayList<>(List.of(
                ServerMappingSettings.createLanguageMappingSettings("JavaScript", null))));
        server.setFileTypeMappings(new ArrayList<>(List.of(
                ServerMappingSettings.createFileTypeMappingSettings("JavaScript", "javascript"),
                patternMapping())));
        return settings;
    }

    /**
     * Returns the run configuration of the given name as RunManager stores it in the workspace.
     */
    private @NotNull Element storedByRunManager(@NotNull String name) {
        Element state = RunManagerImpl.getInstanceImpl(getProject()).getState();
        return find(state, name);
    }

    private static @NotNull Element find(@NotNull Element element, @NotNull String name) {
        if ("configuration".equals(element.getName()) && name.equals(element.getAttributeValue("name"))
                && DAPConfigurationType.ID.equals(element.getAttributeValue("type"))) {
            return element;
        }
        for (var child : element.getChildren()) {
            try {
                return find(child, name);
            } catch (AssertionError e) {
                // Not in this child
            }
        }
        throw new AssertionError("No run configuration " + name + " in " + JDOMUtil.write(element));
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

    /**
     * Asserts that the migration left the run configuration as it was stored before: a copy, which runs as before.
     */
    private static void assertKeptAsACopy(@NotNull String before, @NotNull DAPRunConfiguration configuration) {
        assertTrue("it is still a copy", configuration.getOptions().isCopyOfDebugAdapter());
        assertEquals(before, JDOMUtil.write(store(configuration)));
    }

    private static @NotNull Set<String> optionNames(@NotNull Element stored) {
        return stored.getChildren("option").stream()
                .map(option -> option.getAttributeValue("name"))
                .collect(Collectors.toSet());
    }

    /**
     * Collects the notifications of the migration: the usual one, and one which lists only failures.
     */
    private @NotNull List<Notification> collectNotifications() {
        List<Notification> notifications = new ArrayList<>();
        var titles = Set.of(DAPBundle.message("dap.migration.notification.title"),
                DAPBundle.message("dap.migration.notification.title.failed"));
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC,
                new Notifications() {
                    @Override
                    public void notify(@NotNull Notification notification) {
                        if (LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID.equals(notification.getGroupId())
                                && titles.contains(notification.getTitle())) {
                            notifications.add(notification);
                        }
                    }
                });
        return notifications;
    }

    private @NotNull DAPFragmentedEditorFixture createEditor() {
        var editor = new DAPFragmentedEditorFixture(getProject(), getTestRootDisposable());
        return editor;
    }

    private static @NotNull HyperlinkLabel link(@NotNull DAPFragmentedEditorFixture editor, @NotNull String key) {
        String text = DAPBundle.message(key);
        return UIUtil.findComponentsOfType(editor.getComponent(), HyperlinkLabel.class).stream()
                .filter(link -> text.equals(link.getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No link " + text));
    }

    /**
     * Returns the text of the hint which names the own values, without its markup: the hint is the parent of the
     * panel of its links.
     */
    private static @NotNull String hintText(@NotNull DAPFragmentedEditorFixture editor) {
        var hint = (JComponent) link(editor, "dap.settings.editor.override.use").getParent().getParent();
        assertTrue("the hint is shown", isShown(editor, hint));
        return UIUtil.findComponentsOfType(hint, JEditorPane.class).stream()
                .map(DAPRunConfigurationMigrationTest::textOf)
                .collect(Collectors.joining());
    }

    private static boolean isShown(@NotNull DAPFragmentedEditorFixture editor, @NotNull JComponent component) {
        for (Component current = component; current != null && current != editor.getComponent();
             current = current.getParent()) {
            if (!current.isVisible()) {
                return false;
            }
        }
        return true;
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
        return text.replaceAll("<[^>]+>", "").replaceAll("\\s+", " ").trim();
    }

    private static @NotNull JButton button(@NotNull DAPFragmentedEditorFixture editor, @NotNull String key) {
        String text = DAPBundle.message(key);
        return UIUtil.findComponentsOfType(editor.getComponent(), JButton.class).stream()
                .filter(button -> text.equals(button.getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No button " + text));
    }

    private static @NotNull String selectedDebugAdapter(@NotNull DAPFragmentedEditorFixture editor) {
        var combo = debugAdapterCombo(editor);
        return render(combo, combo.getSelectedItem());
    }

    /**
     * Returns the entries of the drop-down of the debug adapters, as it shows them.
     */
    private static @NotNull List<String> debugAdapterEntries(@NotNull DAPFragmentedEditorFixture editor) {
        var combo = debugAdapterCombo(editor);
        return IntStream.range(0, combo.getItemCount())
                .mapToObj(index -> render(combo, combo.getItemAt(index)))
                .toList();
    }

    /**
     * Switches the editor to the given debug mode with its radio button, as the user does.
     */
    private static void switchDebugMode(@NotNull DAPFragmentedEditorFixture editor, @NotNull DebugMode debugMode) {
        String text = DAPBundle.message(debugMode == DebugMode.ATTACH
                ? "dap.settings.editor.configuration.debug.mode.attach"
                : "dap.settings.editor.configuration.debug.mode.launch");
        UIUtil.findComponentsOfType(editor.getComponent(), JRadioButton.class).stream()
                .filter(button -> text.equals(button.getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No radio button " + text))
                .doClick();
    }

    /**
     * Chooses the debug adapter of the given name in the drop-down of the editor, as the user does.
     */
    private static void chooseDebugAdapter(@NotNull DAPFragmentedEditorFixture editor, @NotNull String name) {
        var combo = debugAdapterCombo(editor);
        var entry = IntStream.range(0, combo.getItemCount())
                .mapToObj(combo::getItemAt)
                .filter(candidate -> name.equals(render(combo, candidate)))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No debug adapter " + name));
        combo.setSelectedItem(entry);
    }

    @SuppressWarnings("unchecked")
    private static @NotNull JComboBox<Object> debugAdapterCombo(@NotNull DAPFragmentedEditorFixture editor) {
        String label = DAPBundle.message("dap.settings.editor.server.field");
        return UIUtil.findComponentsOfType(editor.getComponent(), JLabel.class).stream()
                .filter(candidate -> label.equals(candidate.getText()))
                .map(candidate -> (JComboBox<Object>) candidate.getLabelFor())
                .findFirst()
                .orElseThrow(() -> new AssertionError("No field labeled " + label));
    }

    @SuppressWarnings("unchecked")
    private static @NotNull String render(@NotNull JComboBox<Object> combo, @Nullable Object entry) {
        var renderer = (ListCellRenderer<Object>) combo.getRenderer();
        var rendered = renderer.getListCellRendererComponent(new JBList<>(), entry, 0, false, false);
        return DAPRunConfigurationPanelTest.renderedText(rendered);
    }

    /**
     * A user-defined debug adapter whose installer can't be read once it fails, so that the copy which a conversion makes
     * of it fails, and only that conversion.
     */
    private static final class FailingDebugAdapter extends UserDefinedDebugAdapterServerDefinition {

        private volatile boolean failing;

        FailingDebugAdapter() {
            super("6d9a4b52-0c1e-4c4e-9b0f-2556aa000001", "Failing", "node failing.js", List.of(), List.of());
        }

        @Override
        public String getInstallerConfiguration() {
            if (failing) {
                throw new IllegalStateException("A debug adapter which fails, for the test");
            }
            return super.getInstallerConfiguration();
        }
    }

    /**
     * A debug adapter of a plugin, which its extension point brings.
     */
    private static final class PluginDebugAdapter extends DebugAdapterServerDefinition {

        PluginDebugAdapter() {
            super("com.example.plugin.migrationTest", "Plugin debug adapter");
        }

        @Override
        protected @NotNull DebugAdapterDescriptorFactory createFactory() {
            return new DebugAdapterDescriptorFactory() {
            };
        }

        @Override
        protected @Nullable List<ServerMapping> getServerMappings() {
            return List.of();
        }
    }

    /**
     * A run configuration of a plugin, a subclass of the one of LSP4IJ.
     */
    private static final class PluginRunConfiguration extends DAPRunConfiguration {

        PluginRunConfiguration(@NotNull Project project, @NotNull ConfigurationFactory factory) {
            super(project, factory, "Plugin run configuration");
        }
    }

    /**
     * A run configuration type of a plugin, whose run configurations are of the class of LSP4IJ.
     */
    private static final class PluginConfigurationType extends ConfigurationTypeBase {

        PluginConfigurationType() {
            super("DAPRunConfigurationMigrationTestPluginType", "Plugin", null,
                    NotNullLazyValue.createValue(() -> AllIcons.Debugger.Console));
            addFactory(new ConfigurationFactory(this) {

                @Override
                public @NotNull String getId() {
                    return "DAPRunConfigurationMigrationTestPluginType";
                }

                @Override
                public @NotNull RunConfiguration createTemplateConfiguration(@NotNull Project project) {
                    return new DAPRunConfiguration(project, this, "Plugin type run configuration");
                }

                @Override
                public @Nullable Class<? extends BaseState> getOptionsClass() {
                    return DAPRunConfigurationOptions.class;
                }
            });
        }
    }
}
