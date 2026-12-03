/*******************************************************************************
 * Copyright (c) 2024 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.server.definition.launching;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.util.EnvironmentUtil;
import com.intellij.util.io.IdeUtilIoBundle;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.server.CannotStartProcessException;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tests for {@link CommandUtils}.
 */
public class CommandUtilsTest {

    @Test
    public void testCommand() {
        assertCommand("foo bar",
                "foo",
                "bar"
        );
    }

    @Test
    public void testCommandWithSpaces() {
        assertCommand("foo",
                "foo");
        assertCommand("foo bar",
                "foo",
                "bar");
        assertCommand("foo   bar",
                "foo",
                "bar");
        assertCommand("   foo   bar   ",
                "foo",
                "bar");
    }

    @Test
    public void testGolpsCommand() {
        assertCommand("sh -c gopls -mode=stdio",
                "sh",
                "-c",
                "gopls",
                "-mode=stdio"
        );
    }

    @Test
    public void testGolpsCommandWithSpaces() {
        assertCommand("    sh    -c    gopls    -mode=stdio",
                "sh",
                "-c",
                "gopls",
                "-mode=stdio"
        );
    }

    @Test
    public void testCommandWithQuote() {
        assertCommand("    \"C:\\Users\\USERNAME\\A FOLDER WITH SPACE\\node_modules/.bin/typescript-language-server.cmd\"    --stdio   ",
                "C:\\Users\\USERNAME\\A FOLDER WITH SPACE\\node_modules/.bin/typescript-language-server.cmd",
                "--stdio"
        );
    }

    // The inputs of the command, which the user or the installer fills in (#2368)
    private static final UserDefinedInput INSTALL_PATH = new UserDefinedInput("installpath", "Path to the camel-lsp-server JAR", false, true);
    private static final UserDefinedInput JAVA_HOME = new UserDefinedInput("javahome", "Path to the JDK", false, false);
    private static final UserDefinedInput DEFINITIONS = new UserDefinedInput("definitions", "Path to globalTypes.d.luau", true, false);
    private static final UserDefinedInput DOCS = new UserDefinedInput("docs", "Path to en-us.json", true, false);
    private static final List<UserDefinedInput> INPUTS = List.of(INSTALL_PATH, JAVA_HOME, DEFINITIONS, DOCS);

    @Test
    public void testAnInputIsReplacedWithItsValue() {
        Assertions.assertEquals("java -jar /opt/camel/camel-lsp-server.jar --log=/tmp/camel.log",
                CommandUtils.resolveInputs("java -jar ${input:installpath} --log=/tmp/camel.log", INPUTS,
                        Map.of("installpath", "/opt/camel/camel-lsp-server.jar")));
        // An input which the command takes twice, and a value with what a regular expression would take for a group
        Assertions.assertEquals("C:\\jdk\\$1/bin/java -Djava.home=C:\\jdk\\$1",
                CommandUtils.resolveInputs("${input:javahome}/bin/java -Djava.home=${input:javahome}", INPUTS,
                        Map.of("javahome", "C:\\jdk\\$1")));
    }

    @Test
    public void testAnArgumentWhichTakesAnEmptyOptionalInputIsLeftOut() {
        String command = "luau-lsp lsp --definitions=${input:definitions} --docs=${input:docs}";

        Assertions.assertEquals("luau-lsp lsp --docs=en-us.json",
                CommandUtils.resolveInputs(command, INPUTS, Map.of("docs", "en-us.json")));
        Assertions.assertEquals("luau-lsp lsp", CommandUtils.resolveInputs(command, INPUTS, Map.of()));
        // Only spaces count as empty
        Assertions.assertEquals("luau-lsp lsp", CommandUtils.resolveInputs(command, INPUTS, Map.of("definitions", "  ")));
    }

    @Test
    public void testAnArgumentInQuotesWhichTakesAnEmptyOptionalInputIsLeftOutWithItsQuotes() {
        String command = "\"/Users/Jane Doe/luau-lsp\" lsp \"--definitions=${input:definitions}\" \"--docs=${input:docs}\"";

        String resolved = CommandUtils.resolveInputs(command, INPUTS, Map.of("docs", "/Users/Jane Doe/en-us.json"));

        Assertions.assertEquals("\"/Users/Jane Doe/luau-lsp\" lsp \"--docs=/Users/Jane Doe/en-us.json\"", resolved);
        // A value with a space stays one argument in the quotes
        Assertions.assertEquals(List.of("/Users/Jane Doe/luau-lsp", "lsp", "--docs=/Users/Jane Doe/en-us.json"),
                CommandUtils.createCommands(resolved));
        // An argument in quotes with a space is left out whole
        Assertions.assertEquals("luau-lsp lsp --strict",
                CommandUtils.resolveInputs("luau-lsp lsp \"--definitions=C:/Program Files/Luau/${input:definitions}\" --strict",
                        INPUTS, Map.of()));
    }

    @Test
    public void testTheCommandKeepsItsSpacingWhenAnArgumentIsLeftOut() {
        Assertions.assertEquals("  luau-lsp   lsp ",
                CommandUtils.resolveInputs("  ${input:definitions} luau-lsp   lsp --docs=${input:docs} ", INPUTS, Map.of()));
    }

    @Test
    public void testAValueKeepsItsMacrosForTheExpansionOfTheCommand() {
        Assertions.assertEquals("luau-lsp lsp \"--definitions=$USER_HOME$/luau/globalTypes.d.luau\"",
                CommandUtils.resolveInputs("luau-lsp lsp \"--definitions=${input:definitions}\"", INPUTS,
                        Map.of("definitions", "$USER_HOME$/luau/globalTypes.d.luau")));
    }

    @Test
    public void testACommandWithoutInputsStaysAsItIs() {
        String command = "  node \"server.js\"   --stdio ";
        Assertions.assertSame(command, CommandUtils.resolveInputs(command, List.of(), Map.of()));
        // ${port} and ${instanceRoot} aren't inputs
        Assertions.assertEquals("server --port=${port} ${instanceRoot}",
                CommandUtils.resolveInputs("server --port=${port} ${instanceRoot}", INPUTS, Map.of()));
    }

    @Test
    public void testAnEmptyRequiredInputRefusesTheStart() {
        var refused = Assertions.assertThrows(CannotStartProcessException.class,
                () -> CommandUtils.resolveInputs("${input:javahome}/bin/java -jar server.jar", INPUTS, Map.of("javahome", " ")));
        Assertions.assertEquals(LanguageServerBundle.message("language.server.input.empty", JAVA_HOME.description()),
                refused.getMessage());
        Assertions.assertTrue(refused.getMessage().contains("Path to the JDK"), refused.getMessage());
    }

    @Test
    public void testAnEmptyInputWhichTheInstallerSetsRefusesTheStart() {
        var refused = Assertions.assertThrows(CannotStartProcessException.class,
                () -> CommandUtils.resolveInputs("java -jar ${input:installpath}", INPUTS, Map.of()));
        Assertions.assertEquals(LanguageServerBundle.message("language.server.input.empty.installer", INSTALL_PATH.description()),
                refused.getMessage());
    }

    @Test
    public void testAnInputWhichTheLanguageServerDoesNotHaveRefusesTheStart() {
        var refused = Assertions.assertThrows(CannotStartProcessException.class,
                () -> CommandUtils.resolveInputs("server --config=${input:config}", INPUTS, Map.of()));
        Assertions.assertEquals(LanguageServerBundle.message("language.server.input.undeclared", "${input:config}"),
                refused.getMessage());
    }

    @Test
    public void testThePreviewKeepsTheInputsWhichCanNotBeReplaced() {
        Assertions.assertEquals("java -jar ${input:installpath} --config=${input:config}",
                CommandUtils.withInputs("java -jar ${input:installpath} --config=${input:config} --definitions=${input:definitions}",
                        INPUTS, Map.of()));
    }

    @Test
    public void testTheInputsWhichACommandTakes() {
        Assertions.assertEquals(List.of("installpath", "definitions", ""),
                List.copyOf(CommandUtils.getInputReferences("java -jar ${input:installpath} ${input:definitions} ${input:installpath} ${input:}")));
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    public void testOnWindowsAUserVariableReplacesTheSystemVariableOfTheSameNameInAnotherCase() {
        String systemName = systemPathName();
        String userName = otherCase(systemName);

        GeneralCommandLine cmd = CommandUtils.createCommandLine("node server.js", null, Map.of(userName, "user-path"), true);

        // Windows ignores the case of a name: there is one variable, which the user's replaces
        Assertions.assertEquals(1, pathNames(cmd));
        Assertions.assertEquals("user-path", cmd.getEnvironment().get(systemName));
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    public void testOutsideWindowsAUserVariableInAnotherCaseIsASecondVariable() {
        String systemName = systemPathName();
        String userName = otherCase(systemName);

        GeneralCommandLine cmd = CommandUtils.createCommandLine("node server.js", null, Map.of(userName, "user-path"), true);

        Assertions.assertEquals(2, pathNames(cmd));
        Assertions.assertEquals("user-path", cmd.getEnvironment().get(userName));
        Assertions.assertEquals(EnvironmentUtil.getEnvironmentMap().get(systemName), cmd.getEnvironment().get(systemName));
    }

    @Test
    public void testCreateCommandLineWithWorkingDirectory() {
        GeneralCommandLine cmd = CommandUtils.createCommandLine("node server.js", "C:/test/dir", Collections.emptyMap(), false);
        Assertions.assertNotNull(cmd.getWorkDirectory());
        Assertions.assertEquals(new File("C:/test/dir").getAbsolutePath(), cmd.getWorkDirectory().getAbsolutePath());
    }

    @Test
    public void testCreateCommandLineWithNullOrBlankWorkingDirectory() {
        GeneralCommandLine cmdNull = CommandUtils.createCommandLine("node server.js", null, Collections.emptyMap(), false);
        Assertions.assertNull(cmdNull.getWorkDirectory());

        GeneralCommandLine cmdBlank = CommandUtils.createCommandLine("node server.js", "   ", Collections.emptyMap(), false);
        Assertions.assertNull(cmdBlank.getWorkDirectory());
    }

    @Test
    public void testIncludeParentEnvironmentTruePreservesParentVars() {
        Map<String, String> userEnv = Map.of("USER_VAR", "user_val");
        GeneralCommandLine cmd = CommandUtils.createCommandLine("node server.js", "C:/test/dir", userEnv, true);
        Assertions.assertEquals(GeneralCommandLine.ParentEnvironmentType.CONSOLE, cmd.getParentEnvironmentType());
        Assertions.assertEquals("user_val", cmd.getEnvironment().get("USER_VAR"));
        Assertions.assertFalse(cmd.getEnvironment().isEmpty());
    }

    @Test
    public void testUserEnvironmentVariablesOverrideSystemEnvironmentVariables() {
        Map<String, String> userEnv = Map.of("PATH", "custom-path-override");
        GeneralCommandLine cmd = CommandUtils.createCommandLine("node server.js", null, userEnv, true);
        Assertions.assertEquals("custom-path-override", cmd.getEnvironment().get("PATH"));
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    public void testOnWindowsAUserVariableOverridesTheSystemVariableWhateverTheCaseOfItsName() {
        Map<String, String> userEnv = Map.of("path", "custom-path-override");
        GeneralCommandLine cmd = CommandUtils.createCommandLine("node server.js", null, userEnv, true);
        Assertions.assertEquals("custom-path-override", cmd.getEnvironment().get("path"));
        Assertions.assertEquals("custom-path-override", cmd.getEnvironment().get("PATH"));
        Assertions.assertEquals("custom-path-override", cmd.getEnvironment().get("Path"));
    }

    @Test
    public void testWithoutTheSystemVariablesTheProcessStillInheritsTheIdeEnvironment() {
        // As on main: the system variables aren't copied into the command line, but its process inherits them
        Map<String, String> userEnv = Map.of("USER_VAR", "user_val");
        GeneralCommandLine cmd = CommandUtils.createCommandLine("node server.js", "C:/test/dir", userEnv, false);
        Assertions.assertEquals(GeneralCommandLine.ParentEnvironmentType.CONSOLE, cmd.getParentEnvironmentType());
        Assertions.assertEquals(userEnv, cmd.getEnvironment());
    }

    @Test
    public void testTheExecutableIsLookedUpInTheEnvironmentTheProcessGets() throws Exception {
        Path directory = Files.createTempDirectory("tool-dir");
        try {
            Path tool = createTool(directory);
            // Adds the directory to the PATH when the environment is set up, as a CommandLineEnvCustomizer does for
            // the working directory of a process since 2025.1
            GeneralCommandLine commandLine = withDirectoryInPath(new GeneralCommandLine(tool.getFileName().toString()), directory)
                    .withWorkDirectory(directory.toFile());

            CommandUtils.resolveExecutable(commandLine);

            Assertions.assertEquals(tool.toFile().getCanonicalPath(), new File(commandLine.getExePath()).getCanonicalPath());
        } finally {
            FileUtil.delete(directory.toFile());
        }
    }

    @Test
    public void testACommandLineWithoutAWorkingDirectoryIsLeftAsItIs() throws Exception {
        Path directory = Files.createTempDirectory("tool-dir");
        try {
            Path tool = createTool(directory);
            GeneralCommandLine commandLine = withDirectoryInPath(new GeneralCommandLine(tool.getFileName().toString()), directory);

            CommandUtils.resolveExecutable(commandLine);

            // No directory to take the environment from: the platform looks it up when the process starts, as before
            Assertions.assertEquals(tool.getFileName().toString(), commandLine.getExePath());
        } finally {
            FileUtil.delete(directory.toFile());
        }
    }

    @Test
    public void testAnExecutableGivenWithItsPathIsNotLookedUp() {
        String executable = new File("bin", "tool").getPath();
        GeneralCommandLine commandLine = new GeneralCommandLine(executable)
                .withWorkDirectory(System.getProperty("java.io.tmpdir"));

        CommandUtils.resolveExecutable(commandLine);

        Assertions.assertEquals(executable, commandLine.getExePath());
    }

    @Test
    public void testACommandWithoutPartsIsLeftToThePlatformWithAWorkingDirectory() {
        String workingDirectory = System.getProperty("java.io.tmpdir");

        // As before the lookup: the platform reports the missing executable when the process starts
        GeneralCommandLine commandLine = CommandUtils.createCommandLine("\"\"", workingDirectory, Map.of(), true);
        assertNoExecutable(commandLine);

        GeneralCommandLine withoutExecutable = new GeneralCommandLine().withWorkDirectory(workingDirectory);
        Assertions.assertDoesNotThrow(() -> CommandUtils.resolveExecutable(withoutExecutable));
        assertNoExecutable(withoutExecutable);
    }

    @Test
    public void testAnExecutableGivenWithAPathWithForwardSlashesIsNotLookedUp() throws Exception {
        Path directory = Files.createTempDirectory("tool-dir");
        try {
            // A tool of the same relative path under a directory of the PATH, which Windows mustn't start instead
            Files.createDirectories(directory.resolve("bin"));
            createTool(directory.resolve("bin"));
            GeneralCommandLine commandLine = new GeneralCommandLine("bin/lsp4ij-tool")
                    .withEnvironment("PATH", directory.toString())
                    .withWorkDirectory(System.getProperty("java.io.tmpdir"));

            CommandUtils.resolveExecutable(commandLine);

            Assertions.assertEquals("bin/lsp4ij-tool", commandLine.getExePath());
        } finally {
            FileUtil.delete(directory.toFile());
        }
    }

    @Test
    public void testAnExecutableThatIsNotInThePathIsLeftAsItIs() {
        GeneralCommandLine commandLine = new GeneralCommandLine("lsp4ij-no-such-tool")
                .withEnvironment("PATH", System.getProperty("java.io.tmpdir"))
                .withWorkDirectory(System.getProperty("java.io.tmpdir"));

        CommandUtils.resolveExecutable(commandLine);

        Assertions.assertEquals("lsp4ij-no-such-tool", commandLine.getExePath());
    }

    @Test
    public void testThePathLookupTakesTheExecutableOfTheFirstDirectoryWhichHasOne() throws Exception {
        Path empty = Files.createTempDirectory("empty");
        Path first = Files.createTempDirectory("first");
        Path second = Files.createTempDirectory("second");
        try {
            Path tool = createTool(first, "first");
            createTool(second, "second");
            String path = String.join(File.pathSeparator, empty.toString(), first.toString(), second.toString());

            assertSameFile(tool, CommandUtils.findInPath(tool.getFileName().toString(), path));
        } finally {
            FileUtil.delete(empty.toFile());
            FileUtil.delete(first.toFile());
            FileUtil.delete(second.toFile());
        }
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    public void testThePathLookupSkipsAFileOfTheNameThatCannotBeExecuted() throws Exception {
        Path first = Files.createTempDirectory("not-executable");
        Path second = Files.createTempDirectory("executable");
        try {
            Path notExecutable = first.resolve("lsp4ij-tool");
            Files.writeString(notExecutable, "#!/bin/sh\necho first");
            Assertions.assertTrue(notExecutable.toFile().setExecutable(false));
            Path tool = createTool(second, "second");

            assertSameFile(tool, CommandUtils.findInPath("lsp4ij-tool", first + File.pathSeparator + second));
        } finally {
            FileUtil.delete(first.toFile());
            FileUtil.delete(second.toFile());
        }
    }

    @Test
    public void testThePathLookupSkipsARelativeDirectory() throws Exception {
        // A directory that the PATH gives relative to the current one, which also holds the tool
        Path relative = Files.createTempDirectory(Path.of(""), "lsp4ij-tool-dir");
        try {
            Path tool = createTool(relative);
            String name = tool.getFileName().toString();

            Assertions.assertNull(CommandUtils.findInPath(name, relative.toString()));
            assertSameFile(tool, CommandUtils.findInPath(name, relative + File.pathSeparator + relative.toAbsolutePath()));
        } finally {
            FileUtil.delete(relative.toFile());
        }
    }

    @Test
    public void testACommandLineWithAWorkingDirectoryLooksUpItsExecutable() throws Exception {
        Path directory = Files.createTempDirectory("tool-dir");
        try {
            Path tool = createTool(directory);
            String path = directory + File.pathSeparator + Objects.requireNonNullElse(System.getenv("PATH"), "");
            Map<String, String> environment = Map.of("PATH", path);

            GeneralCommandLine withoutWorkingDirectory = CommandUtils.createCommandLine(
                    tool.getFileName().toString(), null, environment, true);
            GeneralCommandLine withWorkingDirectory = CommandUtils.createCommandLine(
                    tool.getFileName().toString(), directory.toString(), environment, true);

            // Without a working directory, the platform looks it up when the process starts, as before
            Assertions.assertEquals(tool.getFileName().toString(), withoutWorkingDirectory.getExePath());
            // With one, it is looked up as the process starts, in the environment that the process gets there
            Assertions.assertEquals(tool.getFileName().toString(), withWorkingDirectory.getExePath());
            Assertions.assertEquals("ok", run(withWorkingDirectory));
            assertSameFile(tool, new File(withWorkingDirectory.getExePath()));
        } finally {
            FileUtil.delete(directory.toFile());
        }
    }

    @Test
    public void testTheWindowsLookupTriesTheExtensionsOfPathextForANameWithoutOne() throws Exception {
        Path directory = Files.createTempDirectory("tool-dir");
        try {
            // As Node.js ships npx: a shell script without an extension, which Windows can't start, next to npx.cmd
            createFile(directory, "lsp4ij-tool");
            Path cmd = createFile(directory, "lsp4ij-tool.cmd");

            File found = CommandUtils.findInWindowsPath("lsp4ij-tool", directory.toString(), ".COM;.EXE;.BAT;.CMD");

            assertSameFile(cmd, found);
        } finally {
            FileUtil.delete(directory.toFile());
        }
    }

    @Test
    public void testTheWindowsLookupGoesThroughThePathBeforeTheOrderOfPathext() throws Exception {
        Path first = Files.createTempDirectory("tool-dir");
        Path second = Files.createTempDirectory("tool-dir");
        try {
            Path cmd = createFile(first, "lsp4ij-tool.cmd");
            createFile(second, "lsp4ij-tool.exe");

            File found = CommandUtils.findInWindowsPath("lsp4ij-tool", first + File.pathSeparator + second, ".EXE;.CMD");

            assertSameFile(cmd, found);
        } finally {
            FileUtil.delete(first.toFile());
            FileUtil.delete(second.toFile());
        }
    }

    @Test
    public void testTheWindowsLookupTriesTheExtensionsOfADirectoryInTheOrderOfPathext() throws Exception {
        Path directory = Files.createTempDirectory("tool-dir");
        try {
            createFile(directory, "lsp4ij-tool.cmd");
            Path exe = createFile(directory, "lsp4ij-tool.exe");

            File found = CommandUtils.findInWindowsPath("lsp4ij-tool", directory.toString(), ".EXE;.CMD");

            assertSameFile(exe, found);
        } finally {
            FileUtil.delete(directory.toFile());
        }
    }

    @Test
    public void testTheWindowsLookupTakesANameWithAnExecutableExtensionAsItIs() throws Exception {
        Path directory = Files.createTempDirectory("tool-dir");
        try {
            Path cmd = createFile(directory, "lsp4ij-tool.cmd");
            createFile(directory, "lsp4ij-tool.cmd.exe");

            File found = CommandUtils.findInWindowsPath("lsp4ij-tool.cmd", directory.toString(), ".EXE;.CMD");

            assertSameFile(cmd, found);
        } finally {
            FileUtil.delete(directory.toFile());
        }
    }

    @Test
    public void testTheWindowsLookupWithoutPathextTriesTheDefaultExtensions() throws Exception {
        Path directory = Files.createTempDirectory("tool-dir");
        try {
            Path bat = createFile(directory, "lsp4ij-tool.bat");

            File found = CommandUtils.findInWindowsPath("lsp4ij-tool", directory.toString(), null);

            assertSameFile(bat, found);
        } finally {
            FileUtil.delete(directory.toFile());
        }
    }

    @Test
    public void testTheWindowsLookupFindsNoFileWithoutAnExtension() throws Exception {
        Path directory = Files.createTempDirectory("tool-dir");
        try {
            createFile(directory, "lsp4ij-tool");

            Assertions.assertNull(CommandUtils.findInWindowsPath("lsp4ij-tool", directory.toString(), ".EXE;.CMD"));
        } finally {
            FileUtil.delete(directory.toFile());
        }
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    public void testOnWindowsACommandWithoutItsExtensionIsLookedUpInTheEnvironmentTheProcessGets() throws Exception {
        Path directory = Files.createTempDirectory("tool-dir");
        try {
            createFile(directory, "lsp4ij-tool");
            Path bat = createTool(directory);
            // As a CommandLineEnvCustomizer does for the working directory of a process since 2025.1
            GeneralCommandLine commandLine = withDirectoryInPath(new GeneralCommandLine("lsp4ij-tool"), directory)
                    .withWorkDirectory(directory.toFile());

            CommandUtils.resolveExecutable(commandLine);

            assertSameFile(bat, new File(commandLine.getExePath()));
        } finally {
            FileUtil.delete(directory.toFile());
        }
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    public void testOnWindowsTheScriptFoundForACommandWithoutItsExtensionStarts() throws Exception {
        Path directory = Files.createTempDirectory("tool-dir");
        try {
            // Windows can't start the script without an extension, so the .bat next to it must be the one that starts
            createFile(directory, "lsp4ij-tool");
            createTool(directory);
            String path = directory + File.pathSeparator + Objects.requireNonNullElse(System.getenv("PATH"), "");
            GeneralCommandLine commandLine = CommandUtils.createCommandLine("lsp4ij-tool", directory.toString(),
                    Map.of("PATH", path), true);

            Assertions.assertEquals("ok", run(commandLine));
        } finally {
            FileUtil.delete(directory.toFile());
        }
    }

    private static String systemPathName() {
        return EnvironmentUtil.getEnvironmentMap().keySet().stream()
                .filter(name -> name.equalsIgnoreCase("PATH"))
                .findFirst()
                .orElseThrow();
    }

    private static String otherCase(String pathName) {
        return pathName.equals("PATH") ? "Path" : "PATH";
    }

    private static long pathNames(GeneralCommandLine cmd) {
        return cmd.getEnvironment().keySet().stream().filter(name -> name.equalsIgnoreCase("PATH")).count();
    }

    private static Path createFile(Path directory, String name) throws Exception {
        Path file = Files.writeString(directory.resolve(name), "");
        Assertions.assertTrue(file.toFile().setExecutable(true));
        return file;
    }

    /**
     * Asserts that the command line still has no executable: starting it fails with the platform's "executable not
     * specified", and not as a missing working directory, or as an executable that the lookup set and that fails to
     * start. Asking for the executable itself throws, as {@link GeneralCommandLine#getExePath()} is {@code @NotNull}.
     */
    private static void assertNoExecutable(GeneralCommandLine commandLine) {
        ExecutionException failure = Assertions.assertThrows(ExecutionException.class, commandLine::createProcess);
        Assertions.assertEquals(IdeUtilIoBundle.message("run.configuration.error.executable.not.specified"),
                failure.getMessage());
    }

    static void assertSameFile(Path expected, File actual) throws Exception {
        Assertions.assertNotNull(actual);
        Assertions.assertEquals(expected.toFile().getCanonicalPath(), actual.getCanonicalPath());
    }

    /**
     * Starts the process of the command line and returns what it prints.
     */
    static String run(GeneralCommandLine commandLine) throws Exception {
        Process process = commandLine.createProcess();
        try {
            return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        } finally {
            Assertions.assertTrue(process.waitFor(30, TimeUnit.SECONDS), "The process must end");
        }
    }

    /**
     * Returns a command line whose environment, once set up, has the directory in front of its PATH, as a
     * CommandLineEnvCustomizer does for the working directory of a process since 2025.1.
     */
    public static GeneralCommandLine withDirectoryInPath(GeneralCommandLine commandLine, Path directory) {
        return new GeneralCommandLine(commandLine) {
            @Override
            protected void setupEnvironment(@NotNull Map<String, String> environment) {
                super.setupEnvironment(environment);
                putInFrontOfPath(environment, directory);
            }
        };
    }

    /**
     * Returns a command line as LSP4IJ creates it, whose environment, once set up, has the directory in front of its
     * PATH, as a CommandLineEnvCustomizer does for the working directory of a process since 2025.1, and which counts
     * the customizations of its environment.
     */
    public static GeneralCommandLine customizedCommandLine(List<String> command, Path directory, AtomicInteger customizations) {
        return new WorkingDirectoryCommandLine(command) {
            @Override
            protected void setupEnvironment(@NotNull Map<String, String> environment) {
                super.setupEnvironment(environment);
                customizations.incrementAndGet();
                putInFrontOfPath(environment, directory);
            }
        };
    }

    /**
     * Puts the directory in front of the PATH of the environment, whose name Windows compares without its case, and
     * whose case the environment of a ProcessBuilder keeps.
     */
    private static void putInFrontOfPath(Map<String, String> environment, Path directory) {
        String name = environment.keySet().stream()
                .filter(variable -> SystemInfo.isWindows ? variable.equalsIgnoreCase("PATH") : variable.equals("PATH"))
                .findFirst()
                .orElse("PATH");
        String path = environment.get(name);
        environment.put(name, path != null ? directory + File.pathSeparator + path : directory.toString());
    }

    public static Path createTool(Path directory) throws Exception {
        return createTool(directory, "ok");
    }

    /**
     * Creates the tool {@code lsp4ij-tool} in the directory, which prints the output.
     */
    public static Path createTool(Path directory, String output) throws Exception {
        Path tool = directory.resolve(SystemInfo.isWindows ? "lsp4ij-tool.bat" : "lsp4ij-tool");
        Files.writeString(tool, SystemInfo.isWindows ? "@echo off\r\necho " + output : "#!/bin/sh\necho " + output);
        Assertions.assertTrue(tool.toFile().setExecutable(true));
        return tool;
    }

    private static void assertCommand(String command, String... expected) {
        List<String> actual = CommandUtils.createCommands(command);
        Assertions.assertArrayEquals(expected, actual.toArray());
    }
}
