/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.installation.definition.tasks;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.io.NioFiles;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterSettingsRestart;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateBase;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateManager;
import com.redhat.devtools.lsp4ij.dap.settings.ui.UICommandLineUpdater;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerManager;
import org.jetbrains.annotations.NotNull;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * {@code replaceTemplateCommand} of a debug adapter of the IDE, as of a language server: once the IDE started again,
 * the storage of the application has expanded the {@code $USER_HOME$} of the command and of the installer of CodeLLDB,
 * and the settings collapse it back in the command alone (#2384), so that {@code replaceTemplateCommand}, which
 * compares them with their macros expanded (#2775), still gives the debug adapter the command of the file which the
 * check found.
 */
public class ReplaceTemplateCommandOfIdeDebugAdapterAfterRestartTest extends BasePlatformTestCase {

    private static final String TEMPLATE_ID = "codelldb";

    private final List<String> adapterIds = new ArrayList<>();
    private Path serverDist;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // In place of $USER_HOME$/.lsp4ij/dap/codelldb, so that the test doesn't write into the home
        serverDist = Files.createTempDirectory("lsp4ij-codelldb-dist");
        Path adapter = Files.createDirectories(serverDist.resolve("extension").resolve("adapter"));
        Files.createFile(adapter.resolve("codelldb"));
        Files.createFile(adapter.resolve("codelldb.exe"));
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            var manager = DebugAdapterManager.getInstance();
            for (String adapterId : adapterIds) {
                // The one which a restart registered in place of the one which the test added
                var adapter = manager.getDebugAdapterServerById(adapterId);
                if (adapter != null) {
                    manager.removeDebugAdapterServer(adapter);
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
     * template has them, and the check gives the debug adapter the command of the file which it found.
     */
    public void testTheCheckReplacesTheCommandOfTheTemplateOfANewDebugAdapter() {
        var adapter = ideAdapterFromTheTemplate();

        assertTrue("the check passes", check(adapter));

        assertEquals("the command of the file which the check found", foundCommand(), adapter.getCommandLine());
    }

    /**
     * Once the IDE started again, the check still gives the debug adapter, which still has the command of the
     * template, the command of the file which it found.
     */
    public void testTheCheckReplacesTheCommandOfTheTemplateOnceTheIdeStartedAgain() {
        var adapter = DebugAdapterSettingsRestart.restart(ideAdapterFromTheTemplate());
        assertEquals("the debug adapter still has the command of the template, which its settings collapse back",
                template().getProgramArgs(), adapter.getCommandLine());

        assertTrue("the check passes", check(adapter));

        assertEquals("the command of the file which the check found; the templateCommand of the installer is now "
                        + templateCommandOf(Objects.requireNonNull(adapter.getInstallerConfiguration())),
                foundCommand(), adapter.getCommandLine());
    }

    private static @NotNull DAPTemplate template() {
        return Objects.requireNonNull(DAPTemplateManager.getInstance().findTemplateById(TEMPLATE_ID),
                "the template of CodeLLDB");
    }

    /**
     * Adds the debug adapter of the IDE which the New Debug Adapter Server dialog creates from the template, with its
     * command and its installer as the template has them.
     */
    private @NotNull UserDefinedDebugAdapterServerDefinition ideAdapterFromTheTemplate() {
        var template = template();
        var adapter = new UserDefinedDebugAdapterServerDefinition(UUID.randomUUID().toString(), template.getName(),
                template.getProgramArgs(), List.of(), List.of());
        adapter.setInstallerConfiguration(template.getInstallerConfiguration());
        adapter.setTemplateId(TEMPLATE_ID);
        adapter.setTemplateBase(DAPTemplateBase.of(template));
        DebugAdapterManager.getInstance().addDebugAdapterServer(adapter);
        adapterIds.add(adapter.getId());
        return adapter;
    }

    /**
     * Runs the check of the installer of the given debug adapter, as the first debug session of an IDE session does,
     * with the folder of the test as its {@code ${serverDist}}.
     */
    private boolean check(@NotNull UserDefinedDebugAdapterServerDefinition adapter) {
        ServerInstallerDescriptor descriptor = Objects.requireNonNull(adapter.getServerInstallerDescriptor(),
                "the installer of the debug adapter");
        descriptor.addProperty(ServerInstallerDescriptor.SERVER_DIST_PROPERTY, dist());
        var context = new InstallerContext(getProject(), InstallerContext.InstallerAction.CHECK);
        context.setShowNotification(false);
        context.setCommandLineUpdater(new UICommandLineUpdater(adapter));
        return ServerInstallerManager.getInstance().install(descriptor, context);
    }

    private @NotNull String dist() {
        return FileUtil.toSystemIndependentName(serverDist.toString());
    }

    private @NotNull String foundCommand() {
        return "\"" + dist() + "/extension/adapter/" + (SystemInfo.isWindows ? "codelldb.exe" : "codelldb") + "\"";
    }

    /**
     * Returns the {@code templateCommand} of the check of the given installer of CodeLLDB for this OS, as the installer
     * has it.
     */
    private static @NotNull String templateCommandOf(@NotNull String installer) {
        JsonElement templateCommand = JsonParser.parseString(installer).getAsJsonObject()
                .getAsJsonObject("check").getAsJsonObject("fileExists")
                .getAsJsonObject("onSuccess").getAsJsonObject("replaceTemplateCommand")
                .get("templateCommand");
        return templateCommand.getAsJsonObject().get(SystemInfo.isWindows ? "windows" : "default").getAsString();
    }
}
