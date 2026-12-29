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
package com.redhat.devtools.lsp4ij.installation;

import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.io.NioFiles;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.util.EnvironmentUtil;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.RuntimeVersionOffer;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerInstaller;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * An installer whose check fails since mise has no version of the runtime set for the project offers to set the version
 * which has the server, before it offers an installation, which wouldn't help, and checks again once it is set (#2865).
 */
public class InstallQuestionVersionOfferTest extends HeavyPlatformTestCase {

    private static final int TIMEOUT = 60;
    private static final String NOT_SET = "mise ERROR No version is set for shim: fake-ls. "
            + "Run `mise use -g ruby@4.0.9` to set a default, or `mise x ruby@4.0.9 -- fake-ls` to run it once.";

    private final List<InstallQuestion> questions = new CopyOnWriteArrayList<>();
    private final List<CompletableFuture<Boolean>> answers = new CopyOnWriteArrayList<>();
    private final List<Notification> notifications = new CopyOnWriteArrayList<>();
    private Path projectDir;
    private Path tools;
    private UserDefinedLanguageServerDefinition definition;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        projectDir = getTempDir().createDir();
        var directory = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectDir);
        assertNotNull(directory);
        PsiTestUtil.addContentRoot(getModule(), directory);
        tools = getTempDir().createDir();
        // They write the version which they set in the directory where they run, and list the one which it sets
        script(tools.resolve("bin/mise"), """
                case "$1" in
                  ls) [ -f mise-is-unsure.txt ] && exit 1
                      [ -f project-version.txt ] && echo '[{"version": "3.3.0"}]' || echo '[]' ;;
                  use) [ -f mise-fails.txt ] && exit 1; echo "$@" > version-is-set.txt ;;
                esac""", """
                @echo off
                if "%1"=="ls" goto ls
                if exist mise-fails.txt exit /b 1
                echo %*> version-is-set.txt
                exit /b 0
                :ls
                if exist mise-is-unsure.txt exit /b 1
                if exist project-version.txt (echo [{"version": "3.3.0"}]) else (echo [])""");
        script(tools.resolve("bin/asdf"), """
                case "$1" in
                  --version) echo 'asdf version 0.18.0' ;;
                  current) echo 'ruby            ______          ______          '; exit 126 ;;
                  set) echo "$@" > version-is-set.txt ;;
                esac""", """
                @echo off
                if "%1"=="--version" (echo asdf version 0.18.0& exit /b 0)
                if "%1"=="current" (echo ruby            ______          ______& exit /b 126)
                echo %*> version-is-set.txt""");
        getProject().getMessageBus().connect(getTestRootDisposable())
                .subscribe(Notifications.TOPIC, new Notifications() {
                    @Override
                    public void notify(@NotNull Notification notification) {
                        notifications.add(notification);
                    }
                });
        InstallQuestion.setAsker((question, project) -> {
            questions.add(question);
            assertNull("The question goes on for the other projects when the one of the offer closes", project);
            var answer = new CompletableFuture<Boolean>();
            answers.add(answer);
            return answer;
        }, getTestRootDisposable());
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            if (definition != null) {
                LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), definition);
            }
            NioFiles.deleteRecursively(tools);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheOfferSetsTheVersionAndTheCheckRunsAgain() throws Exception {
        var installer = installerOfShim(NOT_SET);

        var installation = installer.checkInstallation();
        waitForQuestions(1);
        var question = questions.get(0);
        assertEquals("Test server doesn't run in the project '" + getProject().getName() + "'", question.getTitle());
        var offer = question.versionOffer();
        assertNotNull(offer);
        assertEquals("Set Ruby 4.0.9 for This Project", offer.getActionText());
        String content = question.getContent();
        assertTrue(content, content.contains("is a shim of mise, which has no Ruby version set for this project"));
        assertTrue(content, content.contains("mise use ruby@4.0.9"));
        assertTrue("It says what Install does too: " + content, content.contains("gem install fake-ls"));
        assertSame(question, installer.whenAsking(installation).getNow(null));
        assertTrue(offer.isFor(getProject()));
        assertFalse("Another project shares the installer of a debug adapter",
                offer.isFor(ProjectManager.getInstance().getDefaultProject()));

        offer.setVersion();

        PlatformTestUtil.waitWithEventsDispatching("The check runs again, and passes", installation::isDone, TIMEOUT);
        assertEquals(ServerInstallationStatus.INSTALLED, installation.join());
        assertEquals("use ruby@4.0.9", versionWhichIsSet());
        assertTrue("The question goes", answers.get(0).isDone());
        assertSize(1, questions);
    }

    public void testTheOfferOfAsdf() throws Exception {
        var installer = installerOf(program(tools.resolve(".asdf/shims/fake-ls"),
                "No version is set for command fake-ls",
                "Consider adding one of the following versions in your config file at .tool-versions", "ruby 4.0.9"));
        var installation = installer.checkInstallation();
        waitForQuestions(1);
        var offer = questions.get(0).versionOffer();
        assertNotNull(offer);

        offer.setVersion();

        PlatformTestUtil.waitWithEventsDispatching("The check runs again, and passes", installation::isDone, TIMEOUT);
        assertEquals("set ruby 4.0.9", versionWhichIsSet());
    }

    public void testTheOfferOfAsdfBefore016() throws Exception {
        // It says that no version is set on its standard error
        script(tools.resolve("bin/asdf"), """
                case "$1" in
                  --version) echo 'v0.15.0' ;;
                  current) echo 'ruby            ______          No version is set.' >&2; exit 126 ;;
                  local) echo "$@" > version-is-set.txt ;;
                esac""", """
                @echo off
                if "%1"=="--version" (echo v0.15.0& exit /b 0)
                if "%1"=="current" (echo ruby            ______          No version is set.>&2& exit /b 126)
                echo %*> version-is-set.txt""");
        var installer = installerOf(program(tools.resolve(".asdf/shims/fake-ls"),
                "No version is set for command fake-ls",
                "Consider adding one of the following versions in your config file at .tool-versions", "ruby 4.0.9"));
        var installation = installer.checkInstallation();
        waitForQuestions(1);
        var offer = questions.get(0).versionOffer();
        assertNotNull(offer);

        offer.setVersion();

        PlatformTestUtil.waitWithEventsDispatching("The check runs again, and passes", installation::isDone, TIMEOUT);
        assertEquals("local ruby 4.0.9", versionWhichIsSet());
    }

    public void testTheOfferKeepsNoProject() throws Exception {
        installerOfShim(NOT_SET).checkInstallation();
        waitForQuestions(1);
        var descriptor = definition.getServerInstallerDescriptor();
        var program = InstallQuestion.getProgram(definition, getProject());

        var offer = RuntimeVersionOffer.find(descriptor, program, getProject(), environment(), () -> null);

        assertNotNull(offer);
        // The installer, which the projects share, keeps its last question, also once the project is closed. Only the
        // fields of the offer itself, as its task leads to the application, and so to each open project
        for (var field : RuntimeVersionOffer.class.getDeclaredFields()) {
            field.setAccessible(true);
            assertNotSame(field.getName() + " keeps the project", getProject(), field.get(offer));
        }
        answers.get(0).complete(false);
    }

    public void testAQuestionWhichAnotherOneReplacesNoLongerWaits() throws Exception {
        var installer = installerOfShim(NOT_SET);
        installer.checkInstallation();
        waitForQuestions(1);
        assertTrue(installer.isAsking(questions.get(0)));

        // As a change in the settings, which a debug run hears of only after them
        assertTrue(installer.checkAgainIfAsking());

        waitForQuestions(2);
        PlatformTestUtil.waitWithEventsDispatching("The new question waits", () -> installer.isAsking(questions.get(1)),
                TIMEOUT);
        assertFalse(installer.isAsking(questions.get(0)));
        assertFalse(installer.isAsking(null));
        answers.get(1).complete(false);
    }

    public void testAVersionWhichTheProjectSetsIsNotReplaced() throws Exception {
        // It doesn't have the server, which asdf and older versions of mise report as if no version was set
        Files.writeString(projectDir.resolve("project-version.txt"), "3.3.0");

        assertOnlyTheInstallation(installerOfShim(NOT_SET));
        assertFalse(Files.exists(projectDir.resolve("version-is-set.txt")));
    }

    public void testAVersionWhichTheUserSetsWhileTheQuestionWaitsIsNotReplaced() throws Exception {
        var installer = installerOfShim(NOT_SET);
        installer.checkInstallation();
        waitForQuestions(1);
        Files.writeString(projectDir.resolve("project-version.txt"), "3.3.0");

        questions.get(0).versionOffer().setVersion();

        // The check runs again, and asks without the offer, as that version doesn't have the server
        waitForQuestions(2);
        assertNull(questions.get(1).versionOffer());
        assertFalse(Files.exists(projectDir.resolve("version-is-set.txt")));
        answers.get(1).complete(false);
    }

    public void testNoVersionIsSetWhenMiseNoLongerSaysWhetherTheProjectSetsOne() throws Exception {
        var installer = installerOfShim(NOT_SET);
        var installation = installer.checkInstallation();
        waitForQuestions(1);
        Files.writeString(projectDir.resolve("mise-is-unsure.txt"), "");

        questions.get(0).versionOffer().setVersion();

        PlatformTestUtil.waitWithEventsDispatching("The user is told", () -> notifications.stream().anyMatch(
                notification -> notification.getTitle().equals("Ruby 4.0.9 isn&#39;t set for the project")
                        && notification.getContent().contains("mise didn't say whether the project sets a Ruby")),
                TIMEOUT);
        assertFalse(Files.exists(projectDir.resolve("version-is-set.txt")));
        assertFalse("The question stays", answers.get(0).isDone());
        assertFalse(installation.isDone());
        answers.get(0).complete(false);
    }

    public void testAVersionWhichCannotBeSetLeavesTheQuestionOpen() throws Exception {
        Files.writeString(projectDir.resolve("mise-fails.txt"), "");
        var installer = installerOfShim(NOT_SET);
        var installation = installer.checkInstallation();
        waitForQuestions(1);

        questions.get(0).versionOffer().setVersion();

        PlatformTestUtil.waitWithEventsDispatching("The failure is told", () -> notifications.stream().anyMatch(
                notification -> notification.getTitle().equals("Ruby 4.0.9 isn&#39;t set for the project")), TIMEOUT);
        assertFalse("The question stays", answers.get(0).isDone());
        assertFalse(installation.isDone());
        answers.get(0).complete(false);
    }

    public void testACheckWhichStillFailsAsksAgainWithoutTheOffer() throws Exception {
        var installer = installerOf(script(tools.resolve(".local/share/mise/shims/fake-ls"),
                "[ -f version-is-set.txt ] && echo 'cannot load such file' >&2 && exit 1\necho '" + NOT_SET
                        + "' >&2\nexit 1",
                "@echo off\nif exist version-is-set.txt (echo cannot load such file>&2& exit /b 1)\necho " + NOT_SET
                        + ">&2\nexit /b 1"));
        var installation = installer.checkInstallation();
        waitForQuestions(1);

        questions.get(0).versionOffer().setVersion();

        waitForQuestions(2);
        assertNull(questions.get(1).versionOffer());
        assertFalse(installation.isDone());
        answers.get(1).complete(false);
    }

    public void testTheFirstActionOfTheNotificationSetsTheVersion() throws Exception {
        installerOfShim(NOT_SET).checkInstallation();
        waitForQuestions(1);
        var answer = InstallQuestion.notify(questions.get(0), getProject());
        try {
            String title = "Test server doesn&#39;t run in the project &#39;" + getProject().getName() + "&#39;";
            PlatformTestUtil.waitWithEventsDispatching("The notification asks", () -> notifications.stream()
                    .anyMatch(notification -> notification.getTitle().equals(title)), TIMEOUT);
            var question = notifications.stream().filter(n -> n.getTitle().equals(title)).findFirst().orElseThrow();
            assertEquals(List.of("Set Ruby 4.0.9 for This Project", "Install", "Not now", "Edit Server"),
                    question.getActions().stream().map(AnAction::getTemplateText).toList());

            Notification.fire(question, question.getActions().get(0), null);

            PlatformTestUtil.waitWithEventsDispatching("The version is set, and the check runs again",
                    () -> answers.get(0).isDone(), TIMEOUT);
            assertTrue(Files.exists(projectDir.resolve("version-is-set.txt")));
        } finally {
            answer.cancel(true);
        }
    }

    public void testAVersionWhichIsSetAfterNotNowSaysToStartAgain() throws Exception {
        var installer = installerOfShim(NOT_SET);
        var installation = installer.checkInstallation();
        waitForQuestions(1);
        var offer = questions.get(0).versionOffer();
        // As when the user closes the balloon while the version is set
        answers.get(0).complete(false);
        PlatformTestUtil.waitWithEventsDispatching("The installation ends", installation::isDone, TIMEOUT);

        offer.setVersion();

        PlatformTestUtil.waitWithEventsDispatching("It says to start the server again", () -> notifications.stream()
                .anyMatch(notification -> notification.getTitle().equals("Ruby 4.0.9 is set for the project")
                        && notification.getContent().contains("Start the server again")), TIMEOUT);
    }

    public void testWhatAsksForTheQuestionAfterItsAnswerGetsItsOffer() throws Exception {
        var installer = installerOfShim(NOT_SET);
        var installation = installer.checkInstallation();
        waitForQuestions(1);
        answers.get(0).complete(false);
        PlatformTestUtil.waitWithEventsDispatching("Not now ends the installation", installation::isDone, TIMEOUT);

        // As a debug run, whose thread gets to it only then
        var question = installer.whenAsking(installation).getNow(null);

        assertSame(questions.get(0), question);
        assertNotNull(question.versionOffer());
    }

    public void testNotNowSaysHowToSetTheVersion() throws Exception {
        var installer = installerOfShim(NOT_SET);
        var installation = installer.checkInstallation();
        waitForQuestions(1);

        answers.get(0).complete(false);

        PlatformTestUtil.waitWithEventsDispatching("The installation ends", installation::isDone, TIMEOUT);
        try {
            installation.join();
            fail("The server doesn't run");
        } catch (CompletionException e) {
            assertInstanceOf(e.getCause(), ServerNotInstalledException.class);
            assertEquals("Test server doesn't run in the project '" + getProject().getName()
                    + "': mise has no Ruby version set for it. "
                    + "Set one with 'mise use ruby@4.0.9', and start it again.", e.getCause().getMessage());
        }
        assertFalse(Files.exists(projectDir.resolve("version-is-set.txt")));
    }

    public void testAShimWhichFailsForAnotherReasonHasNoOffer() throws Exception {
        // A version is set, which doesn't have the server
        assertOnlyTheInstallation(installerOfShim("mise ERROR fake-ls is not provided by ruby@4.0.9"));
    }

    public void testAProgramWhichIsNoShimHasNoOffer() throws Exception {
        assertOnlyTheInstallation(installerOf(program(tools.resolve("bin/fake-ls"), NOT_SET)));
    }

    private void assertOnlyTheInstallation(@NotNull ServerInstallerBase installer) {
        installer.checkInstallation();
        waitForQuestions(1);
        assertNull(questions.get(0).versionOffer());
        assertEquals("Install Test server?", questions.get(0).getTitle());
        answers.get(0).complete(false);
    }

    /**
     * Returns the arguments which set the version. A batch file of Windows gets the one with an @ in quotes.
     */
    private @NotNull String versionWhichIsSet() throws IOException {
        return Files.readString(projectDir.resolve("version-is-set.txt")).replace("\"", "").strip();
    }

    private void waitForQuestions(int number) {
        PlatformTestUtil.waitWithEventsDispatching("The installer asks", () -> questions.size() == number, TIMEOUT);
    }

    private @NotNull ServerInstallerBase installerOfShim(@NotNull String error) throws IOException {
        return installerOf(program(tools.resolve(".local/share/mise/shims/fake-ls"), error));
    }

    /**
     * Writes a program which fails with the given error in a directory without a version.
     */
    private static @NotNull Path program(@NotNull Path file, @NotNull String... error) throws IOException {
        String shell = Stream.of(error).map(line -> "echo '" + line + "' >&2\n").collect(Collectors.joining());
        String windows = Stream.of(error).map(line -> "echo " + line + ">&2\n").collect(Collectors.joining());
        return script(file, "[ -f version-is-set.txt ] && exit 0\n" + shell + "exit 1",
                "@echo off\nif exist version-is-set.txt exit /b 0\n" + windows + "exit /b 1");
    }

    private @NotNull ServerInstallerBase installerOf(@NotNull Path program) {
        definition = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), null, "Test server", null,
                null, "\"" + program + "\" --stdio", null, Map.of(), true, null, false, null, null, null,
                null, """
                {
                  "name": "Test server",
                  "scope": "global",
                  "check": {
                    "exec": { "name": "check", "command": "\\"${server.command.program}\\" --version", "timeout": 30000 }
                  },
                  "run": {
                    "exec": { "name": "run", "command": "gem install fake-ls" }
                  },
                  "start": {
                    "checkRuntime": {
                      "name": "start",
                      "runtime": "Ruby",
                      "program": "ruby",
                      "command": "\\"${runtime.program}\\" --version",
                      "versionManagers": { "mise": "ruby", "asdf": "ruby" }
                    }
                  }
                }""", null);
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), definition, List.of());
        var installer = new UserDefinedLanguageServerInstaller(definition) {
            @Override
            protected @NotNull InstallerContext createInstallerContext(@NotNull InstallerContext.InstallerAction action,
                                                                       @NotNull ProgressIndicator indicator) {
                var context = super.createInstallerContext(action, indicator);
                context.setEnvironment(environment());
                return context;
            }
        };
        // As the start of the language server does, which InstallerProjectDirectoryTest checks
        installer.setCommandsProject(getProject());
        return installer;
    }

    /**
     * Returns the environment of the IDE, whose PATH starts with the mise of the test, under the name that the OS gives
     * it, as {@code Path} on Windows.
     */
    private @NotNull Map<String, String> environment() {
        Map<String, String> environment = new HashMap<>(EnvironmentUtil.getEnvironmentMap());
        String name = environment.keySet().stream().filter("PATH"::equalsIgnoreCase).findFirst().orElse("PATH");
        environment.merge(name, tools.resolve("bin").toString(), (path, bin) -> bin + File.pathSeparator + path);
        return environment;
    }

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
