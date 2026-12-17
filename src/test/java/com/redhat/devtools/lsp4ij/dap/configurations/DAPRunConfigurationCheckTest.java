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

import com.intellij.execution.configurations.ConfigurationFactory;
import com.intellij.execution.configurations.ConfigurationTypeUtil;
import com.intellij.execution.configurations.RuntimeConfigurationError;
import com.intellij.execution.configurations.RuntimeConfigurationException;
import com.intellij.execution.configurations.RuntimeConfigurationWarning;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.testFramework.LightPlatformTestCase;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory;
import com.redhat.devtools.lsp4ij.server.definition.ServerMapping;
import com.redhat.devtools.lsp4ij.settings.ServerReferenceChoices;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Tests what {@link DAPRunConfiguration#checkConfiguration()} reports, which IntelliJ shows in the run configuration
 * dialog and before a run starts. An attach whose port can't be resolved, such as {@code $port} when the DAP
 * parameters have no {@code port}, can never connect, so it is an error which names the field and how to fix it,
 * instead of an {@code IllegalArgumentException: port out of range:-1} in the console. A working directory which isn't a
 * directory, once {@code ~} is expanded and a relative path is resolved against the project's directory, is a warning,
 * with which the run still starts, instead of being dropped without a word. So is a file which doesn't exist, which the
 * debug adapter can't run (#2483). A run configuration refers to its debug adapter and to a debug configuration of it
 * (#2556): without a debug adapter, or with one which isn't found, and without a command of its own, it has nothing
 * to start, and without the debug configuration, and without DAP parameters of its own, nothing to send, which are
 * errors. A shared run configuration in another IDE, whose debug adapter several of the settings match, names them in
 * its error, whose fix chooses one (#2587).
 */
public class DAPRunConfigurationCheckTest extends LightPlatformTestCase {

    // The id of the debug adapter which another IDE stored in a shared run configuration, and those of this IDE
    private static final String OTHER_IDE_ID = "7e6d5c4b-3a29-4180-9f7e-6d5c4b3a2918";
    private static final String FIRST_ID = "8f7e6d5c-4b3a-4291-8a0f-7e6d5c4b3a29";
    private static final String SECOND_ID = "9a8f7e6d-5c4b-43a2-9b1a-0f7e6d5c4b3a";

    // As the attach configuration of the ruby-rdbg template, without a port
    private static final String ATTACH_WITHOUT_PORT = """
            {"type": "rdbg", "name": "Attach with rdbg", "request": "attach", "localfs": true}""";

    @Override
    protected void tearDown() throws Exception {
        try {
            for (String id : List.of(FIRST_ID, SECOND_ID)) {
                var added = DebugAdapterManager.getInstance().getDebugAdapterServerById(id);
                if (added != null) {
                    DebugAdapterManager.getInstance().removeDebugAdapterServer(added);
                }
            }
            // The choices of the user, which the workspace of the project of the tests keeps
            ServerReferenceChoices.getInstance(getProject()).loadState(new ServerReferenceChoices.ChoicesState());
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testAnAttachWhosePortHasNoValueInTheDapParametersIsAnError() {
        var configuration = attach(create(), "$port", ATTACH_WITHOUT_PORT);

        assertError(DAPBundle.messageHtmlBody("dap.settings.editor.configuration.attach.port.unresolved", "port", "$port"),
                configuration);
    }

    public void testAnAttachWhosePortIsNotANumberInTheDapParametersIsAnError() {
        var configuration = attach(create(), "$port", "{\"port\": \"12345\"}");

        assertError(DAPBundle.messageHtmlBody("dap.settings.editor.configuration.attach.port.unresolved", "port", "$port"),
                configuration);
    }

    public void testAnAttachWhosePortInBracesHasNoValueInTheDapParametersIsAnError() {
        var configuration = attach(create(), "${port}", ATTACH_WITHOUT_PORT);

        assertError(DAPBundle.messageHtmlBody("dap.settings.editor.configuration.attach.port.unresolved", "port", "${port}"),
                configuration);
    }

    public void testAnAttachWithoutAPortIsAnError() {
        var configuration = attach(create(), "", ATTACH_WITHOUT_PORT);

        assertError(DAPBundle.message("dap.settings.editor.configuration.attach.port.missing"), configuration);
    }

    public void testAnAttachThatStartsTheDebugAdapterNeedsNoPort() throws RuntimeConfigurationException {
        var configuration = attach(create(), "", ATTACH_WITHOUT_PORT);
        configuration.setAttachStartServer(true);

        // It talks to the debug adapter that it starts, as a launch does, not to one at the attach port
        configuration.checkConfiguration();
    }

    public void testAnAttachWhosePortIsNotANumberIsAnError() {
        var configuration = attach(create(), "port", ATTACH_WITHOUT_PORT);

        assertError(DAPBundle.messageHtmlBody("dap.settings.editor.configuration.attach.port.notNumber", "port"), configuration);
    }

    public void testAnAttachWithAPortNumberIsValid() throws RuntimeConfigurationException {
        attach(create(), "12345", ATTACH_WITHOUT_PORT).checkConfiguration();
    }

    public void testAnAttachWhosePortIsInTheDapParametersIsValid() throws RuntimeConfigurationException {
        attach(create(), "$port", "{\"request\": \"attach\", \"port\": 12345}").checkConfiguration();
        // As the Python Debugpy template, whose address is $connect.host
        attach(create(), "$connect.port", "{\"connect\": {\"host\": \"localhost\", \"port\": 5678}}").checkConfiguration();
    }

    public void testALaunchDoesNotUseTheAttachPort() throws RuntimeConfigurationException {
        var configuration = attach(create(), "$port", ATTACH_WITHOUT_PORT);
        configuration.setDebugMode(DebugMode.LAUNCH);

        configuration.checkConfiguration();
    }

    public void testAnAttachWithAUserDefinedServerIsChecked() {
        var server = new UserDefinedDebugAdapterServerDefinition("dap-check-test", "Check test", "dap-server",
                List.of(), List.of());
        var configuration = attach(create(server), "$port", ATTACH_WITHOUT_PORT);

        assertError(DAPBundle.messageHtmlBody("dap.settings.editor.configuration.attach.port.unresolved", "port", "$port"),
                configuration);
    }

    public void testAnAttachWithAServerFromAnExtensionPointIsNotChecked() throws RuntimeConfigurationException {
        // Its descriptor can reach its Debug Adapter in another way for an attach, as through the process it starts
        var server = new DebugAdapterServerDefinition("dap-check-test-extension", "Extension") {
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

        attach(create(server), "$port", ATTACH_WITHOUT_PORT).checkConfiguration();
    }

    public void testDapParametersWhichAreNotJsonAreLeftToTheRun() throws RuntimeConfigurationException {
        // The run then fails with the message of the JSON parser, as before
        attach(create(), "$port", "{\"port\": ").checkConfiguration();
    }

    public void testAWorkingDirectoryWhichDoesNotExistIsAWarning() throws Exception {
        var configuration = launch(create());
        String missing = new File(createTempDirectory(), "missing").getPath();
        configuration.setWorkingDirectory(missing);

        assertWarning(DAPBundle.message("dap.settings.editor.configuration.cwd.notDirectory", missing), configuration);
    }

    public void testAWorkingDirectoryWhichIsAFileIsAWarning() throws Exception {
        var configuration = launch(create());
        String file = Files.createFile(createTempDirectory().toPath().resolve("hello.rb")).toString();
        configuration.setWorkingDirectory(file);

        assertWarning(DAPBundle.message("dap.settings.editor.configuration.cwd.notDirectory", file), configuration);
    }

    public void testTheWarningNamesTheResolvedWorkingDirectory() {
        var configuration = launch(create());
        configuration.setWorkingDirectory("missing/directory");
        String basePath = getProject().getBasePath();
        assertNotNull("The project of the tests has a directory", basePath);

        assertWarning(DAPBundle.message("dap.settings.editor.configuration.cwd.notDirectory",
                Path.of(basePath).resolve("missing").resolve("directory").normalize().toString()), configuration);
    }

    public void testAnExistingWorkingDirectoryOrNoneIsValid() throws Exception {
        var configuration = launch(create());
        configuration.checkConfiguration();

        configuration.setWorkingDirectory(createTempDirectory().getPath());
        configuration.checkConfiguration();

        // The home directory
        configuration.setWorkingDirectory("~");
        configuration.checkConfiguration();
    }

    public void testAFileWhichDoesNotExistIsAWarning() throws Exception {
        var configuration = launch(create());
        // As a typo, indexa.js for index.js
        String missing = new File(createTempDirectory(), "indexa.js").getPath();
        configuration.setFile(missing);

        assertWarning(DAPBundle.message("dap.settings.editor.configuration.file.notFound", missing), configuration);
    }

    public void testTheWarningNamesTheResolvedFile() throws Exception {
        var configuration = launch(create());
        File workingDirectory = createTempDirectory();
        configuration.setWorkingDirectory(workingDirectory.getPath());
        configuration.setFile("indexa.js");

        // A relative file is relative to the working directory, in which the debug adapter runs
        assertWarning(DAPBundle.message("dap.settings.editor.configuration.file.notFound",
                workingDirectory.toPath().resolve("indexa.js").normalize().toString()), configuration);
    }

    public void testAnExistingFileOrFolderOrNoneIsValid() throws Exception {
        var configuration = launch(create());
        configuration.setFile("");
        configuration.checkConfiguration();

        File directory = createTempDirectory();
        configuration.setFile(Files.createFile(directory.toPath().resolve("index.js")).toString());
        configuration.checkConfiguration();

        // A folder to debug, as a Go package
        configuration.setFile(directory.getPath());
        configuration.checkConfiguration();
    }

    public void testAFileWithAMacroIsLeftToTheRun() throws RuntimeConfigurationException {
        var configuration = launch(create());
        // which the run expands
        configuration.setFile("$FilePath$");

        configuration.checkConfiguration();
    }

    public void testARunConfigurationWithoutADebugAdapterOrACommandOfItsOwnIsAnError() {
        var configuration = create();

        assertError(DAPBundle.message("dap.settings.editor.configuration.server.none"), configuration);

        // As the settings editor stores none
        configuration.setServerId(UserDefinedDebugAdapterServerDefinition.NONE.getId());
        assertError(DAPBundle.message("dap.settings.editor.configuration.server.none"), configuration);
    }

    public void testAnAttachWhichStartsNoDebugAdapterNeedsNoneOrACommand() throws RuntimeConfigurationException {
        // As LSP4IJ 0.30 stored one which connects to a debug server which runs, without a debug adapter
        var configuration = create();
        configuration.setServerId(UserDefinedDebugAdapterServerDefinition.NONE.getId());
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.setAttachStartServer(false);
        configuration.setAttachPort("12345");

        configuration.checkConfiguration();

        // Its port is checked all the same
        configuration.setAttachPort("port");
        assertError(DAPBundle.messageHtmlBody("dap.settings.editor.configuration.attach.port.notNumber", "port"),
                configuration);

        // One which starts the debug adapter needs one, or a command
        configuration.setAttachPort("12345");
        configuration.setAttachStartServer(true);
        assertError(DAPBundle.message("dap.settings.editor.configuration.server.none"), configuration);
    }

    public void testADebugAdapterWhichIsNotFoundIsAnError() {
        var configuration = create();
        configuration.setServerId("a-debug-adapter-which-was-removed");

        assertError(DAPBundle.message("dap.settings.editor.configuration.server.notFound",
                "a-debug-adapter-which-was-removed"), configuration);
    }

    public void testADebugAdapterWhichIsNotFoundWithACommandOfItsOwnIsAWarning() {
        var configuration = launch(create());
        configuration.setServerId("a-debug-adapter-which-was-removed");

        // It runs with its own command
        assertWarning(DAPBundle.message("dap.settings.editor.configuration.server.notFound.ownCommand",
                "a-debug-adapter-which-was-removed"), configuration);
    }

    public void testARunConfigurationWhichRefersToADebugAdapterOfTheSettingsNeedsNoCommand() throws Exception {
        var server = new UserDefinedDebugAdapterServerDefinition("dap-check-settings-test", "Check settings test",
                "dap-server", List.of(), List.of());
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(server);
        try {
            var configuration = create();
            configuration.setServerId(server.getId());

            configuration.checkConfiguration();
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(server);
        }
    }

    public void testALaunchConfigurationWhichIsNotFoundIsAnError() throws RuntimeConfigurationException {
        var configuration = launch(create());
        configuration.setDebugConfigurationId("a-launch-configuration-which-was-removed");

        assertError(DAPBundle.message("dap.settings.editor.configuration.launch.notFound",
                "a-launch-configuration-which-was-removed"), configuration);

        // DAP parameters of its own don't need it
        configuration.setDapParameters("{\"request\": \"launch\"}");
        configuration.checkConfiguration();
    }

    public void testAnAttachConfigurationWhichIsNotFoundIsAnError() {
        var configuration = attach(create(), "12345", "");
        configuration.setDebugConfigurationId("an-attach-configuration-which-was-removed");

        assertError(DAPBundle.message("dap.settings.editor.configuration.attach.notFound",
                "an-attach-configuration-which-was-removed"), configuration);
    }

    public void testOnlyTheDebugConfigurationOfTheDebugModeIsChecked() throws RuntimeConfigurationException {
        var configuration = launch(create());
        // As an LSP4IJ before 0.31.0 stored the debug configuration of the other debug mode too, which a run doesn't
        // use
        configuration.setAttachConfigurationId("an-attach-configuration-which-was-removed");

        configuration.checkConfiguration();
    }

    public void testSeveralDebugAdaptersWhichMatchAreAnErrorWhoseFixChoosesOne() throws Exception {
        var first = addFromTemplate(FIRST_ID, "Python - Debugpy");
        var second = addFromTemplate(SECOND_ID, "Python - Debugpy (2)");
        var configuration = sharedByAnotherIde();

        var error = assertError(DAPBundle.message("dap.settings.editor.configuration.server.ambiguous",
                DAPBundle.message("dap.settings.editor.server.nameAndId", "Python - Debugpy", OTHER_IDE_ID),
                "\"Python - Debugpy\" and \"Python - Debugpy (2)\""), configuration);

        var fix = assertInstanceOf(error.getConfigurationQuickFix(), ChooseDebugAdapterFix.class);
        assertEquals(List.of(first, second), fix.getCandidates());
        // As the user chooses it in the popup of the fix
        fix.choose(second);

        configuration.checkConfiguration();
        assertSame(second, configuration.getOptions().getDebugAdapterServer());
        assertEquals("it keeps the id which it stores", OTHER_IDE_ID, configuration.getServerId());
    }

    public void testSeveralDebugAdaptersWhichMatchARunConfigurationWithACommandOfItsOwnAreAWarning() throws Exception {
        addFromTemplate(FIRST_ID, "Python - Debugpy");
        var second = addFromTemplate(SECOND_ID, "Python - Debugpy (2)");
        var configuration = launch(sharedByAnotherIde());

        // It runs with its own command
        var warning = assertWarning(DAPBundle.message(
                "dap.settings.editor.configuration.server.ambiguous.ownCommand",
                DAPBundle.message("dap.settings.editor.server.nameAndId", "Python - Debugpy", OTHER_IDE_ID),
                "\"Python - Debugpy\" and \"Python - Debugpy (2)\""), configuration);

        assertInstanceOf(warning.getConfigurationQuickFix(), ChooseDebugAdapterFix.class).choose(second);
        configuration.checkConfiguration();
    }

    public void testDebugAdaptersOfTheSameNameAreNamedWithTheirIds() {
        // As those which match a run configuration whose debug adapter wasn't created from a template
        addDebugAdapter(FIRST_ID, "Python - Debugpy", null);
        addDebugAdapter(SECOND_ID, "Python - Debugpy", null);
        var configuration = sharedByAnotherIde();
        configuration.getOptions().setServerTemplateId(null);

        assertError(DAPBundle.message("dap.settings.editor.configuration.server.ambiguous",
                DAPBundle.message("dap.settings.editor.server.nameAndId", "Python - Debugpy", OTHER_IDE_ID),
                "\"Python - Debugpy (" + FIRST_ID + ")\" and \"Python - Debugpy (" + SECOND_ID + ")\""),
                configuration);
    }

    public void testTheOnlyDebugAdapterWhichMatchesIsUsed() throws Exception {
        var only = addFromTemplate(FIRST_ID, "Python - Debugpy");
        var configuration = sharedByAnotherIde();

        configuration.checkConfiguration();
        assertSame(only, configuration.getOptions().getDebugAdapterServer());
    }

    /**
     * Returns a run configuration which another IDE stored in a shared file, whose debug adapter, created from the
     * Python - Debugpy template, has another id in this IDE.
     */
    private @NotNull DAPRunConfiguration sharedByAnotherIde() {
        var configuration = create();
        configuration.setServerId(OTHER_IDE_ID);
        configuration.getOptions().setLastKnownServerName("Python - Debugpy");
        configuration.getOptions().setServerTemplateId("python-debugpy");
        return configuration;
    }

    private static @NotNull UserDefinedDebugAdapterServerDefinition addFromTemplate(@NotNull String id,
                                                                                    @NotNull String name) {
        return addDebugAdapter(id, name, "python-debugpy");
    }

    private static @NotNull UserDefinedDebugAdapterServerDefinition addDebugAdapter(@NotNull String id,
                                                                                    @NotNull String name,
                                                                                    @Nullable String templateId) {
        var debugAdapter = new UserDefinedDebugAdapterServerDefinition(id, name, "python -m debugpy.adapter",
                List.of(), List.of());
        debugAdapter.setTemplateId(templateId);
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(debugAdapter);
        return debugAdapter;
    }

    private static @NotNull RuntimeConfigurationError assertError(@NotNull String expected,
                                                                  @NotNull DAPRunConfiguration configuration) {
        try {
            configuration.checkConfiguration();
            fail("checkConfiguration() reported no error, expected: " + expected);
        } catch (RuntimeConfigurationError e) {
            assertEquals(expected, e.getLocalizedMessage());
            if (expected.contains("<b><code>")) {
                assertEquals("The exception must preserve markup in its rendered HTML",
                        expected, e.getMessageHtml().toString());
            }
            return e;
        } catch (RuntimeConfigurationException e) {
            fail("checkConfiguration() reported \"" + e.getLocalizedMessage() + "\" as "
                    + e.getClass().getSimpleName() + ", expected the error: " + expected);
        }
        throw new AssertionError("unreachable");
    }

    private static @NotNull RuntimeConfigurationWarning assertWarning(@NotNull String expected,
                                                                      @NotNull DAPRunConfiguration configuration) {
        try {
            configuration.checkConfiguration();
            fail("checkConfiguration() reported no warning, expected: " + expected);
        } catch (RuntimeConfigurationWarning e) {
            assertEquals(expected, e.getLocalizedMessage());
            return e;
        } catch (RuntimeConfigurationException e) {
            fail("checkConfiguration() reported \"" + e.getLocalizedMessage() + "\" as "
                    + e.getClass().getSimpleName() + ", expected the warning: " + expected);
        }
        throw new AssertionError("unreachable");
    }

    private static @NotNull DAPRunConfiguration launch(@NotNull DAPRunConfiguration configuration) {
        configuration.setCommand("dap-server");
        configuration.setDebugMode(DebugMode.LAUNCH);
        return configuration;
    }

    private @NotNull File createTempDirectory() throws Exception {
        File directory = FileUtil.createTempDirectory("dap-check", null);
        Disposer.register(getTestRootDisposable(), () -> FileUtil.delete(directory));
        return directory;
    }

    private static @NotNull DAPRunConfiguration attach(@NotNull DAPRunConfiguration configuration,
                                                       @NotNull String attachPort,
                                                       @NotNull String attachConfiguration) {
        configuration.setCommand("dap-server");
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.setAttachPort(attachPort);
        configuration.setDapParameters(attachConfiguration);
        return configuration;
    }

    /**
     * Creates a DAP run configuration without a server, as the template of the DAP run configuration type gives it.
     */
    private @NotNull DAPRunConfiguration create() {
        return (DAPRunConfiguration) factory().createTemplateConfiguration(getProject());
    }

    /**
     * Creates a DAP run configuration with the given server.
     */
    private @NotNull DAPRunConfiguration create(@NotNull DebugAdapterServerDefinition server) {
        return new DAPRunConfiguration(getProject(), factory(), "DAP") {
            @Override
            protected @Nullable DebugAdapterServerDefinition getDebugAdapterServer() {
                return server;
            }
        };
    }

    private static @NotNull ConfigurationFactory factory() {
        var type = ConfigurationTypeUtil.findConfigurationType("DAPConfiguration");
        assertNotNull("The DAP run configuration type is registered", type);
        return type.getConfigurationFactories()[0];
    }
}
