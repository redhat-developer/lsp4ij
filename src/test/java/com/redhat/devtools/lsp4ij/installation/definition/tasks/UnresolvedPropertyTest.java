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
package com.redhat.devtools.lsp4ij.installation.definition.tasks;

import com.google.gson.Gson;
import com.intellij.openapi.util.io.NioFiles;
import com.intellij.testFramework.TestApplicationManager;
import com.redhat.devtools.lsp4ij.installation.CommandLineUpdater;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerOutput;
import com.redhat.devtools.lsp4ij.installation.definition.PrintOutput;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerManager;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A task whose path has a property which the installer doesn't have, as a mistyped {@code ${serverDst}}, or
 * {@code ${serverDist}} in an installer without an {@code id}, fails and names the property, rather than using a folder
 * with that name (#2868). So does a task whose command has a property of LSP4IJ which the installer doesn't have
 * (#2869), while other text in {@code ${}} of a command, as {@code ${HOME}} or {@code ${port}}, stays the command's.
 */
public class UnresolvedPropertyTest {

    private static final String TYPO = "${serverDst}";
    private static final String SERVER_DIST = "${serverDist}";

    private static final List<String> NAMES = List.of("bin", "dir", "home", "name", "version", "installDir", "serverBin", "a", "z");

    private Path dir;

    // The tasks resolve the macros of their paths and commands with an application service
    @BeforeClass
    public static void initPlatform() {
        TestApplicationManager.getInstance();
    }

    @Before
    public void createDir() throws IOException {
        dir = Files.createTempDirectory("lsp4ij-unresolved-property");
    }

    @After
    public void deleteDir() throws IOException {
        NioFiles.deleteRecursively(dir);
    }

    // --- Paths: any property which is left is an error (#2868)

    @Test
    public void testExecWithAnUnknownPropertyInItsWorkingDirFails() throws IOException {
        assertPathFails(null, "exec", Map.of("command", print("hello"), "workingDir", dir + "/" + TYPO), "workingDir", TYPO);
    }

    @Test
    public void testExecOfAnInstallerWithoutIdFailsWithServerDistInItsWorkingDir() throws IOException {
        assertPathFails(null, "exec", Map.of("command", print("hello"), "workingDir", dir + "/" + SERVER_DIST),
                "workingDir", SERVER_DIST);
    }

    @Test
    public void testDownloadWithAnUnknownPropertyInItsDirFailsBeforeItDownloads() throws IOException {
        // An asset which doesn't exist: the download itself would fail with another message
        String url = dir.resolve("missing.txt").toUri().toString();

        String printed = assertPathFails("my-server", "download", Map.of("url", url,
                "output", Map.of("dir", dir + "/" + TYPO, "file", Map.of("name", "server.txt"))), "output.dir", TYPO);

        assertFalse(printed.contains("Downloading asset"), printed);
    }

    @Test
    public void testFileExistsWithAnUnknownPropertyFailsAndNamesIt() throws IOException {
        assertPathFails("my-server", "fileExists", Map.of("file", dir + "/" + TYPO + "/server"), "file", TYPO);
    }

    @Test
    public void testFileExistsWithAnUnknownPropertyInAGlobFailsAndNamesIt() throws IOException {
        assertPathFails("my-server", "fileExists", Map.of("file", dir + "/" + TYPO + "/server_*/server"), "file", TYPO);
    }

    @Test
    public void testCheckRuntimeWithAnUnknownPropertyInItsWorkingDirReportsTheInstaller() throws IOException {
        var failure = start("my-server", Map.of("command", print("hello"), "workingDir", dir + "/" + TYPO));

        assertInstallerError(failure, "workingDir", TYPO);
        assertEmptyDir();
    }

    @Test
    public void testAPathWithAPropertyOfTheInstallerIsUsed() {
        var installer = load("my-server", "run", "exec",
                Map.of("command", print("cwd"), "ignoreStderr", true, "workingDir", "${myDir}/bin"), Map.of("myDir", dir.toString()));
        var context = context(null);

        assertTrue(run(installer, context), printed(context));
        assertTrue(Files.isDirectory(dir.resolve("bin")));
    }

    @Test
    public void testAnEnvironmentVariableInAPathIsAnErrorAsNothingReplacesIt() throws IOException {
        assertPathFails("my-server", "exec", Map.of("command", print("hello"), "workingDir", dir + "/${HOME}"),
                "workingDir", "${HOME}");
    }

    @Test
    public void testAPropertyWithoutItsClosingBraceInAPathIsAnError() throws IOException {
        String expected = "has ${serverDist, which has no closing }";
        String path = dir + "/${serverDist/bin";
        var exec = context(null);
        assertFalse(run(load("my-server", "run", "exec", Map.of("command", print("hello"), "workingDir", path)), exec));
        assertTrue(printed(exec).contains(expected), printed(exec));

        var download = context(null);
        assertFalse(run(load("my-server", "run", "download", Map.of("url", "file:///missing.txt",
                "output", Map.of("dir", path, "file", Map.of("name", "server.txt")))), download));
        assertTrue(printed(download).contains(expected), printed(download));

        var fileExists = context(null);
        assertFalse(run(load("my-server", "run", "fileExists", Map.of("file", path)), fileExists));
        assertTrue(printed(fileExists).contains(expected), printed(fileExists));
        assertEmptyDir();

        // Before a property which is replaced, and at the end of the path
        assertEquals("${dist", fileExists.getUnresolvedPropertyOfPath("${dist/${serverDist}/bin"));
        assertEquals("${", fileExists.getUnresolvedPropertyOfPath("/bin/${"));
    }

    // --- Commands: only a property of LSP4IJ which is left is an error (#2869)

    @Test
    public void testExecWithAnUnresolvedPropertyOfLsp4ijInAnArgumentDoesNotRun() throws IOException {
        for (String property : List.of(SERVER_DIST, "${output.dir}", "${server.workingDir}", "${runtime.program}")) {
            var context = context(null);
            var task = load(null, "run", "exec", exec("touch:" + dir + "/" + property + "/server"));

            assertFalse(run(task, context), property);
            assertTrue(printed(context).contains("its command has " + property + ", which the installer doesn't have"),
                    printed(context));
            assertEmptyDir();
            assertTrue(context.getStatus().isEmpty(), "only the console says it");
        }
    }

    @Test
    public void testTheOnFailOfAnExecWithAnUnresolvedPropertyRuns() {
        var task = load(null, "run", "exec", Map.of("command", List.of(SERVER_DIST + "/server"),
                "onFail", Map.of("exec", Map.of("name", "fallback", "command", print("fallback runs"), "ignoreStderr", true))));
        var context = context(null);

        assertTrue(run(task, context), printed(context));
        assertTrue(printed(context).contains("its command has " + SERVER_DIST + ", which the installer doesn't have"),
                printed(context));
        assertTrue(printed(context).lines().anyMatch("fallback runs"::equals), printed(context));
    }

    @Test
    public void testOtherTextInBracesOfACommandIsPassedOn() {
        var context = context(null);

        assertTrue(run(load(null, "run", "exec", exec("shell=${NOT_OF_LSP4IJ}")), context), printed(context));
        assertTrue(printed(context).lines().anyMatch("shell=${NOT_OF_LSP4IJ}"::equals), printed(context));
        assertNull(start(null, Map.of("command", print("shell=${NOT_OF_LSP4IJ}"))));
    }

    @Test
    public void testCheckRuntimeOfAnInstallerWithoutIdReportsServerDistAsAnErrorOfTheInstaller() {
        assertInstallerError(start(null, Map.of("command", List.of(SERVER_DIST + "/bin/java", "-version"))),
                "command", SERVER_DIST);
    }

    @Test
    public void testServerDistOfAnInstallerWithIdIsReplacedInACommand() {
        var context = context(null);

        assertTrue(run(
                load("my-server", "run", "exec", exec("dist=" + SERVER_DIST)), context), printed(context));
        assertTrue(printed(context).lines().anyMatch(line -> line.startsWith("dist=") && line.endsWith("/.lsp4ij/lsp/my-server")),
                printed(context));
    }

    @Test
    public void testConfigureServerWithAnUnresolvedPropertyOfLsp4ijKeepsTheCommandOfTheServer() {
        for (String command : List.of(SERVER_DIST + "/server --stdio", "${output.dir}/${output.file.name}")) {
            var server = new Server("old");
            var context = context(server);

            assertFalse(run(load(null, "run", "configureServer", Map.of("command", command)), context), command);
            assertEquals("old", server.command);
            String property = command.substring(0, command.indexOf('}') + 1);
            assertTrue(printed(context).contains("has " + property + ", which the installer doesn't have"), printed(context));
        }
    }

    @Test
    public void testConfigureServerKeepsWhatIsReplacedLater() {
        for (String command : List.of("server --port ${port}", "java -jar ${input:installpath}")) {
            var server = new Server("old");

            assertTrue(run(load(null, "run", "configureServer", Map.of("command", command)), context(server)), command);
            assertEquals(command, server.command);
        }
    }

    @Test
    public void testAFileExistsWithAnUnknownPropertyRemovesTheFileOfAnEarlierCheck() {
        var context = context(null);
        context.putProperty("check.file", "earlier");

        assertFalse(run(load("my-server", "run", "fileExists", Map.of("file", dir + "/" + TYPO)), context));
        assertNull(context.getProperty("check.file"));
    }

    // --- A property whose value has another one

    @Test
    public void testAPropertyInTheValueOfAnotherOneIsReplacedWhateverTheirNames() {
        // Several names, as the order of the properties depends on them
        Map<String, Object> properties = new LinkedHashMap<>();
        StringBuilder argument = new StringBuilder("values=");
        for (String name : NAMES) {
            properties.put(name, SERVER_DIST + "/" + name);
            argument.append("${").append(name).append("},");
        }
        var context = context(null);

        assertTrue(run(load("my-server", "run", "exec", exec(argument.toString()), properties), context), printed(context));
        String values = printed(context).lines().filter(line -> line.startsWith("values=")).findFirst().orElseThrow();
        for (String name : NAMES) {
            assertTrue(values.contains("/.lsp4ij/lsp/my-server/" + name + ","), values);
        }
    }

    @Test
    public void testPropertiesWhichHaveEachOtherAreAnError() throws IOException {
        var context = context(null);
        var installer = load("my-server", "run", "exec",
                Map.of("command", print("hello"), "workingDir", dir + "/${one}"), Map.of("one", "${two}", "two", "${one}"));

        assertFalse(run(installer, context));
        assertTrue(printed(context).contains("workingDir '" + dir + "/${one}' has ${"), printed(context));
        assertEmptyDir();
    }

    @Test
    public void testAPropertyWhoseValueLeadsBackToItselfIsNotReportedAsMissing() throws IOException {
        // As one which tries a folder in the default ${serverDist}, which the installer then doesn't get
        for (var properties : List.of(Map.<String, Object>of("serverDist", "${serverDist}/v2"),
                Map.<String, Object>of("serverDist", "${dir}/v2", "dir", "${serverDist}"))) {
            var path = context(null);
            assertFalse(run(load("my-server", "run", "exec",
                    Map.of("command", print("hello"), "workingDir", dir + "/" + SERVER_DIST), properties), path));
            assertRefersBackToItself("workingDir '" + dir + "/" + SERVER_DIST + "'", path);

            var command = context(null);
            assertFalse(run(load("my-server", "run", "exec", exec("dist=" + SERVER_DIST), properties), command));
            assertRefersBackToItself("command", command);

            var server = context(new Server("old"));
            assertFalse(run(load("my-server", "run", "configureServer", Map.of("command", SERVER_DIST + "/server"),
                    properties), server));
            assertRefersBackToItself("command '" + SERVER_DIST + "/server'", server);
        }
        assertEmptyDir();
    }

    private static void assertRefersBackToItself(@NotNull String what, @NotNull InstallerContext context) {
        String printed = printed(context);
        assertTrue(printed.contains(what + " has " + SERVER_DIST
                + ", whose value has a property that refers back to itself"), printed);
        assertFalse(printed.contains("doesn't have"), printed);
    }

    @Test
    public void testAMissingServerDistSaysThatTheInstallerNeedsAnIdWhichCanBeAFolder() {
        String expected = "its command has " + SERVER_DIST
                + ", which the installer doesn't have: it needs an id which can be the name of a folder";
        for (String id : new String[]{null, "my server", "my-server.", "nul.server"}) {
            var context = context(null);

            assertFalse(run(load(id, "run", "exec", exec(SERVER_DIST)), context), id);
            assertTrue(printed(context).contains(expected), printed(context));
        }
        // Another property doesn't come from the id
        var context = context(null);
        assertFalse(run(load(null, "run", "exec", exec("${output.dir}")), context));
        assertFalse(printed(context).contains("needs an id"), printed(context));
    }

    @Test
    public void testPropertiesWhichAllHaveEachOtherStayAsTheyAre() {
        // Each replacement of a property which has the others would make the text longer, until the memory is full
        List<String> names = List.of("a", "b", "c", "d", "e", "f", "g", "h");
        var context = context(null);
        for (String name : names) {
            context.putProperty(name, names.stream().filter(other -> !other.equals(name))
                    .map(other -> "${" + other + "}").collect(Collectors.joining()));
        }
        context.putProperty("known", "value");

        String resolved = context.resolveValues("${a}/${known}");

        assertEquals("${a}/value".length(), resolved.length());
        assertEquals("${a}/value", resolved);
        assertEquals("${a}", context.getUnresolvedPropertyOfPath("${known}/${a}"));
    }

    @Test
    public void testAPropertyWhichSeveralValuesHaveIsReplacedOnce() {
        // Each has the next one twice: 2^28 times the last one otherwise
        var context = context(null);
        for (int i = 0; i < 28; i++) {
            context.putProperty("p" + i, "${p" + (i + 1) + "}${p" + (i + 1) + "}");
        }
        context.putProperty("p28", "");

        Duration timeout = Duration.ofSeconds(5);
        assertEquals("/end", assertTimeoutPreemptively(timeout, () -> context.resolveValues("${p0}/end")));
        assertNull(assertTimeoutPreemptively(timeout, () -> context.getUnresolvedPropertyOfPath("${p0}")));
    }

    @Test
    public void testAFileExistsOfAStartReportsThePropertyRatherThanTheMessageOfItsOnFail() throws IOException {
        var failure = startFileExists(Map.of("showMessage",
                Map.of("name", "Not installed", "content", "Install it")));
        assertNotNull(failure);
        assertEquals("The installer of My server (language server) has an error", failure.title());
        assertTrue(failure.content().contains("its file &#39;" + TYPO + "/server&#39; has " + TYPO
                + ", which the installer doesn&#39;t have"), failure.content());

        // An onFail which passes lets the server start
        Files.createFile(dir.resolve("server"));
        assertNull(startFileExists(Map.of("fileExists", Map.of("file", dir + "/server"))));
    }

    private static @Nullable InstallerContext.StartFailure startFileExists(@NotNull Map<String, Object> onFail) {
        return ServerInstallerManager.checkStart(load("my-server", "start", "fileExists",
                        Map.of("file", TYPO + "/server", "onFail", onFail)), null, "server", null, null, null,
                path -> {
                }, List::of);
    }

    @Test
    public void testAChainOfPropertiesIsReplaced() {
        var context = context(null);
        for (int i = 0; i < 20; i++) {
            context.putProperty("p" + i, "${p" + (i + 1) + "}/" + i);
        }
        context.putProperty("p20", "end");

        assertEquals("end/19/18/17/16/15/14/13/12/11/10/9/8/7/6/5/4/3/2/1/0", context.resolveValues("${p0}"));
    }

    @Test
    public void testThePropertiesInTheCommandOfTheServerAreReplacedWhateverTheirNames() {
        Map<String, Object> properties = new LinkedHashMap<>();
        StringBuilder argument = new StringBuilder("values=");
        for (String name : NAMES) {
            properties.put("output." + name, "value-" + name);
            argument.append("${output.").append(name).append("},");
        }
        var context = context(new Server(commandLine(print(argument.toString()))));

        assertTrue(run(load("my-server", "run", "exec", Map.of("command", "${server.command}", "ignoreStderr", true),
                properties), context), printed(context));
        String expected = NAMES.stream().map(name -> "value-" + name + ",").collect(Collectors.joining("", "values=", ""));
        assertTrue(printed(context).lines().anyMatch(expected::equals), printed(context));
    }

    @Test
    public void testTextInBracesOfTheCommandOfTheServerIsNotAnErrorOfTheInstaller() {
        var context = context(new Server(commandLine(print("level=${output.level}"))));

        assertTrue(run(load("my-server", "run", "exec", Map.of("command", "${server.command}", "ignoreStderr", true)),
                context), printed(context));
        assertTrue(printed(context).lines().anyMatch("level=${output.level}"::equals), printed(context));
    }

    // --- What the user sees

    @Test
    public void testAShowMessageDoesNotHideTheErrorOfTheInstallerBeforeAStart() {
        assertInstallerError(start(null, Map.of("command", List.of(SERVER_DIST + "/bin/java", "-version"),
                        "onFail", Map.of("showMessage", Map.of("name", "Java is missing", "content", "Install Java")))),
                "command", SERVER_DIST);
    }

    @Test
    public void testTheNotificationNamesThePropertyAndEscapesTheTextOfTheInstaller() {
        for (var task : Map.of("download", Map.<String, Object>of("url", "file:///missing.txt",
                        "output", Map.of("dir", "<b>/" + TYPO, "file", Map.of("name", "server.txt"))),
                "configureServer", Map.<String, Object>of("command", "<b>/${output.dir}")).entrySet()) {
            var context = context(new Server("old"));

            assertFalse(run(load("my-server", "run", task.getKey(), task.getValue()), context));
            assertEquals(1, context.getStatus().size(), task.getKey());
            String message = context.getStatus().get(0).message();
            assertTrue(message.contains("&lt;b&gt;/${"), message);
            assertTrue(message.contains(", which the installer doesn&#39;t have"), message);
            assertTrue(printed(context).contains("<b>/${"), printed(context));
        }
    }

    @Test
    public void testTheErrorOfAnExecWithoutANameSaysWhichTaskItIs() {
        var context = context(null);
        var installer = ServerInstallerManager.getInstance().loadInstaller("""
                {"name": "My server", "run": {"exec": {"command": ["${serverDist}/server"]}}}""",
                ServerInstallerDescriptor.ServerKind.LANGUAGE_SERVER);

        assertFalse(run(installer, context));
        assertTrue(printed(context).contains("The step 'exec' can't run"), printed(context));
    }

    // --- Helpers

    private static @NotNull Map<String, Object> exec(@NotNull String argument) {
        // A JVM can write on its standard error, as with JAVA_TOOL_OPTIONS
        return Map.of("command", print(argument), "ignoreStderr", true);
    }

    private static @NotNull String commandLine(@NotNull List<String> command) {
        return command.stream().map(argument -> '"' + argument + '"').collect(Collectors.joining(" "));
    }

    /**
     * Asserts that the given task fails, that its error names the given key and property, and that it creates nothing.
     *
     * @return what the task printed.
     */
    private @NotNull String assertPathFails(@Nullable String id, @NotNull String type, @NotNull Map<String, Object> task,
                                            @NotNull String key, @NotNull String property) throws IOException {
        var context = context(null);

        assertFalse(run(load(id, "run", type, task), context));
        String printed = printed(context);
        assertTrue(printed.contains(key + " '"), printed);
        assertTrue(printed.contains("' has " + property + ", which the installer doesn't have"), printed);
        assertEmptyDir();
        return printed;
    }

    private static void assertInstallerError(@Nullable InstallerContext.StartFailure failure, @NotNull String key,
                                             @NotNull String property) {
        assertNotNull(failure);
        assertEquals("The installer of My server (language server) has an error", failure.title());
        assertTrue(failure.content().contains("its " + key), failure.content());
        assertTrue(failure.content().contains("has " + property + ", which the installer doesn&#39;t have"), failure.content());
    }

    private void assertEmptyDir() throws IOException {
        try (Stream<Path> children = Files.list(dir)) {
            assertEquals(List.of(), children.toList());
        }
    }

    private static boolean run(@NotNull ServerInstallerDescriptor installer, @NotNull InstallerContext context) {
        // As an installation, which gives the tasks the properties of the installer, as ${serverDist} of one with an id
        return ServerInstallerManager.getInstance().install(installer, context);
    }

    private static @Nullable InstallerContext.StartFailure start(@Nullable String id, @NotNull Map<String, Object> task) {
        return ServerInstallerManager.checkStart(load(id, "start", "checkRuntime", task), null, "server", null, null,
                null, path -> {
                }, List::of);
    }

    private static @NotNull ServerInstallerDescriptor load(@Nullable String id, @NotNull String section,
                                                           @NotNull String type, @NotNull Map<String, Object> task) {
        return load(id, section, type, task, Map.of());
    }

    private static @NotNull ServerInstallerDescriptor load(@Nullable String id, @NotNull String section,
                                                           @NotNull String type, @NotNull Map<String, Object> task,
                                                           @NotNull Map<String, Object> properties) {
        Map<String, Object> named = new LinkedHashMap<>(task);
        named.put("name", "Step");
        Map<String, Object> json = new LinkedHashMap<>();
        if (id != null) {
            json.put("id", id);
        }
        json.put("name", "My server");
        json.put("properties", properties);
        json.put(section, Map.of(type, named));
        return ServerInstallerManager.getInstance().loadInstaller(new Gson().toJson(json),
                ServerInstallerDescriptor.ServerKind.LANGUAGE_SERVER);
    }

    private static @NotNull InstallerContext context(@Nullable CommandLineUpdater server) {
        var context = new InstallerContext(null, InstallerContext.InstallerAction.RUN);
        context.setShowNotification(false);
        if (server != null) {
            context.setCommandLineUpdater(server);
        }
        return context;
    }

    private static @NotNull String printed(@NotNull InstallerContext context) {
        return context.getOutput().getPrinted().stream().map(InstallerOutput.PrintedText::text).collect(Collectors.joining());
    }

    /**
     * Returns the command which runs {@link PrintOutput} with the given arguments, with the Java of the test.
     */
    private static @NotNull List<String> print(@NotNull String... arguments) {
        try {
            Path classes = Path.of(PrintOutput.class.getResource("PrintOutput.class").toURI());
            for (int i = PrintOutput.class.getName().split("\\.").length; i > 0; i--) {
                classes = classes.getParent();
            }
            List<String> command = new ArrayList<>(List.of(ProcessHandle.current().info().command().orElseThrow(),
                    "-cp", classes.toString(), PrintOutput.class.getName()));
            command.addAll(List.of(arguments));
            return command;
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final class Server implements CommandLineUpdater {

        private String command;

        private Server(@NotNull String command) {
            this.command = command;
        }

        @Override
        public String getCommandLine() {
            return command;
        }

        @Override
        public void setCommandLine(String commandLine) {
            command = commandLine;
        }
    }
}
