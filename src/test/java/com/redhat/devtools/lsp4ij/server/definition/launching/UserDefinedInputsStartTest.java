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
package com.redhat.devtools.lsp4ij.server.definition.launching;

import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.server.CannotStartProcessException;
import com.redhat.devtools.lsp4ij.server.OSProcessStreamConnectionProvider;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A user-defined language server starts with the values of the inputs of its command, whose macros are expanded, and
 * isn't started while a required input is empty: the start fails with the input which is missing (#2368). Over the
 * standard input and output, over a socket, and for the {@code initialize} task of an installer alike.
 */
public class UserDefinedInputsStartTest extends BasePlatformTestCase {

    private static final UserDefinedInput DEFINITIONS = new UserDefinedInput("definitions", "Path to globalTypes.d.luau", true, false);
    private static final UserDefinedInput DOCS = new UserDefinedInput("docs", "Path to en-us.json", true, false);
    private static final UserDefinedInput INSTALL_PATH = new UserDefinedInput("installpath", "Path to the camel-lsp-server JAR", false, true);
    private static final UserDefinedInput JAVA_HOME = new UserDefinedInput("javahome", "Path to the JDK", false, false);

    public void testTheLanguageServerStartsWithTheValuesOfItsInputs() {
        var definition = definition("luau-lsp lsp \"--definitions=${input:definitions}\" \"--docs=${input:docs}\"",
                DEFINITIONS, DOCS);
        definition.setInputValues(Map.of("definitions", "$USER_HOME$/luau/globalTypes.d.luau"));

        var provider = (OSProcessStreamConnectionProvider) definition.createConnectionProvider(getProject());

        // The macro of the value is expanded, and the argument of the empty optional input is left out
        String home = CommandUtils.resolveCommandLine("$USER_HOME$", getProject());
        assertFalse(home.contains("$"));
        assertEquals(List.of("luau-lsp", "lsp", "--definitions=" + home + "/luau/globalTypes.d.luau"), provider.getCommands());
    }

    public void testAnEmptyRequiredInputRefusesTheStart() {
        var definition = definition("${input:javahome}/bin/java -jar server.jar", JAVA_HOME);

        String expected = LanguageServerBundle.message("language.server.input.empty", JAVA_HOME.description());
        assertEquals(expected, refusal(() -> definition.createConnectionProvider(getProject())));
        // also for the initialize task of an installer
        assertEquals(expected, refusal(() -> definition.getServerStarter().createConnectionProvider(getProject())));
    }

    public void testAnEmptyInputWhichTheInstallerSetsRefusesTheStart() {
        var definition = definition("java -jar ${input:installpath}", INSTALL_PATH);

        assertEquals(LanguageServerBundle.message("language.server.input.empty.installer", INSTALL_PATH.description()),
                refusal(() -> definition.createConnectionProvider(getProject())));

        // Once the installer set it
        assertTrue(definition.setInput("installpath", "/opt/camel/camel-lsp-server.jar"));
        var provider = (OSProcessStreamConnectionProvider) definition.createConnectionProvider(getProject());
        assertEquals(List.of("java", "-jar", "/opt/camel/camel-lsp-server.jar"), provider.getCommands());
    }

    public void testAnInputWhichTheLanguageServerDoesNotHaveRefusesTheStart() {
        var definition = definition("server --config=${input:config}", DEFINITIONS);

        assertEquals(LanguageServerBundle.message("language.server.input.undeclared", "${input:config}"),
                refusal(() -> definition.createConnectionProvider(getProject())));
    }

    public void testALanguageServerWhichLsp4ijStartsOverASocketIsRefusedAlike() {
        for (var mode : List.of(UserDefinedTransport.Mode.START_AND_CONNECT, UserDefinedTransport.Mode.START_AND_ACCEPT)) {
            var definition = definition("${input:javahome}/bin/java -jar server.jar --port=${port}", JAVA_HOME);
            definition.setTransport(new UserDefinedTransport(mode, null, 0));

            assertEquals(mode.getId(), LanguageServerBundle.message("language.server.input.empty", JAVA_HOME.description()),
                    refusal(() -> definition.createConnectionProvider(getProject())));
        }
    }

    public void testALanguageServerWhichRunsAlreadyDoesNotNeedTheInputsOfItsCommand() {
        var definition = definition("${input:javahome}/bin/java -jar server.jar", JAVA_HOME);
        definition.setTransport(new UserDefinedTransport(UserDefinedTransport.Mode.ATTACH, null, 6005));

        assertInstanceOf(definition.createConnectionProvider(getProject()), UserDefinedSocketStreamConnectionProvider.class);
    }

    public void testAnInputWhichTheLanguageServerDoesNotHaveIsNotSet() {
        var definition = definition("server ${input:definitions}", DEFINITIONS);

        assertFalse(definition.setInput("config", "/opt/server/config.json"));
        assertEquals(Map.of(), definition.getInputValues());
    }

    private static @NotNull String refusal(@NotNull Runnable start) {
        try {
            start.run();
        } catch (CannotStartProcessException refused) {
            return refused.getMessage();
        }
        throw new AssertionError("The language server should not start");
    }

    private static @NotNull UserDefinedLanguageServerDefinition definition(@NotNull String commandLine,
                                                                          @NotNull UserDefinedInput... inputs) {
        var definition = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), null, "Server", null,
                null, commandLine, null, Map.of(), false, null, false, null, null, null, null, null, null);
        definition.setInputs(List.of(inputs));
        return definition;
    }
}
