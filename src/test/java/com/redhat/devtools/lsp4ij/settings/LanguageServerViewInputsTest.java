/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.settings;

import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.ui.ComponentValidator;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.table.TableView;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerSettings;
import com.redhat.devtools.lsp4ij.launching.ui.UICommandLineUpdater;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedInput;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.settings.ui.CommandLineWidget;
import com.redhat.devtools.lsp4ij.settings.ui.InputsTablePanel;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JLabel;
import javax.swing.JScrollPane;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Tests the inputs of the command of a user-defined language server on its settings page (#2368): the table below
 * the command shows them with their values, an empty required input is an error which Apply refuses, unless the
 * installer sets it, and a value which Apply saves restarts the language server, as a new command does.
 */
public class LanguageServerViewInputsTest extends BasePlatformTestCase {

    private static final String COMMAND = "${input:javahome}/bin/java -jar ${input:installpath} \"--definitions=${input:definitions}\"";
    private static final UserDefinedInput JAVA_HOME = new UserDefinedInput("javahome", "Path to the JDK", false, false);
    private static final UserDefinedInput INSTALL_PATH = new UserDefinedInput("installpath", "Path to the camel-lsp-server JAR", false, true);
    private static final UserDefinedInput DEFINITIONS = new UserDefinedInput("definitions", "Path to globalTypes.d.luau", true, false);

    private UserDefinedLanguageServerDefinition definition;
    private LanguageServerView view;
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
        definition = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), null, "Test server", null,
                null, COMMAND, null, Map.of(), false, null, false, null, null, null, null, null, null);
        definition.setInputs(List.of(JAVA_HOME, INSTALL_PATH, DEFINITIONS));
        definition.setInputValues(Map.of("javahome", "/opt/jdk-21"));
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), definition, List.of());
        LanguageServersRegistry.getInstance().addLanguageServerDefinitionListener(listener);
        view = new LanguageServerView(definition, null, false, getProject());
        view.reset();
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            LanguageServersRegistry.getInstance().removeLanguageServerDefinitionListener(listener);
            Disposer.dispose(view);
            // The light project outlives the test: the settings of the project which it left for its removed language
            // server would apply to the next one of the same name (#2587)
            ProjectLanguageServerSettings.getInstance(getProject()).getState().myState.remove(definition.getId());
            LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), definition);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheTableShowsTheInputsWithTheirValues() {
        var table = table();

        assertTrue(inputs().isVisible());
        assertEquals(3, table.getRowCount());
        assertEquals(JAVA_HOME.description(), table.getValueAt(0, 0));
        assertEquals(LanguageServerBundle.message("language.server.inputs.installer", INSTALL_PATH.description()),
                table.getValueAt(1, 0));
        assertEquals(LanguageServerBundle.message("language.server.inputs.optional", DEFINITIONS.description()),
                table.getValueAt(2, 0));
        assertEquals("/opt/jdk-21", table.getValueAt(0, 1));
        assertEquals("", table.getValueAt(1, 1));
        assertFalse(view.isModified());
    }

    public void testAnEmptyRequiredInputIsAnErrorWhichApplyRefuses() {
        table().setValueAt("", 0, 1);

        String error = LanguageServerBundle.message("language.server.validation.input.empty", JAVA_HOME.description());
        assertEquals(error, validationInfo(table()).message);
        assertFalse(validationInfo(table()).warning);
        assertTrue("Apply is enabled", view.isModified());
        try {
            view.apply();
            fail("apply() saved an empty required input");
        } catch (ConfigurationException e) {
            assertEquals(error, e.getLocalizedMessage());
        }
        assertEquals(Map.of("javahome", "/opt/jdk-21"), settings().getInputValues());

        table().setValueAt("/opt/jdk-17", 0, 1);
        assertNull(validationInfo(table()));
    }

    public void testAValueWhichApplySavesRestartsTheLanguageServerAsANewCommandDoes() throws ConfigurationException {
        table().setValueAt("/opt/jdk-17", 0, 1);
        table().setValueAt("$USER_HOME$/luau/globalTypes.d.luau", 2, 1);

        assertTrue(view.isModified());
        view.apply();

        var values = Map.of("javahome", "/opt/jdk-17", "definitions", "$USER_HOME$/luau/globalTypes.d.luau");
        assertEquals(values, settings().getInputValues());
        assertEquals(values, definition.getInputValues());
        assertEquals("The command keeps its inputs", COMMAND, settings().getCommandLine());
        assertFalse(view.isModified());
        assertEquals(1, changes.size());
        assertTrue("A new value restarts the language server", changes.get(0).commandChanged);
    }

    public void testAnInputWhichTheInstallerSetsOrWhichTheCommandDoesNotTakeMayStayEmpty() throws ConfigurationException {
        // installpath, set by the installer, is empty already
        commandLine().setText("/opt/jdk-21/bin/java -jar ${input:installpath}");
        table().setValueAt("", 0, 1);

        assertNull(validationInfo(table()));
        view.apply();
        assertEquals(Map.of(), settings().getInputValues());
    }

    public void testApplyRefusesTheEditsOfThePageWithAnUpdateOfAnInstallerWhichAreInvalidTogether() throws Exception {
        // The command doesn't take the JDK, whose input may then stay empty
        String withoutJavaHome = "/opt/jdk-21/bin/java -jar ${input:installpath}";
        definition.setCommandLine(withoutJavaHome);
        settings().setCommandLine(withoutJavaHome);
        view.reset();
        table().setValueAt("", 0, 1);
        assertNull(validationInfo(table()));
        // An installer saves a command which takes the JDK, after the page synced, and before it saves
        var installed = new CountDownLatch(1);
        view.setBeforeApplyServerDefinitionCommit(() -> {
            var installer = new Thread(() -> {
                new UICommandLineUpdater(definition, getProject()).setCommandLine(COMMAND);
                installed.countDown();
            }, "Installer");
            installer.start();
            try {
                assertTrue(installed.await(10, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        });

        try {
            view.apply();
            fail("apply() saved the command of the installer with the empty input which it takes (#2657)");
        } catch (ConfigurationException e) {
            assertEquals(LanguageServerBundle.message("language.server.validation.input.empty", JAVA_HOME.description()),
                    e.getLocalizedMessage());
        }
        assertEquals("the page shows the update of the installer", COMMAND, view.getCommandLine());
        assertEquals("the installer saved its command", COMMAND, settings().getCommandLine());
        assertEquals("the page saved nothing", Map.of("javahome", "/opt/jdk-21"), settings().getInputValues());
        assertTrue("the edit of the input is still to apply", view.isModified());

        // Once the user fills the input, Apply saves it with the command of the installer
        view.setBeforeApplyServerDefinitionCommit(null);
        table().setValueAt("/opt/jdk-25", 0, 1);
        view.apply();
        assertEquals(COMMAND, settings().getCommandLine());
        assertEquals("/opt/jdk-25", settings().getInputValues().get("javahome"));
        assertFalse(view.isModified());
    }

    public void testTheInputsOfALanguageServerWhichRunsAlreadyAreNeitherShownNorChecked() throws ConfigurationException {
        table().setValueAt("", 0, 1);
        var running = new UserDefinedTransport(UserDefinedTransport.Mode.ATTACH, null, 6005);

        view.setTransport(running);

        assertFalse(inputs().isVisible());
        view.apply();
        assertEquals(running, settings().getTransport());
    }

    public void testThePreviewOfTheCommandHasTheValuesOfTheInputs() {
        table().setValueAt("/opt/camel/camel-lsp-server.jar", 1, 1);

        // The optional input which is empty is left out with its argument
        assertEquals("/opt/jdk-21/bin/java -jar /opt/camel/camel-lsp-server.jar", preview().getToolTipText());
    }

    private @NotNull InputsTablePanel inputs() {
        return UIUtil.findComponentOfType(view.getComponent(), InputsTablePanel.class);
    }

    private @NotNull TableView<?> table() {
        return inputs().getTable();
    }

    private @NotNull CommandLineWidget commandLine() {
        return UIUtil.findComponentOfType(view.getComponent(), CommandLineWidget.class);
    }

    /**
     * Returns the label below the command, which previews it with its inputs and macros resolved.
     */
    private @NotNull JLabel preview() {
        return UIUtil.findComponentsOfType(view.getComponent(), JLabel.class).stream()
                .filter(label -> label.getLabelFor() instanceof JScrollPane scrollPane
                        && scrollPane.getViewport().getView() instanceof CommandLineWidget)
                .findFirst()
                .orElseThrow(() -> new AssertionError("No preview of the command"));
    }

    private static @Nullable ValidationInfo validationInfo(@NotNull TableView<?> table) {
        return ComponentValidator.getInstance(table)
                .map(ComponentValidator::getValidationInfo)
                .orElse(null);
    }

    private UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings settings() {
        return UserDefinedLanguageServerSettings.getInstance().getUserDefinedLanguageServerSettings(definition.getId());
    }
}
