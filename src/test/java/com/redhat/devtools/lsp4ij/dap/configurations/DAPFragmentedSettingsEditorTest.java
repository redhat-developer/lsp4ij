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

import com.intellij.execution.ExecutionBundle;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.configurations.RunConfigurationSingletonPolicy;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.options.OptionsBundle;
import com.intellij.openapi.options.SettingsEditor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.TextFieldWithBrowseButton;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.EditorTextField;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPFragmentedEditorFixture.Option;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationPanel.Part;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.server.definition.ServerMapping;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import org.jdom.Element;
import org.jetbrains.annotations.NotNull;

import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.text.JTextComponent;
import java.awt.Component;
import java.util.List;
import java.util.function.Consumer;

/**
 * The editor of a DAP run configuration is the platform's fragmented editor (#2557): a short form, which a new run
 * configuration shows alone, and, under Modify options, the working directory, the file, the run configuration's own
 * DAP parameters and the trace, which show while they have a value, Allow multiple instances, when the factory lets
 * the user choose it, and the platform's options of Before launch. It stores a run configuration as
 * {@link DAPSettingsEditor} stores it, which the factory of a plugin's debug adapter may still give.
 */
public class DAPFragmentedSettingsEditorTest extends BasePlatformTestCase {

    private static final String SERVER_ID = "dap-fragmented-settings-editor-test";
    private static final String PLUGIN_SERVER_ID = "dap-fragmented-settings-editor-test-plugin";

    private static final String LAUNCH = """
            {
              "request": "launch",
              "program": "${file}",
              "cwd": "${workspaceFolder}"
            }""";
    private static final String ATTACH = """
            {
              "request": "attach",
              "host": "127.0.0.1",
              "port": 5678
            }""";
    private static final String OWN = """
            {
              "request": "launch",
              "program": "${file}",
              "args": ["--verbose"]
            }""";

    // Absolute on Linux and macOS, and kept as they are on Windows, where a path which starts with a separator names a
    // directory from the root of the current drive
    private static final String WORKING_DIRECTORY = "/project";
    private static final String FILE = "/project/src/main.py";

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        var server = new UserDefinedDebugAdapterServerDefinition(SERVER_ID, "Fragmented editor test", "debug-adapter",
                List.of(), List.of());
        server.setLaunchConfigurations(List.of(
                new LaunchConfiguration("launch", "Launch", LAUNCH, DebugMode.LAUNCH),
                new LaunchConfiguration("attach", "Attach", ATTACH, DebugMode.ATTACH)));
        server.setAttachAddress("$host");
        server.setAttachPort("$port");
        addToTheSettings(server);
    }

    // The editor of a run configuration

    public void testARunConfigurationHasTheFragmentedEditor() {
        var configuration = DAPFragmentedEditorFixture.newConfiguration(getProject());
        assertEditorIs(DAPFragmentedSettingsEditor.class, configuration);

        // Whose debug adapter's factory doesn't give an editor of its own
        configuration.setServerId(SERVER_ID);
        assertEditorIs(DAPFragmentedSettingsEditor.class, configuration);
    }

    public void testAFactoryWhichGivesAnEditorOfItsOwnKeepsIt() {
        addToTheSettings(pluginDebugAdapter(new OwnEditorFactory()));
        var configuration = DAPFragmentedEditorFixture.newConfiguration(getProject());
        configuration.setServerId(PLUGIN_SERVER_ID);

        assertEditorIs(DAPSettingsEditor.class, configuration);
    }

    public void testAnEditorOfItsOwnIsFoundInTheClassWhichDeclaresIt() {
        assertFalse(DAPRunConfiguration.hasEditorOfItsOwn(new DebugAdapterDescriptorFactory() {
        }));
        assertTrue(DAPRunConfiguration.hasEditorOfItsOwn(new OwnEditorFactory()));
        // Inherited from a factory of the plugin
        assertTrue(DAPRunConfiguration.hasEditorOfItsOwn(new OwnEditorFactory() {
        }));
    }

    // The short form and the options

    public void testANewRunConfigurationShowsTheShortFormOnly() {
        var editor = new DAPFragmentedEditorFixture(getProject(), getTestRootDisposable());
        var configuration = DAPFragmentedEditorFixture.newConfiguration(getProject());
        configuration.setServerId(SERVER_ID);
        configuration.setDebugConfigurationId("launch");

        editor.resetFrom(configuration);

        assertShown(editor, "dap.settings.editor.server.field", "dap.settings.editor.configuration.debug.mode",
                "dap.settings.editor.configuration.debugConfiguration.field");
        assertHidden(editor, "dap.settings.editor.configuration.cwd.field",
                "dap.settings.editor.configuration.file.field",
                "dap.settings.editor.configuration.parameters.field", "dap.settings.editor.server.serverTrace.field");
        for (String option : List.of(workingDirectory(), file(), parameters(), trace())) {
            assertFalse(option + " isn't shown", isSelected(editor, option));
        }
    }

    public void testTheOptionsWhichHaveAValueAreShown() {
        var editor = new DAPFragmentedEditorFixture(getProject(), getTestRootDisposable());

        editor.resetFrom(withAllOptions());

        assertShown(editor, "dap.settings.editor.configuration.cwd.field",
                "dap.settings.editor.configuration.file.field",
                "dap.settings.editor.configuration.parameters.field", "dap.settings.editor.server.serverTrace.field");
        for (String option : List.of(workingDirectory(), file(), parameters(), trace())) {
            assertTrue(option + " is shown", isSelected(editor, option));
        }
    }

    public void testRemovingAnOptionClearsItsValue() throws Exception {
        var editor = new DAPFragmentedEditorFixture(getProject(), getTestRootDisposable());
        var configuration = withAllOptions();
        editor.resetFrom(configuration);

        for (String option : List.of(workingDirectory(), file(), parameters(), trace())) {
            editor.toggle(option);
        }
        editor.applyTo(configuration);

        assertTrue(StringUtils.isBlank(configuration.getWorkingDirectory()));
        assertTrue(StringUtils.isBlank(configuration.getFile()));
        assertEquals("the debug configuration's", LAUNCH, configuration.getDapParameters());
        assertEquals(ServerTrace.off, configuration.getServerTrace());
        // As emptying their fields in DAPSettingsEditor stores them: the working directory and the file empty, the own
        // DAP parameters and the trace not at all
        assertDoesntContain(optionNames(configuration), "launchConfiguration", "serverTrace");
        // Shown again with the run configuration, they would be empty
        editor.resetFrom(configuration);
        assertHidden(editor, "dap.settings.editor.configuration.cwd.field",
                "dap.settings.editor.configuration.file.field",
                "dap.settings.editor.configuration.parameters.field", "dap.settings.editor.server.serverTrace.field");
    }

    public void testAnAddedOptionIsStoredOnceItHasAValue() throws Exception {
        var editor = new DAPFragmentedEditorFixture(getProject(), getTestRootDisposable());
        var configuration = DAPFragmentedEditorFixture.newConfiguration(getProject());
        configuration.setServerId(SERVER_ID);
        configuration.setDebugConfigurationId("launch");
        editor.resetFrom(configuration);

        editor.toggle(file());
        assertShown(editor, "dap.settings.editor.configuration.file.field");
        var field = (TextFieldWithBrowseButton) labeled(editor,
                "dap.settings.editor.configuration.file.field");
        field.setText(FILE);
        editor.applyTo(configuration);

        assertEquals(FILE, configuration.getFile());
        editor.resetFrom(configuration);
        assertTrue("it is shown, as it has a value", isSelected(editor, file()));
    }

    public void testAnAddedOptionFocusesTheFieldWhichTheUserEdits() {
        var editor = new DAPFragmentedEditorFixture(getProject(), getTestRootDisposable());
        editor.resetFrom(withAllOptions());
        var panel = editor.getPanel();

        // Rather than the panel around it, which Modify options doesn't move the focus to
        assertInstanceOf(panel.getField(Part.WORKING_DIRECTORY), JTextComponent.class);
        assertInstanceOf(panel.getField(Part.FILE), JTextComponent.class);
        assertInstanceOf(panel.getField(Part.PARAMETERS), EditorTextField.class);
        assertInstanceOf(panel.getField(Part.TRACE), JComboBox.class);
    }

    public void testTheCommandStaysHiddenInAnAttachWhichDoesntStartTheDebugAdapter() throws Exception {
        var editor = new DAPFragmentedEditorFixture(getProject(), getTestRootDisposable());
        var configuration = DAPFragmentedEditorFixture.newConfiguration(getProject());
        configuration.setServerId(SERVER_ID);
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.setDebugConfigurationId("attach");
        configuration.setAttachStartServer(false);
        editor.resetFrom(configuration);
        var command = editor.getPanel().getPart(Part.COMMAND);
        assertFalse(command.isVisible());

        // As the dialog applies the editor to see whether the run configuration is modified, after which the fragmented
        // editor of IntelliJ 2026.3 shows the form of each selected fragment
        editor.applyTo(configuration);
        command.setVisible(true);
        assertFalse("an empty row, with the gap of its fragment", command.isVisible());

        // Shown once the run starts the debug adapter
        configuration.setAttachStartServer(true);
        editor.resetFrom(configuration);
        assertTrue(command.isVisible());
        configuration.setAttachStartServer(false);
        editor.resetFrom(configuration);
        assertFalse(command.isVisible());
    }

    public void testTheTextsWhichNameAnOptionalFieldSayWhereItIs() {
        String modifyOptions = UIUtil.removeMnemonic(OptionsBundle.message("settings.editor.modify.options"));
        String parametersOption = "the " + parameters() + " option of " + modifyOptions;
        String editParameters = DAPBundle.message("dap.settings.editor.configuration.parameters.edit");
        // A new run configuration doesn't show the DAP parameters, nor Edit DAP parameters below them
        for (String key : List.of("dap.settings.editor.configuration.debugConfiguration.tooltip",
                "dap.settings.editor.configuration.launch.none",
                "dap.settings.editor.configuration.launch.none.runConfiguration",
                "dap.settings.editor.configuration.attach.none",
                "dap.settings.editor.configuration.attach.none.runConfiguration",
                "dap.settings.editor.configuration.none.noDebugAdapter",
                "dap.settings.editor.configuration.launch.notFound",
                "dap.settings.editor.configuration.attach.notFound")) {
            String text = DAPBundle.message(key, "x");
            assertTrue(key, text.contains(editParameters));
            assertTrue(key, text.contains(parametersOption));
        }
        // Nor the file
        assertTrue(DAPBundle.message("dap.launch.file.unresolved", "${file}")
                .contains("the " + file() + " option of " + modifyOptions));
    }

    public void testModifyOptionsHasThePlatformsOptions() {
        var editor = new DAPFragmentedEditorFixture(getProject(), getTestRootDisposable());
        editor.resetFrom(DAPFragmentedEditorFixture.newConfiguration(getProject()));

        String operatingSystem = ExecutionBundle.message("group.operating.system");
        String debug = DAPBundle.message("dap.settings.editor.fragment.group.debug");
        String beforeLaunch = ExecutionBundle.message("run.configuration.before.run.group");
        assertEquals(List.of(
                new Option(operatingSystem, allowMultipleInstances(), false),
                new Option(operatingSystem, workingDirectory(), false),
                new Option(debug, file(), false),
                new Option(debug, parameters(), false),
                new Option(debug, trace(), false),
                // Which a new run configuration has, as the dialog shows it below an editor which isn't fragmented
                new Option(beforeLaunch, ExecutionBundle.message("run.configuration.before.run.open.tool.window"),
                        true),
                new Option(beforeLaunch, ExecutionBundle.message("run.configuration.before.run.focus.tool.window"),
                        false),
                new Option(beforeLaunch, ExecutionBundle.message("run.configuration.before.run.edit.settings"),
                        false),
                new Option(beforeLaunch, ExecutionBundle.message("run.configuration.before.run.task"), false)),
                editor.modifyOptions());
    }

    public void testAllowMultipleInstancesIsStored() throws Exception {
        var editor = new DAPFragmentedEditorFixture(getProject(), getTestRootDisposable());
        var configuration = DAPFragmentedEditorFixture.newConfiguration(getProject());
        editor.resetFrom(configuration);

        editor.toggle(allowMultipleInstances());
        editor.applyTo(configuration);

        assertTrue(configuration.isAllowRunningInParallel());
    }

    public void testAllowMultipleInstancesIsAnOptionOnlyWhenTheFactoryLetsTheUserChooseIt() {
        var factory = new DAPConfigurationFactory(DAPConfigurationType.getInstance()) {

            @Override
            public @NotNull RunConfigurationSingletonPolicy getSingletonPolicy() {
                return RunConfigurationSingletonPolicy.SINGLE_INSTANCE_ONLY;
            }
        };
        var configuration = (DAPRunConfiguration) factory.createTemplateConfiguration(getProject());
        var editor = new DAPFragmentedEditorFixture(configuration, getTestRootDisposable());
        editor.resetFrom(configuration);

        // As the dialog showed its check box above an editor which isn't fragmented
        assertDoesntContain(editor.modifyOptions().stream().map(Option::name).toList(), allowMultipleInstances());
        // The working directory is in a group of the operating system all the same
        assertContainsElements(editor.modifyOptions(), new Option(
                DAPBundle.message("dap.settings.editor.fragment.group.operatingSystem"), workingDirectory(), false));
    }

    // Stored as DAPSettingsEditor stores it

    public void testALaunchIsStoredAsDAPSettingsEditorStoresIt() throws Exception {
        assertStoredAsDAPSettingsEditorStoresIt(configuration -> {
            configuration.setServerId(SERVER_ID);
            configuration.setDebugConfigurationId("launch");
            configuration.setWorkingDirectory(WORKING_DIRECTORY);
            configuration.setFile(FILE);
            configuration.setServerTrace(ServerTrace.messages);
        });
    }

    public void testAnAttachIsStoredAsDAPSettingsEditorStoresIt() throws Exception {
        assertStoredAsDAPSettingsEditorStoresIt(configuration -> {
            configuration.setServerId(SERVER_ID);
            configuration.setDebugMode(DebugMode.ATTACH);
            configuration.setDebugConfigurationId("attach");
            configuration.setAttachAddress("localhost");
            configuration.setAttachPort("5678");
        });
    }

    public void testOwnDapParametersAreStoredAsDAPSettingsEditorStoresThem() throws Exception {
        assertStoredAsDAPSettingsEditorStoresIt(configuration -> {
            configuration.setServerId(SERVER_ID);
            configuration.setDebugConfigurationId("launch");
            configuration.setFile(FILE);
            configuration.setDapParameters(OWN);
        });
    }

    public void testANewRunConfigurationIsStoredAsDAPSettingsEditorStoresIt() throws Exception {
        assertStoredAsDAPSettingsEditorStoresIt(configuration -> {
        });
    }

    // Helpers

    /**
     * Asserts that the fragmented editor stores a run configuration with the given values, once it is reset and
     * applied, as DAPSettingsEditor stores it.
     */
    private void assertStoredAsDAPSettingsEditorStoresIt(@NotNull Consumer<DAPRunConfiguration> setUp)
            throws ConfigurationException {
        var byFragmentedEditor = DAPFragmentedEditorFixture.newConfiguration(getProject());
        setUp.accept(byFragmentedEditor);
        var fragmentedEditor = new DAPFragmentedEditorFixture(byFragmentedEditor, getTestRootDisposable());
        fragmentedEditor.resetFrom(byFragmentedEditor);
        fragmentedEditor.applyTo(byFragmentedEditor);

        var byDAPSettingsEditor = DAPFragmentedEditorFixture.newConfiguration(getProject());
        setUp.accept(byDAPSettingsEditor);
        // Deprecated since 0.31.1, whose DAPFragmentedSettingsEditor replaces it: the editor which a plugin's factory
        // may still give
        var editor = new DAPSettingsEditor(getProject());
        Disposer.register(getTestRootDisposable(), editor);
        editor.resetFrom(byDAPSettingsEditor);
        editor.applyTo(byDAPSettingsEditor);

        assertEquals(JDOMUtil.writeElement(store(byDAPSettingsEditor)),
                JDOMUtil.writeElement(store(byFragmentedEditor)));
    }

    private void assertEditorIs(@NotNull Class<?> type, @NotNull DAPRunConfiguration configuration) {
        SettingsEditor<? extends RunConfiguration> editor = configuration.getConfigurationEditor();
        Disposer.register(getTestRootDisposable(), editor);
        assertInstanceOf(editor, type);
    }

    /**
     * Returns a run configuration whose working directory, file, own DAP parameters and trace have a value.
     */
    private @NotNull DAPRunConfiguration withAllOptions() {
        var configuration = DAPFragmentedEditorFixture.newConfiguration(getProject());
        configuration.setServerId(SERVER_ID);
        configuration.setDebugConfigurationId("launch");
        configuration.setWorkingDirectory(WORKING_DIRECTORY);
        configuration.setFile(FILE);
        configuration.setDapParameters(OWN);
        configuration.setServerTrace(ServerTrace.verbose);
        return configuration;
    }

    private void addToTheSettings(@NotNull DebugAdapterServerDefinition debugAdapter) {
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(debugAdapter);
        Disposer.register(getTestRootDisposable(),
                () -> DebugAdapterManager.getInstance().removeDebugAdapterServer(debugAdapter));
    }

    /**
     * Returns a debug adapter which a plugin brings, with the given factory.
     */
    private static @NotNull DebugAdapterServerDefinition pluginDebugAdapter(
            @NotNull DebugAdapterDescriptorFactory factory) {
        return new DebugAdapterServerDefinition(PLUGIN_SERVER_ID, "Plugin") {

            @Override
            protected @NotNull DebugAdapterDescriptorFactory createFactory() {
                return factory;
            }

            @Override
            protected List<ServerMapping> getServerMappings() {
                return List.of();
            }
        };
    }

    /**
     * A factory of a plugin which gives an editor of its own, as some plugins give their own, or DAPSettingsEditor.
     */
    private static class OwnEditorFactory extends DebugAdapterDescriptorFactory {

        @Override
        public @NotNull SettingsEditor<? extends RunConfiguration> getConfigurationEditor(@NotNull Project project) {
            // Deprecated since 0.31.1, whose DAPFragmentedSettingsEditor replaces it: the editor which such a factory
            // may give
            return new DAPSettingsEditor(project);
        }
    }

    private static boolean isSelected(@NotNull DAPFragmentedEditorFixture editor, @NotNull String option) {
        return editor.modifyOptions().stream()
                .filter(candidate -> option.equals(candidate.name()))
                .findFirst()
                .orElseThrow(() -> new AssertionError(option + " is not in Modify options"))
                .selected();
    }

    private static void assertShown(@NotNull DAPFragmentedEditorFixture editor, @NotNull String... labelKeys) {
        for (String labelKey : labelKeys) {
            assertTrue(DAPBundle.message(labelKey) + " is shown", isShown(editor, labeled(editor, labelKey)));
        }
    }

    private static void assertHidden(@NotNull DAPFragmentedEditorFixture editor, @NotNull String... labelKeys) {
        for (String labelKey : labelKeys) {
            assertFalse(DAPBundle.message(labelKey) + " is hidden", isShown(editor, labeled(editor, labelKey)));
        }
    }

    /**
     * Returns true if the given component is visible, as each of its parents up to the page.
     */
    private static boolean isShown(@NotNull DAPFragmentedEditorFixture editor, @NotNull Component component) {
        for (Component current = component; current != null && current != editor.getComponent();
             current = current.getParent()) {
            if (!current.isVisible()) {
                return false;
            }
        }
        return true;
    }

    private static @NotNull JComponent labeled(@NotNull DAPFragmentedEditorFixture editor, @NotNull String labelKey) {
        String text = DAPBundle.message(labelKey);
        return UIUtil.findComponentsOfType(editor.getComponent(), JLabel.class).stream()
                .filter(label -> text.equals(label.getText()) && label.getLabelFor() instanceof JComponent)
                .map(label -> (JComponent) label.getLabelFor())
                .findFirst()
                .orElseThrow(() -> new AssertionError("No field labeled " + text));
    }

    private static @NotNull Element store(@NotNull DAPRunConfiguration configuration) {
        var element = new Element("configuration");
        configuration.writeExternal(element);
        return element;
    }

    private static @NotNull List<String> optionNames(@NotNull DAPRunConfiguration configuration) {
        return store(configuration).getChildren("option").stream()
                .map(option -> option.getAttributeValue("name"))
                .toList();
    }

    private static @NotNull String allowMultipleInstances() {
        // As the popup shows it, without its mnemonic
        return UIUtil.removeMnemonic(ExecutionBundle.message("run.configuration.allow.running.parallel.tag"));
    }

    private static @NotNull String workingDirectory() {
        return DAPBundle.message("dap.settings.editor.fragment.workingDirectory");
    }

    private static @NotNull String file() {
        return DAPBundle.message("dap.settings.editor.fragment.file");
    }

    private static @NotNull String parameters() {
        return DAPBundle.message("dap.settings.editor.fragment.parameters");
    }

    private static @NotNull String trace() {
        return DAPBundle.message("dap.settings.editor.fragment.trace");
    }
}
