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
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.project;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry.UpdateServerDefinitionRequest;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerSettings;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener.LanguageServerChangedEvent;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.LanguageServerView;
import com.redhat.devtools.lsp4ij.settings.ui.LanguageServerPanel;
import com.redhat.devtools.lsp4ij.ui.ServerIcons;
import com.redhat.devtools.lsp4ij.ui.widget.LanguageServersWidgetItemsProvider;
import kotlin.Unit;
import org.jetbrains.annotations.NotNull;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The icon which the user gives a language server of the IDE, or one which a project shares, is stored with it, is
 * shown, and comes with its export and its template (#3081).
 */
public class ServerIconStorageTest extends ProjectLanguageServersTestCase {

    private final List<LanguageServerView> views = new ArrayList<>();
    private String icon;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        icon = ServerIcons.fromImage(svg("#ff0000").getBytes(StandardCharsets.UTF_8));
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            views.forEach(Disposer::dispose);
            NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            views.clear();
            super.tearDown();
        }
    }

    public void testTheSettingsPageGivesALanguageServerOfTheIdeAnIcon() throws Exception {
        var server = addIdeServer(UUID.randomUUID().toString(), "Icon server");
        var changes = new CopyOnWriteArrayList<LanguageServerChangedEvent>();
        var listener = recorder(changes);
        LanguageServersRegistry.getInstance().addLanguageServerDefinitionListener(listener);
        try {
            assertSame(AllIcons.Webreferences.Server, server.getIcon());
            var view = newView(server);
            assertFalse(view.isModified());

            panel(view).getServerIconField().change(icon);
            assertTrue(view.isModified());
            view.apply();

            assertFalse(view.isModified());
            assertEquals(icon, storedIcon(server));
            assertNotSame(AllIcons.Webreferences.Server, server.getIcon());
            assertSame("the icon is loaded once", server.getIcon(), server.getIcon());
            assertStartsNothingAgain(changes);

            // Back to the default icon
            panel(view).getServerIconField().change(null);
            assertTrue(view.isModified());
            view.apply();
            assertNull(storedIcon(server));
            assertSame(AllIcons.Webreferences.Server, server.getIcon());
        } finally {
            LanguageServersRegistry.getInstance().removeLanguageServerDefinitionListener(listener);
        }
    }

    public void testTheStatusBarShowsTheNewIcon() {
        var ideServer = addIdeServer(UUID.randomUUID().toString(), "Icon server");
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        var updates = new AtomicInteger();
        new LanguageServersWidgetItemsProvider().registerWidgetUpdaters(getProject(), getTestRootDisposable(), () -> {
            updates.incrementAndGet();
            return Unit.INSTANCE;
        });

        for (var server : List.of(ideServer, projectServer)) {
            int before = updates.get();
            LanguageServersRegistry.getInstance().updateServerDefinition(request(server, icon), true);
            PlatformTestUtil.waitWithEventsDispatching("The icon must update the widget", () -> updates.get() > before,
                    30);
        }
    }

    public void testAnotherUpdateKeepsTheIcon() {
        var server = addIdeServer(UUID.randomUUID().toString(), "Icon server");
        update(server, icon);

        update(server, null);

        assertEquals(icon, storedIcon(server));
        assertEquals(icon, server.getCustomIcon());
    }

    public void testALanguageServerOfAProjectHasItsIconInItsFolder() throws Exception {
        var server = registerProjectServer(UUID.randomUUID().toString());
        var changes = new CopyOnWriteArrayList<LanguageServerChangedEvent>();
        ProjectLanguageServers.getInstance(getProject()).addLanguageServerDefinitionListener(recorder(changes));
        Path file = server.getFolder().resolve("icon.svg");
        var view = newView(server);

        panel(view).getServerIconField().change(icon);
        assertTrue(view.isModified());
        view.apply();

        assertFalse(view.isModified());
        assertEquals(icon, Files.readString(file));
        assertNotSame(AllIcons.Webreferences.Server, server.getIcon());
        assertStartsNothingAgain(changes);
        var folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(server.getFolder());
        assertEquals(icon, new LanguageServerFolderReader().read(folder).icon());

        panel(view).getServerIconField().change(null);
        view.apply();
        assertFalse("the default icon leaves no file", Files.exists(file));
        assertSame(AllIcons.Webreferences.Server, server.getIcon());
    }

    public void testAnImageWhichCantBeShownLeavesTheLanguageServerOfAFolder() throws Exception {
        var folder = templateFolder(Map.of("icon.svg", "<<<<<<< no image".getBytes(StandardCharsets.UTF_8)));

        var model = new LanguageServerFolderReader().read(
                LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folder));
        var server = newProjectServer(getProject(), model, folder, newMockServer());

        assertEquals("<<<<<<< no image", model.icon());
        assertSame(AllIcons.Webreferences.Server, server.getIcon());
    }

    public void testAnExportHasTheIcon() {
        var server = addIdeServer(UUID.randomUUID().toString(), "Icon server");
        assertFalse(LanguageServerFolderWriter.export(ProjectLanguageServerModel.of(server)).files()
                .containsKey("icon.svg"));

        update(server, icon);

        assertEquals(icon, LanguageServerFolderWriter.export(ProjectLanguageServerModel.of(server)).get("icon.svg"));
    }

    public void testATemplateHasAnSvgOrAPngIcon() throws Exception {
        byte[] svg = svg("#00ff00").getBytes(StandardCharsets.UTF_8);
        var png = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB), "png", png);

        assertEquals(ServerIcons.fromImage(svg), iconOfTemplate(Map.of("icon.svg", svg)));
        assertEquals(ServerIcons.fromImage(png.toByteArray()), iconOfTemplate(Map.of("icon.png", png.toByteArray())));
        assertEquals("the SVG image comes first", ServerIcons.fromImage(svg),
                iconOfTemplate(Map.of("icon.svg", svg, "icon.png", png.toByteArray())));
        assertNull(iconOfTemplate(Map.of()));
        assertNull("the template is loaded all the same", iconOfTemplate(Map.of("icon.png", new byte[]{1, 2, 3})));
    }

    private String iconOfTemplate(@NotNull Map<String, byte[]> files) throws IOException {
        var template = LanguageServerTemplateManager.getInstance().importServerTemplate(
                LocalFileSystem.getInstance().refreshAndFindFileByNioFile(templateFolder(files)));
        assertNotNull(template);
        assertEquals("Icon template", template.getName());
        return template.getIcon();
    }

    private @NotNull Path templateFolder(@NotNull Map<String, byte[]> files) throws IOException {
        Path folder = folder(getProject(), "template-" + UUID.randomUUID());
        Files.createDirectories(folder);
        Files.writeString(folder.resolve("template.json"), "{\"name\": \"Icon template\"}");
        for (var file : files.entrySet()) {
            Files.write(folder.resolve(file.getKey()), file.getValue());
        }
        return folder;
    }

    private void update(@NotNull UserDefinedLanguageServerDefinition server, String icon) {
        LanguageServersRegistry.getInstance().updateServerDefinition(request(server, icon), false);
    }

    private @NotNull UpdateServerDefinitionRequest request(@NotNull UserDefinedLanguageServerDefinition server,
                                                           String icon) {
        return new UpdateServerDefinitionRequest(getProject(), server, server.getDisplayName(), null,
                server.getCommandLine(), null, Map.of(), true, mappings(PATTERN), "{}", null, null,
                server.getTransport(), null, icon);
    }

    private static String storedIcon(@NotNull UserDefinedLanguageServerDefinition server) {
        return UserDefinedLanguageServerSettings.getInstance().getUserDefinedLanguageServerSettings(server.getId())
                .getIcon();
    }

    private static @NotNull RecordingListener recorder(@NotNull List<LanguageServerChangedEvent> changes) {
        return new RecordingListener() {
            @Override
            public void handleChanged(@NotNull LanguageServerChangedEvent event) {
                changes.add(event);
            }
        };
    }

    private static void assertStartsNothingAgain(@NotNull List<LanguageServerChangedEvent> changes) {
        assertEquals("the views are told", 1, changes.size());
        var change = changes.get(0);
        assertFalse("command", change.commandChanged);
        assertFalse("working directory", change.workingDirChanged);
        assertFalse("mappings", change.mappingsChanged);
        assertFalse("environment", change.userEnvironmentVariablesChanged);
        assertFalse("system environment", change.includeSystemEnvironmentVariablesChanged);
        assertFalse("client configuration", change.clientConfigurationContentChanged);
        assertFalse("installer", change.installerConfigurationContentChanged);
        assertFalse("workspace folders", change.workspaceFolderStrategyConfigurationChanged);
    }

    private @NotNull LanguageServerView newView(@NotNull UserDefinedLanguageServerDefinition server) {
        var view = new LanguageServerView(server, null, true, getProject());
        views.add(view);
        view.reset();
        return view;
    }

    private static @NotNull LanguageServerPanel panel(@NotNull LanguageServerView view) {
        return view.getLanguageServerPanel();
    }

    private static @NotNull String svg(@NotNull String color) {
        return "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"16\" height=\"16\"><rect width=\"16\" height=\"16\" fill=\""
                + color + "\"/></svg>";
    }
}
