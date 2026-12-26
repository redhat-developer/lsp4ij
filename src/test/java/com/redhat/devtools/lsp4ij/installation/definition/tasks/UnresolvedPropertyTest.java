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
                Map.of("command", print("cwd"), "workingDir", "${myDir}/bin"), Map.of("myDir", dir.toString()));
        var context = context(null);

        assertTrue(ServerInstallerManager.getInstance().install(installer, context), printed(context));
        assertTrue(Files.isDirectory(dir.resolve("bin")));
    }

    @Test
    public void testAnEnvironmentVariableInAPathIsAnErrorAsNothingReplacesIt() throws IOException {
        assertPathFails("my-server", "exec", Map.of("command", print("hello"), "workingDir", dir + "/${HOME}"),
                "workingDir", "${HOME}");
    }

    // --- Commands: only a property of LSP4IJ which is left is an error (#2869)

    @Test
    public void testExecWithAnUnresolvedPropertyOfLsp4ijInAnArgumentDoesNotRun() throws IOException {
        for (String property : List.of(SERVER_DIST, "${output.dir}")) {
            var context = context(null);
            var task = load(null, "run", "exec", Map.of("command", print("touch:" + dir + "/" + property + "/server")));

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
                "onFail", Map.of("exec", Map.of("name", "fallback", "command", print("fallback runs")))));
        var context = context(null);

        assertTrue(run(task, context), printed(context));
        assertTrue(printed(context).contains("fallback runs"), printed(context));
    }

    @Test
    public void testOtherTextInBracesOfACommandIsPassedOn() {
        var context = context(null);

        assertTrue(run(load(null, "run", "exec", Map.of("command", print("shell=${NOT_OF_LSP4IJ}"))), context), printed(context));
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

        assertTrue(ServerInstallerManager.getInstance().install(
                load("my-server", "run", "exec", Map.of("command", print("dist=" + SERVER_DIST))), context), printed(context));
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

    // --- Helpers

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
        assertEquals("The installer of My server has an error", failure.title());
        assertTrue(failure.content().contains("its " + key), failure.content());
        assertTrue(failure.content().contains("has " + property + ", which the installer doesn&#39;t have"), failure.content());
    }

    private void assertEmptyDir() throws IOException {
        try (Stream<Path> children = Files.list(dir)) {
            assertEquals(List.of(), children.toList());
        }
    }

    private static boolean run(@NotNull ServerInstallerDescriptor installer, @NotNull InstallerContext context) {
        assertNotNull(installer.getRun());
        return installer.getRun().execute(context);
    }

    private static @Nullable InstallerContext.StartFailure start(@Nullable String id, @NotNull Map<String, Object> task) {
        return ServerInstallerManager.checkStart(load(id, "start", "checkRuntime", task), null, "server", null, null,
                null, List::of);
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
