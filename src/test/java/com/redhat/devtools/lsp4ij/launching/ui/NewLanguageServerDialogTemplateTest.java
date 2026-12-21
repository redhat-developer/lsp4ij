/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.launching.ui;

import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.TextFieldWithBrowseButton;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerSettings;
import com.redhat.devtools.lsp4ij.launching.UserDefinedInputSettings;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateBase;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedInput;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.settings.ui.AbstractServerMappingTablePanel;
import com.redhat.devtools.lsp4ij.settings.ui.InputsTablePanel;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import com.redhat.devtools.lsp4ij.templates.ServerTemplate;
import org.jetbrains.annotations.NotNull;

import javax.swing.JComponent;
import java.awt.Component;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The language server which the New Language Server dialog adds from a template has what the template gives, also
 * what the dialog doesn't show: the working directory and the workspace folders. And the inputs of its command, with
 * the values which the user or the installer fills in (#2368).
 */
public class NewLanguageServerDialogTemplateTest extends BasePlatformTestCase {

    private static final String NAME = "Template server";

    public void testTheAddedLanguageServerHasTheWorkingDirectoryOfTheTemplate() {
        var added = add(template -> template.setWorkingDir("$USER_HOME$/.lsp4ij/server"));
        try {
            assertEquals("$USER_HOME$/.lsp4ij/server", added.getWorkingDir());
        } finally {
            remove(added);
        }
    }

    public void testATemplateWhoseNameALanguageServerHasIsLoadedWithANumber() {
        // As a template exported from a language server, imported again (#2770)
        var added = add(template -> {});
        var dialog = new NewLanguageServerDialog(getProject());
        try {
            dialog.loadFromTemplate(template(template -> {}));

            var name = (JBTextField) dialog.getPreferredFocusedComponent();
            assertEquals(NAME + " (2)", name.getText());
            String taken = LanguageServerBundle.messageHtmlBody(
                    "new.language.server.dialog.validation.serverName.taken", NAME);
            assertFalse(dialog.doValidateAll().stream()
                    .anyMatch(problem -> problem.component == name && !problem.warning));

            // A name of another language server, typed, is refused, as the settings page refuses it
            name.setText(NAME);
            assertTrue(dialog.doValidateAll().stream()
                    .anyMatch(problem -> taken.equals(problem.message) && !problem.warning && problem.component == name));
            name.setText(NAME + " (3)");
            assertFalse(dialog.doValidateAll().stream()
                    .anyMatch(problem -> problem.component == name && !problem.warning));
        } finally {
            Disposer.dispose(dialog.getDisposable());
            remove(added);
        }
    }

    public void testATemplateLoadedAfterAnotherGetsNoWorkingDirectoryOfTheOther() {
        var dialog = new NewLanguageServerDialog(getProject());
        dialog.loadFromTemplate(template(template -> template.setWorkingDir("$USER_HOME$/.lsp4ij/server")));
        dialog.loadFromTemplate(template(template -> template.setWorkingDir(null)));
        var added = add(dialog);
        try {
            assertEquals("", added.getWorkingDir());
        } finally {
            remove(added);
        }
    }

    public void testTheAddedLanguageServerHasTheWorkspaceFoldersOfTheTemplate() {
        // as a template's workspaceFolderSettings.json reads, and the Workspace Folders tab of the settings keeps it
        var added = add(template -> template.setWorkspaceFolderConfiguration("{\n  \"rootType\": \"SOURCE_ROOTS\"\n}\n"));
        try {
            String configuration = "{\n  \"rootType\": \"SOURCE_ROOTS\"\n}";
            assertEquals(configuration, added.getWorkspaceFolderStrategyConfiguration());
            assertEquals(configuration, UserDefinedLanguageServerSettings.getInstance()
                    .getUserDefinedLanguageServerSettings(added.getId())
                    .getWorkspaceFolderStrategyConfiguration());
        } finally {
            remove(added);
        }
    }

    public void testATemplateWithoutWorkspaceFoldersAddsNone() {
        // an exported language server without a workspace folder configuration writes {}
        for (String none : new String[]{null, "", "{}"}) {
            var added = add(template -> template.setWorkspaceFolderConfiguration(none));
            try {
                assertEquals("as before", "", added.getWorkspaceFolderStrategyConfiguration());
            } finally {
                remove(added);
            }
        }
    }

    public void testInstancesOfTheTemplateCanNotShareARunningLanguageServer() {
        var dialog = new NewLanguageServerDialog(getProject());
        try {
            dialog.loadFromTemplate(template(template -> {
                template.setWorkspaceFolderConfiguration("{\"serverInstances\": {}}");
                template.setTransport(new UserDefinedTransport(UserDefinedTransport.Mode.ATTACH, "127.0.0.1", 6005));
            }));

            String error = LanguageServerBundle.messageHtmlBody("language.server.validation.socket.instances.attach");
            assertTrue(dialog.doValidateAll().stream().anyMatch(problem -> error.equals(problem.message)));
        } finally {
            dialog.close(DialogWrapper.CANCEL_EXIT_CODE);
        }
    }

    public void testAnEmptyWorkingDirectoryShowsWhereTheLanguageServerRuns() {
        var dialog = new NewLanguageServerDialog(getProject());
        try {
            dialog.loadFromTemplate(template(template -> template.setWorkingDir(null)));
            assertEquals(LanguageServerBundle.message("language.server.workingDir.emptyText"), workingDirEmptyText(dialog));

            dialog.loadFromTemplate(template(template -> template.setWorkspaceFolderConfiguration("{\"serverInstances\": {}}")));
            assertEquals(LanguageServerBundle.message("language.server.workingDir.emptyText.instances"), workingDirEmptyText(dialog));
        } finally {
            dialog.close(DialogWrapper.CANCEL_EXIT_CODE);
        }
    }

    public void testTheAddedLanguageServerHasTheInputsOfTheTemplateWithTheirValues() {
        var dialog = new NewLanguageServerDialog(getProject());
        dialog.loadFromTemplate(template(TemplateWithInputs::setUp));
        var table = inputs(dialog).getTable();
        assertEquals(3, table.getRowCount());
        table.setValueAt("/opt/jdk-21", 0, 1);

        var added = add(dialog);
        try {
            assertEquals(TemplateWithInputs.INPUTS, added.getInputs());
            assertEquals(Map.of("javahome", "/opt/jdk-21"), added.getInputValues());
            assertEquals(TemplateWithInputs.COMMAND, added.getCommandLine());
            var settings = UserDefinedLanguageServerSettings.getInstance().getUserDefinedLanguageServerSettings(added.getId());
            assertEquals(TemplateWithInputs.INPUTS, UserDefinedInputSettings.toInputs(settings.getInputs()));
            assertEquals(Map.of("javahome", "/opt/jdk-21"), settings.getInputValues());
        } finally {
            remove(added);
        }
    }

    public void testAnEmptyRequiredInputOfTheTemplateKeepsOkDisabled() {
        var dialog = new NewLanguageServerDialog(getProject());
        try {
            dialog.loadFromTemplate(template(TemplateWithInputs::setUp));
            String error = LanguageServerBundle.message("language.server.validation.input.empty", "Path to the JDK");

            assertTrue(dialog.doValidateAll().stream().anyMatch(problem -> error.equals(problem.message) && !problem.warning));

            inputs(dialog).getTable().setValueAt("/opt/jdk-21", 0, 1);
            // The installer sets installpath, and definitions is optional
            assertEmpty(dialog.doValidateAll());
        } finally {
            dialog.close(DialogWrapper.CANCEL_EXIT_CODE);
        }
    }

    public void testTheInstallerSetsAnInputAndLeavesTheCommandAsItIs() {
        var dialog = new NewLanguageServerDialog(getProject());
        try {
            dialog.loadFromTemplate(template(TemplateWithInputs::setUp));

            assertTrue(dialog.setInstalledInput("installpath", "$USER_HOME$/.lsp4ij/lsp/camel/camel-lsp-server.jar"));
            assertFalse("The template has no such input", dialog.setInstalledInput("config", "/opt/config.json"));
            UIUtil.dispatchAllInvocationEvents();

            assertEquals("$USER_HOME$/.lsp4ij/lsp/camel/camel-lsp-server.jar", inputs(dialog).getTable().getValueAt(1, 1));
            assertEquals(Map.of("installpath", "$USER_HOME$/.lsp4ij/lsp/camel/camel-lsp-server.jar"), inputs(dialog).getValues());
        } finally {
            dialog.close(DialogWrapper.CANCEL_EXIT_CODE);
        }
    }

    public void testTheAddedLanguageServerStoresTheValuesOfItsTemplate() {
        var template = template(t -> {
            t.setId("template-server");
            t.setClientConfiguration("{\"trace\": true}");
            t.setConfiguration("{\"server\": {\"lint\": true}}");
            t.setConfigurationSchema("{\"type\": \"object\"}");
            t.setInitializationOptions("{\"provideFormatter\": true}");
            t.setInstallerConfiguration("{\"id\": \"template-server\"}");
            t.addLanguageMapping(ServerMappingSettings.createLanguageMappingSettings("TEXT", "text"));
        });
        var dialog = new NewLanguageServerDialog(getProject());
        dialog.loadFromTemplate(template);

        var added = add(dialog);
        try {
            var expected = LanguageServerTemplateBase.of(template);
            var stored = settings(added).getTemplateBase();
            assertNotNull(stored);
            assertEquals(expected.getTemplateVersion(), stored.getTemplateVersion());
            assertEquals("{\"trace\": true}", stored.getClientConfiguration());
            assertEquals("{\"server\": {\"lint\": true}}", stored.getConfiguration());
            assertEquals("{\"type\": \"object\"}", stored.getConfigurationSchema());
            assertEquals("{\"provideFormatter\": true}", stored.getInitializationOptions());
            assertEquals("{\"id\": \"template-server\"}", stored.getInstallerConfiguration());
            assertEquals(template.getAllMappings(), stored.getMappings());
            assertSame(stored, added.getTemplateBase());

            // The user's changes in the settings of the language server don't change it
            LanguageServersRegistry.getInstance().updateServerDefinition(
                    new LanguageServersRegistry.UpdateServerDefinitionRequest(getProject(), added, NAME, null,
                            "server --stdio --log", null, Map.of(), true, List.of(), "{\"trace\": false}", null, null,
                            UserDefinedTransport.STDIO), false);
            assertSame(stored, settings(added).getTemplateBase());
            assertEquals("{\"trace\": true}", stored.getClientConfiguration());
            assertEquals(expected.getTemplateVersion(), stored.getTemplateVersion());
        } finally {
            remove(added);
        }
    }

    public void testAMappingEditedInTheDialogChangesNeitherTheTemplateNorItsValuesWhichTheLanguageServerStores() {
        var template = template(t -> {
            t.setId("template-server");
            t.addLanguageMapping(ServerMappingSettings.createLanguageMappingSettings("TEXT", "text"));
        });
        var expected = LanguageServerTemplateBase.of(template);
        var dialog = new NewLanguageServerDialog(getProject());
        dialog.loadFromTemplate(template);
        // As the table of the language mappings sets the cell which the user edited
        UIUtil.findComponentsOfType((JComponent) top(dialog), AbstractServerMappingTablePanel.class).stream()
                .flatMap(panel -> panel.getServerMappings().stream())
                .filter(mapping -> "text".equals(mapping.getLanguageId()))
                .findFirst()
                .orElseThrow()
                .setLanguageId("edited");

        var added = add(dialog);
        try {
            assertEquals("text", template.getLanguageMappings().get(0).getLanguageId());
            var stored = settings(added).getTemplateBase();
            assertNotNull(stored);
            assertEquals(expected.getMappings(), stored.getMappings());
            assertEquals(expected.getTemplateVersion(), stored.getTemplateVersion());
        } finally {
            remove(added);
        }
    }

    public void testALanguageServerAddedWithoutATemplateStoresNoBase() {
        var dialog = new NewLanguageServerDialog(getProject());
        ((JBTextField) dialog.getPreferredFocusedComponent()).setText(NAME);
        var added = add(dialog);
        try {
            assertNull(added.getTemplateId());
            assertNull(added.getTemplateBase());
            assertNull(settings(added).getTemplateBase());
        } finally {
            remove(added);
        }
        // Nor one added from an imported template without an id, which an update can't find
        added = add(template -> {});
        try {
            assertNull(added.getTemplateId());
            assertNull(settings(added).getTemplateBase());
        } finally {
            remove(added);
        }
    }

    /**
     * A template whose command takes a JDK which the user fills in, the JAR which the installer sets, and optional type
     * definitions.
     */
    private static final class TemplateWithInputs {

        private static final String COMMAND = "${input:javahome}/bin/java -jar ${input:installpath} \"--definitions=${input:definitions}\"";
        private static final List<UserDefinedInput> INPUTS = List.of(
                new UserDefinedInput("javahome", "Path to the JDK", false, false),
                new UserDefinedInput("installpath", "Path to the camel-lsp-server JAR", false, true),
                new UserDefinedInput("definitions", "Path to globalTypes.d.luau", true, false));

        private static void setUp(@NotNull LanguageServerTemplate template) {
            template.setProgramArgs(Map.of(ServerTemplate.DEFAULT_KEY, COMMAND));
            template.setInputs(INPUTS);
        }
    }

    /**
     * Returns the table of the inputs of the dialog's command.
     */
    private static @NotNull InputsTablePanel inputs(@NotNull NewLanguageServerDialog dialog) {
        return UIUtil.findComponentOfType((JComponent) top(dialog), InputsTablePanel.class);
    }

    /**
     * Returns the top of the dialog's form: the topmost parent of its server name field, without a window.
     */
    private static @NotNull Component top(@NotNull NewLanguageServerDialog dialog) {
        Component top = dialog.getPreferredFocusedComponent();
        while (top.getParent() != null) {
            top = top.getParent();
        }
        return top;
    }

    /**
     * Returns the placeholder of the dialog's working directory field. The server name field is in the dialog's form,
     * and without a window, the top of the form is the topmost parent of that field.
     */
    private static @NotNull String workingDirEmptyText(@NotNull NewLanguageServerDialog dialog) {
        Component top = dialog.getPreferredFocusedComponent();
        while (top.getParent() != null) {
            top = top.getParent();
        }
        var field = UIUtil.findComponentsOfType((JComponent) top, TextFieldWithBrowseButton.class).stream()
                // the environment variables are a subclass
                .filter(component -> component.getClass() == TextFieldWithBrowseButton.class)
                .findFirst()
                .orElseThrow();
        return ((JBTextField) field.getTextField()).getEmptyText().getText();
    }

    private @NotNull UserDefinedLanguageServerDefinition add(@NotNull Consumer<LanguageServerTemplate> templateSetup) {
        var dialog = new NewLanguageServerDialog(getProject());
        dialog.loadFromTemplate(template(templateSetup));
        return add(dialog);
    }

    /**
     * Presses OK, and returns the language server which the dialog adds.
     */
    private static @NotNull UserDefinedLanguageServerDefinition add(@NotNull NewLanguageServerDialog dialog) {
        dialog.doOKAction();
        return LanguageServersRegistry.getInstance().getServerDefinitions().stream()
                .filter(definition -> definition instanceof UserDefinedLanguageServerDefinition
                        && NAME.equals(definition.getDisplayName()))
                .map(UserDefinedLanguageServerDefinition.class::cast)
                .findFirst()
                .orElseThrow();
    }

    private static @NotNull UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings settings(
            @NotNull UserDefinedLanguageServerDefinition added) {
        var settings = UserDefinedLanguageServerSettings.getInstance()
                .getUserDefinedLanguageServerSettings(added.getId());
        assertNotNull(settings);
        return settings;
    }

    private void remove(@NotNull UserDefinedLanguageServerDefinition added) {
        LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), added);
    }

    private static @NotNull LanguageServerTemplate template(@NotNull Consumer<LanguageServerTemplate> setup) {
        var template = new LanguageServerTemplate();
        template.setName(NAME);
        template.setProgramArgs(Map.of(ServerTemplate.DEFAULT_KEY, "server --stdio"));
        setup.accept(template);
        return template;
    }
}
