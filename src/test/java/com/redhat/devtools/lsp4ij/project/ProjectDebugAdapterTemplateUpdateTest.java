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
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.SystemProperties;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateBase;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateManager;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterServerListener;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DebugAdapterTemplateUpdate;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.templates.FakeMergeWindows;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import com.redhat.devtools.lsp4ij.templates.TemplateUpdate;
import com.redhat.devtools.lsp4ij.templates.TemplateUpdates;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import static com.redhat.devtools.lsp4ij.project.LanguageServerFolderContent.BASE_FOLDER;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.assertNoReload;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.assertRevisionOnDisk;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.awaitOnDisk;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.changeInTheVfsAndUndoOnDisk;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.fire;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.loadTheChanges;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.recordFailureNotifications;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.refreshItsFolder;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.refuseToCheckOut;

/**
 * The updates from their templates (#2589) of the debug adapters which a project shares in {@code .lsp4ij/dap/} (G23
 * of #2588): each load of the folders of the project tells of those whose template a later LSP4IJ improved, in that
 * project, with where the project shares them; Apply writes the files of their debug configurations and of their
 * {@code base/} in one write, and Ignore this version writes the version into its {@code template.json}, which the team
 * shares; a write over a file with unsaved changes saves nothing, and says why; the update of a teammate, which a
 * pull brings, tells nothing; and an update which a pull gave another base since its notification showed saves nothing.
 */
public class ProjectDebugAdapterTemplateUpdateTest extends ProjectDebugAdaptersTestCase {

    private static final String TEMPLATE_ID = "project-template-update-test-adapter";
    private static final String OTHER_TEMPLATE_ID = "project-template-update-test-other-adapter";
    private static final String FOLDER_NAME = "tua-adapter";
    private static final String TEMPLATE_FILE = "template.json";
    private static final String LAUNCH_FILE = "launch.json";
    private static final String ATTACH_FILE = "attach.json";
    private static final String LAUNCH_CONFIGURATION = "{\n  \"name\": \"Launch file\",\n  \"request\": \"launch\"\n}";
    private static final String UPDATED_LAUNCH_CONFIGURATION = "{\n  \"name\": \"Launch file\",\n"
            + "  \"request\": \"launch\",\n  \"console\": \"integratedTerminal\"\n}";
    private static final String ATTACH_CONFIGURATION = "{\n  \"name\": \"Attach\",\n  \"request\": \"attach\"\n}";
    private static final String INSTALLER = "{\n  \"id\": \"project-template-update-test-adapter\"\n}";

    // The notifications of the project of the test
    private final List<Notification> notified = new CopyOnWriteArrayList<>();
    private List<DAPTemplate> templates;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The bundled templates are read from the jar of LSP4IJ in the test sandbox, outside the roots that a test may
        // read
        String bundled = PathManager.getResourceRoot(DAPTemplateManager.class, "/templates/dap");
        assertNotNull(bundled);
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), bundled);
        templates = DAPTemplateManager.getInstance().getTemplates();
        getProject().getMessageBus().connect(getTestRootDisposable())
                .subscribe(Notifications.TOPIC, new Notifications() {
                    @Override
                    public void notify(@NotNull Notification notification) {
                        notified.add(notification);
                    }
                });
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            notified.forEach(Notification::expire);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testALoadTellsOfADebugAdapterOfTheProjectWhoseTemplateChangedAndWhereItIsShared() throws Exception {
        var oldTemplate = template("0.31.1", LAUNCH_CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_LAUNCH_CONFIGURATION));

        var projectAdapter = pull(model(DAPTemplateBase.of(oldTemplate), LAUNCH_CONFIGURATION));

        var told = checked();
        assertEquals(1, told.size());
        var notification = told.get(0);
        assertEquals(DAPBundle.message("dap.template.update.notification.title"), notification.getTitle());
        assertEquals(LanguageServerBundle.message("template.update.notification.content.release", "Project adapter",
                        "0.31.2") + "<br>" + LanguageServerBundle.message(
                        "language.server.project.template.update.shared", ".lsp4ij/dap/" + FOLDER_NAME),
                notification.getContent());
        assertEquals(List.of(notification), templateNotifications());
        assertTrue("registered in its project", update(projectAdapter).isRegistered());
        assertEquals(List.of(projectAdapter.getId()), idsOf(TemplateUpdates.findOutdated(getProject())));
        assertEmpty("the IDE's debug adapters only", idsOf(TemplateUpdates.findOutdated()));
        assertEmpty("not one of another project", idsOf(TemplateUpdates.findOutdated(otherProject)));
    }

    public void testApplyWritesTheDebugConfigurationsAndTheBaseTogether() throws Exception {
        var oldTemplate = template("0.31.1", LAUNCH_CONFIGURATION);
        var newTemplate = template("0.31.2", UPDATED_LAUNCH_CONFIGURATION);
        newTemplate.getLaunchConfigurations().add(new LaunchConfiguration(ATTACH_FILE, "Attach", ATTACH_CONFIGURATION,
                DebugMode.ATTACH));
        useTemplate(newTemplate);
        var projectAdapter = pull(model(DAPTemplateBase.of(oldTemplate), LAUNCH_CONFIGURATION));
        var notification = checked().get(0);
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        fire(notification, LanguageServerBundle.message("template.update.action.apply"));

        assertEmpty(failures);
        assertTrue(notification.isExpired());
        Path folder = projectAdapter.getFolder();
        assertJson(UPDATED_LAUNCH_CONFIGURATION, awaitOnDisk(folder.resolve(LAUNCH_FILE),
                text -> text != null && text.contains("console"), "the merged debug configuration"));
        assertJson("the debug configuration which the template added", ATTACH_CONFIGURATION,
                awaitOnDisk(folder.resolve(ATTACH_FILE), Objects::nonNull, "the added debug configuration"));
        String baseTemplate = awaitOnDisk(folder.resolve(BASE_FOLDER).resolve(TEMPLATE_FILE),
                text -> text != null && text.contains("0.31.2"), "the release of the new base");
        assertEquals("0.31.2", JsonParser.parseString(baseTemplate).getAsJsonObject().get("lastChanged")
                .getAsString());
        assertJson(UPDATED_LAUNCH_CONFIGURATION, awaitOnDisk(folder.resolve(BASE_FOLDER).resolve(LAUNCH_FILE),
                text -> text != null && text.contains("console"), "the merged debug configuration of the new base"));
        assertJson(ATTACH_CONFIGURATION, awaitOnDisk(folder.resolve(BASE_FOLDER).resolve(ATTACH_FILE),
                Objects::nonNull, "the added debug configuration of the new base"));
        // One write, whose revision the debug adapter took: the next one is made against it
        assertRevisionOnDisk(projectAdapter.getRevision(), folder, FolderRevision.Format.DEBUG_ADAPTER);
        assertNoReload(getProject());
        assertSame(projectAdapter, ProjectDebugAdapters.getInstance(getProject())
                .getDebugAdapterServer(projectAdapter.getId()));
        assertEquals(List.of(LAUNCH_FILE, ATTACH_FILE), projectAdapter.getLaunchConfigurations().stream()
                .map(LaunchConfiguration::getId).toList());
        assertSame(DebugMode.ATTACH, projectAdapter.getLaunchConfigurations().get(1).getType());
        assertEquals("0.31.2", projectAdapter.getTemplateBase().getTemplateVersion());
        assertFalse(update(projectAdapter).isOutdated());
    }

    public void testApplyKeepsAPathOfTheUsersHomeAsTheFolderHasIt() throws Exception {
        // The folder has the path macros of its command only: a path in a debug configuration stays as the folder has
        // it, rather than become $USER_HOME$, which LSP4IJ would resolve to the home of each teammate
        String path = FileUtil.toSystemIndependentName(SystemProperties.getUserHome()) + "/apps/main";
        String launch = "{\n  \"name\": \"Launch file\",\n  \"request\": \"launch\",\n  \"program\": \"" + path
                + "\"\n}";
        var oldTemplate = template("0.31.1", LAUNCH_CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_LAUNCH_CONFIGURATION));
        var projectAdapter = pull(model(DAPTemplateBase.of(oldTemplate), launch));
        var notification = checked().get(0);

        fire(notification, LanguageServerBundle.message("template.update.action.apply"));

        assertTrue(notification.isExpired());
        assertJson("{\"name\": \"Launch file\", \"request\": \"launch\", \"program\": \"" + path + "\","
                        + " \"console\": \"integratedTerminal\"}",
                awaitOnDisk(projectAdapter.getFolder().resolve(LAUNCH_FILE),
                        text -> text != null && text.contains("console"), "the merged debug configuration"));
    }

    public void testIgnoreWritesTheIgnoredVersionIntoTheTemplateJsonOfTheFolder() throws Exception {
        var oldTemplate = template("0.31.1", LAUNCH_CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_LAUNCH_CONFIGURATION));
        var projectAdapter = pull(model(DAPTemplateBase.of(oldTemplate), LAUNCH_CONFIGURATION));
        var notification = checked().get(0);

        fire(notification, LanguageServerBundle.message("template.update.action.ignore"));

        assertTrue(notification.isExpired());
        String template = awaitOnDisk(projectAdapter.getFolder().resolve(TEMPLATE_FILE),
                text -> text != null && text.contains("ignoredTemplateVersion"), "the ignored version");
        assertEquals("0.31.2", JsonParser.parseString(template).getAsJsonObject().get("ignoredTemplateVersion")
                .getAsString());
        assertEquals("0.31.2", projectAdapter.getIgnoredTemplateVersion());
        assertJson("nothing else changes", LAUNCH_CONFIGURATION, Files.readString(projectAdapter.getFolder()
                .resolve(LAUNCH_FILE)));
        assertNoReload(getProject());
        assertFalse(update(projectAdapter).isOutdated());
    }

    public void testAnUpdateOfATeammateWhichAPullBringsExpiresTheNotificationAndTellsNothing() throws Exception {
        var oldTemplate = template("0.31.1", LAUNCH_CONFIGURATION);
        var newTemplate = template("0.31.2", UPDATED_LAUNCH_CONFIGURATION);
        useTemplate(newTemplate);
        var model = model(DAPTemplateBase.of(oldTemplate), LAUNCH_CONFIGURATION);
        var projectAdapter = pull(model);
        var notification = checked().get(0);

        // The folder as the teammate's Apply wrote it, which a pull brings
        writeFolder(projectAdapter.getFolder(), model.toBuilder()
                .launchConfigurations(List.of(new LaunchConfiguration(LAUNCH_FILE, "Launch file",
                        UPDATED_LAUNCH_CONFIGURATION, DebugMode.LAUNCH)))
                .templateBase(DAPTemplateBase.of(newTemplate))
                .build());
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEmpty(checked());
        assertTrue("no longer offered", notification.isExpired());
        assertEquals(List.of(notification), templateNotifications());
        assertSame("updated in place", projectAdapter, ProjectDebugAdapters.getInstance(getProject())
                .getDebugAdapterServer(projectAdapter.getId()));
        assertEquals("0.31.2", projectAdapter.getTemplateBase().getTemplateVersion());
        assertFalse(update(projectAdapter).isOutdated());
    }

    public void testABaseOfALaterLsp4ijThanThisOneIsNotOutdated() throws Exception {
        // As the update which a teammate with a later LSP4IJ committed
        String later = "{\n  \"name\": \"Launch file\",\n  \"request\": \"launch\",\n  \"stopOnEntry\": true\n}";
        useTemplate(template("0.31.2", UPDATED_LAUNCH_CONFIGURATION));

        // With an outdated one in the same pull, which is told of
        var adapters = pull(Map.of(FOLDER_NAME, model(DAPTemplateBase.of(template("0.32.0", later)), later),
                "outdated-adapter", model(DAPTemplateBase.of(template("0.31.1", LAUNCH_CONFIGURATION)),
                        LAUNCH_CONFIGURATION)));

        assertFalse(update(adapters.get(FOLDER_NAME)).isOutdated());
        assertEquals(1, checked().size());
        assertEquals(1, templateNotifications().size());
        assertEquals("the outdated one only", List.of(adapters.get("outdated-adapter").getId()),
                idsOf(TemplateUpdates.findOutdated(getProject())));
    }

    public void testAnUpdateWhichAPullGaveTheLaterBaseOfATeammateSavesNothing() throws Exception {
        var oldTemplate = template("0.31.1", LAUNCH_CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_LAUNCH_CONFIGURATION));
        var model = model(DAPTemplateBase.of(oldTemplate), LAUNCH_CONFIGURATION);
        var projectAdapter = pull(model);
        var notification = checked().get(0);
        // As the notification has it
        var update = update(projectAdapter);

        // The update which a teammate with a later LSP4IJ committed, which a pull brings
        String later = "{\n  \"name\": \"Launch file\",\n  \"request\": \"launch\",\n  \"stopOnEntry\": true\n}";
        writeFolder(projectAdapter.getFolder(), model.toBuilder()
                .launchConfigurations(List.of(new LaunchConfiguration(LAUNCH_FILE, "Launch file", later,
                        DebugMode.LAUNCH)))
                .templateBase(DAPTemplateBase.of(template("0.32.0", later)))
                .build());
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        assertEmpty(checked());
        assertTrue(notification.isExpired());
        var revision = projectAdapter.getRevision();
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        // Its Apply, as the user may click it before the check of the load expired it
        var done = new AtomicBoolean();
        TemplateUpdates.apply(getProject(), update, () -> done.set(true));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertTrue("the update is over", done.get());
        assertSame("nothing is written", revision, projectAdapter.getRevision());
        assertEquals("0.32.0", projectAdapter.getTemplateBase().getTemplateVersion());
        assertEquals("the base of the teammate's LSP4IJ stays", "0.32.0", JsonParser.parseString(Files.readString(
                        projectAdapter.getFolder().resolve(BASE_FOLDER).resolve(TEMPLATE_FILE)))
                .getAsJsonObject().get("lastChanged").getAsString());
        assertJson(later, Files.readString(projectAdapter.getFolder().resolve(LAUNCH_FILE)));
        assertEquals(List.of(LanguageServerBundle.message("template.update.failed", "Project adapter",
                LanguageServerBundle.message("template.update.updatedMeanwhile"))), failures);
    }

    public void testApplyWhileTheIdeIsStillReadingTheFolderWritesOnceItHasReadIt() throws Exception {
        var oldTemplate = template("0.31.1", LAUNCH_CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_LAUNCH_CONFIGURATION));
        var projectAdapter = pull(model(DAPTemplateBase.of(oldTemplate), LAUNCH_CONFIGURATION));
        var notification = checked().get(0);
        changeInTheVfsAndUndoOnDisk(projectAdapter.getFolder().resolve(TEMPLATE_FILE));
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        fire(notification, LanguageServerBundle.message("template.update.action.apply"));

        PlatformTestUtil.waitWithEventsDispatching("the update must be written once the VFS has read the folder",
                notification::isExpired, 30);
        assertEquals("the user isn't told of a write which is made", List.of(), failures);
        assertEquals("0.31.2", projectAdapter.getTemplateBase().getTemplateVersion());
        assertRevisionOnDisk(projectAdapter.getRevision(), projectAdapter.getFolder(),
                FolderRevision.Format.DEBUG_ADAPTER);
    }

    public void testIgnoreWhileTheIdeIsStillReadingTheFolderWritesOnceItHasReadIt() throws Exception {
        var oldTemplate = template("0.31.1", LAUNCH_CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_LAUNCH_CONFIGURATION));
        var projectAdapter = pull(model(DAPTemplateBase.of(oldTemplate), LAUNCH_CONFIGURATION));
        var notification = checked().get(0);
        changeInTheVfsAndUndoOnDisk(projectAdapter.getFolder().resolve(TEMPLATE_FILE));
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        fire(notification, LanguageServerBundle.message("template.update.action.ignore"));

        PlatformTestUtil.waitWithEventsDispatching("the update must be written once the VFS has read the folder",
                notification::isExpired, 30);
        assertEquals("the user isn't told of a write which is made", List.of(), failures);
        assertEquals("0.31.2", projectAdapter.getIgnoredTemplateVersion());
        assertRevisionOnDisk(projectAdapter.getRevision(), projectAdapter.getFolder(),
                FolderRevision.Format.DEBUG_ADAPTER);
    }

    public void testAnUpdateOfReadOnlyFilesSavesNothingAndSaysWhy() throws Exception {
        var oldTemplate = template("0.31.1", LAUNCH_CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_LAUNCH_CONFIGURATION));
        var projectAdapter = pull(model(DAPTemplateBase.of(oldTemplate), LAUNCH_CONFIGURATION));
        var notification = checked().get(0);
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());
        refuseToCheckOut(getProject(), "locked by a teammate", getTestRootDisposable());
        String reason = StringUtil.escapeXmlEntities(LanguageServerBundle.message(
                "language.server.project.failure.readOnly", "locked by a teammate"));

        fire(notification, LanguageServerBundle.message("template.update.action.apply"));
        fire(notification, LanguageServerBundle.message("template.update.action.ignore"));

        assertEquals(List.of(
                LanguageServerBundle.message("template.update.failed", "Project adapter", reason),
                LanguageServerBundle.message("language.server.project.template.ignore.failed", "Project adapter",
                        reason)),
                failures);
        assertFalse("offered still", notification.isExpired());
        assertEquals("0.31.1", projectAdapter.getTemplateBase().getTemplateVersion());
        assertNull(projectAdapter.getIgnoredTemplateVersion());
    }

    public void testApplyKeepsTheVersionWhichATeammateWithALaterLsp4ijIgnored() throws Exception {
        var oldTemplate = template("0.31.1", LAUNCH_CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_LAUNCH_CONFIGURATION));
        var projectAdapter = pull(model(DAPTemplateBase.of(oldTemplate), LAUNCH_CONFIGURATION).toBuilder()
                .ignoredTemplateVersion("0.32.0")
                .build());
        var notification = checked().get(0);

        fire(notification, LanguageServerBundle.message("template.update.action.apply"));

        assertTrue(notification.isExpired());
        assertEquals("0.31.2", projectAdapter.getTemplateBase().getTemplateVersion());
        assertEquals("0.32.0", projectAdapter.getIgnoredTemplateVersion());
        assertRevisionOnDisk(projectAdapter.getRevision(), projectAdapter.getFolder(),
                FolderRevision.Format.DEBUG_ADAPTER);
        assertEquals("0.32.0", JsonParser.parseString(Files.readString(projectAdapter.getFolder()
                .resolve(TEMPLATE_FILE))).getAsJsonObject().get("ignoredTemplateVersion").getAsString());
    }

    public void testApplyOfATemplateWhichAddsAMappingWritesItAndTellsTheListenersOnce() throws Exception {
        var oldTemplate = template("0.31.1", LAUNCH_CONFIGURATION);
        var newTemplate = template("0.31.2", LAUNCH_CONFIGURATION);
        newTemplate.addFileTypeMapping(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.ptua2"),
                "ptua2"));
        useTemplate(newTemplate);
        var projectAdapter = pull(model(DAPTemplateBase.of(oldTemplate), LAUNCH_CONFIGURATION));
        var notification = checked().get(0);
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        List<DebugAdapterServerListener.ChangedEvent> changes = new CopyOnWriteArrayList<>();
        var listener = new DebugAdapterServerListener() {
            @Override
            public void handleAdded(@NotNull AddedEvent event) {
            }

            @Override
            public void handleRemoved(@NotNull RemovedEvent event) {
            }

            @Override
            public void handleChanged(@NotNull ChangedEvent event) {
                if (event.serverDefinition == projectAdapter) {
                    changes.add(event);
                }
            }
        };
        adapters.addDebugAdapterServerListener(listener);
        try {
            fire(notification, LanguageServerBundle.message("template.update.action.apply"));
        } finally {
            adapters.removeDebugAdapterServerListener(listener);
        }

        assertTrue(notification.isExpired());
        assertEquals(1, changes.size());
        assertTrue(changes.get(0).mappingsChanged);
        assertEquals(Set.of("*.ptua", "*.ptua2"), patternsOf(projectAdapter.getModel().mappings()));
        assertRevisionOnDisk(projectAdapter.getRevision(), projectAdapter.getFolder(),
                FolderRevision.Format.DEBUG_ADAPTER);
        assertEquals(Set.of("*.ptua", "*.ptua2"), patternsOf(templateJsonMappings(projectAdapter)));
    }

    public void testApplyKeepsTheMappingsWhichThisIdeDoesNotResolve() throws Exception {
        // No merge window: nothing conflicts
        var mergeWindows = FakeMergeWindows.install(getProject(), getTestRootDisposable());
        // A language which a plugin of a teammate has, which this IDE doesn't
        var unknown = ServerMappingSettings.createLanguageMappingSettings("lsp4ij-test-unknown-language", "unknown");
        var oldTemplate = template("0.31.1", LAUNCH_CONFIGURATION);
        oldTemplate.addLanguageMapping(unknown.copy());
        var newTemplate = template("0.31.2", LAUNCH_CONFIGURATION);
        newTemplate.addLanguageMapping(unknown.copy());
        newTemplate.addFileTypeMapping(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.ptua2"),
                "ptua2"));
        useTemplate(newTemplate);
        var projectAdapter = pull(model(DAPTemplateBase.of(oldTemplate), LAUNCH_CONFIGURATION).toBuilder()
                .mappings(oldTemplate.getAllMappings())
                .build());
        assertEquals(List.of(unknown), projectAdapter.getModel().unresolvedMappings());
        assertEquals(1, checked().size());
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());
        var done = new AtomicBoolean();

        TemplateUpdates.apply(getProject(), update(projectAdapter), () -> done.set(true));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertTrue(done.get());
        assertEmpty(failures);
        assertEmpty(mergeWindows.getShown());
        assertEquals(Set.of("*.ptua", "*.ptua2"), patternsOf(projectAdapter.getModel().mappings()));
        assertEquals(List.of(unknown), projectAdapter.getModel().unresolvedMappings());
        assertRevisionOnDisk(projectAdapter.getRevision(), projectAdapter.getFolder(),
                FolderRevision.Format.DEBUG_ADAPTER);
        var written = templateJsonMappings(projectAdapter);
        assertEquals(Set.of("*.ptua", "*.ptua2"), patternsOf(written));
        assertTrue("for the teammates who have the language: " + written, written.contains(unknown));
        assertEquals("0.31.2", projectAdapter.getTemplateBase().getTemplateVersion());
    }

    public void testApplyOverAFileWithUnsavedChangesSavesNothingAndSaysWhy() throws Exception {
        var oldTemplate = template("0.31.1", LAUNCH_CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_LAUNCH_CONFIGURATION));
        var projectAdapter = pull(model(DAPTemplateBase.of(oldTemplate), LAUNCH_CONFIGURATION));
        var notification = checked().get(0);
        var revision = projectAdapter.getRevision();
        var launch = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectAdapter.getFolder()
                .resolve(LAUNCH_FILE));
        assertNotNull(launch);
        String onDisk = Files.readString(launch.toNioPath());
        FileEditorManager.getInstance(getProject()).openFile(launch, true);
        var documents = FileDocumentManager.getInstance();
        var document = documents.getDocument(launch);
        assertNotNull(document);
        try {
            String typed = "{\n  \"name\": \"Launch file\",\n  \"request\": \"launch\",\n  \"typed\": true\n}";
            WriteCommandAction.runWriteCommandAction(getProject(), () -> document.setText(typed));
            var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

            fire(notification, LanguageServerBundle.message("template.update.action.apply"));

            assertEquals(1, failures.size());
            assertTrue(failures.get(0), failures.get(0).startsWith(LanguageServerBundle.message(
                    "template.update.failed", "Project adapter", "")));
            assertTrue(failures.get(0), failures.get(0).contains(StringUtil.escapeXmlEntities(
                    LanguageServerBundle.message("language.server.project.failure.unsaved", ""))));
            assertFalse("offered still", notification.isExpired());
            assertTrue("what the user typed stays, unsaved", documents.isDocumentUnsaved(document));
            assertEquals(typed, document.getText());
            assertEquals(onDisk, Files.readString(launch.toNioPath()));
            assertSame(revision, projectAdapter.getRevision());
            assertEquals("0.31.1", projectAdapter.getTemplateBase().getTemplateVersion());
            assertTrue(update(projectAdapter).isOutdated());
        } finally {
            FileEditorManager.getInstance(getProject()).closeFile(launch);
            documents.reloadFromDisk(document);
        }
    }

    public void testIgnoreOfADebugAdapterWithoutABaseWritesItsIgnoredVersionOnlyAndKeepsTheFilesOfBase()
            throws Exception {
        // A debug adapter without a base, as one created before LSP4IJ 0.31.0, whose folder has a base/ without
        // template.json, as a commit which left it out: the folder reads as no base, and the update offers Show changes
        // and Ignore this version
        useTemplate(template("0.31.2", UPDATED_LAUNCH_CONFIGURATION));
        var projectAdapter = pull(model(null, LAUNCH_CONFIGURATION),
                Map.of(BASE_FOLDER + "/" + LAUNCH_FILE, LAUNCH_CONFIGURATION));
        assertNull("no base without base/template.json", projectAdapter.getTemplateBase());
        var notification = checked().get(0);
        assertEquals(List.of(LanguageServerBundle.message("template.update.action.showChanges"),
                        LanguageServerBundle.message("template.update.action.ignore")),
                notification.getActions().stream().map(action -> action.getTemplatePresentation().getText())
                        .toList());
        Path folder = projectAdapter.getFolder();
        JsonObject before = templateJson(folder);
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        fire(notification, LanguageServerBundle.message("template.update.action.ignore"));

        assertEmpty(failures);
        assertTrue(notification.isExpired());
        assertEquals("0.31.2", projectAdapter.getIgnoredTemplateVersion());
        // The write, whose revision the debug adapter took
        assertRevisionOnDisk(projectAdapter.getRevision(), folder, FolderRevision.Format.DEBUG_ADAPTER);
        Path baseLaunch = folder.resolve(BASE_FOLDER).resolve(LAUNCH_FILE);
        assertTrue("the base/ which reads as no base stays", Files.exists(baseLaunch));
        assertEquals(LAUNCH_CONFIGURATION, Files.readString(baseLaunch));
        JsonObject after = templateJson(folder);
        assertEquals("0.31.2", after.remove("ignoredTemplateVersion").getAsString());
        before.remove("ignoredTemplateVersion");
        assertEquals("nothing else of template.json changes", before, after);
        assertJson("nothing else changes", LAUNCH_CONFIGURATION, Files.readString(folder.resolve(LAUNCH_FILE)));
        assertNoReload(getProject());
        assertFalse(update(projectAdapter).isOutdated());
    }

    public void testShowChangesOfADebugAdapterWithoutABaseWritesTheWholeBaseOverABaseFolderWithoutTemplateJson()
            throws Exception {
        // The update gives the debug adapter a base: base/ must then read back as that base, without the debug
        // configuration of before which the template doesn't have, and with the template's for the one which it has
        var mergeWindows = FakeMergeWindows.install(getProject(), getTestRootDisposable());
        useTemplate(template("0.31.2", UPDATED_LAUNCH_CONFIGURATION));
        String stale = "{\n  \"name\": \"Launch file\",\n  \"request\": \"launch\",\n  \"stale\": true\n}";
        var projectAdapter = pull(model(null, LAUNCH_CONFIGURATION), Map.of(BASE_FOLDER + "/" + LAUNCH_FILE, stale,
                BASE_FOLDER + "/" + ATTACH_FILE, ATTACH_CONFIGURATION));
        assertNull("no base without base/template.json", projectAdapter.getTemplateBase());
        var notification = checked().get(0);
        mergeWindows.thenAcceptTemplate();
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        fire(notification, LanguageServerBundle.message("template.update.action.showChanges"));

        assertEmpty(failures);
        assertFalse(mergeWindows.hasAnswersLeft());
        assertTrue(notification.isExpired());
        Path folder = projectAdapter.getFolder();
        assertRevisionOnDisk(projectAdapter.getRevision(), folder, FolderRevision.Format.DEBUG_ADAPTER);
        assertEquals("0.31.2", JsonParser.parseString(Files.readString(folder.resolve(BASE_FOLDER)
                .resolve(TEMPLATE_FILE))).getAsJsonObject().get("lastChanged").getAsString());
        assertJson("the template's", UPDATED_LAUNCH_CONFIGURATION, Files.readString(folder.resolve(BASE_FOLDER)
                .resolve(LAUNCH_FILE)));
        assertFalse("not one of the template", Files.exists(folder.resolve(BASE_FOLDER).resolve(ATTACH_FILE)));
        assertJson(UPDATED_LAUNCH_CONFIGURATION, Files.readString(folder.resolve(LAUNCH_FILE)));
        assertEquals("0.31.2", projectAdapter.getTemplateBase().getTemplateVersion());
        assertFalse(update(projectAdapter).isOutdated());
    }

    public void testAnUpdateWhichAPullGaveAnotherTemplateSavesNothingAndTheOtherTemplateIsToldOf() throws Exception {
        var oldTemplate = template("0.31.1", LAUNCH_CONFIGURATION);
        useTemplate(template("0.31.2", UPDATED_LAUNCH_CONFIGURATION));
        // Another template, changed in the same release, whose version an Ignore of the update of before would ignore
        var otherTemplate = template("0.31.2", "{\n  \"name\": \"Launch file\",\n  \"request\": \"launch\",\n"
                + "  \"other\": true\n}");
        otherTemplate.setId(OTHER_TEMPLATE_ID);
        otherTemplate.setName("Other template adapter");
        useTemplate(otherTemplate);
        var projectAdapter = pull(model(DAPTemplateBase.of(oldTemplate), LAUNCH_CONFIGURATION));
        var notification = checked().get(0);
        // As the notification has it
        var update = update(projectAdapter);

        // A teammate's change of the template of the debug adapter, which keeps its base, which a pull brings
        JsonObject pulled = templateJson(projectAdapter.getFolder());
        pulled.addProperty("templateId", OTHER_TEMPLATE_ID);
        Files.writeString(projectAdapter.getFolder().resolve(TEMPLATE_FILE),
                new GsonBuilder().setPrettyPrinting().create().toJson(pulled));
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        var told = checked();
        assertTrue("no longer offered", notification.isExpired());
        assertEquals("the update of the other template", 1, told.size());
        assertEquals(2, templateNotifications().size());
        assertSame("updated in place", projectAdapter, ProjectDebugAdapters.getInstance(getProject())
                .getDebugAdapterServer(projectAdapter.getId()));
        assertEquals(OTHER_TEMPLATE_ID, projectAdapter.getTemplateId());
        assertEquals("0.31.1", projectAdapter.getTemplateBase().getTemplateVersion());
        assertFalse(update.hasItsTemplate());
        assertFalse(update.isCurrent());
        var otherUpdate = update(projectAdapter);
        assertEquals(OTHER_TEMPLATE_ID, otherUpdate.getTemplate().getId());
        assertTrue(otherUpdate.isOffered());
        var revision = projectAdapter.getRevision();
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        // Its Apply and its Ignore, as the user may click them before the check of the load expired it
        var applied = new AtomicBoolean();
        TemplateUpdates.apply(getProject(), update, () -> applied.set(true));
        var ignored = new AtomicBoolean();
        TemplateUpdates.ignore(getProject(), update, () -> ignored.set(true));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertTrue("the update is over", applied.get());
        assertTrue("the update is over", ignored.get());
        assertEquals(List.of(LanguageServerBundle.message("template.update.failed", "Project adapter",
                LanguageServerBundle.message("template.update.otherTemplate"))), failures);
        assertSame("nothing is written", revision, projectAdapter.getRevision());
        assertEquals("0.31.1", projectAdapter.getTemplateBase().getTemplateVersion());
        assertNull(projectAdapter.getIgnoredTemplateVersion());
        assertJson(LAUNCH_CONFIGURATION, Files.readString(projectAdapter.getFolder().resolve(LAUNCH_FILE)));
        JsonObject template = templateJson(projectAdapter.getFolder());
        assertEquals(OTHER_TEMPLATE_ID, template.get("templateId").getAsString());
        assertFalse(template.has("ignoredTemplateVersion"));
        assertTrue("the update of the other template is offered still", update(projectAdapter).isOffered());
    }

    /**
     * Writes the folder of the given model as a pull brings it, loads it, and returns the debug adapter which the load
     * registered.
     */
    private @NotNull ProjectUserDefinedDebugAdapterServerDefinition pull(@NotNull ProjectDebugAdapterModel model)
            throws IOException {
        return pull(model, Map.of());
    }

    /**
     * Writes the folder of the given model, with the given other files by their paths in it, as a pull brings it,
     * loads it, and returns the debug adapter which the load registered.
     */
    private @NotNull ProjectUserDefinedDebugAdapterServerDefinition pull(@NotNull ProjectDebugAdapterModel model,
                                                                         @NotNull Map<String, String> otherFiles)
            throws IOException {
        Path folder = folder(getProject(), FOLDER_NAME);
        writeFolder(folder, model);
        for (var file : otherFiles.entrySet()) {
            Path path = folder.resolve(file.getKey());
            Files.createDirectories(path.getParent());
            Files.writeString(path, file.getValue());
        }
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        var projectAdapter = ProjectDebugAdapters.getInstance(getProject()).getDebugAdapterServer(model.id());
        assertNotNull("the load must register " + FOLDER_NAME, projectAdapter);
        projectAdapters.add(projectAdapter);
        return projectAdapter;
    }

    /**
     * Writes the folders of the given models, by the names of the folders, as one pull brings them, loads them, and
     * returns the debug adapters which the load registered, by the names of their folders.
     */
    private @NotNull Map<String, ProjectUserDefinedDebugAdapterServerDefinition> pull(
            @NotNull Map<String, ProjectDebugAdapterModel> models) throws IOException {
        for (var model : models.entrySet()) {
            writeFolder(folder(getProject(), model.getKey()), model.getValue());
        }
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        return models.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, model -> {
            var projectAdapter = ProjectDebugAdapters.getInstance(getProject())
                    .getDebugAdapterServer(model.getValue().id());
            assertNotNull("the load must register " + model.getKey(), projectAdapter);
            projectAdapters.add(projectAdapter);
            return projectAdapter;
        }));
    }

    private static @NotNull Set<String> patternsOf(@NotNull List<ServerMappingSettings> mappings) {
        return mappings.stream()
                .map(ServerMappingSettings::getFileNamePatterns)
                .filter(Objects::nonNull)
                .flatMap(List::stream)
                .collect(Collectors.toSet());
    }

    /**
     * Returns the mappings of the {@code template.json} of the folder of the given debug adapter on disk.
     */
    private static @NotNull List<ServerMappingSettings> templateJsonMappings(
            @NotNull ProjectUserDefinedDebugAdapterServerDefinition projectAdapter) throws IOException {
        return ServerMappingSettings.fromTemplateJson(Files.readString(projectAdapter.getFolder()
                .resolve(TEMPLATE_FILE)));
    }

    /**
     * Writes the files of the folder of the given model, as LSP4IJ writes them, as the commit of a teammate has them.
     */
    private void writeFolder(@NotNull Path folder, @NotNull ProjectDebugAdapterModel model) throws IOException {
        var content = DebugAdapterFolderWriter.forProject(getProject())
                .write(model, new DebugAdapterFolderContent(Map.of())).content();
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

    private static @NotNull JsonObject templateJson(@NotNull Path folder) throws IOException {
        return JsonParser.parseString(Files.readString(folder.resolve(TEMPLATE_FILE))).getAsJsonObject();
    }

    /**
     * Waits for the check of the debug adapters of the project which its last load made, and returns the notifications
     * which it showed.
     */
    private @NotNull List<Notification> checked() {
        return PlatformTestUtil.waitForFuture(ProjectDebugAdapters.getInstance(getProject()).getTemplateCheck(),
                30_000);
    }

    private @NotNull List<Notification> templateNotifications() {
        String title = DAPBundle.message("dap.template.update.notification.title");
        return notified.stream()
                .filter(notification -> notification.getType() == NotificationType.INFORMATION)
                .filter(notification -> title.equals(notification.getTitle()))
                .toList();
    }

    private static @NotNull List<String> idsOf(@NotNull List<TemplateUpdate> updates) {
        return updates.stream()
                .filter(update -> update instanceof DebugAdapterTemplateUpdate)
                .filter(update -> TEMPLATE_ID.equals(update.getTemplate().getId()))
                .map(TemplateUpdate::getServerId)
                .toList();
    }

    private static @NotNull TemplateUpdate update(@NotNull ProjectUserDefinedDebugAdapterServerDefinition adapter) {
        var update = DebugAdapterTemplateUpdate.of(adapter);
        assertNotNull(update);
        return update;
    }

    private static @NotNull DAPTemplate template(@Nullable String lastChanged, @NotNull String launch) {
        var template = new DAPTemplate();
        template.setId(TEMPLATE_ID);
        template.setName("Template adapter");
        template.setLastChanged(lastChanged);
        template.setLaunchConfigurations(new ArrayList<>(List.of(
                new LaunchConfiguration(LAUNCH_FILE, "Launch file", launch, DebugMode.LAUNCH))));
        template.setInstallerConfiguration(INSTALLER);
        template.addFileTypeMapping(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.ptua"),
                "ptua"));
        return template;
    }

    /**
     * Makes the given template the one of LSP4IJ until the test ends.
     */
    private void useTemplate(@NotNull DAPTemplate template) {
        templates.removeIf(t -> template.getId().equals(t.getId()));
        templates.add(template);
        Disposer.register(getTestRootDisposable(), () -> templates.remove(template));
    }

    /**
     * Returns the model of a debug adapter which the New Debug Adapter dialog created from the template, with the given
     * base and debug configuration, and the other values of the template.
     */
    private static @NotNull ProjectDebugAdapterModel model(@Nullable DAPTemplateBase base, @NotNull String launch) {
        return new ProjectDebugAdapterModel(UUID.randomUUID().toString(), "Project adapter", TEMPLATE_ID, null,
                "project-adapter", UserDefinedTransport.STDIO, 0, null, template(null, launch).getAllMappings(),
                List.of(), List.of(new LaunchConfiguration(LAUNCH_FILE, "Launch file", launch, DebugMode.LAUNCH)),
                null, null, false, INSTALLER, base, null);
    }

    private static void assertJson(@NotNull String expected, @Nullable String actual) {
        assertJson(null, expected, actual);
    }

    private static void assertJson(@Nullable String message, @NotNull String expected, @Nullable String actual) {
        assertNotNull(message, actual);
        assertEquals(message, JsonParser.parseString(expected), JsonParser.parseString(actual));
    }
}
