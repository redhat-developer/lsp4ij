/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.project;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.command.CommandEvent;
import com.intellij.openapi.command.CommandListener;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.SystemProperties;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateBase;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateUpdate;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener.LanguageServerChangedEvent;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.settings.ui.ServerMappingsPanel;
import com.redhat.devtools.lsp4ij.templates.FakeMergeWindows;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import com.redhat.devtools.lsp4ij.templates.TemplateUpdate;
import com.redhat.devtools.lsp4ij.templates.TemplateUpdates;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.CLIENT_SETTINGS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.SETTINGS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.TEMPLATE_FILE_NAME;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.assertNoReload;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.assertRevisionOnDisk;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.awaitOnDisk;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.changeInTheVfsAndUndoOnDisk;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.fire;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.keepFromBeingPutBack;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.loadTheChanges;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.recordFailureNotifications;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.refreshItsFolder;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.refuseToCheckOut;

/**
 * The updates from their templates (#2589) of the language servers which a project shares in {@code .lsp4ij/lsp/}
 * (G23 of #2588): each load of the folders of the project tells of those whose template a later LSP4IJ improved, in
 * that project, with where the project shares them; Apply writes the files of the folder and of its {@code base/} in
 * one write, and Ignore this version writes the version into its {@code template.json}, which the team shares; a write
 * which can't be made, as over a file with unsaved changes, saves nothing, and says why; the update of a teammate,
 * which a pull brings, tells nothing; and an update whose server a pull changed since its action began, as while its
 * merge window showed, saves nothing over what the pull brought.
 */
public class ProjectLanguageServerTemplateUpdateTest extends ProjectLanguageServersTestCase {

    private static final String TEMPLATE_ID = "project-template-update-test-server";
    private static final String OTHER_TEMPLATE_ID = "project-template-update-test-other-server";
    private static final String FOLDER_NAME = "tus-server";
    private static final String CONFIGURATION = "{\n  \"lint\": true\n}";
    private static final String UPDATED_CONFIGURATION = "{\n  \"lint\": true,\n  \"format\": true\n}";
    private static final String CLIENT_CONFIGURATION = "{\n  \"trace\": true\n}";
    private static final String INSTALLER = "{\n  \"id\": \"project-template-update-test-server\"\n}";

    // The notifications of the project of the test, and of the other project
    private final List<Notification> notified = new CopyOnWriteArrayList<>();
    private final List<Notification> notifiedInOtherProject = new CopyOnWriteArrayList<>();
    private List<LanguageServerTemplate> templates;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The bundled templates are read from the jar of LSP4IJ in the test sandbox, outside the roots that a test may
        // read
        String bundled = PathManager.getResourceRoot(LanguageServerTemplateManager.class, "/templates/lsp");
        assertNotNull(bundled);
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), bundled);
        templates = LanguageServerTemplateManager.getInstance().getTemplates();
        getProject().getMessageBus().connect(getTestRootDisposable())
                .subscribe(Notifications.TOPIC, new Notifications() {
                    @Override
                    public void notify(@NotNull Notification notification) {
                        notified.add(notification);
                    }
                });
        otherProject.getMessageBus().connect(getTestRootDisposable())
                .subscribe(Notifications.TOPIC, new Notifications() {
                    @Override
                    public void notify(@NotNull Notification notification) {
                        notifiedInOtherProject.add(notification);
                    }
                });
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            notified.forEach(Notification::expire);
            notifiedInOtherProject.forEach(Notification::expire);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testALoadTellsOfALanguageServerOfTheProjectWhoseTemplateChangedAndWhereItIsShared() throws Exception {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_CONFIGURATION));

        var projectServer = pull(model(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION));

        var told = checked(getProject());
        assertEquals(1, told.size());
        var notification = told.get(0);
        assertEquals(LanguageServerBundle.message("template.update.notification.title.languageServer"),
                notification.getTitle());
        assertEquals(LanguageServerBundle.message("template.update.notification.content.release", "Project server",
                        "0.31.2") + "<br>" + LanguageServerBundle.message(
                        "language.server.project.template.update.shared", ".lsp4ij/lsp/" + FOLDER_NAME),
                notification.getContent());
        assertEquals(List.of(LanguageServerBundle.message("template.update.action.showChanges"),
                        LanguageServerBundle.message("template.update.action.apply"),
                        LanguageServerBundle.message("template.update.action.ignore")),
                notification.getActions().stream().map(action -> action.getTemplatePresentation().getText())
                        .toList());
        assertEquals("in the project of the language server", List.of(notification), templateNotifications());
        assertEmpty("not in another project", notifiedInOtherProject);
        assertTrue("registered in its project", update(projectServer).isRegistered());
        assertEquals(List.of(projectServer.getId()), idsOf(TemplateUpdates.findOutdated(getProject())));
        assertEmpty("the IDE's language servers only", idsOf(TemplateUpdates.findOutdated()));
        assertEmpty("not one of another project", idsOf(TemplateUpdates.findOutdated(otherProject)));
    }

    public void testApplyWritesTheFolderAndItsBaseTogether() throws Exception {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        var newTemplate = template("0.31.2", UPDATED_CONFIGURATION);
        useTemplate(newTemplate);
        var projectServer = pull(model(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION));
        var notification = checked(getProject()).get(0);
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        fire(notification, LanguageServerBundle.message("template.update.action.apply"));

        assertEmpty(failures);
        assertTrue(notification.isExpired());
        Path folder = projectServer.getFolder();
        assertJson(UPDATED_CONFIGURATION, awaitOnDisk(folder.resolve(SETTINGS_FILE_NAME),
                text -> text != null && text.contains("format"), "the merged configuration"));
        String baseTemplate = awaitOnDisk(folder.resolve(LanguageServerFolderContent.BASE_FOLDER)
                        .resolve(TEMPLATE_FILE_NAME), text -> text != null && text.contains("0.31.2"),
                "the release of the new base");
        assertEquals("0.31.2", JsonParser.parseString(baseTemplate).getAsJsonObject().get("lastChanged")
                .getAsString());
        assertJson(UPDATED_CONFIGURATION, awaitOnDisk(folder.resolve(LanguageServerFolderContent.BASE_FOLDER)
                .resolve(SETTINGS_FILE_NAME), text -> text != null && text.contains("format"), "the new base"));
        // One write, whose revision the language server took: the next one is made against it
        assertRevisionOnDisk(projectServer.getRevision(), folder, FolderRevision.Format.LANGUAGE_SERVER);
        assertNoReload(getProject());
        assertSame(projectServer, ProjectLanguageServers.getInstance(getProject())
                .getServerDefinition(projectServer.getId()));
        assertEquals("0.31.2", projectServer.getTemplateBase().getTemplateVersion());
        assertJson(UPDATED_CONFIGURATION, projectServer.getModel().configuration());
        assertJson(UPDATED_CONFIGURATION, ProjectLanguageServers.getInstance(getProject()).getConfigurations()
                .getLanguageServerSettings(projectServer.getId()).getConfigurationContent());
        assertTrue(notified.stream().anyMatch(n -> LanguageServerBundle.message("template.update.applied",
                "Project server", "Template server").equals(n.getContent())));
        assertFalse(update(projectServer).isOutdated());
    }

    public void testApplyKeepsAPathOfTheUsersHomeAsTheFolderHasIt() throws Exception {
        // The folder has the path macros of its command and its working directory only: a path in a configuration stays
        // as the folder has it, rather than become $USER_HOME$, which LSP4IJ would resolve to the home of each teammate
        String path = FileUtil.toSystemIndependentName(SystemProperties.getUserHome()) + "/tools/lint";
        String configuration = "{\n  \"lint\": true,\n  \"path\": \"" + path + "\"\n}";
        var oldTemplate = template("0.31.1", CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_CONFIGURATION));
        var projectServer = pull(model(LanguageServerTemplateBase.of(oldTemplate), configuration));
        var notification = checked(getProject()).get(0);

        fire(notification, LanguageServerBundle.message("template.update.action.apply"));

        assertTrue(notification.isExpired());
        assertJson("{\"lint\": true, \"path\": \"" + path + "\", \"format\": true}",
                awaitOnDisk(projectServer.getFolder().resolve(SETTINGS_FILE_NAME),
                        text -> text != null && text.contains("format"), "the merged configuration"));
    }

    public void testIgnoreWritesTheIgnoredVersionIntoTheTemplateJsonOfTheFolder() throws Exception {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_CONFIGURATION));
        var projectServer = pull(model(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION));
        var notification = checked(getProject()).get(0);

        fire(notification, LanguageServerBundle.message("template.update.action.ignore"));

        assertTrue(notification.isExpired());
        String template = awaitOnDisk(projectServer.getFolder().resolve(TEMPLATE_FILE_NAME),
                text -> text != null && text.contains("ignoredTemplateVersion"), "the ignored version");
        assertEquals("0.31.2", JsonParser.parseString(template).getAsJsonObject().get("ignoredTemplateVersion")
                .getAsString());
        assertEquals("0.31.2", projectServer.getIgnoredTemplateVersion());
        assertJson("nothing else changes", CONFIGURATION, Files.readString(projectServer.getFolder()
                .resolve(SETTINGS_FILE_NAME)));
        assertEquals("0.31.1", projectServer.getTemplateBase().getTemplateVersion());
        assertNoReload(getProject());
        assertFalse(update(projectServer).isOutdated());
        assertEmpty(idsOf(TemplateUpdates.findOutdated(getProject())));
    }

    public void testALoadDoesNotTellAgainOfALanguageServerWhoseNotificationShows() throws Exception {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_CONFIGURATION));
        pull(model(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION));
        var notification = checked(getProject()).get(0);

        // A pull which brings another language server, without a template
        pull("other-server", model(UUID.randomUUID().toString(), PATTERN));

        assertEmpty("told once", checked(getProject()));
        assertFalse(notification.isExpired());
        assertEquals(List.of(notification), templateNotifications());

        // Once it expired without an action of its own, the next load tells again
        notification.expire();
        pull("third-server", model(UUID.randomUUID().toString(), PATTERN));

        var again = checked(getProject());
        assertEquals(1, again.size());
        assertNotSame(notification, again.get(0));
        assertEquals(2, templateNotifications().size());
    }

    public void testAnUpdateOfATeammateWhichAPullBringsExpiresTheNotificationAndTellsNothing() throws Exception {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        var newTemplate = template("0.31.2", UPDATED_CONFIGURATION);
        useTemplate(newTemplate);
        var model = model(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION);
        var projectServer = pull(model);
        var notification = checked(getProject()).get(0);

        // The folder as the teammate's Apply wrote it, which a pull brings
        writeFolder(projectServer.getFolder(), model.toBuilder()
                .configuration(UPDATED_CONFIGURATION)
                .templateBase(LanguageServerTemplateBase.of(newTemplate))
                .build());
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEmpty(checked(getProject()));
        assertTrue("no longer offered", notification.isExpired());
        assertEquals(List.of(notification), templateNotifications());
        assertSame("updated in place", projectServer, ProjectLanguageServers.getInstance(getProject())
                .getServerDefinition(projectServer.getId()));
        assertEquals("0.31.2", projectServer.getTemplateBase().getTemplateVersion());
        assertFalse(update(projectServer).isOutdated());
        assertEmpty(idsOf(TemplateUpdates.findOutdated(getProject())));
    }

    public void testALanguageServerWhichAPullBringsWithTheBaseOfTheTemplateIsNotToldOf() throws Exception {
        var template = template("0.31.2", UPDATED_CONFIGURATION);
        useTemplate(template);

        // With an outdated one in the same pull, which is told of
        var servers = pull(Map.of(FOLDER_NAME, model(LanguageServerTemplateBase.of(template), UPDATED_CONFIGURATION),
                "outdated-server", model(LanguageServerTemplateBase.of(template("0.31.1", CONFIGURATION)),
                        CONFIGURATION)));

        assertEquals(1, checked(getProject()).size());
        assertEquals(1, templateNotifications().size());
        assertEquals("the outdated one only", List.of(servers.get("outdated-server").getId()),
                idsOf(TemplateUpdates.findOutdated(getProject())));
    }

    public void testABaseOfALaterLsp4ijThanThisOneIsNotOutdated() throws Exception {
        // As the update which a teammate with a later LSP4IJ committed
        var laterTemplate = template("0.32.0", "{\n  \"lint\": false\n}");
        useTemplate(template("0.31.2", UPDATED_CONFIGURATION));

        // With an outdated one in the same pull, which is told of
        var servers = pull(Map.of(FOLDER_NAME, model(LanguageServerTemplateBase.of(laterTemplate),
                        "{\n  \"lint\": false\n}"),
                "outdated-server", model(LanguageServerTemplateBase.of(template("0.31.1", CONFIGURATION)),
                        CONFIGURATION)));

        assertFalse(update(servers.get(FOLDER_NAME)).isOutdated());
        assertEquals(1, checked(getProject()).size());
        assertEquals(1, templateNotifications().size());
        assertEquals("the outdated one only", List.of(servers.get("outdated-server").getId()),
                idsOf(TemplateUpdates.findOutdated(getProject())));
    }

    public void testApplyOverAFileWithUnsavedChangesSavesNothingAndSaysWhy() throws Exception {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_CONFIGURATION));
        var projectServer = pull(model(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION));
        var notification = checked(getProject()).get(0);
        var revision = projectServer.getRevision();
        var settings = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectServer.getFolder()
                .resolve(SETTINGS_FILE_NAME));
        assertNotNull(settings);
        String onDisk = Files.readString(settings.toNioPath());
        FileEditorManager.getInstance(getProject()).openFile(settings, true);
        var documents = FileDocumentManager.getInstance();
        var document = documents.getDocument(settings);
        assertNotNull(document);
        try {
            WriteCommandAction.runWriteCommandAction(getProject(), () -> document.setText(
                    "{\n  \"typed\": \"by the user\"\n}"));
            var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

            fire(notification, LanguageServerBundle.message("template.update.action.apply"));

            assertEquals(1, failures.size());
            assertTrue(failures.get(0), failures.get(0).startsWith(LanguageServerBundle.message(
                    "template.update.failed", "Project server", "")));
            assertTrue(failures.get(0), failures.get(0).contains(StringUtil.escapeXmlEntities(
                    LanguageServerBundle.message("language.server.project.failure.unsaved", ""))));
            assertFalse("offered still", notification.isExpired());
            assertTrue("what the user typed stays, unsaved", documents.isDocumentUnsaved(document));
            assertEquals("{\n  \"typed\": \"by the user\"\n}", document.getText());
            assertEquals(onDisk, Files.readString(settings.toNioPath()));
            assertEquals("0.31.1", JsonParser.parseString(Files.readString(projectServer.getFolder()
                            .resolve(LanguageServerFolderContent.BASE_FOLDER).resolve(TEMPLATE_FILE_NAME)))
                    .getAsJsonObject().get("lastChanged").getAsString());
            assertSame(revision, projectServer.getRevision());
            assertEquals("0.31.1", projectServer.getTemplateBase().getTemplateVersion());
            assertTrue(update(projectServer).isOutdated());
        } finally {
            FileEditorManager.getInstance(getProject()).closeFile(settings);
            documents.reloadFromDisk(document);
        }
    }

    public void testApplyOverAFolderWhichChangedOnDiskSavesNothingAndSaysWhy() throws Exception {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_CONFIGURATION));
        var projectServer = pull(model(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION));
        var notification = checked(getProject()).get(0);
        // As a pull outside of the IDE, which the VFS hasn't refreshed yet
        Path settings = projectServer.getFolder().resolve(SETTINGS_FILE_NAME);
        String pulled = "{\n  \"lint\": false\n}\n";
        Files.writeString(settings, pulled);
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        fire(notification, LanguageServerBundle.message("template.update.action.apply"));

        assertEquals(List.of(LanguageServerBundle.message("template.update.failed", "Project server",
                LanguageServerBundle.message("language.server.project.failure.changed",
                        ".lsp4ij/lsp/" + FOLDER_NAME))), failures);
        assertFalse("offered still", notification.isExpired());
        assertEquals("what the pull brought stays", pulled, Files.readString(settings));
        assertEquals("0.31.1", projectServer.getTemplateBase().getTemplateVersion());
    }

    public void testIgnoreOverAFileWithUnsavedChangesKeepsTheNotificationAndSaysWhy() throws Exception {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_CONFIGURATION));
        var projectServer = pull(model(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION));
        var notification = checked(getProject()).get(0);
        var template = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectServer.getFolder()
                .resolve(TEMPLATE_FILE_NAME));
        assertNotNull(template);
        String onDisk = Files.readString(template.toNioPath());
        FileEditorManager.getInstance(getProject()).openFile(template, true);
        var documents = FileDocumentManager.getInstance();
        var document = documents.getDocument(template);
        assertNotNull(document);
        try {
            WriteCommandAction.runWriteCommandAction(getProject(), () -> document.setText(
                    document.getText().replace("Project server", "Renamed in the editor")));
            var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

            fire(notification, LanguageServerBundle.message("template.update.action.ignore"));

            assertEquals(1, failures.size());
            assertTrue(failures.get(0), failures.get(0).startsWith(LanguageServerBundle.message(
                    "language.server.project.template.ignore.failed", "Project server", "")));
            assertTrue(failures.get(0), failures.get(0).contains(StringUtil.escapeXmlEntities(
                    LanguageServerBundle.message("language.server.project.failure.unsaved", ""))));
            assertFalse("to ignore it once the file is saved", notification.isExpired());
            assertEquals(onDisk, Files.readString(template.toNioPath()));
            assertNull(projectServer.getIgnoredTemplateVersion());
            assertTrue(update(projectServer).isOutdated());
        } finally {
            FileEditorManager.getInstance(getProject()).closeFile(template);
            documents.reloadFromDisk(document);
        }
    }

    public void testAPullWhichRemovesALanguageServerExpiresItsNotificationAndItsUpdateSavesNothing() throws Exception {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_CONFIGURATION));
        var projectServer = pull(model(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION));
        var notification = checked(getProject()).get(0);
        // As the notification has it
        var update = update(projectServer);

        // A pull which removes the folder
        FileUtil.delete(projectServer.getFolder().toFile());
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEmpty(checked(getProject()));
        assertTrue("no longer offered", notification.isExpired());
        assertNull(ProjectLanguageServers.getInstance(getProject()).getServerDefinition(projectServer.getId()));

        // Its Apply, as the user may click it before the check of the load expired it
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());
        var done = apply(update);

        assertTrue("the update is over", done.get());
        assertEquals(List.of(failed(LanguageServerBundle.message("template.update.removed"))), failures);
        assertFalse("nothing is written", Files.exists(projectServer.getFolder()));
    }

    public void testAPullWhichBringsTheVersionWhichATeammateIgnoredExpiresTheNotification() throws Exception {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_CONFIGURATION));
        var model = model(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION);
        var projectServer = pull(model);
        var notification = checked(getProject()).get(0);

        // The template.json of the teammate's Ignore this version, which a pull brings
        writeFolder(projectServer.getFolder(), model.toBuilder().ignoredTemplateVersion("0.31.2").build());
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEmpty(checked(getProject()));
        assertTrue("no longer offered", notification.isExpired());
        assertEquals(List.of(notification), templateNotifications());
        assertEquals("0.31.2", projectServer.getIgnoredTemplateVersion());
        assertEquals("0.31.1", projectServer.getTemplateBase().getTemplateVersion());
    }

    public void testAPullWhichChangesTheSettingsButNotTheBaseKeepsTheNotificationWhoseApplyTakesThem()
            throws Exception {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_CONFIGURATION));
        var model = model(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION);
        var projectServer = pull(model);
        var notification = checked(getProject()).get(0);

        // A teammate's change of the configuration, which a pull brings
        writeFolder(projectServer.getFolder(), model.toBuilder()
                .configuration("{\n  \"lint\": true,\n  \"teammate\": true\n}")
                .build());
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEmpty("told once", checked(getProject()));
        assertFalse("offered still", notification.isExpired());
        assertEquals(List.of(notification), templateNotifications());

        fire(notification, LanguageServerBundle.message("template.update.action.apply"));

        assertTrue(notification.isExpired());
        assertJson("the teammate's change stays", "{\"lint\": true, \"teammate\": true, \"format\": true}",
                awaitOnDisk(projectServer.getFolder().resolve(SETTINGS_FILE_NAME),
                        text -> text != null && text.contains("format"), "the merged configuration"));
    }

    public void testAnUpdateWhichAPullGaveTheLaterBaseOfATeammateSavesNothing() throws Exception {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_CONFIGURATION));
        var model = model(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION);
        var projectServer = pull(model);
        var notification = checked(getProject()).get(0);
        // As the notification has it
        var update = update(projectServer);

        // The update which a teammate with a later LSP4IJ committed, which a pull brings
        String later = "{\n  \"lint\": false\n}";
        writeFolder(projectServer.getFolder(), model.toBuilder()
                .configuration(later)
                .templateBase(LanguageServerTemplateBase.of(template("0.32.0", later)))
                .build());
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        assertEmpty(checked(getProject()));
        assertTrue(notification.isExpired());
        var revision = projectServer.getRevision();

        // Its Apply, as the user may click it before the check of the load expired it
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());
        var done = apply(update);

        assertTrue("the update is over", done.get());
        assertSame("nothing is written", revision, projectServer.getRevision());
        assertEquals("0.32.0", projectServer.getTemplateBase().getTemplateVersion());
        assertEquals("the base of the teammate's LSP4IJ stays", "0.32.0", JsonParser.parseString(Files.readString(
                        projectServer.getFolder().resolve(LanguageServerFolderContent.BASE_FOLDER)
                                .resolve(TEMPLATE_FILE_NAME)))
                .getAsJsonObject().get("lastChanged").getAsString());
        assertJson(later, Files.readString(projectServer.getFolder().resolve(SETTINGS_FILE_NAME)));
        assertEquals(List.of(failed(LanguageServerBundle.message("template.update.updatedMeanwhile"))), failures);
    }

    public void testAPullWhichLoadsWhileAMergeWindowShowsKeepsWhatItBrought() throws Exception {
        var mergeWindows = FakeMergeWindows.install(getProject(), getTestRootDisposable());
        var oldTemplate = template("0.31.1", CONFIGURATION);
        var newTemplate = template("0.31.2", "{\n  \"lint\": false,\n  \"format\": true\n}");
        newTemplate.setClientConfiguration("{\n  \"trace\": \"messages\"\n}");
        useTemplate(newTemplate);
        // The user's own lint, which conflicts with the template's
        var model = model(LanguageServerTemplateBase.of(oldTemplate), "{\n  \"lint\": \"strict\"\n}");
        var projectServer = pull(model);
        var notification = checked(getProject()).get(0);
        // The merge window of the conflict stays open, beside the IDE
        mergeWindows.thenHold();
        fire(notification, LanguageServerBundle.message("template.update.action.apply"));
        assertTrue(mergeWindows.isHolding());

        // Meanwhile, a teammate's change of the client configuration, which a pull brings, and which the update would
        // write over with the template's
        String pulled = "{\n  \"trace\": false\n}";
        writeFolder(projectServer.getFolder(), model.toBuilder().clientConfiguration(pulled).build());
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        assertEmpty(checked(getProject()));
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        mergeWindows.resolveHeld("{\n  \"lint\": \"strict\",\n  \"format\": true\n}");
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertJson("what the pull brought stays", pulled, projectServer.getModel().clientConfiguration());
        assertJson(pulled, Files.readString(projectServer.getFolder().resolve(CLIENT_SETTINGS_FILE_NAME)));
        assertJson("{\"lint\": \"strict\"}", Files.readString(projectServer.getFolder().resolve(SETTINGS_FILE_NAME)));
        assertEquals("0.31.1", projectServer.getTemplateBase().getTemplateVersion());
        assertEquals(List.of(failed(LanguageServerBundle.message("language.server.project.failure.changed",
                ".lsp4ij/lsp/" + FOLDER_NAME))), failures);
        assertFalse("offered still, to try again", notification.isExpired());
    }

    public void testAPullOfAnotherFileWhileAMergeWindowShowsFailsTheWriteAsChanged() throws Exception {
        var mergeWindows = FakeMergeWindows.install(getProject(), getTestRootDisposable());
        var oldTemplate = template("0.31.1", CONFIGURATION);
        useTemplate(template("0.31.2", "{\n  \"lint\": false,\n  \"format\": true\n}"));
        var model = model(LanguageServerTemplateBase.of(oldTemplate), "{\n  \"lint\": \"strict\"\n}");
        var projectServer = pull(model);
        var notification = checked(getProject()).get(0);
        mergeWindows.thenHold();
        fire(notification, LanguageServerBundle.message("template.update.action.apply"));
        assertTrue(mergeWindows.isHolding());

        // Meanwhile, a pull which renames the language server only, which the update doesn't merge: its write, against
        // the folder as Apply began, fails as the folder changed since
        writeFolder(projectServer.getFolder(), model.toBuilder().name("Renamed by a teammate").build());
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        assertEmpty(checked(getProject()));
        assertEquals("Renamed by a teammate", projectServer.getDisplayName());
        var revision = projectServer.getRevision();
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        mergeWindows.resolveHeld("{\n  \"lint\": \"strict\",\n  \"format\": true\n}");
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertEquals(List.of(failed("Renamed by a teammate", LanguageServerBundle.message(
                "language.server.project.failure.changed", ".lsp4ij/lsp/" + FOLDER_NAME))), failures);
        assertFalse("offered still, to try again", notification.isExpired());
        assertSame("nothing is written", revision, projectServer.getRevision());
        assertJson("{\"lint\": \"strict\"}", Files.readString(projectServer.getFolder().resolve(SETTINGS_FILE_NAME)));
    }

    public void testApplyWhileTheIdeIsStillReadingTheFolderWritesOnceItHasReadIt() throws Exception {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_CONFIGURATION));
        var projectServer = pull(model(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION));
        var notification = checked(getProject()).get(0);
        changeInTheVfsAndUndoOnDisk(projectServer.getFolder().resolve(TEMPLATE_FILE_NAME));
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        fire(notification, LanguageServerBundle.message("template.update.action.apply"));

        PlatformTestUtil.waitWithEventsDispatching("the update must be written once the VFS has read the folder",
                notification::isExpired, 30);
        assertEquals("the user isn't told of a write which is made", List.of(), failures);
        assertEquals("0.31.2", projectServer.getTemplateBase().getTemplateVersion());
        assertRevisionOnDisk(projectServer.getRevision(), projectServer.getFolder(),
                FolderRevision.Format.LANGUAGE_SERVER);
    }

    public void testIgnoreWhileTheIdeIsStillReadingTheFolderWritesOnceItHasReadIt() throws Exception {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_CONFIGURATION));
        var projectServer = pull(model(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION));
        var notification = checked(getProject()).get(0);
        changeInTheVfsAndUndoOnDisk(projectServer.getFolder().resolve(TEMPLATE_FILE_NAME));
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        fire(notification, LanguageServerBundle.message("template.update.action.ignore"));

        PlatformTestUtil.waitWithEventsDispatching("the update must be written once the VFS has read the folder",
                notification::isExpired, 30);
        assertEquals("the user isn't told of a write which is made", List.of(), failures);
        assertEquals("0.31.2", projectServer.getIgnoredTemplateVersion());
        assertRevisionOnDisk(projectServer.getRevision(), projectServer.getFolder(),
                FolderRevision.Format.LANGUAGE_SERVER);
    }

    public void testAnUpdateOfReadOnlyFilesSavesNothingAndSaysWhy() throws Exception {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_CONFIGURATION));
        var projectServer = pull(model(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION));
        var notification = checked(getProject()).get(0);
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());
        refuseToCheckOut(getProject(), "locked by a teammate", getTestRootDisposable());
        String reason = StringUtil.escapeXmlEntities(LanguageServerBundle.message(
                "language.server.project.failure.readOnly", "locked by a teammate"));

        fire(notification, LanguageServerBundle.message("template.update.action.apply"));
        fire(notification, LanguageServerBundle.message("template.update.action.ignore"));

        assertEquals(List.of(
                LanguageServerBundle.message("template.update.failed", "Project server", reason),
                LanguageServerBundle.message("language.server.project.template.ignore.failed", "Project server",
                        reason)),
                failures);
        assertFalse("offered still", notification.isExpired());
        assertEquals("0.31.1", projectServer.getTemplateBase().getTemplateVersion());
        assertNull(projectServer.getIgnoredTemplateVersion());
    }

    public void testApplyKeepsTheVersionWhichATeammateWithALaterLsp4ijIgnored() throws Exception {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_CONFIGURATION));
        // The base of 0.31.1, and the Ignore this version of the template of a later LSP4IJ
        var projectServer = pull(model(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION).toBuilder()
                .ignoredTemplateVersion("0.32.0")
                .build());
        var notification = checked(getProject()).get(0);

        fire(notification, LanguageServerBundle.message("template.update.action.apply"));

        assertTrue(notification.isExpired());
        assertEquals("0.31.2", projectServer.getTemplateBase().getTemplateVersion());
        assertEquals("0.32.0", projectServer.getIgnoredTemplateVersion());
        assertRevisionOnDisk(projectServer.getRevision(), projectServer.getFolder(),
                FolderRevision.Format.LANGUAGE_SERVER);
        assertEquals("0.32.0", JsonParser.parseString(Files.readString(projectServer.getFolder()
                .resolve(TEMPLATE_FILE_NAME))).getAsJsonObject().get("ignoredTemplateVersion").getAsString());
    }

    public void testApplyOfATemplateWhichAddsAMappingWritesItAndTellsTheListenersOnce() throws Exception {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        var newTemplate = template("0.31.2", CONFIGURATION);
        newTemplate.addFileTypeMapping(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.ptus2"),
                "ptus2"));
        useTemplate(newTemplate);
        var projectServer = pull(model(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION));
        var notification = checked(getProject()).get(0);
        var servers = ProjectLanguageServers.getInstance(getProject());
        List<LanguageServerChangedEvent> changes = new CopyOnWriteArrayList<>();
        var listener = new RecordingListener() {
            @Override
            public void handleChanged(@NotNull LanguageServerChangedEvent event) {
                if (event.serverDefinition == projectServer) {
                    changes.add(event);
                }
            }
        };
        servers.addLanguageServerDefinitionListener(listener);
        try {
            fire(notification, LanguageServerBundle.message("template.update.action.apply"));
        } finally {
            servers.removeLanguageServerDefinitionListener(listener);
        }

        assertTrue(notification.isExpired());
        assertEquals(1, changes.size());
        assertTrue(changes.get(0).mappingsChanged);
        assertEquals(Set.of("*.ptus", "*.ptus2"), patternsOf(projectServer.getModel().mappings()));
        assertRevisionOnDisk(projectServer.getRevision(), projectServer.getFolder(),
                FolderRevision.Format.LANGUAGE_SERVER);
        assertEquals(Set.of("*.ptus", "*.ptus2"), patternsOf(templateJsonMappings(projectServer)));
    }

    public void testApplyKeepsTheMappingsWhichThisIdeDoesNotResolve() throws Exception {
        // No merge window: nothing conflicts
        var mergeWindows = FakeMergeWindows.install(getProject(), getTestRootDisposable());
        // A language which a plugin of a teammate has, which this IDE doesn't
        var unknown = ServerMappingSettings.createLanguageMappingSettings("lsp4ij-test-unknown-language", "unknown");
        var oldTemplate = template("0.31.1", CONFIGURATION);
        oldTemplate.addLanguageMapping(unknown.copy());
        var newTemplate = template("0.31.2", CONFIGURATION);
        newTemplate.addLanguageMapping(unknown.copy());
        newTemplate.addFileTypeMapping(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.ptus2"),
                "ptus2"));
        useTemplate(newTemplate);
        var model = model(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION);
        var projectServer = pull(model.toBuilder()
                .mappings(List.of(model.mappings().get(0), unknown.copy()))
                .build());
        assertEquals(List.of(unknown), projectServer.getModel().unresolvedMappings());
        assertEquals(1, checked(getProject()).size());
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        var done = apply(update(projectServer));

        assertTrue(done.get());
        assertEmpty(failures);
        assertEmpty(mergeWindows.getShown());
        assertEquals(Set.of("*.ptus", "*.ptus2"), patternsOf(projectServer.getModel().mappings()));
        assertEquals(List.of(unknown), projectServer.getModel().unresolvedMappings());
        assertRevisionOnDisk(projectServer.getRevision(), projectServer.getFolder(),
                FolderRevision.Format.LANGUAGE_SERVER);
        var written = templateJsonMappings(projectServer);
        assertEquals(Set.of("*.ptus", "*.ptus2"), patternsOf(written));
        assertTrue("for the teammates who have the language: " + written, written.contains(unknown));
        assertEquals("0.31.2", projectServer.getTemplateBase().getTemplateVersion());
    }

    public void testApplyAgainOnceTheUnsavedChangesAreDiscardedWritesTheUpdate() throws Exception {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_CONFIGURATION));
        var projectServer = pull(model(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION));
        var notification = checked(getProject()).get(0);
        var settings = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectServer.getFolder()
                .resolve(SETTINGS_FILE_NAME));
        assertNotNull(settings);
        var documents = FileDocumentManager.getInstance();
        var document = documents.getDocument(settings);
        assertNotNull(document);
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());
        WriteCommandAction.runWriteCommandAction(getProject(), () -> document.setText(
                "{\n  \"typed\": \"by the user\"\n}"));
        fire(notification, LanguageServerBundle.message("template.update.action.apply"));
        assertEquals(1, failures.size());
        assertFalse(notification.isExpired());

        // The user discards them, and tries again
        documents.reloadFromDisk(document);
        fire(notification, LanguageServerBundle.message("template.update.action.apply"));

        assertEquals("the failure of the first Apply only", 1, failures.size());
        assertTrue(notification.isExpired());
        assertJson(UPDATED_CONFIGURATION, awaitOnDisk(projectServer.getFolder().resolve(SETTINGS_FILE_NAME),
                text -> text != null && text.contains("format"), "the merged configuration"));
        assertEquals("0.31.2", projectServer.getTemplateBase().getTemplateVersion());
    }

    public void testAWriteWhichCantPutBackAFileSaysTheUpdateWasPartlyWritten() throws Exception {
        // The folder of a base, which the write of base/template.json, where a file is, fails to write once it wrote
        // settings.json, which it then can't put back
        Path folderPath = folder(getProject(), "partly-written");
        Files.createDirectories(folderPath);
        Files.writeString(folderPath.resolve(LanguageServerFolderContent.BASE_FOLDER), "not a directory");
        Path settings = folderPath.resolve(SETTINGS_FILE_NAME);
        Files.writeString(settings, CONFIGURATION);
        var oldTemplate = template("0.31.1", CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_CONFIGURATION));
        var projectServer = registerProjectServer(newProjectServer(getProject(),
                model(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION), folderPath, newMockServer()));
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());
        keepFromBeingPutBack(settings, getTestRootDisposable());
        AtomicBoolean done;
        try {
            done = apply(update(projectServer));
        } finally {
            assertTrue(settings.toFile().setWritable(true));
        }

        assertFalse("the notification stays", done.get());
        assertEquals(1, failures.size());
        String folder = ".lsp4ij/lsp/partly-written";
        assertTrue(failures.get(0), failures.get(0).startsWith(LanguageServerBundle.message(
                "language.server.project.template.update.partlyWritten", "Project server", folder, "")));
        VirtualFile settingsFile = LocalFileSystem.getInstance().findFileByNioFile(settings);
        assertNotNull(settingsFile);
        assertTrue(failures.get(0), failures.get(0).endsWith(StringUtil.escapeXmlEntities(LanguageServerBundle.message(
                "language.server.project.write.notPutBack", settingsFile.getPresentableUrl(), folder))));
        assertEquals("0.31.1", projectServer.getTemplateBase().getTemplateVersion());
    }

    public void testALanguageServerUnregisteredOnceItsFolderWasWrittenIsToldAsUpdated() throws Exception {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_CONFIGURATION));
        var projectServer = pull(model(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION));
        var notification = checked(getProject()).get(0);
        var servers = ProjectLanguageServers.getInstance(getProject());
        String commandName = LanguageServerBundle.message("language.server.project.write.command",
                projectServer.getDisplayName());
        // A listener of the command of the write which unregisters it, as a plugin can
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandFinished(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName())
                                && servers.getServerDefinition(projectServer.getId()) == projectServer) {
                            servers.unregister(projectServer);
                        }
                    }
                });
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        fire(notification, LanguageServerBundle.message("template.update.action.apply"));

        assertNull(servers.getServerDefinition(projectServer.getId()));
        assertEmpty(failures);
        assertTrue(notification.isExpired());
        assertTrue("the folder has the update", notified.stream().anyMatch(n -> LanguageServerBundle.message(
                "template.update.applied", "Project server", "Template server").equals(n.getContent())));
        assertJson(UPDATED_CONFIGURATION, awaitOnDisk(projectServer.getFolder().resolve(SETTINGS_FILE_NAME),
                text -> text != null && text.contains("format"), "the merged configuration"));
    }

    public void testIgnoreOfALanguageServerWithoutABaseWritesItsIgnoredVersionOnlyAndKeepsTheFilesOfBase()
            throws Exception {
        // A language server without a base, as one created before LSP4IJ 0.31.0, whose folder has a base/ without
        // template.json, as a commit which left it out: the folder reads as no base, and the update offers Show changes
        // and Ignore this version
        useTemplate(template("0.31.2", UPDATED_CONFIGURATION));
        String baseSettings = LanguageServerFolderContent.BASE_FOLDER + "/" + SETTINGS_FILE_NAME;
        var projectServer = pull(FOLDER_NAME, model((LanguageServerTemplateBase) null, CONFIGURATION),
                Map.of(baseSettings, CONFIGURATION));
        assertNull("no base without base/template.json", projectServer.getTemplateBase());
        var notification = checked(getProject()).get(0);
        assertEquals(List.of(LanguageServerBundle.message("template.update.action.showChanges"),
                        LanguageServerBundle.message("template.update.action.ignore")),
                notification.getActions().stream().map(action -> action.getTemplatePresentation().getText())
                        .toList());
        Path folder = projectServer.getFolder();
        JsonObject before = templateJson(folder);
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        fire(notification, LanguageServerBundle.message("template.update.action.ignore"));

        assertEmpty(failures);
        assertTrue(notification.isExpired());
        assertEquals("0.31.2", projectServer.getIgnoredTemplateVersion());
        // The write, whose revision the language server took
        assertRevisionOnDisk(projectServer.getRevision(), folder, FolderRevision.Format.LANGUAGE_SERVER);
        Path baseSettingsFile = folder.resolve(LanguageServerFolderContent.BASE_FOLDER).resolve(SETTINGS_FILE_NAME);
        assertTrue("the base/ which reads as no base stays", Files.exists(baseSettingsFile));
        assertEquals(CONFIGURATION, Files.readString(baseSettingsFile));
        JsonObject after = templateJson(folder);
        assertEquals("0.31.2", after.remove("ignoredTemplateVersion").getAsString());
        before.remove("ignoredTemplateVersion");
        assertEquals("nothing else of template.json changes", before, after);
        assertJson("nothing else changes", CONFIGURATION, Files.readString(folder.resolve(SETTINGS_FILE_NAME)));
        assertNoReload(getProject());
        assertFalse(update(projectServer).isOutdated());
    }

    public void testIgnoreOverAFolderWhichChangedOnDiskWritesNothingAndSaysWhy() throws Exception {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_CONFIGURATION));
        var projectServer = pull(model(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION));
        var notification = checked(getProject()).get(0);
        // As a pull outside of the IDE, which the VFS hasn't refreshed yet
        Path settings = projectServer.getFolder().resolve(SETTINGS_FILE_NAME);
        String pulled = "{\n  \"lint\": false\n}\n";
        Files.writeString(settings, pulled);
        Path template = projectServer.getFolder().resolve(TEMPLATE_FILE_NAME);
        String templateOnDisk = Files.readString(template);
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        fire(notification, LanguageServerBundle.message("template.update.action.ignore"));

        assertEquals(List.of(LanguageServerBundle.message("language.server.project.template.ignore.failed",
                "Project server", StringUtil.escapeXmlEntities(LanguageServerBundle.message(
                        "language.server.project.failure.changed", ".lsp4ij/lsp/" + FOLDER_NAME)))), failures);
        assertFalse("to ignore it once the pull is loaded", notification.isExpired());
        assertEquals("what the pull brought stays", pulled, Files.readString(settings));
        assertEquals(templateOnDisk, Files.readString(template));
        assertNull(projectServer.getIgnoredTemplateVersion());
    }

    public void testAnUpdateWhichAPullGaveAnotherTemplateSavesNothingAndTheOtherTemplateIsToldOf() throws Exception {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_CONFIGURATION));
        // Another template, changed in the same release, whose version an Ignore of the update of before would ignore
        var otherTemplate = template("0.31.2", "{\n  \"other\": true\n}");
        otherTemplate.setId(OTHER_TEMPLATE_ID);
        otherTemplate.setName("Other template server");
        useTemplate(otherTemplate);
        var projectServer = pull(model(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION));
        var notification = checked(getProject()).get(0);
        // As the notification has it
        var update = update(projectServer);

        // A teammate's change of the template of the language server, which keeps its base, which a pull brings
        pullTemplateId(projectServer, OTHER_TEMPLATE_ID);

        var told = checked(getProject());
        assertTrue("no longer offered", notification.isExpired());
        assertEquals("the update of the other template", 1, told.size());
        assertEquals(2, templateNotifications().size());
        assertSame("updated in place", projectServer, ProjectLanguageServers.getInstance(getProject())
                .getServerDefinition(projectServer.getId()));
        assertEquals(OTHER_TEMPLATE_ID, projectServer.getTemplateId());
        assertEquals("0.31.1", projectServer.getTemplateBase().getTemplateVersion());
        assertFalse(update.hasItsTemplate());
        assertFalse(update.isCurrent());
        var otherUpdate = update(projectServer);
        assertEquals(OTHER_TEMPLATE_ID, otherUpdate.getTemplate().getId());
        assertTrue(otherUpdate.isOffered());
        var revision = projectServer.getRevision();
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        // Its Apply and its Ignore, as the user may click them before the check of the load expired it
        var applied = apply(update);
        var ignored = new AtomicBoolean();
        TemplateUpdates.ignore(getProject(), update, () -> ignored.set(true));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertTrue("the update is over", applied.get());
        assertTrue("the update is over", ignored.get());
        assertEquals(List.of(failed(LanguageServerBundle.message("template.update.otherTemplate"))), failures);
        assertSame("nothing is written", revision, projectServer.getRevision());
        assertEquals("0.31.1", projectServer.getTemplateBase().getTemplateVersion());
        assertNull(projectServer.getIgnoredTemplateVersion());
        assertJson(CONFIGURATION, Files.readString(projectServer.getFolder().resolve(SETTINGS_FILE_NAME)));
        JsonObject template = templateJson(projectServer.getFolder());
        assertEquals(OTHER_TEMPLATE_ID, template.get("templateId").getAsString());
        assertFalse(template.has("ignoredTemplateVersion"));
        assertTrue("the update of the other template is offered still", update(projectServer).isOffered());
    }

    public void testAPullWhichRemovesTheTemplateOfALanguageServerExpiresItsNotificationAndItsUpdateSavesNothing()
            throws Exception {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_CONFIGURATION));
        var projectServer = pull(model(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION));
        var notification = checked(getProject()).get(0);
        // As the notification has it
        var update = update(projectServer);

        // A teammate's change which removes the template id of the language server, and keeps its base
        pullTemplateId(projectServer, null);

        assertEmpty("a language server without a template has no update", checked(getProject()));
        assertTrue("no longer offered", notification.isExpired());
        assertNull(projectServer.getTemplateId());
        assertNull(LanguageServerTemplateUpdate.of(projectServer));
        var revision = projectServer.getRevision();
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        // Its Apply, as the user may click it before the check of the load expired it
        var done = apply(update);

        assertTrue("the update is over", done.get());
        assertEquals(List.of(failed(LanguageServerBundle.message("template.update.otherTemplate"))), failures);
        assertSame("nothing is written", revision, projectServer.getRevision());
        assertEquals("0.31.1", projectServer.getTemplateBase().getTemplateVersion());
        assertJson(CONFIGURATION, Files.readString(projectServer.getFolder().resolve(SETTINGS_FILE_NAME)));
        assertFalse(templateJson(projectServer.getFolder()).has("templateId"));
    }

    /**
     * Writes the folder of the given model as a pull brings it, loads it, and returns the language server which the
     * load registered.
     */
    private @NotNull ProjectUserDefinedLanguageServerDefinition pull(@NotNull ProjectLanguageServerModel model)
            throws IOException {
        return pull(FOLDER_NAME, model);
    }

    private @NotNull ProjectUserDefinedLanguageServerDefinition pull(@NotNull String folderName,
                                                                     @NotNull ProjectLanguageServerModel model)
            throws IOException {
        return pull(folderName, model, Map.of());
    }

    /**
     * Writes the folder of the given model, with the given other files by their paths in it, as a pull brings it,
     * loads it, and returns the language server which the load registered.
     */
    private @NotNull ProjectUserDefinedLanguageServerDefinition pull(@NotNull String folderName,
                                                                     @NotNull ProjectLanguageServerModel model,
                                                                     @NotNull Map<String, String> otherFiles)
            throws IOException {
        Path folder = folder(getProject(), folderName);
        writeFolder(folder, model);
        for (var file : otherFiles.entrySet()) {
            Path path = folder.resolve(file.getKey());
            Files.createDirectories(path.getParent());
            Files.writeString(path, file.getValue());
        }
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        var projectServer = ProjectLanguageServers.getInstance(getProject()).getServerDefinition(model.id());
        assertNotNull("the load must register " + folderName, projectServer);
        projectServers.add(projectServer);
        return projectServer;
    }

    /**
     * Writes the folders of the given models, by the names of the folders, as one pull brings them, loads them, and
     * returns the language servers which the load registered, by the names of their folders.
     */
    private @NotNull Map<String, ProjectUserDefinedLanguageServerDefinition> pull(
            @NotNull Map<String, ProjectLanguageServerModel> models) throws IOException {
        for (var model : models.entrySet()) {
            writeFolder(folder(getProject(), model.getKey()), model.getValue());
        }
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        return models.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, model -> {
            var projectServer = ProjectLanguageServers.getInstance(getProject())
                    .getServerDefinition(model.getValue().id());
            assertNotNull("the load must register " + model.getKey(), projectServer);
            projectServers.add(projectServer);
            return projectServer;
        }));
    }

    /**
     * Gives the {@code template.json} of the folder of the given language server the given template id, or none, as a
     * pull of a teammate's change brings it, and loads it.
     */
    private void pullTemplateId(@NotNull ProjectUserDefinedLanguageServerDefinition projectServer,
                                @Nullable String templateId) throws IOException {
        JsonObject template = templateJson(projectServer.getFolder());
        if (templateId != null) {
            template.addProperty("templateId", templateId);
        } else {
            template.remove("templateId");
        }
        Files.writeString(projectServer.getFolder().resolve(TEMPLATE_FILE_NAME),
                new GsonBuilder().setPrettyPrinting().create().toJson(template));
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
    }

    private static @NotNull JsonObject templateJson(@NotNull Path folder) throws IOException {
        return JsonParser.parseString(Files.readString(folder.resolve(TEMPLATE_FILE_NAME))).getAsJsonObject();
    }

    /**
     * Runs Apply of the given update, as its notification does, and returns whether the update is over, as the action
     * then expires the notification.
     */
    private @NotNull AtomicBoolean apply(@NotNull TemplateUpdate update) {
        var done = new AtomicBoolean();
        TemplateUpdates.apply(getProject(), update, () -> done.set(true));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        return done;
    }

    /**
     * Returns the notification which tells that nothing of the update of the language server was saved, for the given
     * reason.
     */
    private static @NotNull String failed(@NotNull String reason) {
        return failed("Project server", reason);
    }

    private static @NotNull String failed(@NotNull String serverName, @NotNull String reason) {
        return LanguageServerBundle.message("template.update.failed", serverName, StringUtil.escapeXmlEntities(reason));
    }

    private static @NotNull Set<String> patternsOf(@NotNull List<ServerMappingSettings> mappings) {
        return mappings.stream()
                .map(ServerMappingSettings::getFileNamePatterns)
                .filter(Objects::nonNull)
                .flatMap(List::stream)
                .collect(Collectors.toSet());
    }

    /**
     * Returns the mappings of the {@code template.json} of the folder of the given language server on disk.
     */
    private static @NotNull List<ServerMappingSettings> templateJsonMappings(
            @NotNull ProjectUserDefinedLanguageServerDefinition projectServer) throws IOException {
        return ServerMappingSettings.fromTemplateJson(Files.readString(projectServer.getFolder()
                .resolve(TEMPLATE_FILE_NAME)));
    }

    /**
     * Writes the files of the folder of the given model, as LSP4IJ writes them, as the commit of a teammate has them.
     */
    private void writeFolder(@NotNull Path folder, @NotNull ProjectLanguageServerModel model) throws IOException {
        var content = LanguageServerFolderWriter.forProject(getProject())
                .write(model, new LanguageServerFolderContent(Map.of()));
        // The VFS tells of a new file only in a folder whose files it listed: the one of the project too, which the
        // fixture doesn't make on disk, whose creation would be the one change which the VFS tells
        Path projectDir = Path.of(Objects.requireNonNull(getProject().getBasePath()));
        Files.createDirectories(projectDir);
        var known = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectDir);
        assertNotNull(known);
        known.getChildren();
        for (var file : content.files().entrySet()) {
            Path path = folder.resolve(file.getKey());
            Files.createDirectories(path.getParent());
            Files.writeString(path, file.getValue());
        }
    }

    /**
     * Waits for the check of the language servers of the given project which its last load made, and returns the
     * notifications which it showed.
     */
    private static @NotNull List<Notification> checked(@NotNull Project project) {
        return PlatformTestUtil.waitForFuture(ProjectLanguageServers.getInstance(project).getTemplateCheck(),
                30_000);
    }

    private @NotNull List<Notification> templateNotifications() {
        String title = LanguageServerBundle.message("template.update.notification.title.languageServer");
        return notified.stream()
                .filter(notification -> notification.getType() == NotificationType.INFORMATION)
                .filter(notification -> title.equals(notification.getTitle()))
                .toList();
    }

    private static @NotNull List<String> idsOf(@NotNull List<TemplateUpdate> updates) {
        return updates.stream()
                .filter(update -> update instanceof LanguageServerTemplateUpdate)
                .filter(update -> TEMPLATE_ID.equals(update.getTemplate().getId()))
                .map(TemplateUpdate::getServerId)
                .toList();
    }

    private static @NotNull TemplateUpdate update(@NotNull ProjectUserDefinedLanguageServerDefinition projectServer) {
        var update = LanguageServerTemplateUpdate.of(projectServer);
        assertNotNull(update);
        return update;
    }

    private static @NotNull LanguageServerTemplate template(@Nullable String lastChanged,
                                                            @NotNull String configuration) {
        var template = new LanguageServerTemplate();
        template.setId(TEMPLATE_ID);
        template.setName("Template server");
        template.setLastChanged(lastChanged);
        template.setConfiguration(configuration);
        template.setClientConfiguration(CLIENT_CONFIGURATION);
        template.setInstallerConfiguration(INSTALLER);
        template.addFileTypeMapping(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.ptus"),
                "ptus"));
        return template;
    }

    /**
     * Makes the given template the one of LSP4IJ until the test ends.
     */
    private void useTemplate(@NotNull LanguageServerTemplate template) {
        templates.removeIf(t -> template.getId().equals(t.getId()));
        templates.add(template);
        Disposer.register(getTestRootDisposable(), () -> templates.remove(template));
    }

    /**
     * Returns the model of a language server which the New Language Server dialog created from the template, with the
     * given base and configuration, and the other values of the template.
     */
    private static @NotNull ProjectLanguageServerModel model(@Nullable LanguageServerTemplateBase base,
                                                             @NotNull String configuration) {
        return new ProjectLanguageServerModel(UUID.randomUUID().toString(), "Project server", TEMPLATE_ID, null,
                "project-server", null, UserDefinedTransport.STDIO, List.of(), List.of(),
                ServerMappingsPanel.getMappingsOf(template(null, configuration)), List.of(), true, configuration, null,
                null, null, CLIENT_CONFIGURATION, INSTALLER, null, base, null, null);
    }

    private static void assertJson(@NotNull String expected, @Nullable String actual) {
        assertJson(null, expected, actual);
    }

    private static void assertJson(@Nullable String message, @NotNull String expected, @Nullable String actual) {
        assertNotNull(message, actual);
        assertEquals(message, JsonParser.parseString(expected), JsonParser.parseString(actual));
    }
}
