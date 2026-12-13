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
package com.redhat.devtools.lsp4ij.dap.descriptors;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.configurations.ConfigurationTypeUtil;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.process.NopProcessHandler;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.client.LaunchUtils;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPCommandLineState;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * {@code ${file}} in the DAP parameters of a run configuration without a file is, as in VS Code, the file of the
 * selected editor when the run starts. With no editor either, the run fails before the debug adapter starts, with a
 * message which says what to do, instead of sending {@code ${file}} as it is, with which node, for one, fails with
 * {@code Cannot find module '<project>/${file}'} (#2483). The same goes for {@code ${file}} in the command which
 * starts the debug adapter, as rdbg takes the file to debug there (#2628).
 */
public class DAPFileOfTheSelectedEditorTest extends BasePlatformTestCase {

    // As the launch configuration of the vscode-js-debug template
    private static final String LAUNCH = """
            {"type": "pwa-node", "request": "launch", "program": "${file}", "cwd": "${workspaceFolder}"}""";

    // As the command of the ruby-rdbg template, and DAP parameters without the file, which rdbg doesn't read
    private static final String RDBG = "rdbg --open --port ${port} --stop-at-load \"${file}\"";
    private static final String RDBG_LAUNCH = """
            {"type": "rdbg", "request": "launch"}""";

    public void testWithoutAFileTheFileIsTheFileOfTheSelectedEditor() throws Exception {
        VirtualFile index = findOnDisk(createFileOnDisk("index.js"));
        myFixture.openFileInEditor(index);
        var configuration = launch("");

        // The path of the file on this system, as the debug adapter reads it
        assertEquals(FileUtil.toSystemDependentName(index.getPath()),
                descriptor(configuration).getDapParameters().get("program"));
    }

    public void testTheFileOfTheConfigurationWinsOverTheSelectedEditor() throws Exception {
        Path index = createFileOnDisk("index.js");
        Path other = createFileOnDisk("other.js");
        myFixture.openFileInEditor(findOnDisk(other));
        var configuration = launch(index.toString());

        assertEquals(index.toString(), descriptor(configuration).getDapParameters().get("program"));
    }

    public void testWithoutAFileNorAnEditorTheRunFailsBeforeTheDebugAdapterStarts() {
        var configuration = launch("");
        var descriptor = descriptor(configuration);

        try {
            descriptor.startServer(DebugMode.LAUNCH);
            fail("the run starts the debug adapter, which would get ${file} as it is");
        } catch (ExecutionException e) {
            assertEquals(DAPBundle.message("dap.launch.file.unresolved", "${file}"), e.getMessage());
        }
    }

    public void testAnEditorOfAFileWhichIsNotOnDiskGivesNoFile() throws ExecutionException {
        // The files of the light tests are in memory, as the disassembly of a debug session, which a debug adapter
        // can't run
        myFixture.configureByText("index.js", "console.log('in memory');");
        var configuration = launch("");

        assertNull(LaunchUtils.getPathOnDisk(myFixture.getFile().getVirtualFile()));
        assertTrue(LaunchUtils.isFileUnresolved(options(LAUNCH), getProject(),
                LaunchUtils.getPathOnDisk(myFixture.getFile().getVirtualFile())));
        try {
            descriptor(configuration).startServer(DebugMode.LAUNCH);
            fail("the run starts the debug adapter, which would get ${file} as it is");
        } catch (ExecutionException e) {
            assertEquals(DAPBundle.message("dap.launch.file.unresolved", "${file}"), e.getMessage());
        }
    }

    public void testARestartAndARerunResolveTheFileOfTheRunAndNotTheEditorWhichIsSelectedThen() throws Exception {
        VirtualFile index = findOnDisk(createFileOnDisk("index.js"));
        VirtualFile util = findOnDisk(createFileOnDisk("util.js"));
        myFixture.openFileInEditor(index);
        var configuration = launch("");
        var environment = environment(configuration);
        var descriptor = descriptor(environment);
        String program = FileUtil.toSystemDependentName(index.getPath());
        // As the run resolves it as it starts
        descriptor.checkFile();
        assertEquals(program, descriptor.getDapParameters().get("program"));

        // The program stops in util.js, whose editor is then selected
        myFixture.openFileInEditor(util);

        assertEquals("a restart of the program in its debug session resolves the file of the run",
                program, descriptor.getDapParameters().get("program"));
        assertEquals("a rerun, which runs the environment again, resolves the file of the run",
                program, descriptor(environment).getDapParameters().get("program"));
        assertEquals("a run again which a 'terminated' event asks for, which copies the environment, resolves the file of the run",
                program, descriptor(new ExecutionEnvironmentBuilder(environment).build()).getDapParameters().get("program"));
        assertEquals("a new run resolves the file of the editor which is selected then",
                FileUtil.toSystemDependentName(util.getPath()),
                descriptor(environment(configuration)).getDapParameters().get("program"));
    }

    public void testARestartWhereTheSelectedEditorShowsNoFileOnDiskResolvesTheFileOfTheRun() throws Exception {
        VirtualFile index = findOnDisk(createFileOnDisk("index.js"));
        myFixture.openFileInEditor(index);
        var environment = environment(launch(""));
        var descriptor = descriptor(environment);
        descriptor.checkFile();

        // The program stops in a source which only the IDE has, as a disassembly or a source of the DAP server
        myFixture.configureByText("source.js", "console.log('in memory');");

        descriptor.checkFile();
        assertEquals(FileUtil.toSystemDependentName(index.getPath()), descriptor.getDapParameters().get("program"));
    }

    public void testDapParametersWithoutTheFileNeedNoFile() {
        var options = options("{\"type\": \"pwa-node\", \"request\": \"launch\", \"cwd\": \"${workspaceFolder}\"}");

        assertFalse(LaunchUtils.isFileUnresolved(options, getProject(), null));
    }

    public void testAnAttachWhoseDapParametersUseTheFileIsCheckedToo() {
        var options = options(LAUNCH);
        options.setDebugMode(DebugMode.ATTACH);
        options.setAttachConfiguration("{\"program\": \"${file}\", \"port\": 9229}");

        assertTrue(LaunchUtils.isFileUnresolved(options, getProject(), null));
        options.setAttachConfiguration("{\"port\": 9229}");
        assertFalse("an attach uses its own configuration, not the one of a launch",
                LaunchUtils.isFileUnresolved(options, getProject(), null));
    }

    public void testInTheCommandTheFileIsTheFileOfTheSelectedEditorInOneArgument() throws Exception {
        // In a folder with a space, as C:\Users\Jane Doe, which the quotes of the command keep in one argument
        VirtualFile hello = findOnDisk(createFileOnDisk("dap file", "hello.rb"));
        myFixture.openFileInEditor(hello);
        var configuration = rdbg("");

        List<String> arguments = commandLine(configuration).getParametersList().getList();

        // The path of the file on this system, as it is: the \ of a Windows path isn't doubled, as in the JSON of
        // the DAP parameters
        assertEquals(List.of("--open", "--port", arguments.get(2), "--stop-at-load",
                FileUtil.toSystemDependentName(hello.getPath())), arguments);
        assertTrue("${port} is a free port: " + arguments, arguments.get(2).matches("\\d+"));
    }

    public void testInTheCommandTheFileOfTheConfigurationWinsOverTheSelectedEditor() throws Exception {
        Path hello = createFileOnDisk("dap file", "hello.rb");
        myFixture.openFileInEditor(findOnDisk(createFileOnDisk("other.rb")));
        var configuration = rdbg(hello.toString());

        List<String> arguments = commandLine(configuration).getParametersList().getList();

        assertEquals(hello.toString(), arguments.get(arguments.size() - 1));
    }

    public void testInTheCommandADollarInThePathOfTheFileStaysAsItIs() throws Exception {
        // ${file} is filled after the macros of the command, which would expand $USER_HOME$ in the path
        Path hello = createFileOnDisk("dap $USER_HOME$ file", "hello.rb");
        assertTrue(hello.toString(), hello.toString().contains("$USER_HOME$"));
        var configuration = rdbg(hello.toString());

        List<String> arguments = commandLine(configuration).getParametersList().getList();

        assertEquals(hello.toString(), arguments.get(arguments.size() - 1));
    }

    public void testInTheCommandAPortInThePathOfTheFileStaysAsItIs() throws Exception {
        // ${file} is filled after the ${port} of the command, which would replace the one of the path
        Path hello = createFileOnDisk("dap ${port} file", "hello.rb");
        assertTrue(hello.toString(), hello.toString().contains("${port}"));
        var configuration = rdbg(hello.toString());

        List<String> arguments = commandLine(configuration).getParametersList().getList();

        assertEquals(hello.toString(), arguments.get(arguments.size() - 1));
        assertTrue("${port} of the command is a free port: " + arguments, arguments.get(2).matches("\\d+"));
    }

    public void testWithoutAFileNorAnEditorALaunchWhoseCommandTakesTheFileFailsBeforeTheDebugAdapterStarts() {
        var configuration = rdbg("");

        try {
            descriptor(configuration).startServer(DebugMode.LAUNCH);
            fail("the run starts rdbg, which would get ${file} as it is");
        } catch (ExecutionException e) {
            assertEquals(DAPBundle.message("dap.launch.file.unresolved", "${file}"), e.getMessage());
        }
    }

    public void testAnAttachWhichStartsNoDebugAdapterNeedsNoFileForItsCommand() throws ExecutionException {
        var configuration = rdbg("");
        configuration.setDebugMode(DebugMode.ATTACH);
        // As the attach configuration of the ruby-rdbg template, with the port of an rdbg started by hand
        configuration.setAttachConfiguration("""
                {"type": "rdbg", "request": "attach", "localfs": true, "port": 12345}""");

        // It connects to rdbg, and starts no process
        assertInstanceOf(descriptor(configuration).startServer(DebugMode.ATTACH), NopProcessHandler.class);

        configuration.setAttachStartServer(true);
        try {
            descriptor(configuration).startServer(DebugMode.ATTACH);
            fail("an attach which starts the debug adapter starts its command, which would get ${file} as it is");
        } catch (ExecutionException e) {
            assertEquals(DAPBundle.message("dap.launch.file.unresolved", "${file}"), e.getMessage());
        }
    }

    /**
     * Creates a launch configuration of the given file, without a server, with the launch configuration of the
     * vscode-js-debug template.
     */
    private @NotNull DAPRunConfiguration launch(@NotNull String file) {
        var type = ConfigurationTypeUtil.findConfigurationType("DAPConfiguration");
        assertNotNull("The DAP run configuration type is registered", type);
        var configuration = (DAPRunConfiguration) type.getConfigurationFactories()[0].createTemplateConfiguration(getProject());
        configuration.setCommand("dap-server");
        configuration.setDebugMode(DebugMode.LAUNCH);
        configuration.setFile(file);
        configuration.setLaunchConfiguration(LAUNCH);
        return configuration;
    }

    /**
     * Creates a launch configuration of the given file, without a server, with the command of the ruby-rdbg template.
     */
    private @NotNull DAPRunConfiguration rdbg(@NotNull String file) {
        var configuration = launch(file);
        configuration.setCommand(RDBG);
        configuration.setLaunchConfiguration(RDBG_LAUNCH);
        return configuration;
    }

    /**
     * Returns the command line with which a debug run of the given configuration starts its debug adapter.
     */
    private @NotNull GeneralCommandLine commandLine(@NotNull DAPRunConfiguration configuration)
            throws ExecutionException {
        var descriptor = descriptor(environment(configuration));
        GeneralCommandLine commandLine = descriptor.createStartServerCommandLine(descriptor.options);
        assertNotNull(commandLine);
        return commandLine;
    }

    /**
     * Returns the descriptor with which a debug run of the given configuration starts its debug adapter.
     */
    private @NotNull DebugAdapterDescriptor descriptor(@NotNull DAPRunConfiguration configuration) {
        return descriptor(environment(configuration));
    }

    /**
     * Returns the environment of a new debug run of the given configuration.
     */
    private @NotNull ExecutionEnvironment environment(@NotNull DAPRunConfiguration configuration) {
        try {
            return ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(),
                    configuration).build();
        } catch (ExecutionException e) {
            throw new AssertionError(e);
        }
    }

    /**
     * Returns the descriptor with which a debug run of the given environment starts its debug adapter: each run of the
     * environment, as a rerun, gets a state and a descriptor of its own.
     */
    private static @NotNull DefaultDebugAdapterDescriptor descriptor(@NotNull ExecutionEnvironment environment) {
        try {
            return (DefaultDebugAdapterDescriptor) ((DAPCommandLineState) environment.getState()).getServerDescriptor();
        } catch (ExecutionException e) {
            throw new AssertionError(e);
        }
    }

    /**
     * Returns the options of a launch configuration without a file, with the given launch configuration.
     */
    private static @NotNull DAPRunConfigurationOptions options(@NotNull String launchConfiguration) {
        var options = new DAPRunConfigurationOptions();
        options.setCommand("dap-server");
        options.setDebugMode(DebugMode.LAUNCH);
        options.setFile("");
        options.setLaunchConfiguration(launchConfiguration);
        return options;
    }

    /**
     * Creates a file on disk, in a folder that the test deletes after it: the files of the light tests are in memory.
     */
    private @NotNull Path createFileOnDisk(@NotNull String name) throws IOException {
        return createFileOnDisk("dap-file", name);
    }

    /**
     * Creates a file on disk, in a folder whose name starts with the given prefix, which the test deletes after it.
     */
    private @NotNull Path createFileOnDisk(@NotNull String directoryPrefix, @NotNull String name) throws IOException {
        File directory = FileUtil.createTempDirectory(directoryPrefix, null);
        Disposer.register(getTestRootDisposable(), () -> FileUtil.delete(directory));
        return Files.writeString(directory.toPath().resolve(name), "console.log('" + name + "');");
    }

    private static @NotNull VirtualFile findOnDisk(@NotNull Path file) {
        VirtualFile virtualFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file);
        assertNotNull("the file is on disk: " + file, virtualFile);
        return virtualFile;
    }
}
