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
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.impl.CoreProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.io.NioFiles;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.util.EnvironmentUtil;
import com.redhat.devtools.lsp4ij.LanguageServerManager;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.installation.DebugAdapterServerInstallerBase;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.RuntimeVersionOffer;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerInstaller;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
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
    private final List<UserDefinedLanguageServerDefinition> definitions = new ArrayList<>();
    // The ones of the language servers, which end after their stop
    private final List<ProcessHandle> processes = new ArrayList<>();
    // Where a language server starts, when it isn't the directory of the project
    private @Nullable Path startDirectory;
    // What happens at the end of a check, before the installer goes on, when set
    private volatile @Nullable Runnable afterCheck;
    // What happens before the installer selects the project of its next check, when set
    private volatile @Nullable Runnable beforeSelection;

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
                      [ "$2" = --installed ] && echo '[{"version": "3.3.0"}, {"version": "4.0.9"}]' && exit 0
                      [ -f version-is-set.txt ] && echo '[{"version": "4.0.9"}]' && exit 0
                      [ -f project-version.txt ] && echo '[{"version": "3.3.0"}]' || echo '[]' ;;
                  use) [ -f mise-fails.txt ] && exit 1; echo "$@" > version-is-set.txt ;;
                  which) [ -f version-is-set.txt ] && [ ! -f "$2-is-missing.txt" ] && echo "installs/$2" ;;
                esac""", """
                @echo off
                if "%1"=="ls" goto ls
                if "%1"=="which" goto which
                if exist mise-fails.txt exit /b 1
                echo %*> version-is-set.txt
                exit /b 0
                :which
                if exist %2-is-missing.txt exit /b 1
                if not exist version-is-set.txt exit /b 1
                echo installs/%2
                exit /b 0
                :ls
                if exist mise-is-unsure.txt exit /b 1
                if "%2"=="--installed" (echo [{"version": "3.3.0"}, {"version": "4.0.9"}]& exit /b 0)
                if exist version-is-set.txt (echo [{"version": "4.0.9"}]& exit /b 0)
                if exist project-version.txt (echo [{"version": "3.3.0"}]) else (echo [])""");
        script(tools.resolve("bin/asdf"), """
                case "$1" in
                  --version) echo 'asdf version 0.18.0' ;;
                  current) echo 'ruby            ______          ______          '; exit 126 ;;
                  set) echo "$@" > version-is-set.txt ;;
                  which) [ -f version-is-set.txt ] && echo "installs/$2" ;;
                esac""", """
                @echo off
                if "%1"=="--version" (echo asdf version 0.18.0& exit /b 0)
                if "%1"=="which" (if exist version-is-set.txt (echo installs/%2& exit /b 0) else exit /b 1)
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
            if (question.settings() == null
                    || question.settings().kind() == ServerInstallerDescriptor.ServerKind.LANGUAGE_SERVER) {
                assertNull("The question goes on for the other projects when the one of the offer closes", project);
            }
            var answer = new CompletableFuture<Boolean>();
            answers.add(answer);
            return answer;
        }, getTestRootDisposable());
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            for (var definition : definitions) {
                LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), definition);
            }
            // Windows deletes no directory in which a process runs
            for (var process : processes) {
                try {
                    process.onExit().get(TIMEOUT, TimeUnit.SECONDS);
                } catch (TimeoutException e) {
                    process.destroyForcibly();
                    process.onExit().get(TIMEOUT, TimeUnit.SECONDS);
                }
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
        assertEquals("Test server (language server) doesn't run in the project '" + getProject().getName() + "'",
                question.getTitle());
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
        var installer = installerOfShim(NOT_SET);
        installer.checkInstallation();
        waitForQuestions(1);
        var descriptor = definitions.get(0).getServerInstallerDescriptor();
        var program = InstallQuestion.getProgram(definitions.get(0), getProject());

        var offer = RuntimeVersionOffer.find(descriptor, program, getProject(), environment(), installer);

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
            String title = "Test server (language server) doesn&#39;t run in the project &#39;"
                    + getProject().getName() + "&#39;";
            PlatformTestUtil.waitWithEventsDispatching("The notification asks", () -> notifications.stream()
                    .anyMatch(notification -> notification.getTitle().equals(title)), TIMEOUT);
            var question = notifications.stream().filter(n -> n.getTitle().equals(title)).findFirst().orElseThrow();
            assertEquals(List.of("Set Ruby 4.0.9 for This Project", "Install", "Not now", "Edit Settings..."),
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
        PlatformTestUtil.waitWithEventsDispatching("It is checked as the other servers, and a language server starts",
                () -> installer.getStatus() == ServerInstallationStatus.INSTALLED, TIMEOUT);
        assertSize(1, questions);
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

    // The installation goes into the runtime of the project

    public void testAnInstallationForAnotherRuntimeOffersTheVersionFirst() throws Exception {
        var installer = installerWhichGemInstalls(shimOfGem());
        var installation = installer.checkInstallation();
        waitForQuestions(1);
        var question = questions.get(0);
        assertEquals("Install Test server (language server)?", question.getTitle());
        var offer = question.versionOffer();
        assertNotNull("gem of mise would run the one of the system", offer);
        assertTrue(offer.isBeforeInstall());
        assertEquals("The newest one", "Set Ruby 4.0.9 for This Project", offer.getActionText());
        String content = question.getContent();
        assertTrue(content, content.contains("so it may install for another Ruby"));
        assertTrue(content, content.contains("mise use ruby@4.0.9"));

        offer.setVersion();

        waitForQuestions(2);
        assertEquals("use ruby@4.0.9", versionWhichIsSet());
        assertEquals("Install Test server (language server)?", questions.get(1).getTitle());
        assertNull("gem is the one of the project now", questions.get(1).versionOffer());
        assertFalse(installation.isDone());
        answers.get(1).complete(false);
    }

    public void testAProgramWhichInstallsInADirectoryWithASpace() throws Exception {
        installerWhichGemInstalls(script(tools.resolve("my tools/.local/share/mise/shims/gem"), "exit 0", "@exit /b 0"))
                .checkInstallation();
        waitForQuestions(1);

        assertNotNull(questions.get(0).versionOffer());
        answers.get(0).complete(false);
    }

    public void testNotNowBeforeAnInstallationSaysHowToInstall() throws Exception {
        var installation = installerWhichGemInstalls(shimOfGem()).checkInstallation();
        waitForQuestions(1);
        assertNotNull(questions.get(0).versionOffer());

        answers.get(0).complete(false);

        PlatformTestUtil.waitWithEventsDispatching("The installation ends", installation::isDone, TIMEOUT);
        try {
            installation.join();
            fail("The server isn't installed");
        } catch (CompletionException e) {
            assertInstanceOf(e.getCause(), ServerNotInstalledException.class);
            assertFalse("It isn't in any version: " + e.getCause().getMessage(),
                    e.getCause().getMessage().contains("doesn't run in the project"));
        }
    }

    public void testAnInstallationIntoTheVersionOfTheProjectHasNoOffer() throws Exception {
        Files.writeString(projectDir.resolve("project-version.txt"), "3.3.0");

        assertOnlyTheInstallation(installerWhichGemInstalls(shimOfGem()));
    }

    // The other servers of the runtime

    public void testAnotherServerWhichIsInThatVersionLosesItsQuestion() throws Exception {
        var installation = installerOfShim(NOT_SET).checkInstallation();
        waitForQuestions(1);
        var other = installerOf(program(tools.resolve(".local/share/mise/shims/other-ls"), NOT_SET));
        var otherInstallation = other.checkInstallation();
        waitForQuestions(2);

        questions.get(0).versionOffer().setVersion();

        PlatformTestUtil.waitWithEventsDispatching("Both checks run again, and pass",
                () -> installation.isDone() && otherInstallation.isDone(), TIMEOUT);
        assertEquals(ServerInstallationStatus.INSTALLED, installation.join());
        assertEquals(ServerInstallationStatus.INSTALLED, otherInstallation.join());
        assertSize(2, questions);
    }

    public void testAnotherServerWhichIsInThatVersionIsInstalledAfterNotNow() throws Exception {
        installerOfShim(NOT_SET).checkInstallation();
        waitForQuestions(1);
        var other = installerOf(program(tools.resolve(".local/share/mise/shims/other-ls"), NOT_SET));
        declined(other);

        questions.get(0).versionOffer().setVersion();

        PlatformTestUtil.waitWithEventsDispatching("The other server is installed",
                () -> other.getStatus() == ServerInstallationStatus.INSTALLED, TIMEOUT);
        assertFalse(other.isInstallationDeclined());
        assertSize(2, questions);
    }

    public void testAnotherServerWhichIsStillMissingStaysSilentAfterNotNow() throws Exception {
        var other = installerWhichGemInstalls(shimOfGem());
        declined(other);

        inBackground(() -> {
            other.checkAgainAfterVersionSet(getProject());
            return null;
        });

        assertTrue(other.isInstallationDeclined());
        assertSize(1, questions);
    }

    public void testAnotherServerIsNotAskedAgainForTheProjectWhichAskedLast() throws Exception {
        var other = installerOfShim(NOT_SET);
        declined(other);
        // A file of another project, which sets no version, asked for the server since
        other.setCommandsProject(ProjectManager.getInstance().getDefaultProject());
        Files.writeString(projectDir.resolve("version-is-set.txt"), "");

        inBackground(() -> {
            other.checkAgainAfterVersionSet(getProject());
            return null;
        });

        PlatformTestUtil.waitWithEventsDispatching("The check ends", () -> !other.isInstallationInProgress()
                || questions.size() > 1, TIMEOUT);
        assertSize(1, questions);
        assertEquals(ServerInstallationStatus.INSTALLED, other.getStatus());
    }

    public void testAStartInAnotherProjectWhileTheCheckRunsStaysInItsProject() throws Exception {
        var other = installerOfShim(NOT_SET);
        declined(other);
        Files.writeString(projectDir.resolve("version-is-set.txt"), "");
        var otherProject = ProjectManager.getInstance().getDefaultProject();
        // As a restart of the language server in the other project
        afterCheck = () -> {
            afterCheck = null;
            other.askAgainIfDeclined();
            other.setCommandsProject(otherProject);
        };

        inBackground(() -> {
            other.checkAgainAfterVersionSet(getProject());
            return null;
        });
        assertNull("The check ran", afterCheck);
        other.checkInstallation();

        assertSame(otherProject, other.getCommandsProject());
        waitForQuestions(2);
        answers.get(1).complete(false);
    }

    public void testAStartInAnotherProjectAfterTheCheckStaysInItsProject() throws Exception {
        var other = installerOfShim(NOT_SET);
        declined(other);
        Files.writeString(projectDir.resolve("version-is-set.txt"), "");
        var otherProject = ProjectManager.getInstance().getDefaultProject();
        // As a restart of the language server in the other project, just before the installer selects this one
        var restart = new Thread(() -> {
            other.askAgainIfDeclined();
            other.setCommandsProject(otherProject);
        }, "restart in another project");
        beforeSelection = () -> {
            beforeSelection = null;
            restart.start();
            while (restart.isAlive() && restart.getState() != Thread.State.BLOCKED) {
                Thread.onSpinWait();
            }
        };

        inBackground(() -> {
            other.checkAgainAfterVersionSet(getProject());
            return null;
        });
        assertNull("The check passed", beforeSelection);
        PlatformTestUtil.waitWithEventsDispatching("The restart goes on", () -> !restart.isAlive(), TIMEOUT);
        other.reset();
        other.checkInstallation();

        assertSame(otherProject, other.getCommandsProject());
        other.reset();
    }

    public void testADebugAdapterWhichIsInThatVersionLosesItsQuestion() throws Exception {
        installerOfShim(NOT_SET).checkInstallation();
        waitForQuestions(1);
        var program = program(tools.resolve(".local/share/mise/shims/other-dap"), NOT_SET);
        var debugAdapter = new UserDefinedDebugAdapterServerDefinition(UUID.randomUUID().toString(), "Test adapter",
                "\"" + program + "\"", List.of(), List.of());
        debugAdapter.setInstallerConfiguration(definitions.get(0).getInstallerConfigurationContent());
        DebugAdapterManager.getInstance().addDebugAdapterServer(debugAdapter);
        try {
            var installer = (DebugAdapterServerInstallerBase) debugAdapter.getServerInstaller();
            assertNotNull(installer);
            installer.setProject(getProject());
            var installation = installer.checkInstallation();
            waitForQuestions(2);

            questions.get(0).versionOffer().setVersion();

            PlatformTestUtil.waitWithEventsDispatching("The check runs again, and passes", installation::isDone,
                    TIMEOUT);
            assertEquals(ServerInstallationStatus.INSTALLED, installation.join());
            assertSize(2, questions);
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(debugAdapter);
        }
    }

    public void testTheQuestionOfAnotherProjectStays() throws Exception {
        var other = installerOfShim(NOT_SET);
        other.checkInstallation();
        waitForQuestions(1);
        Files.writeString(projectDir.resolve("version-is-set.txt"), "");

        inBackground(() -> {
            other.checkAgainAfterVersionSet(ProjectManager.getInstance().getDefaultProject());
            return null;
        });

        assertFalse(answers.get(0).isDone());
        answers.get(0).complete(false);
    }

    public void testTheQuestionOfAServerOfAnotherRuntimeStays() throws Exception {
        var installation = installerOfShim(NOT_SET).checkInstallation();
        waitForQuestions(1);
        var other = installerOf(program(tools.resolve(".local/share/mise/shims/other-ls"), NOT_SET),
                "gem install fake-ls", "node");
        other.checkInstallation();
        waitForQuestions(2);

        questions.get(0).versionOffer().setVersion();

        PlatformTestUtil.waitWithEventsDispatching("The first check passes", installation::isDone, TIMEOUT);
        PlatformTestUtil.waitWithEventsDispatching("The version is told", () -> notifications.stream().anyMatch(
                notification -> notification.getTitle().equals("Ruby 4.0.9 is set for the project")), TIMEOUT);
        assertFalse(answers.get(1).isDone());
        answers.get(1).complete(false);
    }

    // The program of the server before a start

    public void testTheStartOffersTheVersionWhichTheProgramNeeds() throws Exception {
        ruby();
        var program = program(tools.resolve(".local/share/mise/shims/fake-ls"), NOT_SET);
        var started = new AtomicInteger();

        var failure = checkStart(program, projectDir, started::incrementAndGet);

        assertNotNull("ruby runs, as the one of the system, but not the program", failure);
        assertEquals("Test server (language server) doesn&#39;t run in the project &#39;"
                        + getProject().getName() + "&#39;",
                failure.title());
        assertTrue(failure.content(), failure.content().contains("mise use ruby@4.0.9"));
        assertEquals(List.of("Set Ruby 4.0.9 for This Project"),
                failure.actions().stream().map(AnAction::getTemplateText).toList());

        fire(failure);

        PlatformTestUtil.waitWithEventsDispatching("The server starts again", () -> started.get() == 1, TIMEOUT);
        assertEquals("use ruby@4.0.9", versionWhichIsSet());
        assertNull("It starts now", checkStart(program, projectDir, null));
    }

    public void testTheActionOfTheStartReplacesNoVersionWhichIsSetMeanwhile() throws Exception {
        ruby();
        var started = new AtomicInteger();
        var failure = checkStart(program(tools.resolve(".local/share/mise/shims/fake-ls"), NOT_SET), projectDir,
                started::incrementAndGet);
        assertNotNull(failure);
        Files.writeString(projectDir.resolve("project-version.txt"), "3.3.0");

        fire(failure);

        PlatformTestUtil.waitWithEventsDispatching("The server starts again", () -> started.get() == 1, TIMEOUT);
        assertFalse(Files.exists(projectDir.resolve("version-is-set.txt")));
    }

    private static void fire(@NotNull InstallerContext.StartFailure failure) {
        var notification = new Notification("LSP4IJ", "", NotificationType.ERROR);
        notification.addAction(failure.actions().get(0));
        Notification.fire(notification, failure.actions().get(0), null);
    }

    public void testTheStartDoesNotRunTheProgramWhenTheProjectSetsAVersion() throws Exception {
        ruby();
        Files.writeString(projectDir.resolve("project-version.txt"), "3.3.0");

        // It may be one which waits for its client
        assertNull(checkStart(programWhichSaysThatItRuns(), projectDir, null));
        assertFalse(Files.exists(tools.resolve("ran.txt")));
    }

    public void testTheStartInADirectoryWithAVersionOfItsOwn() throws Exception {
        ruby();
        Path directory = Files.createDirectories(projectDir.resolve("server"));
        Files.writeString(directory.resolve("project-version.txt"), "3.3.0");

        assertNull(checkStart(programWhichSaysThatItRuns(), directory, null));
        assertFalse(Files.exists(tools.resolve("ran.txt")));
    }

    public void testALanguageServerWhichRunsIsRestartedIfItIsInThatVersion() throws Exception {
        var languageServer = languageServerWhichRuns(".local/share/mise/shims/running-ls");
        var start = languageServer.getRunningStart();
        assertEquals(List.of("before"), starts());

        setVersionOfAnotherServer();

        PlatformTestUtil.waitWithEventsDispatching("It runs again, with the version", () -> starts().size() == 2
                && languageServer.getServerStatus() == ServerStatus.started, TIMEOUT);
        assertEquals(List.of("before", "version"), starts());
        keepProcess(languageServer);
        assertNotSame(start, languageServer.getRunningStart());
        assertEmpty(messagesOfKeptServers());

        // As the check for a start from before it, which a restart by the user replaced meanwhile
        var restarted = languageServer.getRunningStart();
        inBackground(() -> {
            languageServer.restartIfRunning(start);
            return null;
        });
        assertSame(restarted, languageServer.getRunningStart());
        assertEquals("No other start", List.of("before", "version"), starts());
    }

    public void testALanguageServerWhichRunsAndIsNotInThatVersionKeepsRunning() throws Exception {
        var languageServer = languageServerWhichRuns(".local/share/mise/shims/running-ls");
        var start = languageServer.getRunningStart();
        Files.writeString(projectDir.resolve("running-ls-is-missing.txt"), "");

        setVersionOfAnotherServer();

        PlatformTestUtil.waitWithEventsDispatching("The user is told", () -> !messagesOfKeptServers().isEmpty(),
                TIMEOUT);
        String content = messagesOfKeptServers().get(0).getContent();
        assertTrue(content, content.contains("Test server keeps running with the Ruby from before"));
        assertSame(start, languageServer.getRunningStart());
        assertEquals(List.of("before"), starts());
    }

    public void testALanguageServerWhichRunsAndIsNoShimKeepsRunning() throws Exception {
        assertKeepsRunningWithoutAWord(languageServerWhichRuns("bin/running-ls"), "before");
    }

    public void testALanguageServerOfAnotherToolKeepsRunning() throws Exception {
        assertKeepsRunningWithoutAWord(languageServerWhichRuns(".local/share/mise/shims/running-ls", "node"), "before");
    }

    /**
     * The action of a start whose runtime doesn't run, which isn't the one of a server without a version.
     */
    public void testTheActionOfAStartWhoseRuntimeDoesNotRunRestartsTheOthers() throws Exception {
        var languageServer = languageServerWhichRuns(".local/share/mise/shims/running-ls");
        // From here on, ruby is a shim which fails without a version
        NioFiles.deleteRecursively(tools.resolve(SystemInfo.isWindows ? "bin/ruby.cmd" : "bin/ruby"));
        program(tools.resolve(".local/share/mise/shims/ruby"), "it fails");
        var startsAgain = new AtomicInteger();
        var failure = checkStart(script(tools.resolve("bin/other-ls"), "exit 0", "@exit /b 0"), projectDir,
                startsAgain::incrementAndGet);
        assertNotNull(failure);
        assertEquals("Ruby doesn't run", StringUtil.unescapeXmlEntities(failure.title()));

        fire(failure);

        PlatformTestUtil.waitWithEventsDispatching("It runs again, with the version", () -> starts().size() == 2
                && languageServer.getServerStatus() == ServerStatus.started, TIMEOUT);
        waitForTheEndOfTheBackgroundTask();
        keepProcess(languageServer);
        assertEquals(List.of("before", "version"), starts());
        assertEquals(1, startsAgain.get());
    }

    public void testALanguageServerInADirectoryWithAVersionOfItsOwnIsNotRestarted() throws Exception {
        startDirectory = Files.createDirectory(projectDir.resolve("server"));
        Files.writeString(startDirectory.resolve("version-is-set.txt"), "");
        assertKeepsRunningWithoutAWord(languageServerWhichRuns(".local/share/mise/shims/running-ls"), "version");
    }

    public void testALanguageServerWhichIsNotInTheVersionOfItsOwnDirectoryKeepsRunning() throws Exception {
        startDirectory = Files.createDirectory(projectDir.resolve("server"));
        // Ruby 3.3.0, which doesn't have it: to install it in the version of the project wouldn't help
        Files.writeString(startDirectory.resolve("project-version.txt"), "");
        assertKeepsRunningWithoutAWord(languageServerWhichRuns(".local/share/mise/shims/running-ls"), "before");
    }

    private void assertKeepsRunningWithoutAWord(@NotNull LanguageServerWrapper languageServer,
                                                @NotNull String start) throws Exception {
        var running = languageServer.getRunningStart();

        setVersionOfAnotherServer();
        waitForTheEndOfTheBackgroundTask();

        assertSame(running, languageServer.getRunningStart());
        assertEmpty(messagesOfKeptServers());
        assertEquals(List.of(start), starts());
    }

    public void testALanguageServerOfAsdfWhichRunsIsRestarted() throws Exception {
        var languageServer = languageServerWhichRuns(".asdf/shims/running-ls");
        var installation = installerOf(program(tools.resolve(".asdf/shims/fake-ls"),
                "No version is set for command fake-ls",
                "Consider adding one of the following versions in your config file at .tool-versions", "ruby 4.0.9"))
                .checkInstallation();
        waitForQuestions(1);

        questions.get(0).versionOffer().setVersion();

        PlatformTestUtil.waitWithEventsDispatching("It runs again, with the version", () -> starts().size() == 2
                && languageServer.getServerStatus() == ServerStatus.started, TIMEOUT);
        assertTrue(installation.isDone());
        assertEquals(List.of("before", "version"), starts());
        keepProcess(languageServer);
    }

    public void testTheMessageFromBeforeGoesOnceTheServerWasCheckedAgain() throws Exception {
        ruby();
        var other = installerWhichGemInstalls(shimOfGem());
        var definition = definitions.get(definitions.size() - 1);
        declined(other);
        // The start asks again, and Not now then shows the message
        start(definition);
        waitForQuestions(2);
        answers.get(1).complete(false);
        PlatformTestUtil.waitWithEventsDispatching("It says that it can't start",
                () -> wrapperOf(definition) != null && wrapperOf(definition).getStartError() != null, TIMEOUT);
        var message = wrapperOf(definition).getStartError();

        installerOfShim(NOT_SET).checkInstallation();
        waitForQuestions(3);
        assertSame("It still shows", message, wrapperOf(definition).getStartError());
        questions.get(2).versionOffer().setVersion();

        PlatformTestUtil.waitWithEventsDispatching("The message goes", message::isExpired, TIMEOUT);
        assertNull("No other one comes", wrapperOf(definition).getStartError());
        assertTrue(other.isInstallationDeclined());
        assertSize(3, questions);
    }

    /**
     * Sets the version with the question of another server, and waits until its check passes.
     */
    private void setVersionOfAnotherServer() throws IOException {
        int number = questions.size() + 1;
        var installation = installerOfShim(NOT_SET).checkInstallation();
        waitForQuestions(number);
        questions.get(number - 1).versionOffer().setVersion();
        PlatformTestUtil.waitWithEventsDispatching("The version is set", installation::isDone, TIMEOUT);
    }

    private static void waitForTheEndOfTheBackgroundTask() {
        PlatformTestUtil.waitWithEventsDispatching("The task which set the version ends",
                () -> CoreProgressManager.getCurrentIndicators().isEmpty(), TIMEOUT);
    }

    private @NotNull List<Notification> messagesOfKeptServers() {
        return notifications.stream()
                .filter(notification -> notification.getTitle()
                        .equals("Test server (language server) isn&#39;t in Ruby 4.0.9"))
                .toList();
    }

    /**
     * Returns whether a version was set at each start of the language server of {@link #languageServerWhichRuns}.
     */
    private @NotNull List<String> starts() {
        try {
            Path starts = tools.resolve("starts.txt");
            return Files.exists(starts) ? Files.readAllLines(starts).stream().map(String::strip).toList() : List.of();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void keepProcess(@NotNull LanguageServerWrapper languageServer) {
        ProcessHandle.of(Objects.requireNonNull(languageServer.getCurrentProcessId())).ifPresent(process -> {
            // Those of a batch file too
            process.descendants().forEach(processes::add);
            processes.add(process);
        });
    }

    private void start(@NotNull UserDefinedLanguageServerDefinition definition) {
        // No file of it is open
        LanguageServerManager.getInstance(getProject())
                .start(definition, new LanguageServerManager.StartOptions().setForceStart(true));
    }

    private @Nullable LanguageServerWrapper wrapperOf(@NotNull UserDefinedLanguageServerDefinition definition) {
        return LanguageServiceAccessor.getInstance(getProject()).getStartedServers().stream()
                .filter(languageServer -> languageServer.getServerDefinition() == definition)
                .findFirst().orElse(null);
    }

    /**
     * Starts a language server with a program at the given path, which runs without a version too, as mise runs the one
     * of the system then, and waits until it runs.
     */
    private @NotNull LanguageServerWrapper languageServerWhichRuns(@NotNull String path) throws Exception {
        return languageServerWhichRuns(path, "ruby");
    }

    private @NotNull LanguageServerWrapper languageServerWhichRuns(@NotNull String path,
                                                                   @NotNull String tool) throws Exception {
        ruby();
        String java = ProcessHandle.current().info().command()
                .orElse(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        String classes = Objects.requireNonNull(PathManager.getJarPathForClass(AnsweringServer.class));
        String run = "\"" + java + "\" -cp \"" + classes + "\" " + quoted(AnsweringServer.class.getName());
        Path starts = tools.resolve("starts.txt");
        installerOf(script(tools.resolve(path), """
                [ "$1" = --version ] && exit 0
                [ -f version-is-set.txt ] && echo version >> 'STARTS' || echo before >> 'STARTS'
                exec RUN""".replace("STARTS", starts.toString()).replace("RUN", run), """
                @echo off
                if "%1"=="--version" exit /b 0
                if exist version-is-set.txt (echo version>> "STARTS") else (echo before>> "STARTS")
                RUN""".replace("STARTS", starts.toString()).replace("RUN", run)), "gem install fake-ls", tool);
        var definition = definitions.get(definitions.size() - 1);
        start(definition);
        PlatformTestUtil.waitWithEventsDispatching(() -> "The language server runs: "
                + (wrapperOf(definition) == null ? "none" : wrapperOf(definition).getServerStatus() + " "
                + wrapperOf(definition).getServerError()), () -> wrapperOf(definition) != null
                && wrapperOf(definition).getServerStatus() == ServerStatus.started, TIMEOUT);
        startDirectory = null;
        var languageServer = Objects.requireNonNull(wrapperOf(definition));
        keepProcess(languageServer);
        return languageServer;
    }

    private static @NotNull String quoted(@NotNull String argument) {
        // The $ of a nested class, which a shell takes for a variable
        return SystemInfo.isWindows ? argument : "'" + argument + "'";
    }

    /**
     * The process of a language server without capabilities, which answers each request until its input ends.
     */
    public static final class AnsweringServer {

        private static final Pattern ID = Pattern.compile("\"id\":\\s*(\"[^\"]*\"|\\d+)");

        public static void main(String[] args) throws IOException {
            var in = new BufferedInputStream(System.in);
            int length = 0;
            while (true) {
                String line = readLine(in);
                if (line == null) {
                    return;
                }
                if (line.startsWith("Content-Length:")) {
                    length = Integer.parseInt(line.substring(line.indexOf(':') + 1).strip());
                } else if (line.isEmpty()) {
                    String message = new String(in.readNBytes(length), StandardCharsets.UTF_8);
                    var id = ID.matcher(message);
                    if (message.contains("\"method\":\"exit\"")) {
                        return;
                    }
                    if (message.contains("\"method\"") && id.find()) {
                        String answer = "{\"jsonrpc\":\"2.0\",\"id\":" + id.group(1)
                                + ",\"result\":{\"capabilities\":{}}}";
                        System.out.print("Content-Length: " + answer.length() + "\r\n\r\n" + answer);
                        System.out.flush();
                    }
                }
            }
        }

        private static @Nullable String readLine(@NotNull InputStream in) throws IOException {
            var line = new StringBuilder();
            for (int read = in.read(); read != '\n'; read = in.read()) {
                if (read == -1) {
                    return null;
                }
                line.append((char) read);
            }
            return line.toString().strip();
        }
    }

    private void ruby() throws IOException {
        script(tools.resolve("bin/ruby"), "echo 'ruby 2.6.10'", "@echo ruby 2.6.10");
    }

    private @NotNull Path programWhichSaysThatItRuns() throws IOException {
        String ran = tools.resolve("ran.txt").toString();
        return script(tools.resolve(".local/share/mise/shims/fake-ls"),
                "echo ran > '" + ran + "'\necho '" + NOT_SET + "' >&2\nexit 1",
                "@echo off\necho ran> \"" + ran + "\"\necho " + NOT_SET + ">&2\nexit /b 1");
    }

    private @Nullable InstallerContext.StartFailure checkStart(@NotNull Path program,
                                                              @NotNull Path directory,
                                                              @Nullable Runnable startAgain) throws Exception {
        var installer = installerOf(program);
        return inBackground(() -> installer.checkStart(getProject(), "\"" + program + "\" --stdio",
                directory.toString(), environment(), startAgain, path -> {
                }));
    }

    private static <T> T inBackground(@NotNull Callable<T> callable) throws Exception {
        var future = ApplicationManager.getApplication().executeOnPooledThread(callable);
        PlatformTestUtil.waitWithEventsDispatching("It ends", future::isDone, TIMEOUT);
        return future.get();
    }

    /**
     * Has the given installer ask its question, which gets the answer Not now.
     */
    private void declined(@NotNull ServerInstallerBase installer) {
        int number = questions.size() + 1;
        var installation = installer.checkInstallation();
        waitForQuestions(number);
        answers.get(number - 1).complete(false);
        PlatformTestUtil.waitWithEventsDispatching("Not now ends the installation", installation::isDone, TIMEOUT);
        assertTrue(installer.isInstallationDeclined());
    }

    /**
     * A gem which runs without a version, as mise runs the one of the system then.
     */
    private @NotNull Path shimOfGem() throws IOException {
        return script(tools.resolve(".local/share/mise/shims/gem"), "exit 0", "@exit /b 0");
    }

    /**
     * Returns the installer of a server which is in no version yet.
     */
    private @NotNull LanguageServerInstallerBase installerWhichGemInstalls(@NotNull Path gem) {
        return installerOf(tools.resolve("bin/no-such-ls"),
                "\\\"" + gem.toString().replace('\\', '/') + "\\\" install fake-ls", "ruby");
    }

    private void assertOnlyTheInstallation(@NotNull ServerInstallerBase installer) {
        installer.checkInstallation();
        waitForQuestions(1);
        assertNull(questions.get(0).versionOffer());
        assertEquals("Install Test server (language server)?", questions.get(0).getTitle());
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

    private @NotNull LanguageServerInstallerBase installerOfShim(@NotNull String error) throws IOException {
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

    private @NotNull LanguageServerInstallerBase installerOf(@NotNull Path program) {
        return installerOf(program, "gem install fake-ls", "ruby");
    }

    private @NotNull LanguageServerInstallerBase installerOf(@NotNull Path program,
                                                             @NotNull String run,
                                                             @NotNull String tool) {
        var definition = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), null, "Test server",
                null, null, "\"" + program + "\" --stdio",
                (startDirectory != null ? startDirectory : projectDir).toString(), pathWithTools(), true, null,
                false, null, null, null, null, """
                {
                  "name": "Test server",
                  "scope": "global",
                  "check": {
                    "exec": { "name": "check", "command": "\\"${server.command.program}\\" --version", "timeout": 30000 }
                  },
                  "run": {
                    "exec": { "name": "run", "command": "RUN" }
                  },
                  "start": {
                    "checkRuntime": {
                      "name": "start",
                      "runtime": "Ruby",
                      "program": "ruby",
                      "command": "\\"${runtime.program}\\" --version",
                      "versionManagers": { "mise": "TOOL", "asdf": "TOOL" }
                    }
                  }
                }""".replace("RUN", run).replace("TOOL", tool), null) {
            private LanguageServerInstallerBase installer;

            @Override
            public ServerInstaller getServerInstaller() {
                // The one of the test, with its environment, as what looks for the other servers finds it
                return installer != null ? installer : super.getServerInstaller();
            }
        };
        definitions.add(definition);
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), definition, List.of());
        var installer = new UserDefinedLanguageServerInstaller(definition) {
            @Override
            protected @NotNull InstallerContext createInstallerContext(@NotNull InstallerContext.InstallerAction action,
                                                                       @NotNull ProgressIndicator indicator) {
                var context = super.createInstallerContext(action, indicator);
                context.setEnvironment(environment());
                return context;
            }

            @Override
            protected void setProjectOfNextCheck(@NotNull Project project) {
                var before = beforeSelection;
                if (before != null) {
                    before.run();
                }
                super.setProjectOfNextCheck(project);
            }

            @Override
            protected boolean checkServerInstalled(@NotNull ProgressIndicator indicator) throws Exception {
                boolean installed = super.checkServerInstalled(indicator);
                var after = afterCheck;
                if (after != null) {
                    after.run();
                }
                return installed;
            }
        };
        // As the start of the language server does, which InstallerProjectDirectoryTest checks
        installer.setCommandsProject(getProject());
        definition.installer = installer;
        return installer;
    }

    /**
     * Returns the environment of the IDE, whose PATH starts with the mise of the test, under the name that the OS gives
     * it, as {@code Path} on Windows.
     */
    private @NotNull Map<String, String> environment() {
        Map<String, String> environment = new HashMap<>(EnvironmentUtil.getEnvironmentMap());
        String name = environment.keySet().stream().filter("PATH"::equalsIgnoreCase).findFirst().orElse("PATH");
        String directories = tools.resolve("bin") + File.pathSeparator + tools.resolve(".local/share/mise/shims");
        environment.merge(name, directories, (path, first) -> first + File.pathSeparator + path);
        return environment;
    }

    /**
     * Returns the PATH of {@link #environment()}, for the process of a language server.
     */
    private @NotNull Map<String, String> pathWithTools() {
        Map<String, String> path = new HashMap<>(environment());
        path.keySet().removeIf(name -> !"PATH".equalsIgnoreCase(name));
        return path;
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
