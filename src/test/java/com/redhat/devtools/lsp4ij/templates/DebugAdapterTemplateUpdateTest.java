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
package com.redhat.devtools.lsp4ij.templates;

import com.google.gson.JsonParser;
import com.intellij.notification.Notification;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.SystemProperties;
import com.intellij.util.xmlb.SkipDefaultsSerializationFilter;
import com.intellij.util.xmlb.XmlSerializer;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateBase;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateManager;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DebugAdapterTemplateUpdate;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The update of a user-defined debug adapter from its template, which a later LSP4IJ improved (#2589), as that of a
 * language server: which debug adapters are offered it, the notification, its actions, and what they save, a debug
 * configuration merged key by key as a JSON value of a language server.
 */
public class DebugAdapterTemplateUpdateTest extends BasePlatformTestCase {

    private static final String TEMPLATE_ID = "template-update-test-adapter";
    private static final String LAUNCH = "{\n  \"name\": \"Launch file\",\n  \"request\": \"launch\"\n}";
    private static final String INSTALLER = "{\n  \"id\": \"template-update-test-adapter\"\n}";

    private final List<UserDefinedDebugAdapterServerDefinition> adapters = new ArrayList<>();
    private final List<Notification> notifications = new ArrayList<>();
    private List<DAPTemplate> templates;
    private FakeMergeWindows mergeWindows;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The bundled templates are read from the jar of LSP4IJ in the test sandbox, outside the roots that a test may
        // read
        String bundled = PathManager.getResourceRoot(DAPTemplateManager.class, "/templates/dap");
        assertNotNull(bundled);
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), bundled);
        templates = DAPTemplateManager.getInstance().getTemplates();
        mergeWindows = FakeMergeWindows.install(getProject(), getTestRootDisposable());
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            notifications.forEach(Notification::expire);
            adapters.forEach(DebugAdapterManager.getInstance()::removeDebugAdapterServer);
            assertFalse("each merge window which the test expected was shown", mergeWindows.hasAnswersLeft());
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testADebugAdapterWhoseTemplateChangedInALaterReleaseIsOutdated() {
        var oldTemplate = template("0.31.1", LAUNCH);
        var newTemplate = template("0.31.2", "{\n  \"name\": \"Launch file\",\n  \"request\": \"launch\",\n"
                + "  \"console\": \"integratedTerminal\"\n}");
        useTemplate(newTemplate);
        var adapter = adapter(DAPTemplateBase.of(oldTemplate), LAUNCH);

        var update = update(adapter);
        var notification = notification(adapter);

        assertTrue(update.isOutdated());
        assertTrue(TemplateUpdates.findOutdated().stream()
                .anyMatch(outdated -> outdated.getServerId().equals(adapter.getId())));
        assertEquals(DAPBundle.message("dap.template.update.notification.title"), notification.getTitle());
        assertEquals(LanguageServerBundle.message("template.update.notification.content.release", "Test adapter",
                "0.31.2"), notification.getContent());
        assertEquals(List.of(LanguageServerBundle.message("template.update.action.showChanges"),
                        LanguageServerBundle.message("template.update.action.apply"),
                        LanguageServerBundle.message("template.update.action.ignore")),
                actionTexts(notification));
        assertFalse("the release of its template", update(adapter(DAPTemplateBase.of(newTemplate), LAUNCH))
                .isOutdated());
    }

    public void testApplyMergesTheDebugConfigurationsAndAddsThoseWhichTheTemplateAdded() {
        var oldTemplate = template("0.31.1", LAUNCH);
        var newTemplate = template("0.31.2", "{\n  \"name\": \"Launch file\",\n  \"request\": \"launch\",\n"
                + "  \"console\": \"integratedTerminal\"\n}");
        newTemplate.getLaunchConfigurations().add(new LaunchConfiguration("attach.json", "Attach",
                "{\n  \"name\": \"Attach\",\n  \"request\": \"attach\"\n}", DebugMode.ATTACH));
        useTemplate(newTemplate);
        var adapter = adapter(DAPTemplateBase.of(oldTemplate),
                "{\n  \"name\": \"Launch file\",\n  \"request\": \"launch\",\n  \"stopOnEntry\": true\n}");
        var notification = notification(adapter);

        fire(notification, "template.update.action.apply");

        assertEmpty("nothing conflicts, so no merge window", mergeWindows.getShown());
        var configurations = adapter.getLaunchConfigurations();
        assertEquals(List.of("launch.json", "attach.json"),
                configurations.stream().map(LaunchConfiguration::getId).toList());
        assertJson("{\"name\": \"Launch file\", \"request\": \"launch\", \"stopOnEntry\": true,"
                + " \"console\": \"integratedTerminal\"}", configurations.get(0).getContent());
        assertSame(DebugMode.LAUNCH, configurations.get(0).getType());
        assertEquals("Attach", configurations.get(1).getName());
        assertSame(DebugMode.ATTACH, configurations.get(1).getType());
        assertEquals("the settings store them", configurations, settings(adapter).getLaunchConfigurations());
        assertNewBase(adapter, "0.31.2");
        assertTrue(notification.isExpired());
        assertFalse(update(adapter).isOutdated());
    }

    public void testApplyRemovesADebugConfigurationWhichTheTemplateRemovedAndTheUserKept() {
        var oldTemplate = template("0.31.1", LAUNCH);
        oldTemplate.getLaunchConfigurations().add(new LaunchConfiguration("attach.json", "Attach",
                "{\n  \"name\": \"Attach\",\n  \"request\": \"attach\"\n}", DebugMode.ATTACH));
        useTemplate(template("0.31.2", LAUNCH));
        var adapter = adapter(DAPTemplateBase.of(oldTemplate), LAUNCH);
        adapter.getLaunchConfigurations().add(new LaunchConfiguration("attach.json", "Attach",
                "{\n  \"name\": \"Attach\",\n  \"request\": \"attach\"\n}", DebugMode.ATTACH));

        fire(notification(adapter), "template.update.action.apply");

        assertEquals(List.of("launch.json"), adapter.getLaunchConfigurations().stream()
                .map(LaunchConfiguration::getId)
                .toList());
    }

    public void testApplyShowsADebugConfigurationWhichConflictsInTheMergeWindow() {
        var oldTemplate = template("0.31.1", LAUNCH);
        useTemplate(template("0.31.2", "{\n  \"name\": \"Launch file\",\n  \"request\": \"attach\"\n}"));
        var adapter = adapter(DAPTemplateBase.of(oldTemplate),
                "{\n  \"name\": \"Launch file\",\n  \"request\": \"own\"\n}");
        mergeWindows.thenResolve("{\n  \"name\": \"Launch it\",\n  \"request\": \"launch\"\n}");

        fire(notification(adapter), "template.update.action.apply");

        assertEquals(1, mergeWindows.getShown().size());
        var window = mergeWindows.getShown().get(0);
        assertEquals(LanguageServerBundle.message("template.update.merge.title", "Test adapter",
                DAPBundle.message("dap.settings.compare.with.template.debugConfiguration", "Launch file",
                        "launch.json")), window.title());
        assertEquals(DAPBundle.message("dap.settings.compare.with.template.server", "Test adapter"),
                window.titles().get(0));
        var launch = adapter.getLaunchConfigurations().get(0);
        assertEquals("{\n  \"name\": \"Launch it\",\n  \"request\": \"launch\"\n}", launch.getContent());
        assertEquals("the name of its JSON", "Launch it", launch.getName());
        assertNewBase(adapter, "0.31.2");
    }

    public void testADebugConfigurationWhichIsNotValidJsonSavesNothing() {
        var oldTemplate = template("0.31.1", LAUNCH);
        useTemplate(template("0.31.2", "{\n  \"name\": \"Launch file\",\n  \"request\": \"attach\"\n}"));
        var base = DAPTemplateBase.of(oldTemplate);
        var adapter = adapter(base, "{\n  \"name\": \"Launch file\",\n  \"request\": \"own\"\n}");
        var notification = notification(adapter);
        mergeWindows.thenResolve("{");

        fire(notification, "template.update.action.apply");

        assertEquals("{\n  \"name\": \"Launch file\",\n  \"request\": \"own\"\n}",
                adapter.getLaunchConfigurations().get(0).getContent());
        assertSame(base, settings(adapter).getTemplateBase());
        assertTrue(update(adapter).isOutdated());
        assertFalse(notification.isExpired());
    }

    public void testADebugAdapterWithoutABaseGetsTheMergeWindowButNoApply() {
        useTemplate(template("0.31.2", "{\n  \"name\": \"Launch file\",\n  \"request\": \"launch\",\n"
                + "  \"console\": \"integratedTerminal\"\n}"));
        var adapter = adapter(null, LAUNCH);
        assertTrue(update(adapter).isOutdated());
        var notification = notification(adapter);
        assertEquals(List.of(LanguageServerBundle.message("template.update.action.showChanges"),
                        LanguageServerBundle.message("template.update.action.ignore")),
                actionTexts(notification));
        mergeWindows.thenAcceptTemplate();

        fire(notification, "template.update.action.showChanges");

        assertEquals(1, mergeWindows.getShown().size());
        assertEquals("the base is the debug adapter's own value", LAUNCH, mergeWindows.getShown().get(0).texts().get(1));
        assertJson("{\"name\": \"Launch file\", \"request\": \"launch\", \"console\": \"integratedTerminal\"}",
                adapter.getLaunchConfigurations().get(0).getContent());
        assertNewBase(adapter, "0.31.2");
    }

    public void testADebugAdapterWithoutABaseIsSuggestedTheWholeInstallerOfItsTemplate() {
        // Its own installer has no run (#2894)
        var template = template("0.31.2", LAUNCH);
        String installer = "{\n  \"id\": \"new\",\n  \"run\": {\n    \"exec\": {}\n  }\n}";
        template.setInstallerConfiguration(installer);
        useTemplate(template);

        var changed = update(adapter(null, LAUNCH)).getChangedValues();

        assertEquals(List.of("installer"), changed.stream().map(TemplateValue::name).toList());
        assertEquals(installer, changed.get(0).getTemplateOrSuggestion());
    }

    public void testIgnoreThisVersionIsStoredWithTheSettingsOfTheDebugAdapter() {
        var oldTemplate = template("0.31.1", LAUNCH);
        useTemplate(template("0.31.2", "{\n  \"name\": \"Launch file\",\n  \"request\": \"attach\"\n}"));
        var adapter = adapter(DAPTemplateBase.of(oldTemplate), LAUNCH);
        var notification = notification(adapter);

        fire(notification, "template.update.action.ignore");

        assertTrue(notification.isExpired());
        assertEquals("0.31.2", adapter.getIgnoredTemplateVersion());
        assertFalse(update(adapter).isOutdated());
        assertEquals("nothing is saved", LAUNCH, adapter.getLaunchConfigurations().get(0).getContent());
        // As the settings of the IDE write it, and read it when the IDE starts
        var element = XmlSerializer.serialize(settings(adapter), new SkipDefaultsSerializationFilter());
        assertEquals("0.31.2", XmlSerializer.deserialize(element, UserDefinedDebugAdapterServerSettings.ItemSettings.class)
                .getIgnoredTemplateVersion());

        useTemplate(template("0.31.3", "{\n  \"name\": \"Launch file\",\n  \"request\": \"launch\",\n"
                + "  \"console\": \"internalConsole\"\n}"));
        assertTrue("a later change of the template is offered", update(adapter).isOutdated());
    }

    public void testAnUpdateClearsTheIgnoredVersion() {
        var oldTemplate = template("0.31.1", LAUNCH);
        useTemplate(template("0.31.2", "{\n  \"name\": \"Launch file\",\n  \"request\": \"launch\",\n"
                + "  \"console\": \"integratedTerminal\"\n}"));
        var adapter = adapter(DAPTemplateBase.of(oldTemplate), LAUNCH);
        fire(notification(adapter), "template.update.action.ignore");
        assertEquals("0.31.2", adapter.getIgnoredTemplateVersion());

        // As a notification shown before Ignore, which still offers Apply
        fire(notification(adapter), "template.update.action.apply");

        assertNull(adapter.getIgnoredTemplateVersion());
        assertNull(settings(adapter).getIgnoredTemplateVersion());
        assertNewBase(adapter, "0.31.2");
    }

    public void testApplyComparesAPathOfTheUsersHomeAsTheTemplateWritesIt() {
        // The template and the base have $USER_HOME$, which the settings of the IDE expand as they load: the debug
        // adapter didn't change the path, which the template changed, so nothing conflicts
        String home = FileUtil.toSystemIndependentName(SystemProperties.getUserHome());
        var oldTemplate = template("0.31.1", LAUNCH);
        oldTemplate.setInstallerConfiguration("{\n  \"path\": \"$USER_HOME$/tools/old\"\n}");
        var newTemplate = template("0.31.2", LAUNCH);
        newTemplate.setInstallerConfiguration("{\n  \"path\": \"$USER_HOME$/tools/new\"\n}");
        useTemplate(newTemplate);
        var adapter = adapter(DAPTemplateBase.of(oldTemplate), LAUNCH,
                "{\n  \"path\": \"" + home + "/tools/old\"\n}");

        fire(notification(adapter), "template.update.action.apply");

        assertEmpty("nothing conflicts, so no merge window", mergeWindows.getShown());
        String path = JsonParser.parseString(adapter.getInstallerConfiguration()).getAsJsonObject().get("path")
                .getAsString();
        assertTrue("the template's change: " + path, path.endsWith("/tools/new"));
        assertNewBase(adapter, "0.31.2");
    }

    private static @NotNull DAPTemplate template(@Nullable String lastChanged, @NotNull String launch) {
        var template = new DAPTemplate();
        template.setId(TEMPLATE_ID);
        template.setName("Template adapter");
        template.setLastChanged(lastChanged);
        template.setLaunchConfigurations(new ArrayList<>(List.of(
                new LaunchConfiguration("launch.json", "Launch file", launch, DebugMode.LAUNCH))));
        template.setInstallerConfiguration(INSTALLER);
        template.addFileTypeMapping(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.tua"),
                "tua"));
        return template;
    }

    /**
     * Makes the given template the one of LSP4IJ until the test ends.
     */
    private void useTemplate(@NotNull DAPTemplate template) {
        templates.removeIf(t -> TEMPLATE_ID.equals(t.getId()));
        templates.add(template);
        Disposer.register(getTestRootDisposable(), () -> templates.remove(template));
    }

    /**
     * Registers a debug adapter created from the template, as the New Debug Adapter dialog does, with the given base
     * and debug configuration, and the other values of the template.
     */
    private @NotNull UserDefinedDebugAdapterServerDefinition adapter(@Nullable DAPTemplateBase base,
                                                                     @NotNull String launch) {
        return adapter(base, launch, INSTALLER);
    }

    private @NotNull UserDefinedDebugAdapterServerDefinition adapter(@Nullable DAPTemplateBase base,
                                                                     @NotNull String launch,
                                                                     @NotNull String installer) {
        var adapter = new UserDefinedDebugAdapterServerDefinition(UUID.randomUUID().toString(), "Test adapter",
                "adapter --port ${port}", List.of(), List.of(ServerMappingSettings
                .createFileNamePatternsMappingSettings(List.of("*.tua"), "tua")));
        adapter.setTemplateId(TEMPLATE_ID);
        adapter.setLaunchConfigurations(new ArrayList<>(List.of(
                new LaunchConfiguration("launch.json", "Launch file", launch, DebugMode.LAUNCH))));
        adapter.setInstallerConfiguration(installer);
        adapter.setTemplateBase(base);
        DebugAdapterManager.getInstance().addDebugAdapterServer(adapter);
        adapters.add(adapter);
        return adapter;
    }

    private static @NotNull TemplateUpdate update(@NotNull UserDefinedDebugAdapterServerDefinition adapter) {
        var update = DebugAdapterTemplateUpdate.of(adapter);
        assertNotNull(update);
        return update;
    }

    private @NotNull Notification notification(@NotNull UserDefinedDebugAdapterServerDefinition adapter) {
        var notification = TemplateUpdates.createNotification(getProject(), update(adapter));
        notifications.add(notification);
        return notification;
    }

    /**
     * Runs the action of the given notification as the user does, and waits until the merge windows which it opens one
     * after the other are done.
     */
    private void fire(@NotNull Notification notification, @NotNull String actionKey) {
        String text = LanguageServerBundle.message(actionKey);
        AnAction action = notification.getActions().stream()
                .filter(a -> text.equals(a.getTemplatePresentation().getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("the notification has no action " + text));
        // As the balloon of the notification gives its action the notification
        Notification.fire(notification, action, SimpleDataContext.builder()
                .add(CommonDataKeys.PROJECT, getProject())
                .add(Notification.KEY, notification)
                .build());
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    }

    private static @NotNull List<String> actionTexts(@NotNull Notification notification) {
        return notification.getActions().stream()
                .map(action -> action.getTemplatePresentation().getText())
                .toList();
    }

    private static @NotNull UserDefinedDebugAdapterServerSettings.ItemSettings settings(
            @NotNull UserDefinedDebugAdapterServerDefinition adapter) {
        var settings = UserDefinedDebugAdapterServerSettings.getInstance().getSettings(adapter.getId());
        assertNotNull(settings);
        return settings;
    }

    private static void assertNewBase(@NotNull UserDefinedDebugAdapterServerDefinition adapter,
                                      @NotNull String version) {
        assertEquals(version, settings(adapter).getTemplateBase().getTemplateVersion());
        assertSame(settings(adapter).getTemplateBase(), adapter.getTemplateBase());
    }

    private static void assertJson(@NotNull String expected, @Nullable String actual) {
        assertNotNull(actual);
        assertEquals(JsonParser.parseString(expected), JsonParser.parseString(actual));
    }
}
