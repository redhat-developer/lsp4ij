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
package com.redhat.devtools.lsp4ij.dap.descriptors.templates;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.configurations.extractors.NetworkAddressExtractor;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The bundled debug adapter templates, as the New Debug Adapter Server dialog offers them: the files in which they
 * set breakpoints, and their launch and attach configurations, in the order of the dialog, whose first one it fills.
 */
public class BundledDebugAdapterTemplatesTest extends BasePlatformTestCase {

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The bundled templates are read from the jar of LSP4IJ in the test sandbox, outside the roots that a test may
        // read
        String templates = PathManager.getResourceRoot(DAPTemplateManager.class, "/templates/dap");
        assertNotNull(templates);
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), templates);
    }

    /**
     * GDB's debug adapter talks over the standard input and output of {@code gdb -i dap} only, and attaches itself, to a
     * process or to a gdbserver: an attach starts it, as a launch does (#2337).
     */
    public void testGdbDebugsAdaFortranCAndCppAndLaunchesOrAttaches() {
        var template = template("gdb");
        assertEquals("gdb -i dap", template.getOSProgramArgs());
        assertContainsElements(patterns(template), "*.adb", "*.ads", "*.f90", "*.c", "*.cpp", "*.h");
        assertEquals(List.of("Launch program"), names(template, DebugMode.LAUNCH));
        assertTrue("an attach starts gdb -i dap", template.isAttachStartServer());
        assertSameElements(names(template, DebugMode.ATTACH), "Attach to a process", "Attach to a gdbserver");
    }

    /**
     * netcoredbg launches and attaches over the standard input and output of its process: an attach starts it, as a
     * launch does (#2337). Once that is unchecked, an attach connects to the port of a netcoredbg started with
     * {@code --server}.
     */
    public void testNetcoredbgDebugsDotNetAndLaunchesOrAttaches() {
        var template = template("netcoredbg");
        assertTrue(template.getOSProgramArgs(), template.getOSProgramArgs().endsWith(" --interpreter=vscode"));
        assertTrue("an attach starts netcoredbg", template.isAttachStartServer());
        assertEquals("$port", template.getAttachPort());
        assertContainsElements(patterns(template), "*.cs", "*.fs", "*.vb");
        assertEquals(List.of("Launch .NET program"), names(template, DebugMode.LAUNCH));
        assertEquals(List.of("Attach to a .NET process"), names(template, DebugMode.ATTACH));
    }

    /**
     * The debug adapter of the Godot editor runs already, and starts a scene itself: its attach configurations connect
     * to it, and those which start a scene have the request {@code launch} (#3021).
     */
    public void testGodotConnectsToTheDebugAdapterOfItsEditorWhichStartsTheScene() {
        var template = template("godot");
        assertNull("nothing to start", template.getOSProgramArgs());
        assertEquals("127.0.0.1", template.getAttachAddress());
        assertEquals("6006", template.getAttachPort());
        assertFalse(template.isAttachStartServer());
        assertContainsElements(patterns(template), "*.gd");
        assertEmpty(names(template, DebugMode.LAUNCH));
        assertEquals(List.of("Run the main scene", "Run the current scene of the Godot editor",
                "Attach to the scene which runs"), names(template, DebugMode.ATTACH));
        assertEquals(List.of("launch", "launch", "attach"), template.getLaunchConfigurations().stream()
                .map(configuration -> JsonParser.parseString(configuration.getContent()).getAsJsonObject()
                        .get("request").getAsString())
                .toList());
    }

    public void testEmmyLuaDapDebugsLuaWithAConfigurationThatConnectsToTheProgram() {
        var template = template("emmylua-dap");
        assertContainsElements(patterns(template), "*.lua");
        assertEquals(List.of("Debug a Lua program that loads emmy_core"), names(template, DebugMode.LAUNCH));
        assertEmpty(names(template, DebugMode.ATTACH));
    }

    public void testJsDebugSetsBreakpointsInSvelteVueAndAstroFilesAndLaunchesChromeAfterNode() {
        var template = template("vscode-js-debug");
        assertContainsElements(patterns(template), "*.jsx", "*.ts", "*.svelte", "*.vue", "*.astro");
        // The dialog fills the first one: Node's, as before
        assertEquals(List.of("Launch JavaScript file", "Launch TypeScript file", "Launch Chrome"),
                names(template, DebugMode.LAUNCH));
    }

    /**
     * vscode-js-debug checks, before each debug session, that the {@code node} of its command runs in the directory
     * where its debug adapter starts, as a version manager such as mise sets the Node.js of each directory (#2481,
     * #2502); its installation only downloads it, which needs no Node.js.
     */
    public void testJsDebugChecksBeforeEachSessionThatItsNodeRunsWhereItStarts() {
        var template = template("vscode-js-debug");
        JsonObject installer = JsonParser.parseString(template.getInstallerConfiguration()).getAsJsonObject();
        assertTrue(installer.getAsJsonObject("run").has("download"));
        JsonObject check = installer.getAsJsonObject("start").getAsJsonObject("checkRuntime");
        // The node, or nodejs, of the command of the debug adapter, or else the node which the PATH finds
        assertEquals(JsonParser.parseString("[\"node\", \"nodejs\"]"), check.get("program"));
        assertEquals("\"${runtime.program}\" --version", check.get("command").getAsString());
        assertEquals("Node.js", check.get("runtime").getAsString());
        JsonObject versionManagers = check.getAsJsonObject("versionManagers");
        assertEquals("node", versionManagers.get("mise").getAsString());
        assertEquals("nodejs", versionManagers.get("asdf").getAsString());
    }

    public void testDebugpyLaunchesThroughItsAdapterAndStillAttaches() {
        var template = template("python-debugpy");
        assertTrue(template.getOSProgramArgs(), template.getOSProgramArgs().endsWith(" -m debugpy.adapter"));
        assertEquals(List.of("Launch Python file"), names(template, DebugMode.LAUNCH));
        assertEquals(List.of("Attach"), names(template, DebugMode.ATTACH));
    }

    /**
     * Debugpy's installer checks and installs debugpy with the Python of its launch command, also once the user changed
     * it in the settings (#2924): a {@code pip} of another Python would install it where the launch doesn't find it.
     */
    public void testDebugpyInstallsWithThePythonOfItsCheckAndItsLaunch() {
        var template = template("python-debugpy");
        JsonObject installer = JsonParser.parseString(template.getInstallerConfiguration()).getAsJsonObject();
        for (var command : Map.of("check", "-m debugpy --version", "run", "-m pip install debugpy").entrySet()) {
            assertEquals("\"${server.command.program}\" " + command.getValue(),
                    installer.getAsJsonObject(command.getKey()).getAsJsonObject("exec").get("command").getAsString());
        }
        String launchPython = interpreter(template.getOSProgramArgs());
        assertEquals(SystemInfo.isWindows ? "python" : "python3", launchPython);
    }

    /**
     * Ruby Debug launches the file to debug with rdbg, on a free port, and connects to it once rdbg prints the line
     * with its address and port, as vscode-rdbg waits for it (#2628). An attach connects to an rdbg started by hand,
     * at the port of its DAP parameters, without the command and the pattern.
     */
    public void testRubyDebugLaunchesTheFileWithRdbgAndConnectsOnceRdbgPrintsWhereItListens() {
        var template = template("ruby-rdbg");
        assertEquals("rdbg --open --port ${port} --stop-at-load \"${file}\"", template.getOSProgramArgs());
        // An earlier LSP4IJ would start rdbg with ${file} as it is, and this one reads the template
        assertEquals("0.31.0", template.getMinLsp4ijVersion());
        assertNull(template.checkMinLsp4ijVersion());
        assertEquals("DEBUGGER: Debugger can attach via TCP/IP (${address}:${port})",
                template.getDebugServerReadyPattern());
        // As rdbg prints it on its standard error, before "DEBUGGER: wait for debugger connection..."
        var printed = new NetworkAddressExtractor(template.getDebugServerReadyPattern())
                .extract("DEBUGGER: Debugger can attach via TCP/IP (127.0.0.1:12345)\n");
        assertTrue("the pattern matches the line which rdbg prints", printed.matches());
        assertEquals("127.0.0.1", printed.address());
        assertEquals("12345", printed.port());
        assertEquals(List.of("Debug current file with rdbg"), names(template, DebugMode.LAUNCH));

        assertEquals(List.of("Attach with rdbg"), names(template, DebugMode.ATTACH));
        assertFalse("an attach connects to an rdbg which runs", template.isAttachStartServer());
        assertEquals("$port", template.getAttachPort());
    }

    private static @NotNull String interpreter(@NotNull String command) {
        return command.substring(0, command.indexOf(' '));
    }

    /**
     * A template has no transport: a debug adapter made from it gets the one which its command and its ready pattern
     * give (#2563). One whose command takes {@code ${port}}, or whose ready pattern, which the client waits for, finds
     * the port, as Go Delve's, talks over a socket on an Auto port, and the others over their standard input and output,
     * as before the transport existed.
     */
    public void testADebugAdapterMadeFromATemplateGetsTheTransportOfItsCommandAndItsReadyPattern() {
        var sockets = Set.of("go-delve", "julia-debugadapter", "ruby-rdbg", "vscode-js-debug");
        var templates = DAPTemplateManager.getInstance().getTemplates();
        assertContainsElements(templates.stream().map(DAPTemplate::getId).toList(), sockets);

        for (var template : templates) {
            var transport = UserDefinedDebugAdapterServerDefinition.inferTransport(template.getProgramArgs(),
                    template.getConnectTimeout(), template.getDebugServerReadyPattern());
            assertEquals(template.getId(), sockets.contains(template.getId())
                    ? UserDefinedDebugAdapterServerDefinition.SOCKET_AUTO
                    : UserDefinedTransport.STDIO, transport);
        }
        assertFalse("Go Delve's command takes no port: its ready pattern finds it",
                template("go-delve").getProgramArgs().contains(UserDefinedTransport.PORT_MACRO));
    }

    /**
     * The launch configurations of a template are in the order of their file names, whatever the order of the files
     * in its folder, since the New Debug Adapter Server dialog fills the first one of each debug mode.
     */
    public void testTheConfigurationsOfATemplateAreInTheOrderOfTheirFileNames() throws IOException {
        VirtualFile folder = myFixture.getTempDirFixture().findOrCreateDir("template");
        for (String name : List.of("launch.web.json", "attach.json", "launch.js.json", "template.json")) {
            String json = name.equals("template.json")
                    ? "{\"id\": \"ordered\", \"name\": \"Ordered\"}"
                    : "{\"name\": \"" + name + "\"}";
            WriteAction.runAndWait(() -> VfsUtil.saveText(folder.createChildData(this, name), json));
        }

        DAPTemplate template = DAPTemplateManager.getInstance().createDapTemplate(folder);

        assertNotNull(template);
        assertEquals(List.of("launch.js.json", "launch.web.json"), names(template, DebugMode.LAUNCH));
        assertEquals(List.of("attach.json"), names(template, DebugMode.ATTACH));
    }

    private static @NotNull DAPTemplate template(@NotNull String id) {
        DAPTemplate template = DAPTemplateManager.getInstance().findTemplateById(id);
        assertNotNull("The template " + id + " is bundled", template);
        return template;
    }

    private static @NotNull List<String> patterns(@NotNull DAPTemplate template) {
        return template.getFileTypeMappings().stream()
                .flatMap(mapping -> mapping.getFileNamePatterns() != null ? mapping.getFileNamePatterns().stream() : Stream.empty())
                .toList();
    }

    private static @NotNull List<String> names(@NotNull DAPTemplate template, @NotNull DebugMode mode) {
        return template.getLaunchConfigurations().stream()
                .filter(configuration -> configuration.getType() == mode)
                .map(LaunchConfiguration::getName)
                .toList();
    }
}
