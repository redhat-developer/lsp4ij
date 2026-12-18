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
package com.redhat.devtools.lsp4ij.project;

import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.installation.ServerInstallationStatus;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerStore;
import com.redhat.devtools.lsp4ij.launching.ui.UICommandLineUpdater;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedInput;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerInstaller;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * The values of a language server of a project which belong to this machine, the values of its inputs and whether its
 * installer has run, are those of its registration (#2588): a task of a language server which was replaced by another
 * one of its id, as when its folder is read again, sets none of the values of the other one.
 */
public class ProjectLanguageServerLocalValuesTest extends ProjectLanguageServersTestCase {

    public void testAnInputWhichTheInstallerOfAReplacedLanguageServerSetsIsNotOneOfTheLanguageServerWhichReplacedIt() {
        var servers = ProjectLanguageServers.getInstance(getProject());
        String serverId = UUID.randomUUID().toString();
        var replaced = registerProjectServer(withInput(serverId, "replaced"));
        var installer = new UICommandLineUpdater(replaced, getProject());
        // Replaced while its installer runs
        servers.unregister(replaced);
        projectServers.remove(replaced);
        var replacement = registerProjectServer(withInput(serverId, "replacement"));

        assertTrue(installer.setInput("tool", "/installed/tool"));
        // The command line which the installer writes later, which goes to no folder
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();

        assertEquals("the language server which replaced it must not take the input of another one", Map.of(),
                UserDefinedLanguageServerStore.of(replacement).localValues().getInputValues(serverId));
        assertEquals(Map.of(), replacement.getInputValues());
    }

    public void testTheInstallOfAReplacedLanguageServerIsNotOneOfTheLanguageServerWhichReplacedIt() {
        var servers = ProjectLanguageServers.getInstance(getProject());
        String serverId = UUID.randomUUID().toString();
        var replaced = registerProjectServer(newProjectServer(getProject(), model(serverId, PATTERN),
                folder(getProject(), "replaced"), newMockServer()));
        var installer = new Installer(replaced);
        var installation = new CompletableFuture<ServerInstallationStatus>();
        installer.run(installation);
        // Replaced while its installer runs
        servers.unregister(replaced);
        projectServers.remove(replaced);
        var replacement = registerProjectServer(newProjectServer(getProject(), model(serverId, PATTERN),
                folder(getProject(), "replacement"), newMockServer()));

        installation.complete(ServerInstallationStatus.INSTALLED);

        assertFalse("the language server which replaced it must still install",
                UserDefinedLanguageServerStore.of(replacement).localValues().isInstallAlreadyDone(serverId));
    }

    public void testTheInstallOfALanguageServerIsItsOwn() {
        String serverId = UUID.randomUUID().toString();
        var projectServer = registerProjectServer(newProjectServer(getProject(), model(serverId, PATTERN),
                folder(getProject(), "installed"), newMockServer()));
        var installation = new CompletableFuture<ServerInstallationStatus>();
        new Installer(projectServer).run(installation);

        installation.complete(ServerInstallationStatus.INSTALLED);

        assertTrue(UserDefinedLanguageServerStore.of(projectServer).localValues().isInstallAlreadyDone(serverId));
    }

    private @NotNull ProjectUserDefinedLanguageServerDefinition withInput(@NotNull String serverId,
                                                                          @NotNull String folderName) {
        return newProjectServer(getProject(), model(serverId, PATTERN).toBuilder()
                .inputs(List.of(new UserDefinedInput("tool", "Tool", false, false)))
                .build(), folder(getProject(), folderName), newMockServer());
    }

    /**
     * The installer of a language server, whose installation the test ends.
     */
    private static final class Installer extends UserDefinedLanguageServerInstaller {

        Installer(@NotNull LanguageServerDefinition definition) {
            super(definition);
        }

        void run(@NotNull CompletableFuture<ServerInstallationStatus> installation) {
            execute(installation);
        }
    }
}
