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
package com.redhat.devtools.lsp4ij.installation;

import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.psi.PsiManager;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The check and the run of the installer of a user-defined language server, which the projects share, run in the
 * directory of the project whose language server starts, as those of a debug adapter do, so that mise and asdf take the
 * version of the project (#2945).
 */
public class InstallerProjectDirectoryTest extends HeavyPlatformTestCase {

    private static final int TIMEOUT = 60;

    private Path projectDir;
    private UserDefinedLanguageServerDefinition definition;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        projectDir = getTempDir().createDir();
        var directory = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectDir);
        assertNotNull(directory);
        PsiTestUtil.addContentRoot(getModule(), directory);
        definition = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), null, "Test server", null,
                null, "never-started-server", null, Map.of(), true, null, false, null, null, null, null, """
                {
                  "name": "Test server",
                  "check": { "exec": { "name": "check", "command": %s } },
                  "run": { "exec": { "name": "run", "command": %s } }
                }""".formatted(command("check"), command("run")), null);
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), definition,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.projectdir"), null)));
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), definition);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheCheckAndTheRunOfAStartRunInTheDirectoryOfTheProject() throws Exception {
        var installer = (LanguageServerInstallerBase) definition.getServerInstaller();
        assertNotNull(installer);
        assertNull(installer.getCommandsProject());

        // A file which asks for its language server
        var file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(
                Files.writeString(projectDir.resolve("test.projectdir"), "text"));
        assertNotNull(file);
        var psiFile = PsiManager.getInstance(getProject()).findFile(file);
        assertNotNull(psiFile);
        LanguageServiceAccessor.getInstance(getProject()).getLanguageServers(psiFile, null, null);

        for (String task : List.of("check", "run")) {
            PlatformTestUtil.waitWithEventsDispatching("The " + task + " must run in the directory of the project",
                    () -> Files.exists(projectDir.resolve(task + ".txt")), TIMEOUT);
        }
        assertSame(getProject(), installer.getCommandsProject());
        installer.setCommandsProject(ProjectManager.getInstance().getDefaultProject());
        assertSame("Another project, which asks later, doesn't change the one of the installation", getProject(),
                installer.getCommandsProject());
        assertNull("The projects still share it, so that it starts the language server in all of them",
                installer.getProject());
        PlatformTestUtil.waitWithEventsDispatching("The installation ends", () -> !installer.isInstallationInProgress(),
                TIMEOUT);
    }

    /**
     * Returns the JSON of a command which writes a file of the given name in the directory where it runs. The check
     * then fails, so that the run follows.
     */
    private static @NotNull String command(@NotNull String task) {
        String separator = SystemInfo.isWindows ? "& " : "; ";
        String write = "echo ran> " + task + ".txt" + ("check".equals(task) ? separator + "exit 1" : "");
        return SystemInfo.isWindows ? "[\"cmd\", \"/c\", \"" + write + "\"]" : "[\"sh\", \"-c\", \"" + write + "\"]";
    }
}
