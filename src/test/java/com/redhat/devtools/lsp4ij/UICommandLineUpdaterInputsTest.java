/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij;

import com.intellij.testFramework.LightPlatformTestCase;
import com.redhat.devtools.lsp4ij.launching.UserDefinedInputSettings;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerSettings;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings;
import com.redhat.devtools.lsp4ij.launching.ui.UICommandLineUpdater;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedInput;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Tests the input which an installer sets with {@code "setInput"}, for a user-defined language server (#2368): the
 * language server and its settings get the value, and its command stays as the user changed it, which
 * {@code "configureServer"} would overwrite.
 */
public class UICommandLineUpdaterInputsTest extends LightPlatformTestCase {

    private static final String SERVER_ID = "installer-inputs-test";
    // The user added -Xmx2g to the command of the template
    private static final String COMMAND = "java -Xmx2g -jar ${input:installpath}";
    private static final String INSTALLED = "$USER_HOME$/.lsp4ij/lsp/camel-lsp-server/camel-lsp-server.jar";

    private UserDefinedLanguageServerItemSettings settings;
    private UserDefinedLanguageServerDefinition definition;
    private final List<LanguageServerDefinitionListener.LanguageServerChangedEvent> changes = new ArrayList<>();
    private final LanguageServerDefinitionListener listener = new LanguageServerDefinitionListener() {
        @Override
        public void handleAdded(@NotNull LanguageServerAddedEvent event) {
        }

        @Override
        public void handleRemoved(@NotNull LanguageServerRemovedEvent event) {
        }

        @Override
        public void handleChanged(@NotNull LanguageServerChangedEvent event) {
            if (event.serverDefinition == definition) {
                changes.add(event);
            }
        }
    };

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        LanguageServersRegistry.getInstance().addLanguageServerDefinitionListener(listener);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            LanguageServersRegistry.getInstance().removeLanguageServerDefinitionListener(listener);
            UserDefinedLanguageServerSettings.getInstance().removeServerDefinition(SERVER_ID);
        } finally {
            super.tearDown();
        }
    }

    public void testTheInstallerSetsAnInputAndTheCommandOfTheUserStays() {
        var updater = updater();

        assertTrue(updater.setInput("installpath", INSTALLED));

        assertEquals(Map.of("installpath", INSTALLED), definition.getInputValues());
        assertEquals(Map.of("installpath", INSTALLED), settings.getInputValues());
        assertEquals(COMMAND, definition.getCommandLine());
        assertEquals(COMMAND, settings.getCommandLine());
        // as for a command which the installer sets, so that the settings show it
        assertEquals(1, changes.size());
        assertEquals(LanguageServerDefinitionListener.LanguageServerDefinitionEvent.UpdatedBy.INSTALLER,
                changes.get(0).getUpdatedBy());
        assertTrue(changes.get(0).commandChanged);
    }

    public void testTheSameValueAgainChangesNothing() {
        var updater = updater();
        assertTrue(updater.setInput("installpath", INSTALLED));

        assertTrue(updater.setInput("installpath", INSTALLED));

        assertEquals(1, changes.size());
    }

    public void testAnInputWhichTheLanguageServerDoesNotHaveIsNotSet() {
        var updater = updater();

        assertFalse(updater.setInput("javahome", "/opt/jdk-21"));

        assertEquals(Map.of(), definition.getInputValues());
        assertEquals(Map.of(), settings.getInputValues());
        assertEmpty(changes);
    }

    private @NotNull UICommandLineUpdater updater() {
        settings = new UserDefinedLanguageServerItemSettings();
        settings.setServerId(SERVER_ID);
        settings.setServerName("Installer inputs test");
        settings.setCommandLine(COMMAND);
        settings.setUserEnvironmentVariables(Map.of());
        settings.setInputs(UserDefinedInputSettings.toInputSettings(
                List.of(new UserDefinedInput("installpath", "Path to the camel-lsp-server JAR", false, true))));
        UserDefinedLanguageServerSettings.getInstance().setUserDefinedLanguageServerSettings(SERVER_ID, settings);
        definition = LanguageServersRegistry.createUserDefinedServerDefinition(SERVER_ID, settings, null);
        return new UICommandLineUpdater(definition, getProject());
    }
}
