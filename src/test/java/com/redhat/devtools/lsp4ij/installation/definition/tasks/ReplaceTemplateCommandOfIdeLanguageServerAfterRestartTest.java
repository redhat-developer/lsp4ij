/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.installation.definition.tasks;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.io.NioFiles;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.IdeSettingsRestart;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerManager;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateBase;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import com.redhat.devtools.lsp4ij.launching.ui.UICommandLineUpdater;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import org.jetbrains.annotations.NotNull;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * {@code replaceTemplateCommand} compares the {@code templateCommand} of the installer of a language server of the IDE
 * with its command. Once the IDE started again, the storage of the application has expanded the {@code $USER_HOME$} of
 * both, and the settings collapse it back in the command alone (#2384), so the two are compared with their macros
 * expanded (#2775): the check of the template of Camel, which finds the jar that an earlier LSP4IJ saved with its
 * version, still gives the server the command of that jar, rather than keep the command of the template, whose jar
 * doesn't exist.
 */
public class ReplaceTemplateCommandOfIdeLanguageServerAfterRestartTest extends BasePlatformTestCase {

    private static final String TEMPLATE_ID = "camel-lsp-server";
    // The jar which an LSP4IJ before #1959 saved with its version, which the check of the template finds by its glob
    private static final String VERSIONED_JAR = "camel-lsp-server-1.31.0.jar";

    private final List<String> serverIds = new ArrayList<>();
    private Path serverDist;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // In place of $USER_HOME$/.lsp4ij/lsp/camel-lsp-server, so that the test doesn't write into the home
        serverDist = Files.createTempDirectory("lsp4ij-camel-dist");
        Files.createFile(serverDist.resolve(VERSIONED_JAR));
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            var registry = LanguageServersRegistry.getInstance();
            for (String serverId : serverIds) {
                // The one which a restart registered in place of the one which the test added
                if (registry.getServerDefinition(serverId) instanceof UserDefinedLanguageServerDefinition server) {
                    registry.removeServerDefinition(getProject(), server);
                }
            }
            NioFiles.deleteRecursively(serverDist);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    /**
     * Control: before a restart, the command and the {@code templateCommand} both have {@code $USER_HOME$}, as the
     * template has them, and the check gives the server the command of the jar which it found.
     */
    public void testTheCheckReplacesTheCommandOfTheTemplateOfANewLanguageServer() {
        var server = ideServerFromTheTemplate();

        assertTrue("the check passes", check(server));

        assertEquals("the command of the jar which the check found", foundCommand(), server.getCommandLine());
    }

    /**
     * Once the IDE started again, the check still gives the server, which still has the command of the
     * template, the command of the jar which it found.
     */
    public void testTheCheckReplacesTheCommandOfTheTemplateOnceTheIdeStartedAgain() {
        var server = IdeSettingsRestart.restart(getProject(), ideServerFromTheTemplate());
        assertEquals("the server still has the command of the template, which its settings collapse back",
                template().getProgramArgs(), server.getCommandLine());

        assertTrue("the check passes", check(server));

        assertEquals("the command of the jar which the check found; the templateCommand of the installer is now "
                        + templateCommandOf(server.getInstallerConfigurationContent()),
                foundCommand(), server.getCommandLine());
    }

    private static @NotNull LanguageServerTemplate template() {
        return Objects.requireNonNull(LanguageServerTemplateManager.getInstance().findTemplateById(TEMPLATE_ID),
                "the template of Camel");
    }

    /**
     * Adds the language server of the IDE which the New Language Server dialog creates from the template, with its
     * command and its installer as the template has them.
     */
    private @NotNull UserDefinedLanguageServerDefinition ideServerFromTheTemplate() {
        var template = template();
        var server = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), TEMPLATE_ID,
                template.getName(), null, "", template.getProgramArgs(), null, Map.of(), true, null, true, null,
                null, null, "{}", template.getInstallerConfiguration(), "");
        server.setTemplateBase(LanguageServerTemplateBase.of(template));
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), server, List.of());
        serverIds.add(server.getId());
        return server;
    }

    /**
     * Runs the check of the installer of the given language server, as Check installation does, with the folder of
     * the test as its {@code ${serverDist}}.
     */
    private boolean check(@NotNull UserDefinedLanguageServerDefinition server) {
        ServerInstallerDescriptor descriptor = Objects.requireNonNull(server.getServerInstallerDescriptor(),
                "the installer of the server");
        descriptor.addProperty(ServerInstallerDescriptor.SERVER_DIST_PROPERTY, dist());
        var context = new InstallerContext(getProject(), InstallerContext.InstallerAction.CHECK);
        context.setShowNotification(false);
        context.setCommandLineUpdater(new UICommandLineUpdater(server, getProject()));
        return ServerInstallerManager.getInstance().install(descriptor, context);
    }

    private @NotNull String dist() {
        return FileUtil.toSystemIndependentName(serverDist.toString());
    }

    private @NotNull String foundCommand() {
        return "java -jar \"" + dist() + "/" + VERSIONED_JAR + "\"";
    }

    /**
     * Returns the {@code templateCommand} of the check of the given installer of Camel, as the installer has it.
     */
    private static @NotNull String templateCommandOf(@NotNull String installer) {
        JsonObject task = JsonParser.parseString(installer).getAsJsonObject()
                .getAsJsonObject("check").getAsJsonObject("fileExists")
                .getAsJsonObject("onSuccess").getAsJsonObject("replaceTemplateCommand");
        return task.get("templateCommand").getAsString();
    }
}
