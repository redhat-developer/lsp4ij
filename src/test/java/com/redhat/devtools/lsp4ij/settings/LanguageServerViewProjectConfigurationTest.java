/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.settings;

import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.ServerMessageHandler;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.actions.DisableLanguageServerErrorAction;
import com.redhat.devtools.lsp4ij.settings.actions.ReportErrorInLogAction;
import com.redhat.devtools.lsp4ij.settings.jsonSchema.LSPServerConfigurationJsonSchemaManager;
import com.redhat.devtools.lsp4ij.settings.ui.SchemaBackedJsonTextField;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JRadioButton;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The Configuration tab of the settings page and of the LSP console edits the configuration of a language server for
 * this project beside its configuration for all projects (#2305): "This project" shows its editor, Apply saves it in
 * the shared settings of the project, an empty one is none, and the default project, which "Settings for New
 * Projects" edit, has none.
 */
public class LanguageServerViewProjectConfigurationTest extends BasePlatformTestCase {

    private static final String GLOBAL_CONFIGURATION = "{\"server\": {\"mode\": \"debug\"}}";
    private static final String PROJECT_CONFIGURATION = "{\"server\": {\"mode\": \"release\"}}";
    private static final String OTHER_PROJECT_CONFIGURATION = "{\n  \"server\": {\"paths\": [\"c\"]}\n}";
    private static final String PROJECT_CONFIGURATION_WITH_MACROS =
            "{\n  \"server\": {\"root\": \"$PROJECT_DIR$/lib\", \"cache\": \"$USER_HOME$/cache\"}\n}";
    private static final String SCHEMA = "{\"type\": \"object\", \"properties\": {\"server\": {\"type\": \"object\"}}}";

    private UserDefinedLanguageServerDefinition definition;
    private LanguageServerView view;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        definition = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(),
                null,
                "Test server",
                null,
                null,
                "test-server",
                null,
                Map.of(),
                false,
                GLOBAL_CONFIGURATION,
                true,
                null,
                null,
                null,
                null,
                null,
                null);
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), definition, List.of());
        view = new LanguageServerView(definition, null, false, getProject());
        view.reset();
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            if (view != null) {
                Disposer.dispose(view);
            }
            // The light project outlives the test
            var state = ProjectLanguageServerSettings.getInstance(getProject()).getState();
            if (state != null) {
                state.myState.remove(definition.getId());
            }
            LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), definition);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheProjectConfigurationRoundTripsThroughResetAndApply() throws ConfigurationException {
        setStoredProjectConfiguration(getProject(), PROJECT_CONFIGURATION);
        view.reset();
        assertEquals(PROJECT_CONFIGURATION, view.getProjectConfigurationContent());
        assertEquals(GLOBAL_CONFIGURATION, view.getConfigurationContent());
        assertFalse(view.isModified());

        view.setProjectConfigurationContent(OTHER_PROJECT_CONFIGURATION);
        assertTrue(view.isModified());
        view.apply();

        assertEquals(OTHER_PROJECT_CONFIGURATION, storedProjectConfiguration(getProject()));
        assertEquals("the configuration of all projects stays as it is", GLOBAL_CONFIGURATION,
                GlobalLanguageServerSettings.getInstance().getLanguageServerSettings(definition.getId())
                        .getConfigurationContent());
        assertFalse(view.isModified());
        view.setProjectConfigurationContent(PROJECT_CONFIGURATION);
        view.reset();
        assertEquals(OTHER_PROJECT_CONFIGURATION, view.getProjectConfigurationContent());
    }

    public void testIsModifiedSeesAChangeOfTheProjectConfiguration() {
        assertNull(view.getProjectConfigurationContent());
        assertFalse(view.isModified());

        view.setProjectConfigurationContent(PROJECT_CONFIGURATION);
        assertTrue(view.isModified());
        view.setProjectConfigurationContent(" \n ");
        assertFalse("an empty configuration of the project is none", view.isModified());

        setStoredProjectConfiguration(getProject(), PROJECT_CONFIGURATION);
        view.reset();
        assertFalse(view.isModified());
        view.setProjectConfigurationContent(PROJECT_CONFIGURATION.replace("release", "test"));
        assertTrue(view.isModified());
        view.setProjectConfigurationContent("");
        assertTrue("clearing the configuration of the project is a change", view.isModified());
    }

    public void testAnEmptyProjectConfigurationSavesNothing() throws ConfigurationException {
        view.setProjectConfigurationContent("  ");
        view.apply();
        assertNull(storedProjectConfiguration(getProject()));

        setStoredProjectConfiguration(getProject(), PROJECT_CONFIGURATION);
        view.reset();
        view.setProjectConfigurationContent("\n");
        view.apply();
        assertNull(storedProjectConfiguration(getProject()));
        assertNull(view.getProjectConfigurationContent());
        assertFalse(view.isModified());
    }

    public void testInvalidProjectConfigurationIsNotSaved() {
        setStoredProjectConfiguration(getProject(), PROJECT_CONFIGURATION);
        view.reset();
        view.setProjectConfigurationContent("{\"server\": ");

        String error = applyError();
        String prefix = LanguageServerBundle.message("language.server.validation.json.invalid",
                LanguageServerBundle.message("language.server.validation.json.projectConfiguration"), "");
        assertTrue(error, error.startsWith(prefix));
        assertEquals(PROJECT_CONFIGURATION, storedProjectConfiguration(getProject()));
    }

    public void testThisProjectShowsTheEditorOfTheProjectConfiguration() {
        view.setConfigurationContent(GLOBAL_CONFIGURATION);
        view.setProjectConfigurationContent(PROJECT_CONFIGURATION);
        JComponent page = view.getComponent();
        List<SchemaBackedJsonTextField> editors = UIUtil.findComponentsOfType(page, SchemaBackedJsonTextField.class);
        assertEquals(2, editors.size());
        SchemaBackedJsonTextField allProjectsEditor = editorWithText(editors, GLOBAL_CONFIGURATION);
        SchemaBackedJsonTextField projectEditor = editorWithText(editors, PROJECT_CONFIGURATION);
        JRadioButton allProjects = radioButton(page, "language.server.configuration.scope.all.projects");
        JRadioButton thisProject = radioButton(page, "language.server.configuration.scope.this.project");
        String overridden = LanguageServerBundle.message("language.server.configuration.scope.all.projects.overridden");
        // With "All projects", the hint tells that this project has its own configuration
        JLabel hint = labelWithText(page, overridden);

        assertTrue(allProjects.isSelected());
        assertTrue(allProjectsEditor.isVisible());
        assertFalse(projectEditor.isVisible());

        thisProject.setSelected(true);
        assertTrue(projectEditor.isVisible());
        assertFalse(allProjectsEditor.isVisible());
        assertTrue(hint.isVisible());
        assertEquals(LanguageServerBundle.message("language.server.configuration.scope.this.project.hint"), hint.getText());

        allProjects.setSelected(true);
        assertTrue(allProjectsEditor.isVisible());
        assertFalse(projectEditor.isVisible());
        assertEquals(overridden, hint.getText());
    }

    public void testTheJsonSchemaAppliesToBothEditors() throws IOException {
        view.setConfigurationSchemaContent(SCHEMA);

        List<SchemaBackedJsonTextField> editors = UIUtil.findComponentsOfType(view.getComponent(),
                SchemaBackedJsonTextField.class);
        assertEquals(2, editors.size());
        var providers = LSPServerConfigurationJsonSchemaManager.getInstance(getProject()).getProviders();
        Set<Integer> indexes = new HashSet<>();
        for (SchemaBackedJsonTextField editor : editors) {
            int index = schemaIndexOf(editor);
            indexes.add(index);
            assertEquals(SCHEMA, VfsUtilCore.loadText(providers.get(index).getSchemaFile()));
        }
        assertEquals("each editor has a provider of its own", 2, indexes.size());
    }

    /**
     * Returns the index of the JSON Schema provider whose file the given editor has.
     */
    private static int schemaIndexOf(@NotNull SchemaBackedJsonTextField editor) {
        var file = LSPIJUtils.getFile(editor.getDocument());
        assertNotNull(file);
        Matcher matcher = Pattern.compile("lsp\\.server\\.(\\d+)\\.json").matcher(file.getName());
        assertTrue("The editor has the file of a JSON Schema provider: " + file.getName(), matcher.matches());
        return Integer.parseInt(matcher.group(1));
    }

    public void testTheDefaultProjectHasNoProjectConfiguration() throws ConfigurationException {
        Project defaultProject = ProjectManager.getInstance().getDefaultProject();
        LanguageServerView defaultView = null;
        try {
            // Not edited by its page, as a hand edit of its settings can leave it
            setStoredProjectConfiguration(defaultProject, PROJECT_CONFIGURATION);
            defaultView = new LanguageServerView(definition, null, false, defaultProject);
            defaultView.reset();
            JComponent page = defaultView.getComponent();
            assertEmpty(UIUtil.findComponentsOfType(page, JRadioButton.class).stream()
                    .filter(radioButton -> LanguageServerBundle.message("language.server.configuration.scope.this.project")
                            .equals(radioButton.getText()))
                    .toList());
            assertEquals(1, UIUtil.findComponentsOfType(page, SchemaBackedJsonTextField.class).size());
            assertNull(defaultView.getProjectConfigurationContent());
            assertFalse(defaultView.isModified());

            defaultView.setServerTrace(ServerTrace.verbose);
            defaultView.apply();
            assertEquals("Apply keeps what the page doesn't show", PROJECT_CONFIGURATION,
                    storedProjectConfiguration(defaultProject));
        } finally {
            if (defaultView != null) {
                Disposer.dispose(defaultView);
            }
            var state = ProjectLanguageServerSettings.getInstance(defaultProject).getState();
            if (state != null) {
                state.myState.remove(definition.getId());
            }
        }
    }

    public void testTheErrorReportingActionsKeepEveryOtherSetting() {
        var stored = new LanguageServerSettings.LanguageServerDefinitionSettings();
        stored.setConfigurationContent(PROJECT_CONFIGURATION);
        stored.setDebugPort("5005");
        stored.setDebugSuspend(true);
        stored.setServerTrace(ServerTrace.verbose);
        stored.setErrorReportingKind(ErrorReportingKind.as_notification);
        stored.setWorkspaceFolderStrategyConfiguration("{\"rootType\": \"SOURCE_ROOTS\"}");
        ProjectLanguageServerSettings.getInstance(getProject()).updateSettings(definition.getId(), stored.copy(), false);
        var event = TestActionEvent.createTestEvent(SimpleDataContext.getProjectContext(getProject()));

        // What finds the user-defined language server in another IDE, which the settings store with its own (#2587)
        stored.setServerName(definition.getDisplayName());
        new DisableLanguageServerErrorAction(notification(), definition, getProject()).actionPerformed(event);
        stored.setErrorReportingKind(ErrorReportingKind.none);
        ProjectLanguageServerSettingsTest.assertSameFields(stored, storedProjectSettings(getProject()));

        new ReportErrorInLogAction(notification(), definition, getProject()).actionPerformed(event);
        stored.setErrorReportingKind(ErrorReportingKind.in_log);
        ProjectLanguageServerSettingsTest.assertSameFields(stored, storedProjectSettings(getProject()));
    }

    public void testApplyRefusesAProjectConfigurationWhichIsNotAJsonObject() {
        setStoredProjectConfiguration(getProject(), PROJECT_CONFIGURATION);
        view.reset();
        String expected = LanguageServerBundle.message("language.server.validation.json.projectConfiguration.object");
        for (String value : List.of("null", "[{\"server\": {}}]", "1", "\"text\"", "foo", "// off\nnull")) {
            view.setProjectConfigurationContent(value);
            assertEquals(value, expected, applyError());
            assertEquals(PROJECT_CONFIGURATION, storedProjectConfiguration(getProject()));
        }
    }

    public void testAProjectConfigurationWithCommentsOnlyIsSavedAndIsNone() throws ConfigurationException {
        for (String comments : List.of("// {\"server\": {\"mode\": \"release\"}}", "/* off */", "# off")) {
            view.setProjectConfigurationContent(comments);
            view.apply();
            assertEquals("kept as typed", comments, storedProjectConfiguration(getProject()));
            assertNull("no configuration", ProjectLanguageServerSettings.getInstance(getProject())
                    .getLanguageServerConfiguration(definition.getId(), getProject(), true));
            assertFalse(view.isModified());
        }
    }

    public void testAllProjectsTellsWhenThisProjectHasItsOwnConfiguration() {
        setStoredProjectConfiguration(getProject(), PROJECT_CONFIGURATION);
        view.reset();
        JComponent page = view.getComponent();
        String overridden = LanguageServerBundle.message("language.server.configuration.scope.all.projects.overridden");
        assertTrue(radioButton(page, "language.server.configuration.scope.all.projects").isSelected());

        JLabel hint = labelWithText(page, overridden);
        assertTrue(hint.isVisible());
        view.setProjectConfigurationContent("// none");
        assertFalse("comments only are no configuration", hint.isVisible());
        view.setProjectConfigurationContent("");
        assertFalse(hint.isVisible());
        view.setProjectConfigurationContent(PROJECT_CONFIGURATION);
        assertTrue(hint.isVisible());
        assertEquals(overridden, hint.getText());

        radioButton(page, "language.server.configuration.scope.this.project").setSelected(true);
        assertTrue(hint.isVisible());
        assertEquals(LanguageServerBundle.message("language.server.configuration.scope.this.project.hint"), hint.getText());
    }

    public void testTheJsonSchemaSlotsAreReleasedWhenTheViewIsDisposed() {
        view.setConfigurationSchemaContent(SCHEMA);
        var providers = LSPServerConfigurationJsonSchemaManager.getInstance(getProject()).getProviders();
        List<Integer> indexes = UIUtil.findComponentsOfType(view.getComponent(), SchemaBackedJsonTextField.class).stream()
                .map(LanguageServerViewProjectConfigurationTest::schemaIndexOf)
                .toList();
        assertSize(2, indexes);
        indexes.forEach(index -> assertFalse(providers.get(index).isUnused()));

        Disposer.dispose(view);
        view = null;

        indexes.forEach(index -> assertTrue("slot " + index + " is released", providers.get(index).isUnused()));
    }

    public void testApplySavesTheProjectConfigurationWithItsMacrosInTheSharedSettingsOfTheProject() throws Exception {
        Path projectDir = FileUtil.createTempDirectory("projectConfiguration", null, true).toPath();
        Disposable projectLifetime = Disposer.newDisposable();
        try {
            Project project = PlatformTestUtil.loadAndOpenProject(projectDir, projectLifetime);
            var projectView = new LanguageServerView(definition, null, false, project);
            try {
                projectView.reset();
                projectView.setProjectConfigurationContent(PROJECT_CONFIGURATION_WITH_MACROS);
                projectView.apply();
            } finally {
                Disposer.dispose(projectView);
            }
            PlatformTestUtil.saveProject(project, true);
        } finally {
            Disposer.dispose(projectLifetime);
        }
        assertSharedSettingsHaveTheMacros(projectDir);

        Disposable reopenedLifetime = Disposer.newDisposable();
        try {
            Project reopened = PlatformTestUtil.loadAndOpenProject(projectDir, reopenedLifetime);
            // With its macros, which the storage of the project expands when it loads it, as written
            assertEquals(PROJECT_CONFIGURATION_WITH_MACROS, storedProjectConfiguration(reopened));
            var reopenedView = new LanguageServerView(definition, null, false, reopened);
            try {
                reopenedView.reset();
                assertEquals(PROJECT_CONFIGURATION_WITH_MACROS, reopenedView.getProjectConfigurationContent());
                assertFalse(reopenedView.isModified());
            } finally {
                Disposer.dispose(reopenedView);
            }
            // Another change of the same file, which saves the configuration again
            var anotherServer = new LanguageServerSettings.LanguageServerDefinitionSettings();
            anotherServer.setServerTrace(ServerTrace.verbose);
            ProjectLanguageServerSettings.getInstance(reopened).updateSettings("another-server", anotherServer, false);
            PlatformTestUtil.saveProject(reopened, false);
        } finally {
            Disposer.dispose(reopenedLifetime);
        }
        // Saved again with the macros, not with the paths of this computer
        String shared = assertSharedSettingsHaveTheMacros(projectDir);
        assertTrue(shared, shared.contains("another-server"));
    }

    /**
     * Returns the shared settings file of the project, which a team that commits {@code .idea} shares, once it is
     * checked that it has the configuration of the project with its macros, not the paths of this computer.
     */
    private @NotNull String assertSharedSettingsHaveTheMacros(@NotNull Path projectDir) throws IOException {
        Path sharedFile = projectDir.resolve(".idea/LanguageServersSettings.xml");
        assertTrue(sharedFile.toString(), Files.isRegularFile(sharedFile));
        String shared = Files.readString(sharedFile);
        assertTrue(shared, shared.contains(definition.getId()) && shared.contains("configurationContent"));
        assertTrue(shared, shared.contains("$PROJECT_DIR$/lib") && shared.contains("$USER_HOME$/cache"));
        return shared;
    }

    private @NotNull String applyError() {
        try {
            view.apply();
        } catch (Exception e) {
            return assertInstanceOf(e, ConfigurationException.class).getLocalizedMessage();
        }
        throw new AssertionError("apply() saved invalid JSON");
    }

    private void setStoredProjectConfiguration(@NotNull Project project, @Nullable String content) {
        var settings = new LanguageServerSettings.LanguageServerDefinitionSettings();
        settings.setConfigurationContent(content);
        ProjectLanguageServerSettings.getInstance(project).updateSettings(definition.getId(), settings, false);
    }

    private @Nullable String storedProjectConfiguration(@NotNull Project project) {
        return storedProjectSettings(project).getConfigurationContent();
    }

    private @NotNull LanguageServerSettings.LanguageServerDefinitionSettings storedProjectSettings(@NotNull Project project) {
        var settings = ProjectLanguageServerSettings.getInstance(project).getLanguageServerSettings(definition.getId());
        assertNotNull("The project has settings for the language server", settings);
        return settings;
    }

    private static @NotNull SchemaBackedJsonTextField editorWithText(@NotNull List<SchemaBackedJsonTextField> editors,
                                                                     @NotNull String text) {
        return editors.stream()
                .filter(editor -> text.equals(editor.getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No editor shows " + text));
    }

    private static @NotNull JRadioButton radioButton(@NotNull JComponent page, @NotNull String textKey) {
        String text = LanguageServerBundle.message(textKey);
        return UIUtil.findComponentsOfType(page, JRadioButton.class).stream()
                .filter(radioButton -> text.equals(radioButton.getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("The page has no radio button " + text));
    }

    private static @NotNull JLabel labelWithText(@NotNull JComponent page, @NotNull String text) {
        return UIUtil.findComponentsOfType(page, JLabel.class).stream()
                .filter(label -> text.equals(label.getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("The page has no hint " + text));
    }

    private static @NotNull Notification notification() {
        return new Notification(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID, "Error", "An error",
                NotificationType.ERROR);
    }
}
