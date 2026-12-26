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
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.xmlb.SkipDefaultsSerializationFilter;
import com.intellij.util.xmlb.XmlSerializer;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerSettings;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateBase;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateUpdate;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.GlobalLanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.ui.ServerMappingsPanel;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The update of a user-defined language server from its template, which a later LSP4IJ improved (#2589): which
 * language servers are offered it, the notification, its actions Show changes, Apply and Ignore this version, and what
 * they save.
 */
public class LanguageServerTemplateUpdateTest extends BasePlatformTestCase {

    private static final String TEMPLATE_ID = "template-update-test-server";
    private static final String CONFIGURATION = "{\n  \"lint\": true\n}";
    private static final String CLIENT_CONFIGURATION = "{\n  \"trace\": \"off\"\n}";
    private static final String INSTALLER = "{\n  \"id\": \"template-update-test-server\"\n}";

    private final List<UserDefinedLanguageServerDefinition> servers = new ArrayList<>();
    private final List<Notification> notified = new ArrayList<>();
    private List<LanguageServerTemplate> templates;
    private FakeMergeWindows mergeWindows;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The bundled templates are read from the jar of LSP4IJ in the test sandbox, outside the roots that a test may
        // read
        String bundled = PathManager.getResourceRoot(LanguageServerTemplateManager.class, "/templates/lsp");
        assertNotNull(bundled);
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), bundled);
        templates = LanguageServerTemplateManager.getInstance().getTemplates();
        mergeWindows = FakeMergeWindows.install(getProject(), getTestRootDisposable());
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
            for (var server : servers) {
                LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), server);
            }
            assertFalse("each merge window which the test expected was shown", mergeWindows.hasAnswersLeft());
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testALanguageServerWhoseTemplateChangedInALaterReleaseIsOutdated() {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        useTemplate(template("0.31.2", "{\n  \"lint\": true,\n  \"format\": true\n}"));
        var server = server(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION);

        var update = update(server);

        assertTrue(update.isOutdated());
        assertEquals("0.31.2", update.getUpdatedIn());
        var notification = TemplateUpdates.createNotification(getProject(), update);
        assertEquals(LanguageServerBundle.message("template.update.notification.title.languageServer"),
                notification.getTitle());
        assertEquals(LanguageServerBundle.message("template.update.notification.content.release", "Test server",
                "0.31.2"), notification.getContent());
        assertEquals(List.of(LanguageServerBundle.message("template.update.action.showChanges"),
                        LanguageServerBundle.message("template.update.action.apply"),
                        LanguageServerBundle.message("template.update.action.ignore")),
                actionTexts(notification));
    }

    public void testALanguageServerWhichHasTheReleaseOfItsTemplateIsNotOutdated() {
        var template = template("0.31.2", CONFIGURATION);
        useTemplate(template);

        assertFalse(update(server(LanguageServerTemplateBase.of(template), CONFIGURATION)).isOutdated());
        // A template which a later LSP4IJ has, with an earlier release, as when the user goes back to an earlier
        // LSP4IJ, offers no update
        assertFalse(update(server(LanguageServerTemplateBase.of(template("0.32.0", CONFIGURATION)), CONFIGURATION))
                .isOutdated());
    }

    public void testALanguageServerWhoseBaseIsAHashTookTheTemplateOfLsp4ij0310() {
        // As a language server which LSP4IJ 0.31.0 created, before the templates had lastChanged
        var hashed = LanguageServerTemplateBase.of(template(null, CONFIGURATION));
        assertTrue(ServerTemplateBase.isHash(hashed.getTemplateVersion()));
        // As the installers of #2699: a change since its hash which its users needn't get keeps lastChanged at 0.31.0
        useTemplate(template("0.31.0", "{\n  \"lint\": true,\n  \"format\": true\n}"));
        assertFalse(update(server(hashed, CONFIGURATION)).isOutdated());

        useTemplate(template("0.31.1", "{\n  \"lint\": true,\n  \"format\": true\n}"));
        var changed = update(server(hashed, CONFIGURATION));

        assertTrue(changed.isOutdated());
        assertEquals("0.31.1", changed.getUpdatedIn());
        assertEquals(LanguageServerBundle.message("template.update.notification.content.release", "Test server",
                "0.31.1"), TemplateUpdates.createNotification(getProject(), changed).getContent());
    }

    public void testALanguageServerOfATemplateWithoutLastChangedComparesTheHash() {
        // As a template which another plugin adds, which has no release
        var hashed = LanguageServerTemplateBase.of(template(null, CONFIGURATION));
        useTemplate(template(null, CONFIGURATION));
        assertFalse("the template has the values which it had then", update(server(hashed, CONFIGURATION)).isOutdated());

        useTemplate(template(null, "{\n  \"lint\": true,\n  \"format\": true\n}"));
        var changed = update(server(hashed, CONFIGURATION));

        assertTrue(changed.isOutdated());
        assertNull("a hash tells that the template changed, not in which release", changed.getUpdatedIn());
        assertEquals(LanguageServerBundle.message("template.update.notification.content", "Test server"),
                TemplateUpdates.createNotification(getProject(), changed).getContent());
    }

    public void testALanguageServerWithoutABaseIsToldOnlyOfAChangeAfterLsp4ij0310() {
        // As one created before LSP4IJ 0.31.0, which lacks a key that a change which its users needn't get added, as
        // the minLsp4ijVersion of the installers of #2699
        useTemplate(template("0.31.0", "{\n  \"lint\": true,\n  \"format\": true\n}"));
        var server = server(null, "{\n  \"lint\": false\n}");
        assertFalse(update(server).isOutdated());
        var notifications = TemplateUpdateActivity.notifyOnce(getProject(), new AtomicBoolean());
        notified.addAll(notifications);
        assertTrue(notifications.stream()
                .noneMatch(notification -> notification.getContent().contains(server.getDisplayName())));

        useTemplate(template("0.31.1", "{\n  \"lint\": true,\n  \"format\": true\n}"));

        assertTrue(update(server).isOutdated());
        assertEquals("0.31.1", update(server).getUpdatedIn());
    }

    public void testALanguageServerWhoseTemplateLsp4ijDoesNotHaveIsOfferedNoUpdate() {
        useTemplate(template("0.31.2", CONFIGURATION));
        var removed = server("removed-template", LanguageServerTemplateBase.of(template("0.31.1", "{}")), "{}");
        var withoutTemplate = server(null, null, "{}");

        assertNull("as one which was imported, or which a later LSP4IJ removed",
                LanguageServerTemplateUpdate.of(removed));
        assertNull(LanguageServerTemplateUpdate.of(withoutTemplate));
        assertTrue(TemplateUpdates.findOutdated().stream()
                .noneMatch(update -> update.getServerId().equals(removed.getId())
                        || update.getServerId().equals(withoutTemplate.getId())));
    }

    public void testTheOutdatedLanguageServersAreNotifiedOncePerStart() {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        var newTemplate = template("0.31.2", "{\n  \"lint\": true,\n  \"format\": true\n}");
        useTemplate(newTemplate);
        var outdated = server(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION);
        var upToDate = server(LanguageServerTemplateBase.of(newTemplate), CONFIGURATION);
        var checked = new AtomicBoolean();

        var notifications = TemplateUpdateActivity.notifyOnce(getProject(), checked);
        notified.addAll(notifications);

        assertEquals(1, notifications.stream()
                .filter(notification -> notification.getContent().contains(outdated.getDisplayName()))
                .count());
        assertTrue(TemplateUpdates.findOutdated().stream()
                .noneMatch(update -> update.getServerId().equals(upToDate.getId())));
        assertEmpty("once per start of the IDE, not for each opened project",
                TemplateUpdateActivity.notifyOnce(getProject(), checked));
    }

    public void testApplyMergesTheValuesAndSavesThemWhenNothingConflicts() {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        var newTemplate = template("0.31.2", "{\n  \"lint\": true,\n  \"format\": true\n}");
        newTemplate.setClientConfiguration("{\n  \"trace\": \"off\",\n  \"timeout\": 5\n}");
        useTemplate(newTemplate);
        var server = server(LanguageServerTemplateBase.of(oldTemplate), "{\n  \"lint\": false\n}");
        var notification = notification(server);

        fire(notification, "template.update.action.apply");

        assertEmpty("nothing conflicts, so no merge window", mergeWindows.getShown());
        assertJson("{\"lint\": false, \"format\": true}", configuration(server));
        assertJson("{\"trace\": \"off\", \"timeout\": 5}", settings(server).getClientConfigurationContent());
        assertJson("{\"trace\": \"off\", \"timeout\": 5}", server.getClientConfigurationContent());
        assertNewBase(server, "0.31.2");
        assertTrue(notification.isExpired());
        assertTrue(notified.stream().anyMatch(n -> n.getContent().equals(LanguageServerBundle.message(
                "template.update.applied", "Test server", "Template server"))));
        assertFalse(update(server).isOutdated());
    }

    public void testApplyMergesTheMappingsWhole() {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        var newTemplate = template("0.31.2", CONFIGURATION);
        newTemplate.addLanguageMapping(ServerMappingSettings.createLanguageMappingSettings("TEXT", "plaintext"));
        useTemplate(newTemplate);
        var server = server(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION);

        fire(notification(server), "template.update.action.apply");

        assertEquals(ServerMappingSettings.toTemplateJson(ServerMappingsPanel.getMappingsOf(newTemplate)),
                ServerMappingSettings.toTemplateJson(settings(server).getMappings()));
        assertNewBase(server, "0.31.2");
    }

    public void testApplyShowsOnlyTheValuesWhichConflictInTheMergeWindow() {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        var newTemplate = template("0.31.2", "{\n  \"lint\": \"warn\"\n}");
        newTemplate.setClientConfiguration("{\n  \"trace\": \"messages\"\n}");
        useTemplate(newTemplate);
        var server = server(LanguageServerTemplateBase.of(oldTemplate), "{\n  \"lint\": false\n}");
        mergeWindows.thenResolve("{\n  \"lint\": \"error\"\n}");

        fire(notification(server), "template.update.action.apply");

        assertEquals(1, mergeWindows.getShown().size());
        var window = mergeWindows.getShown().get(0);
        assertEquals(LanguageServerBundle.message("template.update.merge.title", "Test server",
                LanguageServerBundle.message("template.compare.part.configuration")), window.title());
        assertEquals(List.of(
                LanguageServerBundle.message("language.server.compare.with.template.server", "Test server"),
                LanguageServerBundle.message("template.update.merge.base", "Template server", "Test server"),
                LanguageServerBundle.message("template.update.merge.template.release", "Template server", "0.31.2")),
                window.titles());
        assertEquals(List.of("{\n  \"lint\": false\n}", CONFIGURATION, "{\n  \"lint\": \"warn\"\n}"), window.texts());
        assertEquals("{\n  \"lint\": \"error\"\n}", configuration(server));
        assertJson("the value without a conflict is merged too", "{\"trace\": \"messages\"}",
                settings(server).getClientConfigurationContent());
        assertNewBase(server, "0.31.2");
    }

    public void testCancellingAMergeWindowSavesNothing() {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        var newTemplate = template("0.31.2", "{\n  \"lint\": \"warn\"\n}");
        newTemplate.setClientConfiguration("{\n  \"trace\": \"messages\"\n}");
        useTemplate(newTemplate);
        var base = LanguageServerTemplateBase.of(oldTemplate);
        var server = server(base, "{\n  \"lint\": false\n}");
        var notification = notification(server);
        mergeWindows.thenCancel();

        fire(notification, "template.update.action.apply");

        assertEquals("{\n  \"lint\": false\n}", configuration(server));
        assertEquals(CLIENT_CONFIGURATION, settings(server).getClientConfigurationContent());
        assertSame(base, settings(server).getTemplateBase());
        assertFalse("the user may update later", notification.isExpired());
        assertTrue(update(server).isOutdated());
    }

    public void testCancellingTheSecondMergeWindowSavesNothingOfTheFirst() {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        var newTemplate = template("0.31.2", "{\n  \"lint\": true,\n  \"format\": true\n}");
        newTemplate.setClientConfiguration("{\n  \"trace\": \"messages\"\n}");
        useTemplate(newTemplate);
        var base = LanguageServerTemplateBase.of(oldTemplate);
        var server = server(base, CONFIGURATION);
        var notification = notification(server);
        mergeWindows.thenAcceptTemplate().thenCancel();

        fire(notification, "template.update.action.showChanges");

        assertEquals(2, mergeWindows.getShown().size());
        assertEquals("what the first window accepted isn't saved", CONFIGURATION, configuration(server));
        assertEquals(CLIENT_CONFIGURATION, settings(server).getClientConfigurationContent());
        assertSame(base, settings(server).getTemplateBase());
        assertFalse("the user may update later", notification.isExpired());
    }

    public void testAMergeResultWhichIsNotValidJsonSavesNothing() {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        var newTemplate = template("0.31.2", "{\n  \"lint\": true,\n  \"format\": true\n}");
        newTemplate.setClientConfiguration("{\n  \"trace\": \"messages\"\n}");
        useTemplate(newTemplate);
        var base = LanguageServerTemplateBase.of(oldTemplate);
        var server = server(base, CONFIGURATION);
        var notification = notification(server);
        // The user takes the configuration of the template, and leaves the client configuration broken
        mergeWindows.thenAcceptTemplate().thenResolve("{");

        fire(notification, "template.update.action.showChanges");

        assertEquals(2, mergeWindows.getShown().size());
        assertEquals("nothing is saved, not even the valid value", CONFIGURATION, configuration(server));
        assertEquals(CLIENT_CONFIGURATION, settings(server).getClientConfigurationContent());
        assertSame(base, settings(server).getTemplateBase());
        assertSame(base, server.getTemplateBase());
        assertTrue(update(server).isOutdated());
        assertFalse("the user may update later", notification.isExpired());
        String error = LanguageServerBundle.message("template.update.failed", "Test server",
                LanguageServerBundle.message("template.update.invalidJson",
                        LanguageServerBundle.message("template.compare.part.clientConfiguration")));
        assertTrue(notified.stream().anyMatch(n -> n.getType() == NotificationType.ERROR
                && n.getContent().equals(error)));
    }

    public void testShowChangesShowsEachValueWhichTheTemplateChanged() {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        var newTemplate = template("0.31.2", "{\n  \"lint\": true,\n  \"format\": true\n}");
        newTemplate.setClientConfiguration("{\n  \"trace\": \"messages\"\n}");
        useTemplate(newTemplate);
        var server = server(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION);
        var notification = notification(server);
        mergeWindows.thenResolve("{\n  \"lint\": true,\n  \"format\": false\n}").thenAcceptTemplate();

        fire(notification, "template.update.action.showChanges");

        // In the order of the tabs of the settings page
        assertEquals(List.of(
                        LanguageServerBundle.message("template.update.merge.title", "Test server",
                                LanguageServerBundle.message("template.compare.part.configuration")),
                        LanguageServerBundle.message("template.update.merge.title", "Test server",
                                LanguageServerBundle.message("template.compare.part.clientConfiguration"))),
                mergeWindows.getShown().stream().map(FakeMergeWindows.Shown::title).toList());
        assertEquals("{\n  \"lint\": true,\n  \"format\": false\n}", configuration(server));
        assertEquals("{\n  \"trace\": \"messages\"\n}", settings(server).getClientConfigurationContent());
        assertNewBase(server, "0.31.2");
        assertTrue(notification.isExpired());
    }

    public void testALanguageServerWithoutABaseGetsTheMergeWindowButNoApply() {
        // As one created by an LSP4IJ before 0.31.0: what the template changed since is unknown, so the window shows
        // the language server with the keys of the template which it lacks
        useTemplate(template("0.31.2", "{\n  \"lint\": true,\n  \"format\": true\n}"));
        var server = server(null, "{\n  \"lint\": false\n}");
        var update = update(server);
        assertTrue(update.isOutdated());
        assertEquals("it is told only of a release after 0.31.0, which it names", "0.31.2", update.getUpdatedIn());
        var notification = notification(server);
        assertEquals(List.of(LanguageServerBundle.message("template.update.action.showChanges"),
                        LanguageServerBundle.message("template.update.action.ignore")),
                actionTexts(notification));
        mergeWindows.thenAcceptTemplate();

        fire(notification, "template.update.action.showChanges");

        assertEquals(1, mergeWindows.getShown().size());
        var window = mergeWindows.getShown().get(0);
        assertEquals(List.of(
                        LanguageServerBundle.message("language.server.compare.with.template.server", "Test server"),
                        LanguageServerBundle.message("language.server.compare.with.template.server", "Test server"),
                        LanguageServerBundle.message("template.update.merge.missingKeys", "Test server",
                                "Template server")),
                window.titles());
        assertEquals("{\n  \"lint\": false\n}", window.texts().get(0));
        assertEquals("the base is the language server's own value", "{\n  \"lint\": false\n}", window.texts().get(1));
        assertJson("{\"lint\": false, \"format\": true}", window.texts().get(2));
        assertJson("{\"lint\": false, \"format\": true}", configuration(server));
        assertNewBase(server, "0.31.2");
    }

    public void testShowChangesOfAnAstroServerFromBeforeLsp4ij0310GivesItTheWholeInstallerOfItsTemplate() {
        // The run of the installer of LSP4IJ 0.30.3. The template's runs npm init first, and the npm install, which
        // names typescript@6, in its onSuccess, where the old configureServer would come first, and run alone (#2894)
        String oldInstaller = """
                {
                  "id": "astro-ls",
                  "name": "Astro Language Server",
                  "executeOnStartServer": false,
                  "properties": {
                    "workingDir" : "$USER_HOME$/.lsp4ij/lsp/astro-ls/node_modules"
                  },
                  "run": {
                    "exec": {
                      "name": "Install Astro Language Server",
                      "workingDir": "${workingDir}",
                      "command": {
                        "windows": "npm.cmd install @astrojs/language-server prettier-plugin-astro typescript --force",
                        "default": "npm install @astrojs/language-server prettier-plugin-astro typescript --force"
                      },
                      "onSuccess": {
                        "configureServer": {
                          "name": "Configure Astro Language Server command",
                          "command": {
                            "windows": "\\"${workingDir}/.bin/astro-ls.cmd\\" --stdio",
                            "default": "\\"${workingDir}/.bin/astro-ls\\" --stdio"
                          },
                          "update": true
                        }
                      }
                    }
                  }
                }
                """;
        var template = LanguageServerTemplateManager.getInstance().findTemplateById("astro-ls");
        assertNotNull(template);
        assertNotNull(template.getInstallerConfiguration());
        var server = server("astro-ls", null, "{}", oldInstaller);
        assertTrue(update(server).isOutdated());
        var changed = update(server).getChangedValues();
        changed.forEach(value -> mergeWindows.thenAcceptTemplate());

        fire(notification(server), "template.update.action.showChanges");

        var window = mergeWindows.getShown().get(mergeWindows.getShown().size() - 1);
        assertEquals("the installer is the last value", LanguageServerBundle.message("template.update.merge.title",
                "Test server", LanguageServerBundle.message("template.compare.part.installer")), window.title());
        assertEquals(LanguageServerBundle.message("template.update.merge.template.release", template.getName(),
                template.getLastChanged()), window.titles().get(2));
        assertJson(oldInstaller, window.texts().get(0));
        assertJson(template.getInstallerConfiguration(), window.texts().get(2));
        assertJson(template.getInstallerConfiguration(), settings(server).getInstallerConfigurationContent());
        assertNewBase(server, template.getLastChanged());
    }

    public void testALanguageServerWithoutABaseWhichHasEachKeyOfItsTemplateIsNotOutdated() {
        useTemplate(template("0.31.2", "{\n  \"lint\": true\n}"));

        assertFalse(update(server(null, "{\n  \"lint\": false\n}")).isOutdated());
    }

    public void testIgnoreThisVersionOffersNoUpdateUntilTheTemplateChangesAgain() {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        useTemplate(template("0.31.2", "{\n  \"lint\": true,\n  \"format\": true\n}"));
        var server = server(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION);
        var notification = notification(server);

        fire(notification, "template.update.action.ignore");

        assertTrue(notification.isExpired());
        assertEquals("0.31.2", server.getIgnoredTemplateVersion());
        assertEquals("0.31.2", settings(server).getIgnoredTemplateVersion());
        assertFalse(update(server).isOutdated());
        assertEquals("nothing is saved", CONFIGURATION, configuration(server));

        // As the settings of the IDE write it, and read it when the IDE starts
        var element = XmlSerializer.serialize(settings(server), new SkipDefaultsSerializationFilter());
        var loaded = XmlSerializer.deserialize(element, UserDefinedLanguageServerItemSettings.class);
        assertEquals("0.31.2", loaded.getIgnoredTemplateVersion());

        useTemplate(template("0.31.3", "{\n  \"lint\": true,\n  \"format\": true,\n  \"fix\": true\n}"));
        assertTrue("a later change of the template is offered", update(server).isOutdated());
    }

    public void testAnUpdateClearsTheIgnoredVersion() {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        useTemplate(template("0.31.2", "{\n  \"lint\": true,\n  \"format\": true\n}"));
        var server = server(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION);
        fire(notification(server), "template.update.action.ignore");

        // As Compare with template, or a notification shown before Ignore, which still offers Apply
        fire(notification(server), "template.update.action.apply");

        assertNull(server.getIgnoredTemplateVersion());
        assertNull(settings(server).getIgnoredTemplateVersion());
        assertNewBase(server, "0.31.2");
    }

    public void testSettingsWhichChangedWhileAMergeWindowShowedSaveNothingOfTheUpdate() {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        var newTemplate = template("0.31.2", "{\n  \"lint\": \"warn\"\n}");
        newTemplate.setClientConfiguration("{\n  \"trace\": \"messages\"\n}");
        useTemplate(newTemplate);
        var server = server(LanguageServerTemplateBase.of(oldTemplate), "{\n  \"lint\": false\n}");
        var notification = notification(server);
        // The merge window of the conflict stays open, beside the IDE
        mergeWindows.thenHold();
        fire(notification, "template.update.action.apply");
        assertTrue(mergeWindows.isHolding());

        // Meanwhile, the user changes the client configuration on the settings page, which the update would write over
        // with the template's
        String changed = "{\n  \"trace\": \"verbose\"\n}";
        var settings = settings(server);
        LanguageServersRegistry.getInstance().updateServerDefinition(
                new LanguageServersRegistry.UpdateServerDefinitionRequest(getProject(), server,
                        settings.getServerName(), settings.getServerUrl(), settings.getCommandLine(),
                        settings.getWorkingDir(), settings.getUserEnvironmentVariables(),
                        settings.isIncludeSystemEnvironmentVariables(), settings.getMappings(), changed,
                        settings.getInstallerConfigurationContent(), settings.getWorkspaceFolderStrategyConfiguration(),
                        settings.getTransport()),
                true);
        mergeWindows.resolveHeld("{\n  \"lint\": \"error\"\n}");
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();

        assertJson("the user's change stays", changed, settings(server).getClientConfigurationContent());
        assertEquals("{\n  \"lint\": false\n}", configuration(server));
        assertEquals("0.31.1", settings(server).getTemplateBase().getTemplateVersion());
        assertEquals(List.of(LanguageServerBundle.message("template.update.failed", "Test server",
                        LanguageServerBundle.message("template.update.changedMeanwhile"))),
                notified.stream()
                        .filter(n -> n.getType() == NotificationType.ERROR)
                        .map(Notification::getContent)
                        .toList());
        assertFalse("offered still, to try again", notification.isExpired());
    }

    public void testAnActionOfALanguageServerWhichWasRemovedSavesNothing() {
        var oldTemplate = template("0.31.1", CONFIGURATION);
        useTemplate(template("0.31.2", "{\n  \"lint\": true,\n  \"format\": true\n}"));
        var server = server(LanguageServerTemplateBase.of(oldTemplate), CONFIGURATION);
        var notification = notification(server);
        LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), server);
        servers.remove(server);

        fire(notification, "template.update.action.apply");

        assertTrue(notification.isExpired());
        assertNull(UserDefinedLanguageServerSettings.getInstance().getUserDefinedLanguageServerSettings(server.getId()));
    }

    private static @NotNull LanguageServerTemplate template(@Nullable String lastChanged, @NotNull String configuration) {
        var template = new LanguageServerTemplate();
        template.setId(TEMPLATE_ID);
        template.setName("Template server");
        template.setLastChanged(lastChanged);
        template.setConfiguration(configuration);
        template.setClientConfiguration(CLIENT_CONFIGURATION);
        template.setInstallerConfiguration(INSTALLER);
        template.addFileTypeMapping(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.tus"),
                "tus"));
        return template;
    }

    /**
     * Makes the given template the one of LSP4IJ until the test ends.
     */
    private void useTemplate(@NotNull LanguageServerTemplate template) {
        templates.removeIf(t -> TEMPLATE_ID.equals(t.getId()));
        templates.add(template);
        Disposer.register(getTestRootDisposable(), () -> templates.remove(template));
    }

    private @NotNull UserDefinedLanguageServerDefinition server(@Nullable LanguageServerTemplateBase base,
                                                                @NotNull String configuration) {
        return server(TEMPLATE_ID, base, configuration);
    }

    /**
     * Registers a language server created from the template of the given id, as the New Language Server dialog does,
     * with the given base and configuration, and the other values of the template.
     */
    private @NotNull UserDefinedLanguageServerDefinition server(@Nullable String templateId,
                                                                @Nullable LanguageServerTemplateBase base,
                                                                @NotNull String configuration) {
        return server(templateId, base, configuration, INSTALLER);
    }

    private @NotNull UserDefinedLanguageServerDefinition server(@Nullable String templateId,
                                                                @Nullable LanguageServerTemplateBase base,
                                                                @NotNull String configuration,
                                                                @NotNull String installer) {
        var server = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), templateId, "Test server",
                null, "", "test-server --stdio", null, Map.of(), true, configuration, true, null, null, null,
                CLIENT_CONFIGURATION, installer, null);
        server.setTemplateBase(base);
        var mappings = base != null
                ? ServerMappingsPanel.getMappingsOf(
                base.getMappings().stream().filter(mapping -> mapping.getLanguage() != null).toList(),
                base.getMappings().stream().filter(mapping -> mapping.getLanguage() == null).toList())
                : ServerMappingsPanel.getMappingsOf(template(null, configuration));
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), server, mappings);
        servers.add(server);
        return server;
    }

    private static @NotNull TemplateUpdate update(@NotNull UserDefinedLanguageServerDefinition server) {
        var update = LanguageServerTemplateUpdate.of(server);
        assertNotNull(update);
        return update;
    }

    private @NotNull Notification notification(@NotNull UserDefinedLanguageServerDefinition server) {
        var notification = TemplateUpdates.createNotification(getProject(), update(server));
        notified.add(notification);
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

    private static @NotNull UserDefinedLanguageServerItemSettings settings(
            @NotNull UserDefinedLanguageServerDefinition server) {
        var settings = UserDefinedLanguageServerSettings.getInstance().getUserDefinedLanguageServerSettings(
                server.getId());
        assertNotNull(settings);
        return settings;
    }

    private static @Nullable String configuration(@NotNull UserDefinedLanguageServerDefinition server) {
        var settings = GlobalLanguageServerSettings.getInstance().getLanguageServerSettings(server.getId());
        assertNotNull(settings);
        return settings.getConfigurationContent();
    }

    private static void assertNewBase(@NotNull UserDefinedLanguageServerDefinition server, @NotNull String version) {
        assertEquals(version, settings(server).getTemplateBase().getTemplateVersion());
        assertSame(settings(server).getTemplateBase(), server.getTemplateBase());
    }

    private static void assertJson(@NotNull String expected, @Nullable String actual) {
        assertJson(null, expected, actual);
    }

    private static void assertJson(@Nullable String message, @NotNull String expected, @Nullable String actual) {
        assertNotNull(actual);
        assertEquals(message, JsonParser.parseString(expected), JsonParser.parseString(actual));
    }
}
