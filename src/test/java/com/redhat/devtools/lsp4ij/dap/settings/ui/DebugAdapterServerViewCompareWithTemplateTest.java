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
package com.redhat.devtools.lsp4ij.dap.settings.ui;

import com.intellij.diff.contents.DocumentContent;
import com.intellij.diff.requests.SimpleDiffRequest;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.components.ActionLink;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateManager;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Compare with template on the settings page of a user-defined debug adapter (#2604): the link is enabled for a debug
 * adapter whose template LSP4IJ has, and the diff requests show the mappings, each debug configuration and the
 * installer which differ from the template. The installer is the page's own editor, so that what the user takes over
 * changes the page, which Apply saves; the others are read only.
 */
public class DebugAdapterServerViewCompareWithTemplateTest extends BasePlatformTestCase {

    private static final String TEMPLATE_ID = "compare-with-template-test-adapter";
    private static final String LAUNCH = "{\n  \"name\": \"Launch file\",\n  \"request\": \"launch\"\n}";
    private static final String ATTACH = "{\n  \"name\": \"Attach\",\n  \"request\": \"attach\"\n}";
    private static final String INSTALLER = "{\n  \"id\": \"compare-with-template-test-adapter\"\n}";

    private DAPTemplate template;
    private final List<UserDefinedDebugAdapterServerDefinition> servers = new ArrayList<>();
    private final List<DebugAdapterServerView> views = new ArrayList<>();

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The bundled templates are read from the jar of LSP4IJ in the test sandbox, outside the roots that a test may
        // read
        String templates = PathManager.getResourceRoot(DAPTemplateManager.class, "/templates/dap");
        assertNotNull(templates);
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), templates);
        // One of the bundled templates until the test ends, as the template of the debug adapter
        template = new DAPTemplate();
        template.setId(TEMPLATE_ID);
        template.setName("Template adapter");
        template.setLaunchConfigurations(List.of(
                new LaunchConfiguration("attach.json", "Attach", ATTACH, DebugMode.ATTACH),
                new LaunchConfiguration("launch.json", "Launch file", LAUNCH, DebugMode.LAUNCH)));
        template.setInstallerConfiguration(INSTALLER);
        template.addFileTypeMapping(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.cwt"),
                "cwt"));
        var bundled = DAPTemplateManager.getInstance().getTemplates();
        bundled.add(template);
        Disposer.register(getTestRootDisposable(), () -> bundled.remove(template));
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            views.forEach(Disposer::dispose);
            servers.forEach(DebugAdapterManager.getInstance()::removeDebugAdapterServer);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheLinkIsEnabledForADebugAdapterWhoseTemplateIsFound() {
        var link = link(view(server(TEMPLATE_ID)));

        assertNotNull(link);
        assertTrue(link.isEnabled());
        assertEquals(DAPBundle.message("dap.settings.compare.with.template.tooltip"), link.getToolTipText());
    }

    public void testTheLinkIsDisabledForATemplateWhichLsp4ijDoesNotHave() {
        var link = link(view(server("removed-template")));

        assertNotNull(link);
        assertFalse(link.isEnabled());
        assertEquals(LanguageServerBundle.message("template.compare.action.notFound", "removed-template"),
                link.getToolTipText());
    }

    public void testADebugAdapterCreatedWithoutATemplateHasNoLink() {
        assertNull(link(view(server(null))));
    }

    public void testADebugAdapterWithTheValuesOfItsTemplateHasNothingToCompare() {
        assertEmpty(view(server(TEMPLATE_ID)).createTemplateDiffRequests(template));
    }

    public void testEachPartWhichDiffersIsCompared() {
        // A debug adapter created from an earlier template: another launch, no attach, and one of its own
        var server = server(TEMPLATE_ID);
        server.setLaunchConfigurations(List.of(
                new LaunchConfiguration("launch.json", "Launch file", "{\"request\": \"launch\"}", DebugMode.LAUNCH),
                new LaunchConfiguration("own.json", "Own launch", "{\"own\": true}", DebugMode.LAUNCH)));
        var view = view(server);
        view.setLanguageMappings(List.of(ServerMappingSettings.createLanguageMappingSettings("TEXT", "plaintext")));
        view.setInstallerConfiguration("{\"id\": \"own\"}");

        var requests = view.createTemplateDiffRequests(template);

        // In the order of the tabs of the page, the debug configurations in the order of the template
        assertEquals(List.of(
                        title(LanguageServerBundle.message("template.compare.part.mappings")),
                        title(DAPBundle.message("dap.settings.compare.with.template.debugConfiguration", "Attach",
                                "attach.json")),
                        title(DAPBundle.message("dap.settings.compare.with.template.debugConfiguration", "Launch file",
                                "launch.json")),
                        title(DAPBundle.message("dap.settings.compare.with.template.debugConfiguration", "Own launch",
                                "own.json")),
                        title(LanguageServerBundle.message("template.compare.part.installer"))),
                requests.stream().map(SimpleDiffRequest::getTitle).toList());
        var contentTitles = List.of(
                LanguageServerBundle.message("template.compare.content.template", "Template adapter"),
                DAPBundle.message("dap.settings.compare.with.template.server", "Test adapter"));
        for (var request : requests) {
            assertEquals(contentTitles, request.getContentTitles());
            assertFalse("the template is read only", templateSide(request).getDocument().isWritable());
        }
        assertCompared(requests.get(0), ServerMappingSettings.toTemplateJson(template.getAllMappings()),
                ServerMappingSettings.toTemplateJson(view.getMappings()), false);
        assertCompared(requests.get(1), ATTACH, "", false);
        assertCompared(requests.get(2), LAUNCH, "{\"request\": \"launch\"}", false);
        assertCompared(requests.get(3), "", "{\"own\": true}", false);
        assertCompared(requests.get(4), INSTALLER, "{\"id\": \"own\"}", true);
    }

    public void testWhatTheUserTakesOverIntoTheInstallerChangesThePageWhichApplySaves() throws ConfigurationException {
        // A debug adapter with an installer of its own
        var server = server(TEMPLATE_ID);
        server.setInstallerConfiguration("{\"id\": \"own\"}");
        var view = view(server);
        assertFalse(view.isModified());
        var requests = view.createTemplateDiffRequests(template);
        assertEquals(1, requests.size());

        // As the diff viewer edits the side of the debug adapter when the user takes over a change of the template
        var document = serverSide(requests.get(0)).getDocument();
        WriteCommandAction.runWriteCommandAction(getProject(), () -> document.setText(INSTALLER));

        assertEquals(INSTALLER, view.getInstallerConfiguration());
        var stored = UserDefinedDebugAdapterServerSettings.getInstance().getSettings(server.getId());
        assertNotNull(stored);
        assertEquals("nothing is saved before Apply", "{\"id\": \"own\"}", stored.getInstallerConfiguration());
        assertTrue(view.isModified());
        view.apply();
        assertEquals(INSTALLER, stored.getInstallerConfiguration());
        assertEquals(INSTALLER, server.getInstallerConfiguration());
    }

    private static @NotNull String title(@NotNull String part) {
        return LanguageServerBundle.message("template.compare.request.title", "Test adapter", part);
    }

    private static void assertCompared(@NotNull SimpleDiffRequest request,
                                       @NotNull String template,
                                       @NotNull String server,
                                       boolean edited) {
        assertEquals(template, templateSide(request).getDocument().getText());
        assertEquals(server, serverSide(request).getDocument().getText());
        assertEquals(edited, serverSide(request).getDocument().isWritable());
    }

    private static @NotNull DocumentContent templateSide(@NotNull SimpleDiffRequest request) {
        return (DocumentContent) request.getContents().get(0);
    }

    private static @NotNull DocumentContent serverSide(@NotNull SimpleDiffRequest request) {
        return (DocumentContent) request.getContents().get(1);
    }

    /**
     * Returns a debug adapter created from the template of the given id, as the New Debug Adapter Server dialog
     * creates it, with the values of the test's template.
     */
    private @NotNull UserDefinedDebugAdapterServerDefinition server(@Nullable String templateId) {
        var server = new UserDefinedDebugAdapterServerDefinition(UUID.randomUUID().toString(), "Test adapter",
                "test-adapter", template.getLanguageMappings(), template.getFileTypeMappings());
        server.setLaunchConfigurations(template.getLaunchConfigurations());
        server.setInstallerConfiguration(INSTALLER);
        server.setTemplateId(templateId);
        servers.add(server);
        return server;
    }

    /**
     * Returns the settings page of the given debug adapter, which is added to the settings.
     */
    private @NotNull DebugAdapterServerView view(@NotNull UserDefinedDebugAdapterServerDefinition server) {
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(server);
        var view = new DebugAdapterServerView(server, null, getProject());
        views.add(view);
        view.reset();
        return view;
    }

    private static @Nullable ActionLink link(@NotNull DebugAdapterServerView view) {
        String text = LanguageServerBundle.message("template.compare.action");
        return UIUtil.findComponentsOfType(view.getComponent(), ActionLink.class).stream()
                .filter(link -> text.equals(link.getText()))
                .findFirst()
                .orElse(null);
    }
}
