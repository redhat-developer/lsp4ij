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
package com.redhat.devtools.lsp4ij.settings.runtimes;

import com.google.gson.JsonParser;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.project.ProjectUtil;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.ui.ComponentUtil;
import com.intellij.ui.components.ActionLink;
import com.intellij.util.EnvironmentUtil;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.RuntimeLookup;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.RuntimeLookup.State;
import com.redhat.devtools.lsp4ij.installation.download.InstalledRuntimes;
import com.redhat.devtools.lsp4ij.installation.download.NodejsInstallation;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.settings.LanguageServerView;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import javax.swing.JPanel;
import java.awt.Component;
import java.awt.event.HierarchyEvent;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.intellij.openapi.util.text.StringUtil.escapeXmlEntities;

/**
 * The page Runtimes lists the runtimes which the language servers and debug adapters of the project need, as each of
 * them gets it, with its PATH and in its directory, and whether they support its version (#3007).
 */
public class RuntimesConfigurableTest extends HeavyPlatformTestCase {

    private static final int BOUND_SECONDS = 60;
    // The name of the runtimes of this test, which the program fakeruntime stands for
    private static final String RUNTIME = "FakeRuntime";

    private Path projectDir;
    private RuntimesConfigurable configurable;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        var directory = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(getTempDir().createDir());
        assertNotNull(directory);
        PsiTestUtil.addContentRoot(getModule(), directory);
        projectDir = Objects.requireNonNull(ProjectUtil.guessProjectDir(getProject())).toNioPath();
        configurable = new RuntimesConfigurable(getProject());
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            configurable.disposeUIResources();
            // Its runtime could still run in a directory which the end of the test deletes
            waitForLookupTask();
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheServersWhichFindTheSameRuntimeShareARow() throws IOException {
        Path bin = getTempDir().createDir();
        Path program = printing(bin, "v22.11.0");
        addLanguageServer("My server", bin, null);
        addDebugAdapter("My adapter", bin, null);

        var row = assertOneElement(rows());

        assertEquals(new RuntimeLookup(RUNTIME, State.FOUND, "22.11.0", program, null, null, null, null),
                row.runtime());
        assertEquals(List.of("My adapter (debug adapter)", "My server (language server)"), row.usedBy());
        assertEquals(program.toString(), RuntimesConfigurable.getPathText(row.runtime()));
    }

    public void testTheVersionIsComparedWithTheRangeOfEachServer() throws IOException {
        Path bin = getTempDir().createDir();
        printing(bin, "v22.11.0");
        addLanguageServer("Found", bin, ">=22 <25");
        addLanguageServer("Old", bin, ">=24");
        addLanguageServer("New", bin, "<22");
        addLanguageServer("Wrong", bin, "^22");

        var states = rows().stream().collect(Collectors.toMap(
                row -> Objects.requireNonNull(row.runtime().neededVersion()), row -> row.runtime().state()));

        assertEquals(Map.of(">=22 <25", State.FOUND, ">=24", State.TOO_OLD, "<22", State.TOO_NEW,
                "^22", State.NOT_CHECKED), states);
    }

    public void testARuntimeWhichThePathDoesNotFindIsMissing() throws IOException {
        addLanguageServer("My server", getTempDir().createDir(), ">=22");

        var runtime = assertOneElement(rows()).runtime();

        assertEquals(State.MISSING, runtime.state());
        assertNull(runtime.path());
        assertNull(runtime.version());
        assertNotNull("the tooltip says why", runtime.problem());
    }

    public void testARuntimeWhichFailsDoesNotRun() throws IOException {
        Path bin = getTempDir().createDir();
        Path program = script(bin.resolve("fakeruntime"), "echo broken >&2\nexit 3", "@echo broken>&2\n@exit /b 3");
        addLanguageServer("My server", bin, ">=22");

        var row = assertOneElement(rows());

        assertEquals(State.DOES_NOT_RUN, row.runtime().state());
        assertEquals(program, row.runtime().path());
        assertEquals("exited with 3: broken", row.runtime().problem());
        assertEquals("<html>a &lt;b&gt;<br>exited with 3: broken</html>",
                RuntimesConfigurable.getTooltip("a <b>", row.runtime()));
    }

    public void testARuntimeWhichDoesNotSayItsVersionIsNotComparedWithARange() throws IOException {
        Path bin = getTempDir().createDir();
        printing(bin, "ready");
        addLanguageServer("With a range", bin, ">=22");
        addLanguageServer("Without one", bin, null);

        var rows = rows();

        assertEquals(List.of(State.FOUND, State.NOT_CHECKED), rows.stream().map(row -> row.runtime().state()).toList());
        assertNull(rows.get(1).runtime().version());
    }

    public void testTheVersionOfTheStandardErrorShowsAfterTheLogOfTheJvm() throws IOException {
        Path bin = getTempDir().createDir();
        script(bin.resolve("fakeruntime"),
                "echo '[0.001s][warning][gc] deprecated'\necho 'openjdk version \"25.0.1\"' >&2",
                "@echo [0.001s][warning][gc] deprecated\n@echo openjdk version \"25.0.1\">&2");
        addLanguageServer("My server", bin, ">=25");

        var runtime = assertOneElement(rows()).runtime();

        assertEquals("25.0.1", runtime.version());
        assertEquals(State.FOUND, runtime.state());
    }

    public void testNodejsCanBeDownloadedWhenNoServerFindsOneItSupports() throws IOException {
        InstalledRuntimes.setDirectory(getTempDir().createDir(), getTestRootDisposable());
        Path old = getTempDir().createDir();
        script(old.resolve("node"), "echo v20.1.0", "@echo v20.1.0");
        Path supported = getTempDir().createDir();
        script(supported.resolve("node"), "echo v24.0.0", "@echo v24.0.0");
        String installer = installer(">=22", "").replace("fakeruntime", "node");
        add(languageServer("Old", old, null, installer));
        add(languageServer("Supported", supported, null, installer));
        add(languageServer("Other runtime", old, null, installer(">=22", "")));

        var downloadable = rows().stream().collect(Collectors.toMap(
                row -> row.usedBy().get(0), row -> row.runtime().downloadable()));

        assertEquals(Map.of("Old (language server)", true, "Supported (language server)", false,
                "Other runtime (language server)", false), downloadable);
    }

    public void testAnInstalledNodejsWhichNoServerUsesShowsAndCanBeRemoved() throws IOException {
        Path runtimes = getTempDir().createDir();
        InstalledRuntimes.setDirectory(runtimes, getTestRootDisposable());
        Path home = runtimes.resolve("26.15.1");
        Path program = home.resolve(SystemInfo.isWindows ? "node.exe" : "bin/node");
        Files.createDirectories(program.getParent());
        Files.createFile(program);
        configurable.createComponent();
        waitForRows();
        var row = assertOneElement(installedRows());
        assertEquals(List.of(), row.usedBy());
        assertEquals("26.15.1", row.runtime().version());

        List<String> questions = new ArrayList<>();
        TestDialogManager.setTestDialog(message -> {
            questions.add(message);
            return questions.size() == 1 ? Messages.CANCEL : Messages.OK;
        }, getTestRootDisposable());
        configurable.remove(Objects.requireNonNull(row.installed()));
        assertTrue("cancelled", Files.exists(home));

        configurable.remove(row.installed());
        waitForRows();

        assertFalse(Files.exists(home));
        assertEmpty(installedRows());
        assertEquals(questions.get(0), questions.get(1));
        assertFalse(questions.get(0), questions.get(0).contains("next start"));
    }

    public void testAServerWhoseInstallerHasNoCheckIsNotOfferedTheDownload() throws IOException {
        InstalledRuntimes.setDirectory(getTempDir().createDir(), getTestRootDisposable());
        Path old = getTempDir().createDir();
        script(old.resolve("node"), "echo v16.1.0", "@echo v16.1.0");
        add(languageServer("typescript-language-server", "Before the check", old, null, "{\"name\": \"Test\"}"));
        configurable.createComponent();
        waitForRows();

        var runtime = assertOneElement(Objects.requireNonNull(configurable.getTable()).getItems().stream()
                .filter(row -> row.usedBy().contains("Before the check (language server)")).toList()).runtime();

        assertEquals(State.TOO_OLD, runtime.state());
        assertFalse(runtime.downloadable());
        assertEquals(LanguageServerBundle.message("runtimes.problem.old.installer"), runtime.problem());
    }

    public void testTheRemovalNamesTheServersOfEachRow() throws IOException {
        Path runtimes = getTempDir().createDir();
        InstalledRuntimes.setDirectory(runtimes, getTestRootDisposable());
        Path home = runtimes.resolve("26.15.1");
        Path bin = Files.createDirectories(SystemInfo.isWindows ? home : home.resolve("bin"));
        script(bin.resolve("node"), "echo v26.15.1", "@echo v26.15.1");
        if (SystemInfo.isWindows) {
            Files.createFile(bin.resolve("node.exe"));
        }
        Path old = getTempDir().createDir();
        script(old.resolve("node"), "echo v16.1.0", "@echo v16.1.0");
        for (String range : List.of(">=18", ">=22")) {
            String installer = installer(range, "").replace("fakeruntime", "node");
            var definition = languageServer("Needs " + range, old, null, installer);
            if (SystemInfo.isWindows) {
                // The script is found before node.exe, which is no program here
                Map<String, String> environment = new HashMap<>(definition.getUserEnvironmentVariables());
                environment.put("PATHEXT", ".CMD;.EXE");
                definition.setUserEnvironmentVariables(environment);
            }
            add(definition);
        }
        configurable.createComponent();
        waitForRows();
        var rows = installedRows();
        assertSize(2, rows);

        List<String> questions = new ArrayList<>();
        TestDialogManager.setTestDialog(message -> {
            questions.add(message);
            return Messages.CANCEL;
        }, getTestRootDisposable());
        configurable.remove(Objects.requireNonNull(rows.get(0).installed()));

        String question = assertOneElement(questions);
        assertTrue(question, question.contains("Needs >=18 (language server), Needs >=22 (language server)"));
    }

    public void testAFailedDownloadShowsInFrontOfTheSettings() throws IOException {
        InstalledRuntimes.setDirectory(getTempDir().createDir(), getTestRootDisposable());
        NodejsInstallation.set(range -> (releases, assets, reporter) -> {
            reporter.addFailureReason("nodejs.org can't be reached");
            return null;
        }, (question, reason) -> {
            throw new AssertionError("There is nothing to ask");
        }, getTestRootDisposable());
        List<String> errors = new ArrayList<>();
        TestDialogManager.setTestDialog(message -> {
            errors.add(message);
            return Messages.OK;
        }, getTestRootDisposable());
        configurable.createComponent();
        waitForRows();

        configurable.download(new RuntimeRow(new RuntimeLookup("Node.js", State.MISSING, null, null, null, null,
                ">=22", null, true), List.of("My server (language server)"), null));
        waitForRows();

        assertEquals(List.of("nodejs.org can't be reached"), errors);
    }

    private @NotNull List<RuntimeRow> installedRows() {
        return Objects.requireNonNull(configurable.getTable()).getItems().stream()
                .filter(row -> row.installed() != null).toList();
    }

    public void testAServerOfAPluginBuiltForAnotherLsp4ijDoesNotHideTheOthers() throws IOException {
        Path bin = getTempDir().createDir();
        printing(bin, "v22.11.0");
        add(new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), null, "Broken", null, null,
                "no-such-server", null, path(bin), true, null, false, null, null, null, null, installer(null, ""),
                null) {
            @Override
            public ServerInstallerDescriptor getServerInstallerDescriptor() {
                throw new NoSuchMethodError("removed");
            }
        });
        addLanguageServer("My server", bin, null);

        assertEquals(List.of("My server (language server)"), assertOneElement(rows()).usedBy());
        assertUnknown("Broken (language server)", true);
    }

    public void testAServerWithoutACheckGetsTheOneOfItsTemplate() throws IOException {
        Path bin = getTempDir().createDir();
        script(bin.resolve("node"), "echo v99.1.2", "@echo v99.1.2");
        String withoutCheck = "{\"name\": \"Test\"}";
        add(languageServer("typescript-language-server", "Old", bin, null, withoutCheck));
        add(languageServer("typescript-language-server", "Without installer", bin, null, ""));
        addDebugAdapter("Old adapter", "vscode-js-debug", bin, withoutCheck);

        rows();

        var usedBy = Objects.requireNonNull(configurable.getTable()).getItems().stream()
                .filter(row -> "99.1.2".equals(row.runtime().version()))
                .peek(row -> assertEquals("Node.js", row.runtime().runtime()))
                .flatMap(row -> row.usedBy().stream())
                .sorted()
                .toList();
        assertEquals(List.of("Old (language server)", "Old adapter (debug adapter)",
                "Without installer (language server)"), usedBy);
        usedBy.forEach(name -> assertUnknown(name, false));
    }

    public void testTheCheckOfTheServerComesBeforeTheOneOfItsTemplate() throws IOException {
        Path bin = getTempDir().createDir();
        printing(bin, "v22.11.0");
        script(bin.resolve("node"), "echo v99.1.2", "@echo v99.1.2");
        add(languageServer("typescript-language-server", "My server", bin, null, installer(null, "")));

        assertEquals(List.of("My server (language server)"), assertOneElement(rows()).usedBy());
        assertFalse(Objects.requireNonNull(configurable.getTable()).getItems().stream()
                .anyMatch(row -> "99.1.2".equals(row.runtime().version())));
    }

    public void testEachTemplateWithACheckGivesItToItsOldServers() throws IOException {
        Path bin = getTempDir().createDir();
        List<String> names = new ArrayList<>();
        for (var template : LanguageServerTemplateManager.getInstance().getTemplates()) {
            String installer = template.getInstallerConfiguration();
            // basedpyright has one, but only where it installs
            var start = installer != null
                    ? JsonParser.parseString(installer).getAsJsonObject().getAsJsonObject("start") : null;
            if (start != null && start.has("checkRuntime")) {
                String name = "Old " + template.getId();
                add(languageServer(template.getId(), name, bin, null, "{\"name\": \"Test\"}"));
                names.add(name + " (language server)");
            }
        }
        assertNotEmpty(names);

        rows();

        names.forEach(name -> assertUnknown(name, false));
    }

    public void testThePageCanBecomeNarrower() throws IOException {
        add(languageServer("Without template", getTempDir().createDir(), null, ""));
        var page = configurable.createComponent();
        waitForRows();

        page.setSize(900, 600);
        UIUtil.uiTraverser(page).forEach(Component::doLayout);

        assertTrue("the text area has its width", page.getComponent(2).getWidth() > 800);
        assertTrue("the minimum is not the current width", page.getMinimumSize().width < 800);
    }

    public void testAServerWhoseRuntimeIsNotKnownIsNamed() throws IOException {
        Path bin = getTempDir().createDir();
        printing(bin, "v22.11.0");
        addLanguageServer("Known", bin, null);
        add(languageServer("Without template", bin, null, ""));
        // A native program, whose template checks no runtime
        add(languageServer("rust-analyzer", "Native", bin, null, ""));
        add(languageServer("no-such-template", "Removed template", bin, null, ""));
        addDebugAdapter("My adapter", null, bin, "");

        assertSize(1, rows());

        assertUnknown("Known (language server)", false);
        for (String name : List.of("Without template (language server)", "Native (language server)",
                "Removed template (language server)", "My adapter (debug adapter)")) {
            assertUnknown(name, true);
        }
    }

    public void testAShimIsShownWithTheProgramWhichItRuns() throws IOException {
        Path tools = getTempDir().createDir();
        Path shims = tools.resolve(".local/share/mise/shims");
        Path shim = printing(shims, "v22.11.0");
        // mise itself, which says what the shim runs
        script(shims.resolve("mise"), "echo /installs/22/fakeruntime", "@echo /installs/22/fakeruntime");
        addLanguageServer("My server", shims, null);

        var runtime = assertOneElement(rows()).runtime();

        assertEquals(new RuntimeLookup(RUNTIME, State.FOUND, "22.11.0", shim, "mise", "/installs/22/fakeruntime", null,
                null), runtime);
        assertEquals(shim + " (shim of mise, which runs /installs/22/fakeruntime)",
                RuntimesConfigurable.getPathText(runtime));
    }

    public void testTheRuntimeRunsWhereTheServerStarts() throws IOException {
        Path bin = getTempDir().createDir();
        script(bin.resolve("fakeruntime"), "read version < runtime-version\necho \"$version\"",
                "@type runtime-version");
        Path directory = getTempDir().createDir();
        Files.writeString(directory.resolve("runtime-version"), "1.2.3\n");
        // Where a language server starts without a directory of its own
        Path root = Files.createDirectories(Path.of(Objects.requireNonNull(getProject().getBasePath())));
        Files.writeString(root.resolve("runtime-version"), "4.5.6\n");
        add(languageServer("In its directory", bin, directory.toString(), installer(null, "")));
        add(languageServer("In the project", bin, null, installer(null, "")));

        assertEquals(List.of("1.2.3", "4.5.6"), rows().stream().map(row -> row.runtime().version()).sorted().toList());
    }

    public void testARelativeProgramIsFoundInTheDirectoryWhereItRuns() throws IOException {
        if (SystemInfo.isWindows) {
            // Where a relative program isn't started from the directory of the command
            return;
        }
        Path directory = getTempDir().createDir();
        Path program = printing(directory, "v22.11.0");
        add(languageServer("My server", directory, directory.toString(),
                installer(null, "").replace("\\\"${runtime.program}\\\"", "./fakeruntime")));

        var runtime = assertOneElement(rows()).runtime();

        assertEquals(State.FOUND, runtime.state());
        assertEquals(program, runtime.path());
    }

    public void testTheTimeoutOfTheInstallerDoesNotCount() throws IOException {
        Path bin = getTempDir().createDir();
        printing(bin, "v22.11.0");
        add(languageServer("One", bin, null, installer(null, "\"timeout\": 1,")));
        add(languageServer("Two", bin, null, installer(null, "")));

        var row = assertOneElement(rows());

        assertEquals(State.FOUND, row.runtime().state());
        assertSize(2, row.usedBy());
    }

    public void testALookupCreatesNoDirectory() throws IOException {
        Path bin = getTempDir().createDir();
        printing(bin, "v22.11.0");
        Path missing = projectDir.resolve("missing");
        add(languageServer("My server", bin, null, installer(null, "\"workingDir\": \"$PROJECT_DIR$/missing\",")));

        var runtime = assertOneElement(rows()).runtime();

        assertEquals(State.NOT_CHECKED, runtime.state());
        assertFalse(Files.exists(missing));
    }

    public void testRefreshLooksTheRuntimesUpAgain() throws IOException {
        Path bin = getTempDir().createDir();
        addLanguageServer("My server", bin, ">=22");
        assertEquals(State.MISSING, assertOneElement(rows()).runtime().state());

        printing(bin, "v22.11.0");
        configurable.refresh();
        assertTrue("in the background", configurable.isLookingUp());
        assertSize(1, shownRows());

        assertEquals(State.FOUND, assertOneElement(waitForRows()).runtime().state());
    }

    public void testAClosedPageShowsNothingMore() throws IOException {
        Path bin = getTempDir().createDir();
        waitingForGo(bin);
        // In two directories, so that the runtime runs once for each of them
        for (String name : List.of("One", "Two")) {
            add(languageServer(name, bin, getTempDir().createDir().toString(), installer(null, "")));
        }
        configurable.createComponent();
        var table = Objects.requireNonNull(configurable.getTable());
        waitForFile(bin.resolve("runs"));

        configurable.disposeUIResources();
        waitForLookupTask();

        assertFalse(configurable.isLookingUp());
        assertEmpty(table.getItems());
        assertSize(1, Files.readAllLines(bin.resolve("runs")));
    }

    public void testRefreshWhileARuntimeRunsStartsOver() throws IOException {
        Path bin = getTempDir().createDir();
        waitingForGo(bin);
        addLanguageServer("My server", bin, null);
        configurable.createComponent();
        waitForFile(bin.resolve("runs"));

        // It returns, though the runtime still waits
        configurable.refresh();
        assertTrue(configurable.isLookingUp());
        Files.createFile(bin.resolve("go"));

        assertEquals("1.2.3", assertOneElement(waitForRows()).runtime().version());
    }

    public void testARuntimeRunsOnceForTheServersWhichStartItAlike() throws IOException {
        Path bin = getTempDir().createDir();
        waitingForGo(bin);
        Files.createFile(bin.resolve("go"));
        addLanguageServer("One", bin, ">=1");
        addLanguageServer("Two", bin, ">=2");

        assertSize(2, rows());

        assertSize(1, Files.readAllLines(bin.resolve("runs")));
    }

    public void testTheDetailsOfALanguageServerShowItsRuntimes() throws IOException {
        Path bin = getTempDir().createDir();
        Path program = printing(bin, "v22.11.0");

        var link = assertOneElement(links(languageServer("My server", bin, null, installer(null, ""))));
        assertEquals(RUNTIME + " 22.11.0", link.getText());
        assertTrue(link.getToolTipText(), link.getToolTipText().contains(escapeXmlEntities(program.toString())));

        var tooOld = assertOneElement(links(languageServer("Too old", bin, null, installer(">=24", ""))));
        assertEquals(RUNTIME + " 22.11.0 (Too old)", tooOld.getText());

        var missing = assertOneElement(links(languageServer("Missing", getTempDir().createDir(), null,
                installer(null, ""))));
        assertEquals(RUNTIME + " (Missing)", missing.getText());
    }

    public void testTheDetailsOfALanguageServerHideTheRowWithoutAKnownRuntime() throws IOException {
        assertEmpty(links(languageServer("My server", getTempDir().createDir(), null, "")));
    }

    public void testTheDetailsOfALanguageServerLookUpOnlyWhileTheyShowAndOnceItChanges() throws IOException {
        Path bin = getTempDir().createDir();
        Path otherBin = getTempDir().createDir();
        printing(otherBin, "v22.11.0");
        var definition = languageServer("My server", bin, null, installer(null, ""));
        var page = new JPanel();
        var links = new RuntimeLinks(definition, getProject(), page);
        try {
            links.refreshIfChanged();
            assertFalse("not before the page shows", links.isLookingUp());

            setShows(page, true);
            assertEquals(RUNTIME + " (Missing)", assertOneElement(waitForLinks(links)).getText());
            links.refreshIfChanged();
            assertFalse("not without a change", links.isLookingUp());

            definition.setUserEnvironmentVariables(path(otherBin));
            links.refreshIfChanged();
            assertEquals(RUNTIME + " 22.11.0", assertOneElement(waitForLinks(links)).getText());

            setShows(page, false);
            definition.setUserEnvironmentVariables(path(bin));
            links.refreshIfChanged();
            assertFalse("not while the page is hidden", links.isLookingUp());
            setShows(page, true);
            assertEquals(RUNTIME + " (Missing)", assertOneElement(waitForLinks(links)).getText());
        } finally {
            links.dispose();
        }
        setShows(page, true);
        assertFalse("not once the page is closed", links.isLookingUp());
    }

    public void testTheDetailsOfALanguageServerHideTheRowOnceItConnectsToARunningServer() throws IOException {
        Path bin = getTempDir().createDir();
        printing(bin, "v22.11.0");
        var definition = languageServer("My server", bin, null, installer(null, ""));
        var page = new JPanel();
        var links = new RuntimeLinks(definition, getProject(), page);
        try {
            setShows(page, true);
            assertSize(1, waitForLinks(links));

            definition.setTransport(UserDefinedTransport.of(UserDefinedTransport.Mode.ATTACH, "localhost", 5007));
            links.refreshIfChanged();

            assertEmpty(waitForLinks(links));
        } finally {
            links.dispose();
        }
    }

    public void testTheDetailsOfALanguageServerStopTheLookupWhenTheyHide() throws IOException {
        Path bin = getTempDir().createDir();
        waitingForGo(bin);
        var page = new JPanel();
        var links = new RuntimeLinks(languageServer("My server", bin, null, installer(null, "")), getProject(), page);
        try {
            setShows(page, true);
            waitForFile(bin.resolve("runs"));

            setShows(page, false);

            assertFalse(links.isLookingUp());
            // The runtime still waits for the file "go": only a stop ends its lookup
            PlatformTestUtil.waitWithEventsDispatching("the lookup ends", () -> links.getLookupTask().isDone(),
                    BOUND_SECONDS);
        } finally {
            links.dispose();
        }
    }

    public void testTheDetailsOfALanguageServerStopTheLookupWhenTheyClose() throws IOException {
        Path bin = getTempDir().createDir();
        waitingForGo(bin);
        var page = new JPanel();
        var links = new RuntimeLinks(languageServer("My server", bin, null, installer(null, "")), getProject(), page);
        setShows(page, true);
        waitForFile(bin.resolve("runs"));

        links.dispose();

        PlatformTestUtil.waitWithEventsDispatching("the lookup ends", () -> links.getLookupTask().isDone(),
                BOUND_SECONDS);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertFalse(links.getComponent().isVisible());
    }

    public void testThePageOfALanguageServerHasTheRowAndFollowsItsChanges() throws IOException {
        Path bin = getTempDir().createDir();
        Path otherBin = getTempDir().createDir();
        printing(otherBin, "v22.11.0");
        var definition = languageServer("My server", bin, null, installer(null, ""));
        add(definition);
        var view = new LanguageServerView(definition, null, false, getProject());
        try {
            view.reset();
            setShows(view.getComponent(), true);
            waitForText(view, RUNTIME + " (Missing)");

            definition.setUserEnvironmentVariables(path(otherBin));
            view.syncInstallerUpdates();

            waitForText(view, RUNTIME + " 22.11.0");
        } finally {
            Disposer.dispose(view);
        }
    }

    private static void waitForText(@NotNull LanguageServerView view, @NotNull String text) {
        PlatformTestUtil.waitWithEventsDispatching("the page shows " + text,
                () -> UIUtil.findComponentsOfType(view.getComponent(), ActionLink.class).stream()
                        .anyMatch(link -> text.equals(link.getText())), BOUND_SECONDS);
    }

    /**
     * Shows the given page, or hides it, without a window, which a headless test doesn't have.
     */
    private static void setShows(@NotNull JComponent page, boolean shows) {
        ComponentUtil.forceMarkAsShowing(page, shows);
        page.dispatchEvent(new HierarchyEvent(page, HierarchyEvent.HIERARCHY_CHANGED, page, null,
                HierarchyEvent.SHOWING_CHANGED));
    }

    private @NotNull List<ActionLink> links(@NotNull UserDefinedLanguageServerDefinition definition) {
        var page = new JPanel();
        var links = new RuntimeLinks(definition, getProject(), page);
        try {
            setShows(page, true);
            return waitForLinks(links);
        } finally {
            links.dispose();
        }
    }

    /**
     * Waits for the lookup, and returns the links which show then, none if their row is hidden.
     */
    private static @NotNull List<ActionLink> waitForLinks(@NotNull RuntimeLinks links) {
        assertTrue(links.isLookingUp());
        PlatformTestUtil.waitWithEventsDispatching("the runtimes are looked up", () -> !links.isLookingUp(),
                BOUND_SECONDS);
        var shown = UIUtil.findComponentsOfType(links.getComponent(), ActionLink.class);
        assertEquals(!shown.isEmpty(), links.getComponent().isVisible());
        assertEquals(0, links.getComponent().getMinimumSize().width);
        return shown;
    }

    public void testThePageIsBelowTheOneOfTheLanguageServers() {
        var page = assertOneElement(Configurable.PROJECT_CONFIGURABLE.getExtensions(getProject()).stream()
                .filter(ep -> configurable.getId().equals(ep.id))
                .toList());

        assertEquals("LanguageServers", page.parentId);
        assertEquals(configurable.getDisplayName(), page.getDisplayName());
        assertInstanceOf(page.createConfigurable(), RuntimesConfigurable.class);
    }

    private void assertUnknown(@NotNull String nameWithKind, boolean expected) {
        String text = configurable.getUnknownServersText();
        assertEquals(nameWithKind + " in: " + text, expected, text.contains(nameWithKind));
    }

    /**
     * Writes a runtime which adds a line to the file {@code runs} beside it, and then waits for the file {@code go}.
     */
    private static void waitingForGo(@NotNull Path bin) throws IOException {
        script(bin.resolve("fakeruntime"), """
                dir=$(dirname "$0")
                echo run >> "$dir/runs"
                while [ ! -f "$dir/go" ]; do sleep 0.1; done
                echo 1.2.3""", """
                @echo off
                echo run>>"%~dp0runs"
                :wait
                if not exist "%~dp0go" goto wait
                echo 1.2.3""");
    }

    private static void waitForFile(@NotNull Path file) {
        PlatformTestUtil.waitWithEventsDispatching(file + " exists", () -> Files.exists(file), BOUND_SECONDS);
    }

    /**
     * Waits for the end of the last lookup, and of what it left to the EDT.
     */
    private void waitForLookupTask() {
        PlatformTestUtil.waitWithEventsDispatching("the lookup ends", () -> configurable.getLookupTask().isDone(),
                BOUND_SECONDS);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
    }

    /**
     * Opens the page, and returns its rows of the runtimes of this test once they are looked up.
     */
    private @NotNull List<RuntimeRow> rows() {
        configurable.createComponent();
        return waitForRows();
    }

    private @NotNull List<RuntimeRow> waitForRows() {
        PlatformTestUtil.waitWithEventsDispatching("the runtimes are looked up", () -> !configurable.isLookingUp(),
                BOUND_SECONDS);
        return shownRows();
    }

    private @NotNull List<RuntimeRow> shownRows() {
        return Objects.requireNonNull(configurable.getTable()).getItems().stream()
                .filter(row -> RUNTIME.equals(row.runtime().runtime()))
                .toList();
    }

    private void addLanguageServer(@NotNull String name, @NotNull Path bin, @Nullable String range) {
        add(languageServer(name, bin, null, installer(range, "")));
    }

    private void add(@NotNull UserDefinedLanguageServerDefinition definition) {
        var registry = LanguageServersRegistry.getInstance();
        registry.addServerDefinition(getProject(), definition, List.of());
        Disposer.register(getTestRootDisposable(), () -> registry.removeServerDefinition(getProject(), definition));
    }

    private static @NotNull UserDefinedLanguageServerDefinition languageServer(@NotNull String name,
                                                                               @NotNull Path bin,
                                                                               @Nullable String directory,
                                                                               @NotNull String installer) {
        return languageServer(null, name, bin, directory, installer);
    }

    private static @NotNull UserDefinedLanguageServerDefinition languageServer(@Nullable String templateId,
                                                                               @NotNull String name,
                                                                               @NotNull Path bin,
                                                                               @Nullable String directory,
                                                                               @NotNull String installer) {
        return new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), templateId, name, null, null,
                "no-such-server --stdio", directory, path(bin), true, null, false, null, null, null, null, installer,
                null);
    }

    private void addDebugAdapter(@NotNull String name, @NotNull Path bin, @Nullable String range) {
        addDebugAdapter(name, null, bin, installer(range, ""));
    }

    private void addDebugAdapter(@NotNull String name, @Nullable String templateId, @NotNull Path bin,
                                 @NotNull String installer) {
        var definition = new UserDefinedDebugAdapterServerDefinition(UUID.randomUUID().toString(), name,
                "no-such-adapter", List.of(), List.of());
        definition.setUserEnvironmentVariables(path(bin));
        definition.setIncludeSystemEnvironmentVariables(true);
        definition.setTemplateId(templateId);
        definition.setInstallerConfiguration(installer);
        var manager = DebugAdapterManager.getInstance();
        manager.addDebugAdapterServer(definition);
        Disposer.register(getTestRootDisposable(), () -> manager.removeDebugAdapterServer(definition));
    }

    private static @NotNull String installer(@Nullable String range, @NotNull String keys) {
        return """
                {
                  "name": "Test",
                  "start": {
                    "checkRuntime": {
                      "runtime": "%s",
                      "program": "fakeruntime",
                      %s
                      %s
                      "command": "\\"${runtime.program}\\" --version"
                    }
                  }
                }
                """.formatted(RUNTIME, keys, range != null ? "\"version\": \"" + range + "\"," : "");
    }

    /**
     * Returns the PATH of the IDE after the given directory, under the name that the OS gives it.
     */
    private static @NotNull Map<String, String> path(@NotNull Path bin) {
        String path = Objects.requireNonNullElse(
                CommandUtils.getVariable(EnvironmentUtil.getEnvironmentMap(), "PATH"), "");
        return Map.of(SystemInfo.isWindows ? "Path" : "PATH", bin + File.pathSeparator + path);
    }

    private static @NotNull Path printing(@NotNull Path bin, @NotNull String output) throws IOException {
        return script(bin.resolve("fakeruntime"), "echo '" + output + "'", "@echo " + output);
    }

    /**
     * Writes a program: a shell script with the given body, or on Windows a batch file with the other one.
     */
    private static @NotNull Path script(@NotNull Path file, @NotNull String shellBody, @NotNull String windowsBody)
            throws IOException {
        Files.createDirectories(file.getParent());
        if (SystemInfo.isWindows) {
            Path batch = file.resolveSibling(file.getFileName() + ".cmd");
            Files.writeString(batch, windowsBody.replace("\n", "\r\n") + "\r\n");
            return batch;
        }
        Files.writeString(file, "#!/bin/sh\n" + shellBody + "\n");
        assertTrue(file.toFile().setExecutable(true));
        return file;
    }
}
