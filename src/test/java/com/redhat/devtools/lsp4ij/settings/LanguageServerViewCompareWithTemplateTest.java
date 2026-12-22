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
package com.redhat.devtools.lsp4ij.settings;

import com.intellij.diff.DiffManager;
import com.intellij.diff.contents.DocumentContent;
import com.intellij.diff.requests.SimpleDiffRequest;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.impl.EditorComponentImpl;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.components.ActionLink;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerSettings;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.ui.ServerMappingsPanel;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import com.redhat.devtools.lsp4ij.ui.FormPanelBuilder;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Compare with template on the settings page of a user-defined language server (#2604): the link is enabled for a
 * language server whose template LSP4IJ has, and the diff requests show each part of the page which differs from the
 * template, the template read only, and the page's own editors on the other side, so that what the user takes over
 * changes the page, which Apply saves.
 */
public class LanguageServerViewCompareWithTemplateTest extends BasePlatformTestCase {

    private static final String TEMPLATE_ID = "compare-with-template-test-server";
    private static final String CLIENT_CONFIGURATION = "{\n  \"trace\": true\n}";
    private static final String CONFIGURATION = "{\n  \"server.lint\": true\n}";
    private static final String CONFIGURATION_SCHEMA = "{\n  \"type\": \"object\"\n}";
    private static final String INITIALIZATION_OPTIONS = "{\n  \"provideFormatter\": true\n}";
    private static final String INSTALLER = "{\n  \"id\": \"compare-with-template-test-server\"\n}";

    private LanguageServerTemplate template;
    private final List<UserDefinedLanguageServerDefinition> definitions = new ArrayList<>();
    private final List<LanguageServerView> views = new ArrayList<>();

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The bundled templates are read from the jar of LSP4IJ in the test sandbox, which is outside the roots that a
        // test may read when the checkout isn't in the user's home directory
        String templates = PathManager.getResourceRoot(LanguageServerTemplateManager.class, "/templates/lsp");
        assertNotNull(templates);
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), templates);
        // One of the bundled templates until the test ends, as the template of the language server
        template = new LanguageServerTemplate();
        template.setId(TEMPLATE_ID);
        template.setName("Template server");
        template.setClientConfiguration(CLIENT_CONFIGURATION);
        template.setConfiguration(CONFIGURATION);
        template.setConfigurationSchema(CONFIGURATION_SCHEMA);
        template.setInitializationOptions(INITIALIZATION_OPTIONS);
        template.setInstallerConfiguration(INSTALLER);
        template.addLanguageMapping(ServerMappingSettings.createLanguageMappingSettings("TEXT", "plaintext"));
        template.addFileTypeMapping(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.cwt"),
                "cwt"));
        var bundled = LanguageServerTemplateManager.getInstance().getTemplates();
        bundled.add(template);
        Disposer.register(getTestRootDisposable(), () -> bundled.remove(template));
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            views.forEach(Disposer::dispose);
            for (var definition : definitions) {
                // The light project outlives the test: the settings of the project which it left for its removed
                // language server would apply to the next one of the same name (#2587)
                ProjectLanguageServerSettings.getInstance(getProject()).getState().myState.remove(definition.getId());
                LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), definition);
            }
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheLinkIsEnabledForALanguageServerWhoseTemplateIsFound() {
        var link = link(view(TEMPLATE_ID));

        assertNotNull(link);
        assertTrue(link.isEnabled());
        assertEquals(LanguageServerBundle.message("language.server.compare.with.template.tooltip"),
                link.getToolTipText());
    }

    public void testTheLinkIsDisabledForATemplateWhichLsp4ijDoesNotHave() {
        // As one which was imported, or which a later LSP4IJ removed
        var link = link(view("imported-template"));

        assertNotNull(link);
        assertFalse(link.isEnabled());
        assertEquals(LanguageServerBundle.message("template.compare.action.notFound", "imported-template"),
                link.getToolTipText());
    }

    public void testALanguageServerCreatedWithoutATemplateHasNoLink() {
        assertNull(link(view(null)));
    }

    public void testALanguageServerWithTheValuesOfItsTemplateHasNothingToCompare() {
        assertEmpty(view(TEMPLATE_ID).createTemplateDiffRequests(template));
    }

    public void testAFileTypeWhichThisIdeDoesNotKnowIsNoDifferenceOfTheMappings() {
        // As the Go template names its file types with their patterns, which an IDE without the Go plugin doesn't know:
        // the template has a mapping of the patterns and one of the name (#2656)
        template.addFileTypeMapping(ServerMappingSettings.createFileNamePatternsMappingSettings(
                List.of("*.lsp4ijunknown"), "unknown"));
        template.addFileTypeMapping(ServerMappingSettings.createFileTypeMappingSettings("LSP4IJ Unknown File",
                "unknown"));
        // The mappings which the New Language Server dialog gives the language server that it creates from the template
        var mappingsPanel = new ServerMappingsPanel(new FormPanelBuilder(), true);
        mappingsPanel.refreshMappings(template);
        var mappings = mappingsPanel.getAllMappings();
        assertFalse("the IDE doesn't know the file type, so the language server doesn't get its name",
                mappings.stream().anyMatch(mapping -> "LSP4IJ Unknown File".equals(mapping.getFileType())));

        assertEmpty(view(TEMPLATE_ID, mappings).createTemplateDiffRequests(template));
    }

    public void testEachPartWhichDiffersIsCompared() {
        var view = view(TEMPLATE_ID);
        view.setLanguageMappings(List.of());
        view.setConfigurationContent("{\n  \"server.lint\": false\n}");
        view.setConfigurationSchemaContent("{}");
        view.setInitializationOptionsContent("{}");
        view.setClientConfigurationContent("{\n  \"trace\": false\n}");
        view.setInstallerConfigurationContent("{\n  \"id\": \"own\"\n}");

        var requests = view.createTemplateDiffRequests(template);

        // In the order of the tabs of the page
        assertEquals(List.of("mappings", "configuration", "configurationSchema", "initializationOptions",
                        "clientConfiguration", "installer").stream()
                        .map(part -> LanguageServerBundle.message("template.compare.request.title", "Test server",
                                LanguageServerBundle.message("template.compare.part." + part)))
                        .toList(),
                requests.stream().map(SimpleDiffRequest::getTitle).toList());
        var contentTitles = List.of(
                LanguageServerBundle.message("template.compare.content.template", "Template server"),
                LanguageServerBundle.message("language.server.compare.with.template.server", "Test server"));
        for (var request : requests) {
            assertEquals(contentTitles, request.getContentTitles());
            assertFalse("the template is read only", templateSide(request).getDocument().isWritable());
        }
        assertEquals(ServerMappingSettings.toTemplateJson(template.getAllMappings()),
                text(templateSide(requests.get(0))));
        assertEquals(ServerMappingSettings.toTemplateJson(view.getMappings()), text(serverSide(requests.get(0))));
        assertFalse("the mappings, which tables edit, are read only",
                serverSide(requests.get(0)).getDocument().isWritable());
        assertCompared(requests.get(1), CONFIGURATION, "{\n  \"server.lint\": false\n}");
        assertCompared(requests.get(2), CONFIGURATION_SCHEMA, "{}");
        assertCompared(requests.get(3), INITIALIZATION_OPTIONS, "{}");
        assertCompared(requests.get(4), CLIENT_CONFIGURATION, "{\n  \"trace\": false\n}");
        assertCompared(requests.get(5), INSTALLER, "{\n  \"id\": \"own\"\n}");
    }

    public void testOnlyThePartsWhichDifferAreCompared() {
        var view = view(TEMPLATE_ID);
        view.setClientConfigurationContent("{}");

        var requests = view.createTemplateDiffRequests(template);

        assertEquals(1, requests.size());
        assertEquals(LanguageServerBundle.message("template.compare.request.title", "Test server",
                LanguageServerBundle.message("template.compare.part.clientConfiguration")), requests.get(0).getTitle());
    }

    public void testWhatTheUserTakesOverChangesThePageWhichApplySaves() throws ConfigurationException {
        var view = view(TEMPLATE_ID);
        view.setClientConfigurationContent("{}");
        view.setInstallerConfigurationContent("{\"id\": \"own\"}");
        var requests = view.createTemplateDiffRequests(template);
        assertEquals(2, requests.size());

        // As the diff viewer edits the side of the language server when the user takes over a change of the template
        takeOver(requests.get(0), "{\n  \"trace\": true,\n  \"own\": 1\n}");
        takeOver(requests.get(1), INSTALLER);

        assertEquals("{\n  \"trace\": true,\n  \"own\": 1\n}", view.getClientConfigurationContent());
        assertEquals(INSTALLER, view.getInstallerConfigurationContent());
        var stored = UserDefinedLanguageServerSettings.getInstance()
                .getUserDefinedLanguageServerSettings(definitions.get(0).getId());
        assertEquals("nothing is saved before Apply", CLIENT_CONFIGURATION, stored.getClientConfigurationContent());
        view.apply();
        assertEquals("{\n  \"trace\": true,\n  \"own\": 1\n}", stored.getClientConfigurationContent());
        assertEquals(INSTALLER, stored.getInstallerConfigurationContent());
    }

    public void testTakingOverTheJsonSchemaSetsItOnThePage() throws ConfigurationException {
        var view = view(TEMPLATE_ID);
        view.setConfigurationSchemaContent("{}");
        var requests = view.createTemplateDiffRequests(template);
        assertEquals(1, requests.size());

        takeOver(requests.get(0), CONFIGURATION_SCHEMA);
        // The page takes it once the edit is done
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();

        assertEquals(CONFIGURATION_SCHEMA, view.getConfigurationSchemaContent());
        view.apply();
        assertEquals(CONFIGURATION_SCHEMA, GlobalLanguageServerSettings.getInstance()
                .getLanguageServerSettings(definitions.get(0).getId()).getConfigurationSchemaContent());
    }

    public void testTheDiffViewerShowsTheTemplateReadOnlyAndLetsTheUserEditTheLanguageServer() {
        var view = view(TEMPLATE_ID);
        view.setClientConfigurationContent("{}");
        var request = view.createTemplateDiffRequests(template).get(0);

        // The viewer of IntelliJ which Compare with template opens, in a panel rather than in its dialog
        var panel = DiffManager.getInstance().createRequestPanel(getProject(), getTestRootDisposable(), null);
        panel.setRequest(request);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();

        var editors = UIUtil.findComponentsOfType(panel.getComponent(), EditorComponentImpl.class).stream()
                .map(EditorComponentImpl::getEditor)
                .toList();
        var serverDocument = serverSide(request).getDocument();
        var serverEditor = editors.stream()
                .filter(editor -> editor.getDocument() == serverDocument)
                .findFirst()
                .orElseThrow(() -> new AssertionError("the viewer shows the page's editor of the language server"));
        assertFalse("the user takes changes over into the language server", serverEditor.isViewer());
        var templateEditor = editors.stream()
                .filter(editor -> editor.getDocument() == templateSide(request).getDocument())
                .findFirst()
                .orElseThrow(() -> new AssertionError("the viewer shows the template"));
        assertFalse("the template is read only", templateEditor.getDocument().isWritable());
    }

    private void assertCompared(@NotNull SimpleDiffRequest request, @NotNull String template, @NotNull String server) {
        assertEquals(template, text(templateSide(request)));
        assertEquals(server, text(serverSide(request)));
        assertTrue("the page's editor, which the diff viewer edits", serverSide(request).getDocument().isWritable());
    }

    private void takeOver(@NotNull SimpleDiffRequest request, @NotNull String text) {
        var document = serverSide(request).getDocument();
        WriteCommandAction.runWriteCommandAction(getProject(), () -> document.setText(text));
    }

    private static @NotNull DocumentContent templateSide(@NotNull SimpleDiffRequest request) {
        return (DocumentContent) request.getContents().get(0);
    }

    private static @NotNull DocumentContent serverSide(@NotNull SimpleDiffRequest request) {
        return (DocumentContent) request.getContents().get(1);
    }

    private static @NotNull String text(@NotNull DocumentContent content) {
        return content.getDocument().getText();
    }

    /**
     * Returns the settings page of a language server created from the template of the given id, as the New Language
     * Server dialog creates it.
     */
    private @NotNull LanguageServerView view(@Nullable String templateId) {
        return view(templateId, template.getAllMappings());
    }

    /**
     * Returns the settings page of a language server created from the template of the given id, with the given mappings.
     */
    private @NotNull LanguageServerView view(@Nullable String templateId, @NotNull List<ServerMappingSettings> mappings) {
        var definition = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), templateId,
                "Test server", null, "", "test-server --stdio", null, Map.of(), true, CONFIGURATION, true,
                CONFIGURATION_SCHEMA, INITIALIZATION_OPTIONS, "{}", CLIENT_CONFIGURATION, INSTALLER, "");
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), definition,
                mappings);
        definitions.add(definition);
        var view = new LanguageServerView(definition, null, false, getProject());
        views.add(view);
        view.reset();
        return view;
    }

    private static @Nullable ActionLink link(@NotNull LanguageServerView view) {
        String text = LanguageServerBundle.message("template.compare.action");
        return UIUtil.findComponentsOfType(view.getComponent(), ActionLink.class).stream()
                .filter(link -> text.equals(link.getText()))
                .findFirst()
                .orElse(null);
    }
}
