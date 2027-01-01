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
package com.redhat.devtools.lsp4ij.settings;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.intellij.execution.configuration.EnvironmentVariablesComponent;
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.icons.AllIcons;
import com.intellij.ide.trustedProjects.TrustedProjects;
import com.intellij.notification.Notification;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.Presentation;
import com.intellij.openapi.actionSystem.Separator;
import com.intellij.openapi.actionSystem.ex.ActionUtil;
import com.intellij.openapi.application.impl.LaterInvocator;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.MasterDetailsComponent;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.LocalFileOperationsHandler;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.ui.EditorNotificationPanel;
import com.intellij.ui.HyperlinkLabel;
import com.intellij.ui.components.ActionLink;
import com.intellij.util.ThrowableConsumer;
import com.intellij.util.ThrowableRunnable;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.console.explorer.actions.ExportServerAction;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerStore;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.project.FolderRevision;
import com.redhat.devtools.lsp4ij.project.FolderWriteFailure;
import com.redhat.devtools.lsp4ij.project.LanguageServerFolderReader;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServerModel;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServers;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServersTestCase;
import com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.project.ServerStoreChoice;
import com.redhat.devtools.lsp4ij.project.StoredInRow;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.ui.VSCodeSettingsHint;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import com.redhat.devtools.lsp4ij.templates.ServerTemplate;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JTextField;
import javax.swing.tree.TreeNode;
import javax.swing.tree.TreePath;
import java.awt.Component;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.zip.ZipInputStream;

/**
 * Tests the list of the Language Servers settings with the language servers which the project shares in
 * {@code .lsp4ij/lsp}: its groups (G20 of #2588), the actions which move and copy a language server between the IDE
 * and the project, and remove one of the project (G21), and the banner of a project which isn't trusted.
 */
public class LanguageServerListProjectGroupsTest extends ProjectLanguageServersTestCase {

    private LanguageServerListConfigurable configurable;
    private List<AnAction> popupActions;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        TestDialogManager.setTestDialog(TestDialog.OK);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            TestDialogManager.setTestDialog(TestDialog.DEFAULT);
            if (configurable != null) {
                configurable.disposeUIResources();
            }
            // While the project is open: a page computes the preview of its workspace folders in the background
            NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheListStaysFlatWithoutLanguageServersOfTheProject() {
        var ideServer = addIdeServer(UUID.randomUUID().toString(), "IDE server");
        openSettings();

        assertFalse("no group without .lsp4ij/lsp", hasGroups());
        assertSame(root(), nodeOf(ideServer).getParent());
        assertFalse(banner().isVisible());
    }

    public void testTheListGroupsOnceTheProjectSharesALanguageServer() {
        var ideServer = addIdeServer(UUID.randomUUID().toString(), "IDE server");
        String sharedId = UUID.randomUUID().toString();
        var shadowed = addIdeServer(sharedId, "Shadowed server");
        openSettings();
        assertFalse(hasGroups());

        var projectServer = create(sharedId, "Project server");

        assertTrue("the tree groups once the project shares a language server", hasGroups());
        var projectGroup = group(ServerGroupConfigurable.Group.PROJECT);
        var ideGroup = group(ServerGroupConfigurable.Group.IDE);
        assertSame(projectGroup, root().getChildAt(0));
        assertSame(ideGroup, root().getChildAt(1));
        assertSame(projectGroup, nodeOf(projectServer).getParent());
        assertSame(ideGroup, nodeOf(ideServer).getParent());
        assertSame("a language server of the IDE which the project replaces stays in its group", ideGroup,
                nodeOf(shadowed).getParent());
        assertEquals(LanguageServerBundle.message("language.servers.group.ide.shadowed"),
                nodeOf(shadowed).getLocationString());
        assertNull(nodeOf(ideServer).getLocationString());
        assertNull(nodeOf(projectServer).getLocationString());
    }

    public void testTheListGroupsWhenTheFolderOfTheLanguageServersExists() throws Exception {
        Files.createDirectories(Path.of(getProject().getBasePath(), ".lsp4ij", "lsp"));
        openSettings();

        assertTrue(hasGroups());
        assertEquals(0, group(ServerGroupConfigurable.Group.PROJECT).getChildCount());
    }

    public void testAnEditOfAPageStaysWhenAnotherLanguageServerIsAddedOrRemoved() {
        var ideServer = addIdeServer(UUID.randomUUID().toString(), "IDE server");
        openSettings();
        configurable.selectNodeAndInitializeDetails(ideServer);
        var page = (LanguageServerConfigurable) nodeOf(ideServer).getConfigurable();
        var view = page.getView();
        assertNotNull(view);
        view.setCommandLine("ide-server --edited");
        assertTrue(configurable.isModified());

        var projectServer = create(UUID.randomUUID().toString(), "Project server");
        var other = addIdeServer(UUID.randomUUID().toString(), "Other server");
        ProjectLanguageServers.getInstance(getProject()).unregister(projectServer);
        LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), other);

        assertSame("the page of the language server stays, with its edit", page,
                nodeOf(ideServer).getConfigurable());
        assertEquals("ide-server --edited", view.getCommandLine());
        assertTrue(configurable.isModified());
        assertNull(MasterDetailsComponent.findNodeByObject(root(), projectServer));
        assertNull(MasterDetailsComponent.findNodeByObject(root(), other));
    }

    public void testALanguageServerWhichAPullAddsOrRemovesShowsInTheList() throws Exception {
        var removed = create(UUID.randomUUID().toString(), "Removed server");
        openSettings();
        String addedId = UUID.randomUUID().toString();

        // A pull which adds a folder and deletes another
        Path added = folder(getProject(), "Added server").resolve("template.json");
        Files.createDirectories(added.getParent());
        Files.writeString(added, "{\"id\": \"" + addedId + "\", \"name\": \"Added server\", "
                + "\"programArgs\": {\"default\": \"added-server\"}}");
        FileUtil.delete(removed.getFolder().toFile());
        ProjectServerTestSupport.refreshItsFolder(getProject());
        ProjectServerTestSupport.loadTheChanges(getProject());
        ProjectServerTestSupport.dispatchTheEventsQueuedSoFar();

        var addedServer = ProjectLanguageServers.getInstance(getProject()).getServerDefinition(addedId);
        assertNotNull(addedServer);
        assertSame(group(ServerGroupConfigurable.Group.PROJECT), nodeOf(addedServer).getParent());
        assertNull(MasterDetailsComponent.findNodeByObject(root(), removed));
    }

    public void testAPullShowsInTheOpenPageOfTheLanguageServerWhereThePageWasntEdited() throws Exception {
        var projectServer = create(UUID.randomUUID().toString(), "Project server");
        openSettings();
        configurable.selectNodeAndInitializeDetails(projectServer);
        var view = ((LanguageServerConfigurable) nodeOf(projectServer).getConfigurable()).getView();
        assertNotNull(view);
        view.setCommandLine("project-server --edited");

        Files.writeString(projectServer.getFolder().resolve("settings.json"), "{\"pulled\": 1}");
        ProjectServerTestSupport.refreshItsFolder(getProject());
        ProjectServerTestSupport.loadTheChanges(getProject());
        ProjectServerTestSupport.dispatchTheEventsQueuedSoFar();

        assertSame("the page stays", view,
                ((LanguageServerConfigurable) nodeOf(projectServer).getConfigurable()).getView());
        assertEquals("the page shows the pull", "{\"pulled\": 1}", view.getConfigurationContent());
        assertEquals("and keeps its edit", "project-server --edited", view.getCommandLine());
        configurable.apply();
        ProjectServerTestSupport.assertRevisionOnDisk(projectServer.getRevision(), projectServer.getFolder(),
                FolderRevision.Format.LANGUAGE_SERVER);
        assertEquals("{\"pulled\": 1}", Files.readString(projectServer.getFolder().resolve("settings.json")));
        assertEquals("project-server --edited", read(projectServer).command());
    }

    public void testAPullOfTheWorkspaceFoldersOfAFolderWhoseFileHasAnEmptyObjectShowsInTheOpenPage() throws Exception {
        var projectServer = create(UUID.randomUUID().toString(), "Project server");
        Path workspaceFolders = projectServer.getFolder().resolve("workspaceFolderSettings.json");
        // As a teammate wrote it, which the Workspace Folders tab shows as no configuration
        Files.writeString(workspaceFolders, "{}\n");
        ProjectServerTestSupport.refreshItsFolder(getProject());
        ProjectServerTestSupport.loadTheChanges(getProject());
        assertEquals("{}\n", projectServer.getWorkspaceFolderStrategyConfiguration());
        openSettings();
        var view = viewOf(projectServer);
        assertFalse("the page shows the folder as it is", configurable.isModified());
        view.setCommandLine("project-server --edited");

        Files.writeString(workspaceFolders, "{\"serverInstances\": {}}");
        loadThePull();

        assertEquals("the page shows the pull of a field which it didn't edit", "{\"serverInstances\": {}}",
                view.getWorkspaceFolderStrategyConfiguration());
        configurable.apply();
        assertEquals("and its Apply writes the edit of the command, without a conflict", "project-server --edited",
                read(projectServer).command());
        assertEquals("{\"serverInstances\": {}}", Files.readString(workspaceFolders));
    }

    public void testAPullOfTheMappingsOfAFolderWhichListsAPatternBeforeAFileTypeShowsInTheOpenPage() throws Exception {
        var projectServer = create(UUID.randomUUID().toString(), "Project server");
        // As a teammate wrote it: a file type after the pattern, which the page shows in the table before the one of
        // the patterns
        Path template = projectServer.getFolder().resolve(ServerTemplate.TEMPLATE_FILE_NAME);
        var json = JsonParser.parseString(Files.readString(template)).getAsJsonObject();
        json.getAsJsonArray("fileTypeMappings").add(fileTypeMapping(PlainTextFileType.INSTANCE.getName()));
        Files.writeString(template, json.toString());
        ProjectServerTestSupport.refreshItsFolder(getProject());
        ProjectServerTestSupport.loadTheChanges(getProject());
        var fileType = ServerMappingSettings.createFileTypeMappingSettings(PlainTextFileType.INSTANCE.getName(), null);
        assertEquals(List.of(mappings(PATTERN).get(0), fileType), projectServer.getModel().mappings());
        openSettings();
        var view = viewOf(projectServer);
        assertFalse("the page shows the folder as it is", configurable.isModified());

        pull(projectServer, pulled -> pulled.getAsJsonArray("fileTypeMappings").get(0).getAsJsonObject()
                .getAsJsonObject("fileType").getAsJsonArray("patterns").set(0, new JsonPrimitive("*.pulled")));

        var pattern = ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.pulled"), null);
        assertEquals("the page, which didn't edit the mappings, shows the pull in the order of its tables",
                List.of(fileType, pattern), view.getMappings());
        assertFalse("and isn't modified", configurable.isModified());
        configurable.apply();
        assertEquals("the Apply keeps the pull, without a conflict", List.of(pattern, fileType),
                read(projectServer).mappings());
    }

    public void testThePageOfAFolderWithoutANameIsntModifiedAndItsApplyWritesNoName() throws Exception {
        String serverId = UUID.randomUUID().toString();
        Path folderPath = folder(getProject(), "unnamed");
        Files.createDirectories(folderPath);
        Path template = folderPath.resolve("template.json");
        Files.writeString(template, """
                {
                  "id": "%s",
                  "programArgs": {
                    "default": "unnamed-server"
                  }
                }
                """.formatted(serverId));
        var folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath);
        assertNotNull(folder);
        var projectServer = registerProjectServer(new ProjectUserDefinedLanguageServerDefinition(getProject(),
                new LanguageServerFolderReader().read(folder), folderPath));
        assertEquals("unnamed", projectServer.getDisplayName());
        openSettings();
        configurable.selectNodeAndInitializeDetails(projectServer);
        var view = ((LanguageServerConfigurable) nodeOf(projectServer).getConfigurable()).getView();
        assertNotNull(view);

        assertFalse("the page shows the language server as it is", configurable.isModified());
        view.setCommandLine("unnamed-server --verbose");
        configurable.apply();

        ProjectServerTestSupport.assertRevisionOnDisk(projectServer.getRevision(), folderPath,
                FolderRevision.Format.LANGUAGE_SERVER);
        var written = JsonParser.parseString(Files.readString(template)).getAsJsonObject();
        assertFalse("the name which the page shows, of the folder, stays out of it: " + written, written.has("name"));
        assertEquals("unnamed-server --verbose", read(projectServer).command());
    }

    public void testANameWhichTheNameFieldOfThePageSetsIsWritten() throws Exception {
        var projectServer = create(UUID.randomUUID().toString(), "Project server");
        openSettings();
        configurable.selectNodeAndInitializeDetails(projectServer);
        var page = (LanguageServerConfigurable) nodeOf(projectServer).getConfigurable();
        assertFalse(configurable.isModified());

        // As the name field does, as the name is typed
        page.setDisplayName("Renamed");

        assertTrue("a rename is an edit of the page", configurable.isModified());
        configurable.apply();
        assertEquals("Renamed", read(projectServer).name());
        assertFalse(configurable.isModified());
    }

    /**
     * A rename of a language server of the project, which it takes only once the page is applied, is a name which
     * another language server can't take, nor a language server loaded from a template, while it waits (#2770).
     */
    public void testANameTypedOnThePageOfALanguageServerOfTheProjectIsTakenBeforeItIsApplied() throws Exception {
        var projectServer = create(UUID.randomUUID().toString(), "Project server");
        var ideServer = addIdeServer(UUID.randomUUID().toString(), "IDE server");
        openSettings();
        var projectPage = (LanguageServerConfigurable) nodeOf(projectServer).getConfigurable();
        var idePage = (LanguageServerConfigurable) nodeOf(ideServer).getConfigurable();

        projectPage.setDisplayName("Renamed");
        assertEquals("the language server takes the name once the page is applied", "Project server",
                projectServer.getDisplayName());

        var refused = refusalOf(() -> idePage.checkName("Renamed"));
        assertEquals(LanguageServerBundle.messagePlain("new.language.server.dialog.validation.serverName.taken",
                "Renamed"), refused.getLocalizedMessage());
        assertTrue("the name which a template loaded in the New Language Server dialog can't keep",
                configurable.takenServerNames().contains("Renamed"));
        // Its own page, and the name which the language server of the project has until the page is applied
        projectPage.checkName("Renamed");
        refusalOf(() -> idePage.checkName("Project server"));
    }

    /**
     * An apply doesn't give a language server of the project a name which it was renamed to on its page when another
     * language server took that name since, and keeps the name it has.
     */
    public void testAnApplyRefusesANameTypedOnThePageWhichAnotherLanguageServerTookSince() throws Exception {
        var projectServer = create(UUID.randomUUID().toString(), "Project server");
        var ideServer = addIdeServer(UUID.randomUUID().toString(), "IDE server");
        openSettings();
        configurable.selectNodeAndInitializeDetails(projectServer);
        var projectPage = (LanguageServerConfigurable) nodeOf(projectServer).getConfigurable();

        projectPage.setDisplayName("Renamed");
        // As a language server which a pull adds, or a rename which doesn't go through the name field
        ideServer.setName("Renamed");

        var refused = refusalOf(() -> configurable.apply());
        assertEquals(LanguageServerBundle.messagePlain("new.language.server.dialog.validation.serverName.taken",
                "Renamed"), refused.getLocalizedMessage());
        assertEquals("Project server", read(projectServer).name());
        assertEquals("Project server", projectServer.getDisplayName());
    }

    /**
     * A language server of the project which has the name of another language server, as two could before 0.31.1,
     * applies its other edits: an apply refuses only a name which the page gives it.
     */
    public void testALanguageServerOfTheProjectWithTheNameOfAnotherAppliesItsOtherEdits() throws Exception {
        var projectServer = create(UUID.randomUUID().toString(), "Same name");
        addIdeServer(UUID.randomUUID().toString(), "Same name");
        openSettings();
        configurable.selectNodeAndInitializeDetails(projectServer);
        var view = ((LanguageServerConfigurable) nodeOf(projectServer).getConfigurable()).getView();
        assertNotNull(view);

        view.setCommandLine("server --verbose");
        configurable.apply();

        assertEquals("server --verbose", read(projectServer).command());
        assertEquals("Same name", read(projectServer).name());
    }

    public void testThePageOfALanguageServerOfTheProjectTellsWhereItIsStoredAndWhatStaysOnThisMachine() {
        String serverId = UUID.randomUUID().toString();
        var projectServer = create(serverId, "Project server");
        var ideServer = addIdeServer(UUID.randomUUID().toString(), "IDE server");
        openSettings();
        configurable.selectNodeAndInitializeDetails(projectServer);
        var view = ((LanguageServerConfigurable) nodeOf(projectServer).getConfigurable()).getView();
        assertNotNull(view);

        var link = UIUtil.uiTraverser(view.getComponent()).filter(ActionLink.class).first();
        assertNotNull("the page links its folder", link);
        assertEquals(".lsp4ij/lsp/Project server", link.getText());
        assertNull("nothing is local yet", visibleHint(view));

        // The values of the inputs, and a command which an installer set which the folder couldn't take
        projectServer.getStore().localValuesOf(projectServer).setInputValues(serverId, Map.of("token", "secret"));
        view.syncInstallerUpdates();
        assertEquals(StoredInRow.localValuesText(false, true, false), visibleHint(view));
        projectServer.setCommandLine("installed-server");
        view.syncInstallerUpdates();
        assertEquals(StoredInRow.localValuesText(true, true, false), visibleHint(view));
        // And its environment, which the page shows, and which the workspace of the project keeps (#2815)
        assertTrue("the page shows the environment variables of a language server of the project",
                UIUtil.uiTraverser(view.getComponent()).filter(EnvironmentVariablesComponent.class)
                        .filter(Component::isVisible).isNotEmpty());
        projectServer.setUserEnvironmentVariables(Map.of("TOKEN", "secret"));
        view.syncInstallerUpdates();
        assertEquals(StoredInRow.localValuesText(true, true, true), visibleHint(view));
        assertEquals("Kept on this machine, not in the folder: the command which an installer set, the values of the "
                + "inputs, and the environment variables.", visibleHint(view));

        configurable.selectNodeAndInitializeDetails(ideServer);
        var ideView = ((LanguageServerConfigurable) nodeOf(ideServer).getConfigurable()).getView();
        assertNotNull(ideView);
        assertTrue("a language server of the IDE is stored in the IDE",
                UIUtil.uiTraverser(ideView.getComponent()).filter(ActionLink.class)
                        // Hidden without a .vscode/settings.json
                        .filter(shown -> !(shown.getParent() instanceof VSCodeSettingsHint))
                        .isEmpty());
    }

    public void testCopyToProjectKeepsTheIdAndTheConfigurationsOfTheLanguageServer() throws Exception {
        String serverId = UUID.randomUUID().toString();
        var ideServer = addIdeServer(serverId, "Copied server");
        var configurations = new LanguageServerSettings.LanguageServerDefinitionSettings();
        configurations.setConfigurationContent("{\"copied\": true}");
        configurations.setInitializationOptionsContent("{\"option\": 1}");
        GlobalLanguageServerSettings.getInstance().updateSettings(serverId, configurations, false);
        UserDefinedLanguageServerStore.ide().localValues().setInputValues(serverId, Map.of("token", "secret"));
        Disposer.register(getTestRootDisposable(),
                () -> UserDefinedLanguageServerStore.ide().localValues().setInputValues(serverId, Map.of()));
        openSettings();
        select(ideServer);
        // What the listeners of the project see of the copy as it is added, as one which starts it
        List<Map<String, String>> added = new ArrayList<>();
        var listener = new LanguageServerDefinitionListener() {
            @Override
            public void handleAdded(@NotNull LanguageServerAddedEvent event) {
                event.serverDefinitions.forEach(definition -> added.add(
                        ((UserDefinedLanguageServerDefinition) definition).getInputValues()));
            }

            @Override
            public void handleRemoved(@NotNull LanguageServerRemovedEvent event) {
            }

            @Override
            public void handleChanged(@NotNull LanguageServerChangedEvent event) {
            }
        };
        var servers = ProjectLanguageServers.getInstance(getProject());
        servers.addLanguageServerDefinitionListener(listener);
        try {
            perform(action("language.server.action.copy.to.project"));
        } finally {
            servers.removeLanguageServerDefinitionListener(listener);
        }

        var projectServer = servers.getServerDefinition(serverId);
        assertNotNull("the project has a language server of the same id", projectServer);
        projectServers.add(projectServer);
        assertEquals("the copy starts with the values of the inputs of this machine", Map.of("token", "secret"),
                projectServer.getInputValues());
        assertEquals("which its listeners see as it is added", List.of(Map.of("token", "secret")), added);
        assertSame("the other projects keep the language server of the IDE", ideServer,
                LanguageServersRegistry.getInstance().getServerDefinition(serverId));
        assertEquals(folder(getProject(), "Copied server"), projectServer.getFolder());
        var model = read(projectServer);
        assertEquals(serverId, model.id());
        assertEquals("Copied server", model.name());
        assertEquals("ide-server", model.command());
        assertEquals(mappings(PATTERN), model.mappings());
        assertEquals(JsonParser.parseString("{\"copied\": true}"), JsonParser.parseString(model.configuration()));
        assertEquals(JsonParser.parseString("{\"option\": 1}"),
                JsonParser.parseString(model.initializationOptions()));
        assertEquals("the values of the inputs stay on this machine", Map.of("token", "secret"),
                projectServer.getStore().localValuesOf(projectServer).getInputValues(serverId));
        assertSame("the copy is selected", projectServer, selectedDefinition());
        assertEquals(LanguageServerBundle.message("language.servers.group.ide.shadowed"),
                nodeOf(ideServer).getLocationString());
    }

    public void testMoveToProjectRemovesTheLanguageServerOfTheIde() throws Exception {
        String serverId = UUID.randomUUID().toString();
        var ideServer = addIdeServer(serverId, "Moved server");
        openSettings();
        select(ideServer);

        perform(action("language.server.action.move.to.project"));

        var projectServer = ProjectLanguageServers.getInstance(getProject()).getServerDefinition(serverId);
        assertNotNull(projectServer);
        projectServers.add(projectServer);
        assertNull("the language server of the IDE is gone",
                LanguageServersRegistry.getInstance().getServerDefinition(serverId));
        assertEquals(serverId, read(projectServer).id());
        assertNull(MasterDetailsComponent.findNodeByObject(root(), ideServer));
    }

    public void testMoveToIdeKeepsTheIdAndRemovesTheFolder() throws Exception {
        String serverId = UUID.randomUUID().toString();
        var projectServer = create(serverId, "Project server");
        Path folder = projectServer.getFolder();
        openSettings();
        select(projectServer);

        perform(action("language.server.action.move.to.ide"));

        assertNull("the project no longer has it",
                ProjectLanguageServers.getInstance(getProject()).getServerDefinition(serverId));
        var ideServer = LanguageServersRegistry.getInstance().getServerDefinition(serverId);
        assertInstanceOf(ideServer, UserDefinedLanguageServerDefinition.class);
        try {
            assertEquals("Project server", ideServer.getDisplayName());
            assertEquals("project-server", ((UserDefinedLanguageServerDefinition) ideServer).getCommandLine());
            assertFalse("the folder is removed", Files.exists(folder));
            assertSame(group(ServerGroupConfigurable.Group.IDE), nodeOf(ideServer).getParent());
            // A write of LSP4IJ, which the watcher doesn't load again
            ProjectServerTestSupport.assertNoReload(getProject());
        } finally {
            LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), ideServer);
        }
    }

    public void testMoveToIdeStoresTheValuesOfTheProjectInTheIde() {
        String serverId = UUID.randomUUID().toString();
        var projectServer = create(serverId, "Project server");
        var servers = ProjectLanguageServers.getInstance(getProject());
        assertEquals(ProjectLanguageServers.WriteResult.WRITTEN, servers.write(projectServer,
                projectServer.getModel().toBuilder().configuration("{\"shared\": 1}").build()));
        projectServer.getStore().localValuesOf(projectServer).setInputValues(serverId, Map.of("token", "secret"));
        // A command which an installer set which the folder couldn't take, which stays on this machine
        projectServer.setCommandLine("installed-server");
        // And the environment of this machine, which the workspace of the project keeps (#2815)
        projectServer.setUserEnvironmentVariables(Map.of("TOKEN", "secret"));
        projectServer.setIncludeSystemEnvironmentVariables(false);
        openSettings();
        select(projectServer);

        perform(action("language.server.action.move.to.ide"));

        var ideServer = LanguageServersRegistry.getInstance().getServerDefinition(serverId);
        assertNotNull(ideServer);
        try {
            var settings = UserDefinedLanguageServerStore.ide().getItemSettings(serverId);
            assertNotNull(settings);
            assertEquals(mappings(PATTERN), settings.getMappings());
            assertEquals("the command which the language server used on this machine", "installed-server",
                    settings.getCommandLine());
            assertEquals(Map.of("token", "secret"),
                    UserDefinedLanguageServerStore.ide().localValues().getInputValues(serverId));
            assertEquals(Map.of("TOKEN", "secret"), settings.getUserEnvironmentVariables());
            assertFalse(settings.isIncludeSystemEnvironmentVariables());
            var configurations = GlobalLanguageServerSettings.getInstance().getLanguageServerSettings(serverId);
            assertNotNull("the configurations of the project go to the IDE", configurations);
            assertEquals(JsonParser.parseString("{\"shared\": 1}"),
                    JsonParser.parseString(configurations.getConfigurationContent()));
            assertSame("the language server of the IDE is selected", ideServer, selectedDefinition());
        } finally {
            LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), ideServer);
            UserDefinedLanguageServerStore.ide().localValues().setInputValues(serverId, Map.of());
        }
    }

    public void testMoveToIdeKeepsTheMappingsOfALanguageWhichThisIdeDoesntHave() throws Exception {
        String serverId = UUID.randomUUID().toString();
        Path folderPath = folder(getProject(), "unresolved");
        Files.createDirectories(folderPath);
        // A language of a plugin which isn't installed, which the folder keeps for the teammates who have it
        Files.writeString(folderPath.resolve("template.json"), """
                {
                  "id": "%s",
                  "name": "Project server",
                  "programArgs": {
                    "default": "project-server"
                  },
                  "languageMappings": [
                    {
                      "language": "NoSuchLanguage",
                      "languageId": "nosuch"
                    }
                  ],
                  "fileTypeMappings": [
                    {
                      "fileType": {
                        "patterns": ["%s"]
                      }
                    }
                  ]
                }
                """.formatted(serverId, PATTERN));
        var folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath);
        assertNotNull(folder);
        var projectServer = registerProjectServer(new ProjectUserDefinedLanguageServerDefinition(getProject(),
                new LanguageServerFolderReader().read(folder), folderPath));
        var model = projectServer.getModel();
        assertEquals(1, model.unresolvedMappings().size());
        openSettings();
        select(projectServer);

        perform(action("language.server.action.move.to.ide"));

        var ideServer = LanguageServersRegistry.getInstance().getServerDefinition(serverId);
        assertNotNull(ideServer);
        try {
            var settings = UserDefinedLanguageServerStore.ide().getItemSettings(serverId);
            assertNotNull(settings);
            assertEquals("the settings of the IDE keep the mapping which it doesn't resolve, in the order of the tables "
                            + "of its page, the languages first",
                    List.of(model.unresolvedMappings().get(0), model.mappings().get(0)), settings.getMappings());
            assertFalse("the page of the language server which moved isn't modified", pageOf(ideServer).isModified());
            select(ideServer);
            assertTrue("so that it can move again", update(action("language.server.action.move.to.project"))
                    .isEnabled());
        } finally {
            LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), ideServer);
        }
    }

    public void testMoveToIdeOfALanguageServerWithoutAConfigurationKeepsNoneOfTheIde() {
        String serverId = UUID.randomUUID().toString();
        var globalSettings = GlobalLanguageServerSettings.getInstance();
        // As the IDE keeps it of a language server of this id which was moved to the project before
        var kept = new LanguageServerSettings.LanguageServerDefinitionSettings();
        kept.setConfigurationContent("{\"kept\": 1}");
        globalSettings.updateSettings(serverId, kept, false);
        var projectServer = create(serverId, "Project server");
        assertNull("the folder has no settings.json", projectServer.getModel().configuration());
        openSettings();
        select(projectServer);

        perform(action("language.server.action.move.to.ide"));

        var ideServer = LanguageServersRegistry.getInstance().getServerDefinition(serverId);
        assertNotNull(ideServer);
        try {
            var configurations = globalSettings.getLanguageServerSettings(serverId);
            assertNotNull(configurations);
            assertNull("as the project had none", configurations.getConfigurationContent());
        } finally {
            LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), ideServer);
            globalSettings.getState().myState.remove(serverId);
        }
    }

    public void testMoveToIdeReplacesTheLanguageServerOfTheIdeOfItsIdOnceTheUserChoseTo() {
        String serverId = UUID.randomUUID().toString();
        var replaced = addIdeServer(serverId, "Replaced server");
        var projectServer = create(serverId, "Project server");
        openSettings();
        select(projectServer);

        perform(action("language.server.action.move.to.ide"));

        var ideServer = LanguageServersRegistry.getInstance().getServerDefinition(serverId);
        assertNotNull(ideServer);
        try {
            assertNotSame(replaced, ideServer);
            assertEquals("Project server", ideServer.getDisplayName());
        } finally {
            LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), ideServer);
        }
    }

    public void testMoveToIdeCancelledChangesNothing() {
        String serverId = UUID.randomUUID().toString();
        var projectServer = create(serverId, "Project server");
        openSettings();
        select(projectServer);
        TestDialogManager.setTestDialog(TestDialog.NO);

        perform(action("language.server.action.move.to.ide"));

        assertSame(projectServer, ProjectLanguageServers.getInstance(getProject()).getServerDefinition(serverId));
        assertNull(LanguageServersRegistry.getInstance().getServerDefinition(serverId));
        assertTrue(Files.exists(projectServer.getFolder()));
    }

    public void testRemoveDeletesTheFolderOfALanguageServerOfTheProject() {
        String serverId = UUID.randomUUID().toString();
        var projectServer = create(serverId, "Project server");
        Path folder = projectServer.getFolder();
        openSettings();
        select(projectServer);

        perform(toolbarAction("action.lsp.console.explorer.delete.server.text"));

        assertNull(ProjectLanguageServers.getInstance(getProject()).getServerDefinition(serverId));
        assertFalse("the folder is removed", Files.exists(folder));
        assertNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folder));
        assertNull(MasterDetailsComponent.findNodeByObject(root(), projectServer));
        // A write of LSP4IJ, which the watcher doesn't load again
        ProjectServerTestSupport.assertNoReload(getProject());
    }

    public void testRemoveCancelledKeepsTheFolder() {
        String serverId = UUID.randomUUID().toString();
        var projectServer = create(serverId, "Project server");
        openSettings();
        select(projectServer);
        TestDialogManager.setTestDialog(TestDialog.NO);

        perform(toolbarAction("action.lsp.console.explorer.delete.server.text"));

        assertSame(projectServer, ProjectLanguageServers.getInstance(getProject()).getServerDefinition(serverId));
        assertTrue(Files.exists(projectServer.getFolder()));
    }

    public void testTheActionsApplyToTheLanguageServersOfTheirPlaceAndWaitForTheEditsOfThePage() {
        var ideServer = addIdeServer(UUID.randomUUID().toString(), "IDE server");
        var projectServer = create(UUID.randomUUID().toString(), "Project server");
        openSettings();

        select(ideServer);
        assertTrue(update(action("language.server.action.copy.to.project")).isEnabledAndVisible());
        assertTrue(update(action("language.server.action.move.to.project")).isEnabledAndVisible());
        assertFalse(update(action("language.server.action.move.to.ide")).isVisible());
        assertIconAndTooltip(action("language.server.action.copy.to.project"), AllIcons.Actions.Copy,
                LanguageServerBundle.message("language.server.action.copy.to.project.description"));
        assertIconAndTooltip(action("language.server.action.move.to.project"), AllIcons.Actions.MoveToButton,
                LanguageServerBundle.message("language.server.action.move.to.project.description"));
        select(projectServer);
        assertFalse(update(action("language.server.action.copy.to.project")).isVisible());
        assertTrue(update(action("language.server.action.move.to.ide")).isEnabledAndVisible());
        assertIconAndTooltip(action("language.server.action.move.to.ide"), AllIcons.Actions.MoveToButton,
                LanguageServerBundle.message("language.server.action.move.to.ide.description"));

        configurable.selectNodeAndInitializeDetails(projectServer);
        var view = ((LanguageServerConfigurable) nodeOf(projectServer).getConfigurable()).getView();
        assertNotNull(view);
        view.setCommandLine("project-server --edited");
        var presentation = update(action("language.server.action.move.to.ide"));
        assertTrue(presentation.isVisible());
        assertFalse("an edit of the page is applied first", presentation.isEnabled());
        assertIconAndTooltip(action("language.server.action.move.to.ide"), AllIcons.Actions.MoveToButton,
                LanguageServerBundle.message("language.server.action.apply.changes.first"));
    }

    /**
     * Checks that the given action has the given icon, and says in its tooltip, as in its description, what the given
     * text says: the tooltip is what the menu of the settings shows (#2864).
     */
    private static void assertIconAndTooltip(@NotNull AnAction action, @NotNull Icon icon, @NotNull String tooltip) {
        var presentation = update(action);
        assertSame(icon, presentation.getIcon());
        assertEquals(tooltip, presentation.getDescription());
        assertEquals(tooltip, presentation.getClientProperty(ActionUtil.TOOLTIP_TEXT));
    }

    public void testCopyToProjectIsUnavailableInAProjectWhichIsntTrusted() {
        var ideServer = addIdeServer(UUID.randomUUID().toString(), "IDE server");
        openSettings();
        select(ideServer);
        try (var ignored = ProjectServerTestSupport.distrust(getProject())) {
            assertFalse(update(action("language.server.action.copy.to.project")).isVisible());
        }
    }

    public void testTheBannerTellsTheLanguageServersWhichWaitForTheTrustOfTheProject() throws Exception {
        Files.createDirectories(folder(getProject(), "waiting server"));
        try (var ignored = ProjectServerTestSupport.distrustAndLoad(getProject())) {
            var ideServer = addIdeServer(UUID.randomUUID().toString(), "IDE server");
            class ShownList extends LanguageServerListConfigurable {
                ShownList() {
                    super(getProject());
                }

                /**
                 * Shows the page of the given language server, as the list does once the selection of its tree
                 * settles, which records it as the page which the user saw last, which a reset selects again.
                 */
                void showPage(@NotNull LanguageServerDefinition definition) {
                    setSelectedNode(findNodeByObject(myRoot, definition));
                }
            }
            var list = new ShownList();
            openSettings(list);

            assertTrue(banner().isVisible());
            assertEquals(LanguageServerBundle.message("language.servers.project.not.trusted", 1), banner().getText());
            assertTrue(hasGroups());
            select(ideServer);
            list.showPage(ideServer);
            configurable.selectProjectGroup();
            configurable.reset();
            var selected = configurable.getTree().getSelectionPath();
            assertNotNull(selected);
            assertTrue("Show in Settings selects the group of the project",
                    ServerGroupConfigurable.isGroup(selected.getLastPathComponent(), ServerGroupConfigurable.Group.PROJECT));
            var page = group(ServerGroupConfigurable.Group.PROJECT).getConfigurable().createOptionsPanel();
            assertTrue("its page lists the folders which wait for the trust of the project",
                    UIUtil.uiTraverser(page).filter(JLabel.class)
                            .filter(label -> label.getText() != null && label.getText().contains("waiting server"))
                            .isNotEmpty());
        }
        configurable.reset();
        assertFalse("a trusted project has no banner", banner().isVisible());
    }

    public void testAPulledUrlStaysOverTheNextApplyOfThePage() throws Exception {
        var projectServer = create(UUID.randomUUID().toString(), "Project server");
        openSettings();
        var view = viewOf(projectServer);
        view.setCommandLine("project-server --edited");

        pull(projectServer, json -> json.addProperty(ServerTemplate.URL_JSON_PROPERTY, "https://example.org/pulled"));

        assertEquals("the page shows the URL of the pull", "https://example.org/pulled", view.getServerUrl());
        configurable.apply();
        var model = read(projectServer);
        assertEquals("the Apply keeps the URL of the pull", "https://example.org/pulled", model.url());
        assertEquals("project-server --edited", model.command());
    }

    public void testAPulledNameShowsInThePageWhoseNameWasntEditedAndStaysOverItsApply() throws Exception {
        var projectServer = create(UUID.randomUUID().toString(), "Project server");
        openSettings();
        var page = pageOf(projectServer);
        var view = viewOf(projectServer);
        view.setCommandLine("project-server --edited");

        pull(projectServer, json -> json.addProperty(ServerTemplate.NAME_JSON_PROPERTY, "Pulled server"));

        assertEquals("the name field shows the name of the pull", "Pulled server", page.getDisplayName());
        configurable.apply();
        var model = read(projectServer);
        assertEquals("the Apply keeps the name of the pull", "Pulled server", model.name());
        assertEquals("project-server --edited", model.command());
    }

    public void testAPulledNameShowsInTheListForAPageWhichWasntShown() throws Exception {
        var projectServer = create(UUID.randomUUID().toString(), "Project server");
        openSettings();
        var page = (LanguageServerConfigurable) nodeOf(projectServer).getConfigurable();
        assertNull("the page isn't shown", page.getView());

        pull(projectServer, json -> json.addProperty(ServerTemplate.NAME_JSON_PROPERTY, "Pulled server"));

        assertEquals("Pulled server", projectServer.getDisplayName());
        assertEquals("the list shows the name of the pull", "Pulled server", nodeOf(projectServer).getDisplayName());
    }

    public void testANameTypedInThePageStaysOverAPullOfAnotherValue() throws Exception {
        var projectServer = create(UUID.randomUUID().toString(), "Project server");
        openSettings();
        var page = pageOf(projectServer);
        // As the name field does, as the name is typed
        page.setDisplayName("Typed server");

        Files.writeString(projectServer.getFolder().resolve("settings.json"), "{\"pulled\": 1}");
        loadThePull();

        assertEquals("the name field keeps what the user typed", "Typed server", page.getDisplayName());
        assertEquals("the language server keeps its name until the page is applied", "Project server",
                projectServer.getDisplayName());
        configurable.apply();
        var model = read(projectServer);
        assertEquals("Typed server", model.name());
        assertEquals("{\"pulled\": 1}", Files.readString(projectServer.getFolder().resolve("settings.json")));
    }

    public void testAConflictOfAPullStaysUntilTheNextApplyAlsoOverALaterPull() throws Exception {
        var projectServer = create(UUID.randomUUID().toString(), "Project server");
        openSettings();
        var view = viewOf(projectServer);
        // Not the command, which the rules of the installers keep in conflict as long as the page edits it
        view.setConfigurationContent("{\"edited\": 1}");
        Path settings = projectServer.getFolder().resolve("settings.json");

        // A pull which changes the configuration which the page edited, then one which changes another value
        Files.writeString(settings, "{\"pulled\": 1}");
        loadThePull();
        pull(projectServer, json -> json.addProperty("url", "https://example.org/later"));

        assertEquals("the page takes the later pull, which changed a value it didn't edit", "https://example.org/later",
                view.getServerUrl());
        assertEquals(LanguageServerBundle.message("language.server.project.write.changed.apply",
                projectServer.getFolder()), ProjectServerTestSupport.messageOfFailed(configurable::apply));
        assertEquals("{\"pulled\": 1}", Files.readString(settings));
        configurable.apply();
        // Which 2026.3 saves in the background
        String written = ProjectServerTestSupport.awaitOnDisk(settings,
                text -> text != null && text.contains("edited"), "the edit");
        assertEquals("the Apply after it writes the edit over the pull, as the user chose",
                JsonParser.parseString("{\"edited\": 1}"), JsonParser.parseString(written));
        assertEquals("and keeps the later pull", "https://example.org/later", read(projectServer).url());
    }

    public void testAPullWhichRemovesALanguageServerWhosePageWasEditedTellsThatTheEditsAreLost() throws Exception {
        var projectServer = create(UUID.randomUUID().toString(), "Project server");
        var kept = create(UUID.randomUUID().toString(), "Kept server");
        openSettings();
        List<Notification> feedback = new ArrayList<>();
        configurable.setFeedbackObserver((anchor, notification) -> feedback.add(notification));
        viewOf(projectServer).setCommandLine("project-server --edited");
        viewOf(kept);

        FileUtil.delete(projectServer.getFolder().toFile());
        FileUtil.delete(kept.getFolder().toFile());
        loadThePull();

        assertNull(MasterDetailsComponent.findNodeByObject(root(), projectServer));
        assertEquals("only the language server whose page was edited is told",
                List.of(LanguageServerBundle.message("language.server.project.gone.edits", "Project server")),
                feedback.stream().map(Notification::getContent).toList());
    }

    public void testAPullWhichRemovesALanguageServerWhoseEnvironmentWasEditedTellsThatTheEditIsLost()
            throws Exception {
        var projectServer = create(UUID.randomUUID().toString(), "Project server");
        var applied = create(UUID.randomUUID().toString(), "Applied server");
        // An environment of this machine which the page shows as it is, which isn't an edit
        applied.setUserEnvironmentVariables(Map.of("APPLIED", "1"));
        openSettings();
        List<Notification> feedback = new ArrayList<>();
        configurable.setFeedbackObserver((anchor, notification) -> feedback.add(notification));
        // An edit of the environment of this machine, which the folder doesn't have, and which isn't applied (#2815)
        viewOf(projectServer).setEnvData(EnvironmentVariablesData.create(Map.of("TOKEN", "secret"), true));
        viewOf(applied);

        FileUtil.delete(projectServer.getFolder().toFile());
        FileUtil.delete(applied.getFolder().toFile());
        loadThePull();

        assertEquals("only the language server whose environment was edited is told",
                List.of(LanguageServerBundle.message("language.server.project.gone.edits", "Project server")),
                feedback.stream().map(Notification::getContent).toList());
    }

    public void testThePageOfALanguageServerOfTheProjectFollowsARenameOfItsFolder() throws Exception {
        var projectServer = create(UUID.randomUUID().toString(), "Project server");
        openSettings();
        var view = viewOf(projectServer);
        var link = UIUtil.uiTraverser(view.getComponent()).filter(ActionLink.class).first();
        assertNotNull(link);
        assertEquals(".lsp4ij/lsp/Project server", link.getText());

        // A pull which renames the folder
        Path renamed = folder(getProject(), "Renamed folder");
        Files.move(projectServer.getFolder(), renamed);
        loadThePull();
        assertEquals(renamed, projectServer.getFolder());
        // As the settings ask each page as they update their buttons
        configurable.isModified();

        assertEquals(".lsp4ij/lsp/Renamed folder", link.getText());
        link.doClick();
        var opened = FileEditorManager.getInstance(getProject()).getSelectedFiles();
        try {
            assertEquals("the link opens the template.json of the folder which it shows",
                    List.of(renamed.resolve(ServerTemplate.TEMPLATE_FILE_NAME)),
                    Arrays.stream(opened).map(VirtualFile::toNioPath).toList());
        } finally {
            FileEditorManagerEx.getInstanceEx(getProject()).closeAllFiles();
        }
    }

    public void testTheLinkOfAFolderWithoutTemplateJsonSaysSo() throws Exception {
        var projectServer = create(UUID.randomUUID().toString(), "Project server");
        openSettings();
        var link = UIUtil.uiTraverser(viewOf(projectServer).getComponent()).filter(ActionLink.class).first();
        assertNotNull(link);
        // Removed on disk, as by a pull which the IDE didn't load yet
        Files.delete(projectServer.getFolder().resolve(ServerTemplate.TEMPLATE_FILE_NAME));
        List<String> messages = new ArrayList<>();
        TestDialogManager.setTestDialog(message -> {
            messages.add(message);
            return Messages.OK;
        });

        link.doClick();

        assertEquals(List.of(LanguageServerBundle.message("language.server.project.stored.in.missing",
                ".lsp4ij/lsp/Project server", ServerTemplate.TEMPLATE_FILE_NAME)), messages);
        assertEquals(0, FileEditorManager.getInstance(getProject()).getOpenFiles().length);
    }

    public void testMoveToProjectWhoseCopyFailsKeepsTheLanguageServerOfTheIde() {
        String serverId = UUID.randomUUID().toString();
        var ideServer = addIdeServer(serverId, "IDE server");
        // As a pull did while the user confirmed: the project has a language server of the id now
        var projectServer = create(serverId, "Project server");
        var messages = answerEach(Messages.OK);

        assertNull(LanguageServerStoreActions.moveToProject(getProject(), ideServer));

        assertSame("the language server of the IDE stays", ideServer,
                LanguageServersRegistry.getInstance().getServerDefinition(serverId));
        assertSame(projectServer, ProjectLanguageServers.getInstance(getProject()).getServerDefinition(serverId));
        assertEquals(2, messages.size());
        assertEquals(FolderWriteFailure.asSentence(LanguageServerBundle.message(
                "language.server.action.copy.to.project.failed", "IDE server",
                LanguageServerBundle.message("language.server.project.create.taken", "Project server"))),
                messages.get(1));
        assertFalse("no other folder is written", Files.exists(folder(getProject(), "IDE server")));
    }

    public void testMoveToIdeWhoseReplaceIsCancelledKeepsBoth() {
        String serverId = UUID.randomUUID().toString();
        var replaced = addIdeServer(serverId, "Replaced server");
        var projectServer = create(serverId, "Project server");
        // The move is confirmed, the replace isn't
        var messages = answerEach(Messages.OK, Messages.CANCEL);

        assertNull(LanguageServerStoreActions.moveToIde(getProject(), projectServer));

        assertEquals(2, messages.size());
        assertSame(replaced, LanguageServersRegistry.getInstance().getServerDefinition(serverId));
        assertSame(projectServer, ProjectLanguageServers.getInstance(getProject()).getServerDefinition(serverId));
        assertTrue(Files.exists(projectServer.getFolder()));
    }

    public void testMoveToIdeOfAFolderWhichCantBeDeletedChangesNothingInTheIde() throws Exception {
        String serverId = UUID.randomUUID().toString();
        var replaced = addIdeServer(serverId, "Replaced server");
        var projectServer = create(serverId, "Project server");
        var settings = typeWithoutSaving(projectServer, "settings.json");
        try {
            var messages = answerEach(Messages.OK, Messages.OK, Messages.OK);

            assertNull(LanguageServerStoreActions.moveToIde(getProject(), projectServer));

            assertSame("the language server of the IDE stays as it was", replaced,
                    LanguageServersRegistry.getInstance().getServerDefinition(serverId));
            var ideSettings = UserDefinedLanguageServerStore.ide().getItemSettings(serverId);
            assertNotNull(ideSettings);
            assertEquals("and so do its settings", "Replaced server", ideSettings.getServerName());
            assertSame(projectServer, ProjectLanguageServers.getInstance(getProject()).getServerDefinition(serverId));
            assertTrue(Files.exists(projectServer.getFolder()));
            assertEquals(3, messages.size());
            String folder = ".lsp4ij/lsp/Project server";
            assertEquals(FolderWriteFailure.asSentence(LanguageServerBundle.message(
                    "language.server.action.move.to.ide.failed", "Project server", folder,
                    LanguageServerBundle.message("language.server.project.failure.unsaved", settings.getPresentableUrl()))),
                    messages.get(2));
        } finally {
            discardTyped(settings);
        }
    }

    public void testMoveToIdeOfAFolderWhichAPullChangedSinceItLoadedChangesNothingUntilThePullLoads()
            throws Exception {
        String serverId = UUID.randomUUID().toString();
        var projectServer = create(serverId, "Project server");
        Path template = projectServer.getFolder().resolve(ServerTemplate.TEMPLATE_FILE_NAME);
        var json = JsonParser.parseString(Files.readString(template)).getAsJsonObject();
        json.getAsJsonObject("programArgs").addProperty("default", "project-server --pulled");
        // A pull which the VFS saw, but which isn't loaded, as the Settings dialog, which is modal, holds its load
        // until it closes
        Files.writeString(template, json.toString());
        ProjectServerTestSupport.refreshItsFolder(getProject());
        assertEquals("project-server", projectServer.getCommandLine());
        var messages = answerEach(Messages.OK, Messages.OK);

        assertNull(LanguageServerStoreActions.moveToIde(getProject(), projectServer));

        assertNull("the IDE doesn't get the values from before the pull",
                LanguageServersRegistry.getInstance().getServerDefinition(serverId));
        assertSame(projectServer, ProjectLanguageServers.getInstance(getProject()).getServerDefinition(serverId));
        assertEquals("the folder keeps the pull", "project-server --pulled",
                JsonParser.parseString(Files.readString(template)).getAsJsonObject()
                        .getAsJsonObject("programArgs").get("default").getAsString());
        assertEquals(2, messages.size());
        assertEquals(FolderWriteFailure.asSentence(LanguageServerBundle.message(
                "language.server.action.move.to.ide.changed", "Project server", ".lsp4ij/lsp/Project server")),
                messages.get(1));

        // Once the pull loaded, as once the dialog closed, the move takes it
        ProjectServerTestSupport.loadTheChanges(getProject());
        assertEquals("project-server --pulled", projectServer.getCommandLine());
        answerEach(Messages.OK);
        var ideServer = LanguageServerStoreActions.moveToIde(getProject(), projectServer);
        assertNotNull(ideServer);
        try {
            assertEquals("project-server --pulled", ideServer.getCommandLine());
            assertFalse("the folder is removed", Files.exists(projectServer.getFolder()));
        } finally {
            LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), ideServer);
        }
    }

    public void testMoveToIdeOfALanguageServerWhoseRemovalAListenerCancelledAddsItToTheIde() {
        String serverId = UUID.randomUUID().toString();
        var projectServer = create(serverId, "Project server");
        var servers = ProjectLanguageServers.getInstance(getProject());
        var cancelling = new AtomicBoolean(true);
        var cancels = new LanguageServerDefinitionListener() {
            @Override
            public void handleAdded(@NotNull LanguageServerAddedEvent event) {
            }

            @Override
            public void handleRemoved(@NotNull LanguageServerRemovedEvent event) {
                if (cancelling.getAndSet(false)) {
                    throw new ProcessCanceledException();
                }
            }

            @Override
            public void handleChanged(@NotNull LanguageServerChangedEvent event) {
            }
        };
        servers.addLanguageServerDefinitionListener(cancels);
        Disposer.register(getTestRootDisposable(), () -> servers.removeLanguageServerDefinitionListener(cancels));
        answerEach(Messages.OK);

        try {
            assertThrows(ProcessCanceledException.class,
                    () -> LanguageServerStoreActions.moveToIde(getProject(), projectServer));

            assertFalse("the listener cancelled", cancelling.get());
            assertNull(servers.getServerDefinition(serverId));
            assertFalse("the folder is removed", Files.exists(projectServer.getFolder()));
            assertTrue("the IDE has it all the same", LanguageServersRegistry.getInstance()
                    .getServerDefinition(serverId) instanceof UserDefinedLanguageServerDefinition);
        } finally {
            removeTheIdeServerOf(serverId);
        }
    }

    public void testRemoveOfAFolderWhichCantBeDeletedKeepsTheLanguageServerAndSaysWhy() throws Exception {
        var projectServer = create(UUID.randomUUID().toString(), "Project server");
        var settings = typeWithoutSaving(projectServer, "settings.json");
        try {
            var messages = answerEach(Messages.OK, Messages.OK);

            assertFalse(LanguageServerStoreActions.removeFromProject(getProject(), projectServer));

            assertSame(projectServer,
                    ProjectLanguageServers.getInstance(getProject()).getServerDefinition(projectServer.getId()));
            assertTrue(Files.exists(projectServer.getFolder()));
            assertEquals(FolderWriteFailure.asSentence(LanguageServerBundle.message(
                    "language.server.action.remove.from.project.failed", "Project server", ".lsp4ij/lsp/Project server",
                    LanguageServerBundle.message("language.server.project.failure.unsaved", settings.getPresentableUrl()))),
                    messages.get(1));
        } finally {
            discardTyped(settings);
        }
    }

    public void testMoveToIdeOfTheIdOfALanguageServerOfAPluginSaysWhy() {
        String serverId = UUID.randomUUID().toString();
        var projectServer = create(serverId, "Project server");
        // Added since the project registered its language server, as by a plugin installed meanwhile
        var pluginServer = new MockLanguageServerDefinition(serverId, true);
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), pluginServer, List.of());
        try {
            var messages = answerEach(Messages.OK, Messages.OK);

            assertNull(LanguageServerStoreActions.moveToIde(getProject(), projectServer));

            assertEquals(FolderWriteFailure.asSentence(LanguageServerBundle.message(
                    "language.server.action.move.to.ide.plugin", "Project server", pluginServer.getDisplayName())),
                    messages.get(1));
            assertTrue("the folder stays", Files.exists(projectServer.getFolder()));
        } finally {
            LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), pluginServer);
        }
    }

    public void testExportAllExportsTheLanguageServersOfTheProjectTooWhoseImportGoesToTheIde() throws Exception {
        var projectServer = create(UUID.randomUUID().toString(), "Project server");
        var ideServer = addIdeServer(UUID.randomUUID().toString(), "IDE server");
        openSettings();
        var exportAll = (ExportServerAction) toolbarAction("language.server.action.export.all");
        assertTrue(update(exportAll).isEnabled());
        VirtualFile zip = myFixture.getTempDirFixture().createFile("export.zip");

        assertEquals("both groups of the list", 2, exportAll.exportToZip(zip));

        Map<String, String> files = new HashMap<>();
        try (var entries = new ZipInputStream(new ByteArrayInputStream(zip.contentsToByteArray()))) {
            for (var entry = entries.getNextEntry(); entry != null; entry = entries.getNextEntry()) {
                files.put(entry.getName(), new String(entries.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        assertTrue(files.keySet().toString(), files.containsKey("IDE server/template.json"));
        String exported = files.get("Project server/template.json");
        assertNotNull(files.keySet().toString(), exported);
        assertFalse("the export has no id: " + exported,
                JsonParser.parseString(exported).getAsJsonObject().has("id"));

        // Imported, the language server of the project goes to the IDE as another one, beside it
        var folder = myFixture.getTempDirFixture().createFile("imported/Project server/template.json", exported)
                .getParent();
        var dialog = configurable.createImportedServerDialog(folder);
        assertNotNull(dialog);
        UserDefinedLanguageServerDefinition imported = null;
        try {
            assertEquals("a name which the list hasn't", "Project server (2)",
                    dialog.getPreferredFocusedComponent() instanceof JTextField field ? field.getText() : null);
            dialog.performOKAction();
            imported = dialog.getCreatedDefinition();
            assertNotNull(imported);
            assertFalse("a language server of the IDE",
                    imported instanceof ProjectUserDefinedLanguageServerDefinition);
            assertFalse("of its own id", projectServer.getId().equals(imported.getId()));
            assertSame(imported, LanguageServersRegistry.getInstance().getServerDefinition(imported.getId()));
            assertSame("the language server of the project stays", projectServer,
                    ProjectLanguageServers.getInstance(getProject()).getServerDefinition(projectServer.getId()));
            assertSame(ideServer, LanguageServersRegistry.getInstance().getServerDefinition(ideServer.getId()));
        } finally {
            if (!dialog.isDisposed()) {
                dialog.close(DialogWrapper.CANCEL_EXIT_CODE);
            }
            if (imported != null) {
                LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), imported);
            }
        }
    }

    public void testTheActionsOfAModifiedPageDoNothing() {
        var projectServer = create(UUID.randomUUID().toString(), "Project server");
        openSettings();
        viewOf(projectServer).setCommandLine("project-server --edited");
        var messages = answerEach();

        perform(action("language.server.action.move.to.ide"));

        assertEquals("nothing is asked", List.of(), messages);
        assertSame(projectServer,
                ProjectLanguageServers.getInstance(getProject()).getServerDefinition(projectServer.getId()));
        assertNull(LanguageServersRegistry.getInstance().getServerDefinition(projectServer.getId()));
    }

    public void testTheActionsOfAModifiedPageSelectedWithItsGroupDoNothing() {
        var projectServer = create(UUID.randomUUID().toString(), "Project server");
        openSettings();
        viewOf(projectServer).setCommandLine("project-server --edited");
        // The group and the language server, as a click with Ctrl selects both
        configurable.getTree().setSelectionPaths(new TreePath[]{
                new TreePath(group(ServerGroupConfigurable.Group.PROJECT).getPath()),
                new TreePath(nodeOf(projectServer).getPath())});
        var messages = answerEach();

        var presentation = update(action("language.server.action.move.to.ide"));
        assertTrue("the action applies to the language server", presentation.isVisible());
        assertFalse("an edit of its page is applied first", presentation.isEnabled());
        perform(action("language.server.action.move.to.ide"));

        assertEquals("nothing is asked", List.of(), messages);
        assertSame(projectServer,
                ProjectLanguageServers.getInstance(getProject()).getServerDefinition(projectServer.getId()));
        assertNull(LanguageServersRegistry.getInstance().getServerDefinition(projectServer.getId()));
    }

    public void testALanguageServerOfTheIdeWhichTheProjectReplacesCantBeCopiedOrMovedToIt() {
        String serverId = UUID.randomUUID().toString();
        var shadowed = addIdeServer(serverId, "Shadowed server");
        create(serverId, "Project server");
        openSettings();

        select(shadowed);

        assertFalse(update(action("language.server.action.copy.to.project")).isVisible());
        assertFalse(update(action("language.server.action.move.to.project")).isVisible());
    }

    public void testTheBannerFollowsTheLoadWhichFoundTheProjectUntrustedRatherThanItsTrustNow() throws Exception {
        Files.createDirectories(folder(getProject(), "waiting server"));
        try (var ignored = ProjectServerTestSupport.distrustAndLoad(getProject())) {
            // Trusted by its path, as by the trusted locations, which name no project to the listeners: its
            // language servers still wait
            TrustedProjects.setProjectTrusted(Path.of(getProject().getBasePath()), true);
            assertTrue(TrustedProjects.isProjectTrusted(getProject()));
            var ideServer = addIdeServer(UUID.randomUUID().toString(), "IDE server");
            openSettings();

            assertTrue("the banner offers to load them", banner().isVisible());
            select(ideServer);
            assertFalse("a copy would take the id of one which waits",
                    update(action("language.server.action.copy.to.project")).isVisible());
            assertEquals(LanguageServerBundle.message("new.server.dialog.store.in.project.not.loaded"),
                    ServerStoreChoice.whyNotIn(getProject()));
        }
    }

    public void testTrustProjectOfTheBannerLoadsTheLanguageServersWhileTheSettingsShow() throws Exception {
        String serverId = UUID.randomUUID().toString();
        Path waiting = folder(getProject(), "waiting server");
        Files.createDirectories(waiting);
        Files.writeString(waiting.resolve(ServerTemplate.TEMPLATE_FILE_NAME), "{\"id\": \"" + serverId
                + "\", \"name\": \"Waiting server\", \"programArgs\": {\"default\": \"waiting-server\"}}");
        try (var ignored = ProjectServerTestSupport.distrustAndLoad(getProject())) {
            openSettings();
            var page = group(ServerGroupConfigurable.Group.PROJECT).getConfigurable().createOptionsPanel();
            assertTrue(hasLabelWith(page, "waiting server"));
            // Trusted in the trust dialog of the IDE, which the banner shows
            TrustedProjects.setProjectTrusted(Path.of(getProject().getBasePath()), true);
            // The Settings dialog, which is modal
            var modal = new Object();
            LaterInvocator.enterModal(modal);
            try {
                var trust = UIUtil.uiTraverser(banner()).filter(HyperlinkLabel.class).first();
                assertNotNull(trust);
                trust.doClick();

                var servers = ProjectLanguageServers.getInstance(getProject());
                PlatformTestUtil.waitWithEventsDispatching("the language server must load while the settings show",
                        () -> servers.getServerDefinition(serverId) != null
                                && MasterDetailsComponent.findNodeByObject(root(), servers.getServerDefinition(serverId)) != null,
                        30);
            } finally {
                LaterInvocator.leaveModal(modal);
            }
            var loaded = ProjectLanguageServers.getInstance(getProject()).getServerDefinition(serverId);
            projectServers.add(loaded);
            assertFalse("no language server waits", banner().isVisible());
            assertSame(group(ServerGroupConfigurable.Group.PROJECT), nodeOf(loaded).getParent());
            assertFalse("the page of the group no longer lists it as waiting", hasLabelWith(page, "waiting server"));
        }
    }

    public void testAnEditOfACommandWhichStaysOnThisMachineIsWrittenToTheFolder() throws Exception {
        var projectServer = create(UUID.randomUUID().toString(), "Project server");
        openSettings();
        var view = viewOf(projectServer);
        // A command which an installer set which the folder couldn't take, which the page takes
        projectServer.setCommandLine("installed-server");
        view.syncInstallerUpdates();
        assertEquals("installed-server", view.getCommandLine());

        view.setCommandLine("edited-server");
        configurable.apply();

        assertEquals("the edit is written to the folder", "edited-server", read(projectServer).command());
        assertEquals("edited-server", projectServer.getCommandLine());
    }

    public void testTheBannerOfAProjectWhoseFolderOfLanguageServersCantBeListedStillShows() throws Exception {
        Path lsp = folder(getProject(), "x").getParent();
        Files.createDirectories(lsp);
        // Neither on Windows, which has no such permissions
        if (!lsp.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            return;
        }
        try (var ignored = ProjectServerTestSupport.distrustAndLoad(getProject())) {
            var permissions = Files.getPosixFilePermissions(lsp);
            // Which can't be listed then
            Files.setPosixFilePermissions(lsp, Set.of());
            try {
                if (Files.isReadable(lsp)) {
                    // Nor by a runner which the permissions don't bind, as root
                    return;
                }
                openSettings();

                assertTrue("the banner offers to trust the project", banner().isVisible());
                assertEquals(LanguageServerBundle.message("language.servers.project.not.trusted.unlisted"),
                        banner().getText());
                var page = group(ServerGroupConfigurable.Group.PROJECT).getConfigurable().createOptionsPanel();
                assertTrue("the page of the group tells why it lists none",
                        hasLabelWith(page, LanguageServerBundle.message("language.servers.group.project.waiting.unlisted")));
            } finally {
                Files.setPosixFilePermissions(lsp, permissions);
            }
        }
    }

    // Helpers

    /**
     * Returns the page of the given language server, which the list shows.
     */
    public void testMoveToIdeOfAFolderWhichAPullDeletedWhileTheSettingsShowCompletesTheMove() {
        String serverId = UUID.randomUUID().toString();
        var projectServer = create(serverId, "Project server");
        var servers = ProjectLanguageServers.getInstance(getProject());
        // A pull which the VFS saw, but which isn't loaded, as the Settings dialog, which is modal, holds its load
        // until it closes
        FileUtil.delete(projectServer.getFolder().toFile());
        ProjectServerTestSupport.refreshItsFolder(getProject());
        assertSame(projectServer, servers.getServerDefinition(serverId));
        var messages = answerEach(Messages.OK);

        var ideServer = LanguageServerStoreActions.moveToIde(getProject(), projectServer);

        try {
            assertNotNull("nothing is left to delete: the move completes", ideServer);
            assertEquals("only the move is asked", 1, messages.size());
            assertSame(ideServer, LanguageServersRegistry.getInstance().getServerDefinition(serverId));
            assertEquals("project-server", ideServer.getCommandLine());
            assertNull(servers.getServerDefinition(serverId));
            ProjectServerTestSupport.loadTheChanges(getProject());
            assertNull("the load of the pull, once the dialog closed, changes nothing",
                    servers.getServerDefinition(serverId));
            assertSame(ideServer, LanguageServersRegistry.getInstance().getServerDefinition(serverId));
        } finally {
            if (ideServer != null) {
                LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), ideServer);
            }
        }
    }

    public void testMoveToIdeOfAFolderWhichAPullRenamedWhileTheSettingsShowSaysSoAndChangesNothingInTheIde()
            throws Exception {
        String serverId = UUID.randomUUID().toString();
        var replaced = addIdeServer(serverId, "Replaced server");
        var projectServer = create(serverId, "Project server");
        var servers = ProjectLanguageServers.getInstance(getProject());
        // A pull which renamed the folder, which the VFS saw, but which isn't loaded, as the Settings dialog, which is
        // modal, holds its load until it closes: the language server, whose id its template.json has, takes the
        // renamed folder then
        Path renamed = folder(getProject(), "Renamed folder");
        Files.move(projectServer.getFolder(), renamed);
        ProjectServerTestSupport.refreshItsFolder(getProject());
        var messages = answerEach(Messages.OK, Messages.OK, Messages.OK);

        assertNull(LanguageServerStoreActions.moveToIde(getProject(), projectServer));

        assertSame("the language server of the IDE stays as it was", replaced,
                LanguageServersRegistry.getInstance().getServerDefinition(serverId));
        assertSame(projectServer, servers.getServerDefinition(serverId));
        assertTrue("the renamed folder stays", Files.exists(renamed.resolve(ServerTemplate.TEMPLATE_FILE_NAME)));
        assertEquals(3, messages.size());
        assertEquals(FolderWriteFailure.asSentence(LanguageServerBundle.message(
                "language.server.action.move.to.ide.renamed", "Project server", ".lsp4ij/lsp/Project server",
                ".lsp4ij/lsp/Renamed folder")), messages.get(2));

        // Once the pull loaded, as once the dialog closed, the language server has the renamed folder
        ProjectServerTestSupport.loadTheChanges(getProject());
        assertSame(projectServer, servers.getServerDefinition(serverId));
        assertEquals(renamed, projectServer.getFolder());
    }

    public void testMoveToIdeWhoseAddFailsOnceAListenerCancelledTheRemovalThrowsTheFailureWithTheCancellation() {
        String serverId = UUID.randomUUID().toString();
        // A language server of the IDE which the move replaces, whose removal fails, as with a bug
        var failing = new AtomicBoolean();
        var replaced = new UserDefinedLanguageServerDefinition(serverId, null, "Replaced server", null, null,
                "ide-server", null, Map.of(), true, null, true, null, null, null, "{}", null, null) {
            @Override
            public void resetWorkspaceFolderStrategy() {
                super.resetWorkspaceFolderStrategy();
                if (failing.getAndSet(false)) {
                    throw new IllegalStateException("The removal failed");
                }
            }
        };
        var registry = LanguageServersRegistry.getInstance();
        registry.addServerDefinition(getProject(), replaced, mappings(PATTERN));
        try {
            var projectServer = create(serverId, "Project server");
            var cancelling = cancelOnceAListenerIsTold(false);
            answerEach(Messages.OK, Messages.OK);

            RuntimeException error = null;
            failing.set(true);
            try {
                LanguageServerStoreActions.moveToIde(getProject(), projectServer);
            } catch (RuntimeException e) {
                error = e;
            }

            assertFalse("the listener cancelled", cancelling.get());
            assertFalse("the add failed", failing.get());
            assertNotNull(error);
        assertFalse("the failure of the add goes first, which the cancellation would hide: " + error,
                error instanceof ProcessCanceledException);
            assertTrue("with the cancellation", Arrays.stream(error.getSuppressed())
                    .anyMatch(ProcessCanceledException.class::isInstance));
            assertFalse("the folder is removed", Files.exists(projectServer.getFolder()));
        } finally {
            failing.set(false);
            var left = registry.getServerDefinition(serverId);
            if (left != null) {
                registry.removeServerDefinition(getProject(), left);
            }
        }
    }

    public void testMoveToProjectWhoseRegistrationAListenerCancelledRemovesTheLanguageServerOfTheIde() {
        String serverId = UUID.randomUUID().toString();
        var ideServer = addIdeServer(serverId, "Moved server");
        var servers = ProjectLanguageServers.getInstance(getProject());
        var cancelling = cancelOnceAListenerIsTold(true);
        answerEach(Messages.OK);

        assertThrows(ProcessCanceledException.class,
                () -> LanguageServerStoreActions.moveToProject(getProject(), ideServer));

        assertFalse("the listener cancelled", cancelling.get());
        var projectServer = servers.getServerDefinition(serverId);
        assertNotNull("the copy stays registered, with its folder", projectServer);
        projectServers.add(projectServer);
        assertTrue(Files.exists(projectServer.getFolder().resolve(ServerTemplate.TEMPLATE_FILE_NAME)));
        assertNull("and the move goes on: the IDE no longer has it",
                LanguageServersRegistry.getInstance().getServerDefinition(serverId));
    }

    public void testMoveToProjectOfALanguageServerWhichAListenerUnregisteredAsItWasAddedKeepsTheOneOfTheIde() {
        String serverId = UUID.randomUUID().toString();
        var ideServer = addIdeServer(serverId, "Moved server");
        var servers = ProjectLanguageServers.getInstance(getProject());
        var unregistering = new AtomicBoolean(true);
        var unregisters = new LanguageServerDefinitionListener() {
            @Override
            public void handleAdded(@NotNull LanguageServerAddedEvent event) {
                if (unregistering.getAndSet(false)) {
                    event.serverDefinitions.forEach(definition ->
                            servers.unregister((ProjectUserDefinedLanguageServerDefinition) definition));
                }
            }

            @Override
            public void handleRemoved(@NotNull LanguageServerRemovedEvent event) {
            }

            @Override
            public void handleChanged(@NotNull LanguageServerChangedEvent event) {
            }
        };
        servers.addLanguageServerDefinitionListener(unregisters);
        Disposer.register(getTestRootDisposable(), () -> servers.removeLanguageServerDefinitionListener(unregisters));
        var messages = answerEach(Messages.OK);

        assertNull(LanguageServerStoreActions.moveToProject(getProject(), ideServer));

        assertFalse("the listener unregistered it", unregistering.get());
        assertSame("the language server of the IDE stays", ideServer,
                LanguageServersRegistry.getInstance().getServerDefinition(serverId));
        assertNull(servers.getServerDefinition(serverId));
        assertEquals(2, messages.size());
        assertEquals(FolderWriteFailure.asSentence(LanguageServerBundle.message(
                "language.server.action.copy.to.project.failed", "Moved server",
                LanguageServerBundle.message("language.server.project.create.not.registered"))), messages.get(1));
        assertFalse("its folder is deleted", Files.exists(folder(getProject(), "Moved server")));
    }

    public void testMoveToIdeOfALanguageServerWhoseDeletionAListenerCancelledAddsItToTheIde() {
        String serverId = UUID.randomUUID().toString();
        var projectServer = create(serverId, "Project server");
        var cancelling = cancelOnceTheVfsDeletes(projectServer.getFolder(), false);
        answerEach(Messages.OK);

        try {
            try {
                assertThrows(ProcessCanceledException.class,
                        () -> LanguageServerStoreActions.moveToIde(getProject(), projectServer));
            } finally {
                assertFalse("the listener cancelled", cancelling.get());
            }

            assertFalse("the folder is removed", Files.exists(projectServer.getFolder()));
            var ideServer = LanguageServersRegistry.getInstance().getServerDefinition(serverId);
            assertTrue("the IDE has it all the same", ideServer instanceof UserDefinedLanguageServerDefinition);
            assertFalse(ideServer instanceof ProjectUserDefinedLanguageServerDefinition);
            // The VFS hears of the deletion as it refreshes, whose load removes the language server of the project
            ProjectServerTestSupport.refreshItsFolder(getProject());
            ProjectServerTestSupport.loadTheChanges(getProject());
            assertNull(ProjectLanguageServers.getInstance(getProject()).getServerDefinition(serverId));
        } finally {
            removeTheIdeServerOf(serverId);
        }
    }

    public void testMoveToIdeWhoseDeletionAListenerCancelledBeforeItKeepsTheLanguageServerInTheProject() {
        String serverId = UUID.randomUUID().toString();
        var projectServer = create(serverId, "Project server");
        var cancelling = cancelOnceTheVfsDeletes(projectServer.getFolder(), true);
        answerEach(Messages.OK);

        try {
            assertThrows(ProcessCanceledException.class,
                    () -> LanguageServerStoreActions.moveToIde(getProject(), projectServer));

            assertFalse("the listener cancelled", cancelling.get());
            assertTrue("the folder stays", Files.exists(projectServer.getFolder().resolve(
                    ServerTemplate.TEMPLATE_FILE_NAME)));
            assertSame(projectServer,
                    ProjectLanguageServers.getInstance(getProject()).getServerDefinition(serverId));
            assertNull("the IDE doesn't get it", LanguageServersRegistry.getInstance().getServerDefinition(serverId));
        } finally {
            removeTheIdeServerOf(serverId);
        }
    }

    public void testRemoveOfALanguageServerWhosePageWasEditedDoesntTellThatTheEditsAreLost() {
        var projectServer = create(UUID.randomUUID().toString(), "Project server");
        openSettings();
        List<Notification> feedback = new ArrayList<>();
        configurable.setFeedbackObserver((anchor, notification) -> feedback.add(notification));
        viewOf(projectServer).setCommandLine("project-server --edited");
        select(projectServer);

        perform(toolbarAction("action.lsp.console.explorer.delete.server.text"));

        assertNull(ProjectLanguageServers.getInstance(getProject()).getServerDefinition(projectServer.getId()));
        assertNull(MasterDetailsComponent.findNodeByObject(root(), projectServer));
        assertEquals("the user removed its edits with it", List.of(),
                feedback.stream().map(Notification::getContent).toList());
    }

    public void testCopyToProjectKeepsTheEnvironmentOfTheLanguageServerOnThisMachineWithoutAsking() throws Exception {
        String serverId = UUID.randomUUID().toString();
        var ideServer = addIdeServer(serverId, "IDE server");
        ideServer.setUserEnvironmentVariables(Map.of("TOKEN", "secret"));
        ideServer.setIncludeSystemEnvironmentVariables(false);
        var messages = answerEach();

        var projectServer = LanguageServerStoreActions.copyToProject(getProject(), ideServer);

        assertNotNull(projectServer);
        assertEquals("the copy loses nothing, which nobody is asked about", List.of(), messages);
        assertEquals(Map.of("TOKEN", "secret"), projectServer.getUserEnvironmentVariables());
        assertFalse(projectServer.isIncludeSystemEnvironmentVariables());
        assertNoEnvironmentIn(projectServer);
    }

    public void testMoveToProjectKeepsTheEnvironmentOfTheLanguageServerOnThisMachine() throws Exception {
        String serverId = UUID.randomUUID().toString();
        var ideServer = addIdeServer(serverId, "IDE server");
        ideServer.setUserEnvironmentVariables(Map.of("TOKEN", "secret"));
        var messages = answerEach(Messages.OK);

        var projectServer = LanguageServerStoreActions.moveToProject(getProject(), ideServer);

        assertNotNull(projectServer);
        assertEquals(List.of(LanguageServerBundle.message("language.server.action.move.to.project.confirm",
                "IDE server")), messages);
        assertNull("the language server of the IDE is removed",
                LanguageServersRegistry.getInstance().getServerDefinition(serverId));
        assertEquals(Map.of("TOKEN", "secret"), projectServer.getUserEnvironmentVariables());
        assertTrue(projectServer.isIncludeSystemEnvironmentVariables());
        assertNoEnvironmentIn(projectServer);
    }

    /**
     * Asserts that no file of the folder of the given language server has its environment, which belongs to this
     * machine (#2815).
     */
    private static void assertNoEnvironmentIn(@NotNull ProjectUserDefinedLanguageServerDefinition projectServer)
            throws IOException {
        try (var files = Files.walk(projectServer.getFolder())) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                String content = Files.readString(file);
                assertFalse(file + " has the environment of this machine", content.contains("TOKEN")
                        || content.contains("secret") || content.contains("includeSystemEnvironmentVariables"));
            }
        }
    }

    private @NotNull LanguageServerConfigurable pageOf(@NotNull LanguageServerDefinition definition) {
        configurable.selectNodeAndInitializeDetails(definition);
        return (LanguageServerConfigurable) nodeOf(definition).getConfigurable();
    }

    private @NotNull LanguageServerView viewOf(@NotNull LanguageServerDefinition definition) {
        var view = pageOf(definition).getView();
        assertNotNull(view);
        return view;
    }

    /**
     * Changes the template.json of the given language server on disk, as a pull does, and loads the change.
     */
    private void pull(@NotNull ProjectUserDefinedLanguageServerDefinition projectServer,
                      @NotNull Consumer<JsonObject> change) throws Exception {
        Path template = projectServer.getFolder().resolve(ServerTemplate.TEMPLATE_FILE_NAME);
        var json = JsonParser.parseString(Files.readString(template)).getAsJsonObject();
        change.accept(json);
        Files.writeString(template, json.toString());
        loadThePull();
    }

    /**
     * Removes the language server of the IDE of the given id, as a move to the IDE adds it, if there is one, also once
     * an assertion failed: the fixture doesn't know of it, and it would stay for the next tests, as the Export All
     * test, which counts the language servers.
     */
    private void removeTheIdeServerOf(@NotNull String serverId) {
        var registry = LanguageServersRegistry.getInstance();
        var ideServer = registry.getServerDefinition(serverId);
        if (ideServer != null) {
            registry.removeServerDefinition(getProject(), ideServer);
        }
    }

    /**
     * Returns the entry of {@code fileTypeMappings} of a template.json which maps the file type of the given name.
     */
    private static @NotNull JsonObject fileTypeMapping(@NotNull String fileTypeName) {
        var fileType = new JsonObject();
        fileType.addProperty("name", fileTypeName);
        var mapping = new JsonObject();
        mapping.add("fileType", fileType);
        return mapping;
    }

    /**
     * Loads the changes which a test made in .lsp4ij on disk, as a pull, and runs the updates of the pages after it,
     * also those of a change which no event tells, as of the URL, which the Settings take as they ask the list whether
     * it is modified, as they do each time they update their buttons.
     */
    private void loadThePull() {
        ProjectServerTestSupport.refreshItsFolder(getProject());
        ProjectServerTestSupport.loadTheChanges(getProject());
        ProjectServerTestSupport.dispatchTheEventsQueuedSoFar();
        configurable.isModified();
    }

    /**
     * Types in the given file of the folder of the given language server, in its document, without saving it.
     */
    private @NotNull VirtualFile typeWithoutSaving(@NotNull ProjectUserDefinedLanguageServerDefinition projectServer,
                                                   @NotNull String fileName) throws Exception {
        Path path = projectServer.getFolder().resolve(fileName);
        if (!Files.exists(path)) {
            Files.writeString(path, "{}");
        }
        var file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path);
        assertNotNull(file);
        var document = FileDocumentManager.getInstance().getDocument(file);
        assertNotNull(document);
        WriteCommandAction.runWriteCommandAction(getProject(), () -> document.setText("{\"typed\": 1}"));
        assertTrue(FileDocumentManager.getInstance().isDocumentUnsaved(document));
        return file;
    }

    /**
     * Drops what the test typed in the document of the given file, which it didn't save.
     */
    private static void discardTyped(@NotNull VirtualFile file) {
        var document = FileDocumentManager.getInstance().getCachedDocument(file);
        if (document != null && file.isValid()) {
            FileDocumentManager.getInstance().reloadFromDisk(document);
        }
    }

    /**
     * Answers the dialogs which show with the given answers, in their order, OK once they are used, and returns the
     * messages of the dialogs which showed.
     */
    private static @NotNull List<String> answerEach(int... answers) {
        List<String> messages = new ArrayList<>();
        TestDialogManager.setTestDialog(message -> {
            messages.add(message);
            return messages.size() <= answers.length ? answers[messages.size() - 1] : Messages.OK;
        });
        return messages;
    }

    private static boolean hasLabelWith(@NotNull JComponent component, @NotNull String text) {
        return UIUtil.uiTraverser(component).filter(JLabel.class)
                .filter(label -> label.getText() != null && label.getText().contains(text))
                .isNotEmpty();
    }

    private void openSettings() {
        openSettings(new LanguageServerListConfigurable(getProject()));
    }

    /**
     * Returns why the given check, or apply, refused a name, which it must.
     */
    private static @NotNull ConfigurationException refusalOf(@NotNull ThrowableRunnable<ConfigurationException> check) {
        try {
            check.run();
        } catch (ConfigurationException e) {
            return e;
        }
        throw new AssertionError("the name wasn't refused");
    }

    private void openSettings(@NotNull LanguageServerListConfigurable list) {
        configurable = list;
        configurable.createComponent();
        configurable.reset();
        popupActions = configurable.createActions(true);
    }

    private @NotNull ProjectUserDefinedLanguageServerDefinition create(@NotNull String serverId, @NotNull String name) {
        var result = ProjectLanguageServers.getInstance(getProject())
                .create(model(serverId, PATTERN).toBuilder().name(name).build(), Map.of());
        assertNull(result.failure());
        var projectServer = result.definition();
        assertNotNull(projectServer);
        projectServers.add(projectServer);
        ProjectServerTestSupport.assertRevisionOnDisk(projectServer.getRevision(), projectServer.getFolder(),
                FolderRevision.Format.LANGUAGE_SERVER);
        return projectServer;
    }

    private static @NotNull ProjectLanguageServerModel read(
            @NotNull ProjectUserDefinedLanguageServerDefinition projectServer) throws Exception {
        ProjectServerTestSupport.assertRevisionOnDisk(projectServer.getRevision(), projectServer.getFolder(),
                FolderRevision.Format.LANGUAGE_SERVER);
        var folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectServer.getFolder());
        assertNotNull(folder);
        return new LanguageServerFolderReader().read(folder);
    }

    private @NotNull MasterDetailsComponent.MyNode root() {
        return (MasterDetailsComponent.MyNode) configurable.getTree().getModel().getRoot();
    }

    private boolean hasGroups() {
        for (int i = 0; i < root().getChildCount(); i++) {
            if (ServerGroupConfigurable.isGroup(root().getChildAt(i))) {
                return true;
            }
        }
        return false;
    }

    private @NotNull MasterDetailsComponent.MyNode group(@NotNull ServerGroupConfigurable.Group group) {
        for (int i = 0; i < root().getChildCount(); i++) {
            TreeNode child = root().getChildAt(i);
            if (ServerGroupConfigurable.isGroup(child, group)) {
                return (MasterDetailsComponent.MyNode) child;
            }
        }
        throw new AssertionError("No group " + group);
    }

    private @NotNull MasterDetailsComponent.MyNode nodeOf(@NotNull LanguageServerDefinition definition) {
        var node = MasterDetailsComponent.findNodeByObject(root(), definition);
        assertNotNull("Expected a node for " + definition.getDisplayName(), node);
        return node;
    }

    private void select(@NotNull LanguageServerDefinition definition) {
        configurable.getTree().setSelectionPath(new TreePath(nodeOf(definition).getPath()));
    }

    private @Nullable LanguageServerDefinition selectedDefinition() {
        var path = configurable.getTree().getSelectionPath();
        return path != null && path.getLastPathComponent() instanceof MasterDetailsComponent.MyNode node
                && node.getConfigurable() instanceof LanguageServerConfigurable page
                ? page.getEditableObject()
                : null;
    }

    /**
     * Returns the hint of the given page which tells which values stay on this machine, if it shows.
     */
    private static @Nullable String visibleHint(@NotNull LanguageServerView view) {
        Set<String> hints = new HashSet<>();
        for (int values = 1; values < 8; values++) {
            hints.add(StoredInRow.localValuesText((values & 1) != 0, (values & 2) != 0, (values & 4) != 0));
        }
        return UIUtil.uiTraverser(view.getComponent()).filter(JLabel.class)
                .filter(label -> label.isVisible() && label.getText() != null && hints.contains(label.getText()))
                .map(JLabel::getText)
                .first();
    }

    private @NotNull EditorNotificationPanel banner() {
        return configurable.getUntrustedBanner();
    }

    private @NotNull AnAction action(@NotNull String key) {
        return actionIn(popupActions, key);
    }

    private @NotNull AnAction toolbarAction(@NotNull String key) {
        return actionIn(configurable.createActions(false), key);
    }

    private static @NotNull AnAction actionIn(@NotNull List<AnAction> actions, @NotNull String key) {
        String text = LanguageServerBundle.message(key);
        return new ArrayList<>(actions).stream()
                .filter(action -> !(action instanceof Separator))
                .filter(action -> text.equals(action.getTemplatePresentation().getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No action " + text));
    }

    private static @NotNull Presentation update(@NotNull AnAction action) {
        var event = TestActionEvent.createTestEvent(action, DataContext.EMPTY_CONTEXT);
        action.update(event);
        return event.getPresentation();
    }

    private static void perform(@NotNull AnAction action) {
        action.actionPerformed(TestActionEvent.createTestEvent(action, DataContext.EMPTY_CONTEXT));
    }

    /**
     * Has a listener of the language servers of the project cancel what it does the next time that it hears of an
     * added language server, if added, or else of a removed one, and returns whether it is still to cancel.
     */
    private @NotNull AtomicBoolean cancelOnceAListenerIsTold(boolean added) {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var cancelling = new AtomicBoolean(true);
        var cancels = new LanguageServerDefinitionListener() {
            @Override
            public void handleAdded(@NotNull LanguageServerAddedEvent event) {
                if (added && cancelling.getAndSet(false)) {
                    throw new ProcessCanceledException();
                }
            }

            @Override
            public void handleRemoved(@NotNull LanguageServerRemovedEvent event) {
                if (!added && cancelling.getAndSet(false)) {
                    throw new ProcessCanceledException();
                }
            }

            @Override
            public void handleChanged(@NotNull LanguageServerChangedEvent event) {
            }
        };
        servers.addLanguageServerDefinitionListener(cancels);
        Disposer.register(getTestRootDisposable(), () -> servers.removeLanguageServerDefinitionListener(cancels));
        return cancelling;
    }

    /**
     * Has a handler of the operations of the local file system, as one of a VCS, cancel what it does as the given
     * folder is deleted, before the deletion, if before, or else once the folder is deleted, before the VFS hears of
     * it, and returns whether it is still to cancel.
     */
    private @NotNull AtomicBoolean cancelOnceTheVfsDeletes(@NotNull Path folder, boolean before) {
        var cancelling = new AtomicBoolean(true);
        var deleting = new AtomicBoolean();
        var deleted = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folder);
        assertNotNull(deleted);
        var handler = new LocalFileOperationsHandler() {
            @Override
            public boolean delete(@NotNull VirtualFile file) {
                if (deleted.equals(file)) {
                    if (before && cancelling.getAndSet(false)) {
                        throw new ProcessCanceledException();
                    }
                    deleting.set(true);
                }
                return false;
            }

            @Override
            public boolean move(@NotNull VirtualFile file, @NotNull VirtualFile toDir) {
                return false;
            }

            @Override
            public @Nullable File copy(@NotNull VirtualFile file,
                                       @NotNull VirtualFile toDir,
                                       @NotNull String copyName) {
                return null;
            }

            @Override
            public boolean rename(@NotNull VirtualFile file, @NotNull String newName) {
                return false;
            }

            @Override
            public boolean createFile(@NotNull VirtualFile dir, @NotNull String name) {
                return false;
            }

            @Override
            public boolean createDirectory(@NotNull VirtualFile dir, @NotNull String name) {
                return false;
            }

            @Override
            public void afterDone(
                    @NotNull ThrowableConsumer<? super LocalFileOperationsHandler, ? extends IOException> invoker) {
                if (deleting.getAndSet(false) && !before && cancelling.getAndSet(false)) {
                    throw new ProcessCanceledException();
                }
            }
        };
        LocalFileSystem.getInstance().registerAuxiliaryFileOperationsHandler(handler);
        Disposer.register(getTestRootDisposable(),
                () -> LocalFileSystem.getInstance().unregisterAuxiliaryFileOperationsHandler(handler));
        return cancelling;
    }
}
