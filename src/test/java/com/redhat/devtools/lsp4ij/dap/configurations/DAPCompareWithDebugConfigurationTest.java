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
package com.redhat.devtools.lsp4ij.dap.configurations;

import com.intellij.diff.DiffDialogHints;
import com.intellij.diff.DiffManager;
import com.intellij.diff.DiffRequestPanel;
import com.intellij.diff.chains.DiffRequestChain;
import com.intellij.diff.chains.SimpleDiffRequestChain;
import com.intellij.diff.contents.DocumentContent;
import com.intellij.diff.merge.MergeRequest;
import com.intellij.diff.requests.DiffRequest;
import com.intellij.diff.requests.SimpleDiffRequest;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.testFramework.ServiceContainerUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.HyperlinkLabel;
import com.intellij.ui.components.ActionLink;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.settings.ui.JsonTextField;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import javax.swing.JEditorPane;
import javax.swing.JLabel;
import java.awt.Component;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;

/**
 * Compare with debug configuration (#2736): a run configuration with its own DAP parameters has a link next to them,
 * which shows them, as its editor has them, against those of the debug configuration of its debug mode which they were
 * copied from, in the diff viewer. What the user takes over changes the field of the DAP parameters, which Apply of the
 * editor saves: the diff viewer saves nothing. Without a debug adapter, or without the debug configuration which the
 * run configuration refers to, the link is disabled, with a tooltip which says why.
 */
public class DAPCompareWithDebugConfigurationTest extends BasePlatformTestCase {

    private static final String SERVER_ID = "dap-compare-with-debug-configuration-test";
    private static final String SERVER_NAME = "Compare test adapter";

    private static final String LAUNCH = """
            {
              "request": "launch",
              "program": "${file}",
              "cwd": "${workspaceFolder}"
            }""";
    private static final String OTHER_LAUNCH = """
            {
              "request": "launch",
              "module": "main"
            }""";
    private static final String ATTACH = """
            {
              "request": "attach",
              "host": "127.0.0.1",
              "port": 5678
            }""";
    private static final String OWN = """
            {
              "request": "launch",
              "program": "${file}",
              "args": ["--verbose"]
            }""";
    private static final String OWN_ATTACH = """
            {
              "request": "attach",
              "port": 9229
            }""";

    // Absolute on Linux and macOS, and kept as they are on Windows, where a path which starts with a separator names a
    // directory from the root of the current drive
    private static final String FILE = "/project/src/main.py";

    private DAPFragmentedEditorFixture editor;
    private DiffViewers diffViewers;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        var server = new UserDefinedDebugAdapterServerDefinition(SERVER_ID, SERVER_NAME, "debug-adapter", List.of(),
                List.of());
        server.setLaunchConfigurations(List.of(
                new LaunchConfiguration("launch", "Launch", LAUNCH, DebugMode.LAUNCH),
                new LaunchConfiguration("other", "Other launch", OTHER_LAUNCH, DebugMode.LAUNCH),
                new LaunchConfiguration("attach", "Attach", ATTACH, DebugMode.ATTACH)));
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(server);
        Disposer.register(getTestRootDisposable(),
                () -> DebugAdapterManager.getInstance().removeDebugAdapterServer(server));
        editor = new DAPFragmentedEditorFixture(getProject(), getTestRootDisposable());
        diffViewers = DiffViewers.install(getTestRootDisposable());
    }

    // Where the link shows

    public void testTheLinkShowsOnlyWithOwnDapParameters() {
        var configuration = launch("launch");
        editor.resetFrom(configuration);
        // The DAP parameters of the debug configuration, which the editor shows once the user adds them
        editor.toggle(DAPBundle.message("dap.settings.editor.fragment.parameters"));
        assertTrue(isShown(link("dap.settings.editor.configuration.parameters.edit")));
        assertFalse("nothing of its own to compare", isShown(compareLink()));

        link("dap.settings.editor.configuration.parameters.edit").doClick();

        var link = compareLink();
        assertTrue(isShown(link));
        assertTrue(link.isEnabled());
        assertEquals(DAPBundle.message("dap.settings.editor.configuration.parameters.compare.tooltip"),
                link.getToolTipText());

        resetLink("Launch").doClick();

        assertFalse(isShown(compareLink()));
    }

    // What the own DAP parameters say (#2756)

    public void testTheOwnDapParametersNameTheDebugConfigurationAndItsDebugAdapter() {
        // In the editor of a run configuration, "the debug configuration" could be read as the one which is edited
        var configuration = launch("other");
        configuration.setDapParameters(OWN);

        editor.resetFrom(configuration);

        assertEquals(DAPBundle.message("dap.settings.editor.configuration.parameters.compare.named", "Other launch",
                SERVER_NAME), compareLink().getText());
        assertEquals(DAPBundle.message("dap.settings.editor.configuration.parameters.reset.named", "Other launch",
                SERVER_NAME), resetLink("Other launch").getText());
        assertEquals(List.of("Own copy: debug configuration 'Other launch' of 'Compare test adapter' is not used."),
                ownCopyComments());
    }

    public void testTheOwnDapParametersSayTheDebugConfigurationWhenItIsNotFound() {
        // As a debug configuration which the debug adapter no longer has: the link which compares is disabled then
        var configuration = launch("removed");
        configuration.setDapParameters(OWN);

        editor.resetFrom(configuration);

        assertEquals(DAPBundle.message("dap.settings.editor.configuration.parameters.compare"),
                compareLink().getText());
        assertEquals(DAPBundle.message("dap.settings.editor.configuration.parameters.reset"),
                resetLink().getText());
        assertEquals(List.of(DAPBundle.message("dap.settings.editor.configuration.parameters.own")),
                ownCopyComments());
    }

    public void testTheNamesOfALinkAreShortenedAndTheCommentGivesThemWhole() {
        String longName = "Launch the program with all the arguments which its integration tests need";
        var server = (UserDefinedDebugAdapterServerDefinition) DebugAdapterManager.getInstance()
                .getDebugAdapterServerById(SERVER_ID);
        assertNotNull(server);
        server.setLaunchConfigurations(List.of(
                new LaunchConfiguration("long", longName, LAUNCH, DebugMode.LAUNCH)));
        var configuration = launch("long");
        configuration.setDapParameters(OWN);

        editor.resetFrom(configuration);

        // To 40 characters, in the middle
        String shortName = StringUtil.trimMiddle(longName, 40);
        assertTrue(shortName.length() < longName.length());
        assertEquals(DAPBundle.message("dap.settings.editor.configuration.parameters.reset.named", shortName,
                SERVER_NAME), resetLink(shortName).getText());
        assertEquals(List.of("Own copy: debug configuration '" + longName + "' of 'Compare test adapter' is not used."),
                ownCopyComments());
    }

    public void testARunConfigurationWithOwnDapParametersShowsTheLink() {
        var configuration = launch("launch");
        configuration.setDapParameters(OWN);

        editor.resetFrom(configuration);

        var link = compareLink();
        assertTrue(isShown(link));
        assertTrue(link.isEnabled());
    }

    // What the diff viewer shows

    public void testTheDebugConfigurationIsComparedWithTheDapParametersAsTheEditorHasThem() {
        var configuration = launch("launch");
        configuration.setFile(FILE);
        configuration.setDapParameters(OWN);
        editor.resetFrom(configuration);
        // Edited, and not applied yet
        String edited = OWN.replace("--verbose", "--quiet");
        setText(parameters().getDocument(), edited);

        var request = compare();

        assertEquals(DAPBundle.message("dap.settings.editor.configuration.parameters.compare.title", "Launch"),
                request.getTitle());
        assertEquals(List.of(
                        DAPBundle.message("dap.settings.editor.configuration.parameters.compare.debugConfiguration",
                                "Launch", SERVER_NAME),
                        DAPBundle.message("dap.settings.editor.configuration.parameters.compare.own")),
                request.getContentTitles());
        // As the debug configuration writes them, which Edit DAP parameters copied, without the file filled in
        assertEquals(LAUNCH, debugConfigurationSide(request).getDocument().getText());
        assertFalse("the debug configuration is read only",
                debugConfigurationSide(request).getDocument().isWritable());
        assertEquals(edited, ownSide(request).getDocument().getText());
        assertSame("the field itself", parameters().getDocument(), ownSide(request).getDocument());
        assertTrue(ownSide(request).getDocument().isWritable());
    }

    public void testWhatTheUserTakesOverChangesTheFieldWhichApplySaves() throws Exception {
        var configuration = launch("launch");
        configuration.setDapParameters(OWN);
        editor.resetFrom(configuration);
        List<Object> stateChanges = new ArrayList<>();
        editor.getEditor().addSettingsEditorListener(stateChanges::add);
        var request = compare();

        // As the diff viewer edits the side of the run configuration when the user takes over the "cwd" of the debug
        // configuration
        String merged = OWN.replace("\"args\": [\"--verbose\"]",
                "\"args\": [\"--verbose\"],\n  \"cwd\": \"${workspaceFolder}\"");
        setText(ownSide(request).getDocument(), merged);

        assertEquals(merged, parameters().getText());
        assertFalse("the dialog of the run configurations is told that it changed", stateChanges.isEmpty());
        assertEquals("nothing is saved before Apply", OWN, configuration.getOptions().getOwnDapParameters());
        editor.applyTo(configuration);
        assertEquals(merged, configuration.getOptions().getOwnDapParameters());
    }

    public void testALaunchIsComparedWithTheLaunchConfigurationWhichItRefersTo() {
        var configuration = launch("other");
        configuration.setDapParameters(OWN);
        editor.resetFrom(configuration);

        var request = compare();

        assertEquals(OTHER_LAUNCH, debugConfigurationSide(request).getDocument().getText());
        assertEquals(DAPBundle.message("dap.settings.editor.configuration.parameters.compare.debugConfiguration",
                "Other launch", SERVER_NAME), request.getContentTitles().get(0));
    }

    public void testAnAttachIsComparedWithItsAttachConfiguration() {
        var configuration = DAPFragmentedEditorFixture.newConfiguration(getProject());
        configuration.setServerId(SERVER_ID);
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.setDebugConfigurationId("attach");
        configuration.setDapParameters(OWN_ATTACH);
        editor.resetFrom(configuration);

        var request = compare();

        assertEquals(ATTACH, debugConfigurationSide(request).getDocument().getText());
        assertEquals(OWN_ATTACH, ownSide(request).getDocument().getText());
        assertEquals(DAPBundle.message("dap.settings.editor.configuration.parameters.compare.debugConfiguration",
                "Attach", SERVER_NAME), request.getContentTitles().get(0));
    }

    public void testOwnDapParametersWhichAreThoseOfTheDebugConfigurationAreSaidToBeSo() {
        var configuration = launch("launch");
        editor.resetFrom(configuration);
        editor.toggle(DAPBundle.message("dap.settings.editor.fragment.parameters"));
        // A copy of the DAP parameters of the debug configuration, as they are written
        link("dap.settings.editor.configuration.parameters.edit").doClick();
        List<String> messages = new ArrayList<>();
        TestDialog previous = TestDialogManager.setTestDialog(message -> {
            messages.add(message);
            return Messages.OK;
        });
        try {
            compareLink().doClick(0);
        } finally {
            TestDialogManager.setTestDialog(previous);
        }

        assertEquals(List.of(DAPBundle.message("dap.settings.editor.configuration.parameters.compare.same",
                "Launch")), messages);
        assertEmpty("no diff viewer", diffViewers.getShown());
    }

    // When there is nothing to compare with

    public void testTheLinkIsDisabledWhenTheDebugConfigurationIsNotFound() {
        // As a debug configuration which the debug adapter no longer has
        var configuration = launch("removed");
        configuration.setDapParameters(OWN);

        editor.resetFrom(configuration);

        var link = compareLink();
        assertTrue(isShown(link));
        assertFalse(link.isEnabled());
        assertEquals(DAPBundle.message("dap.settings.editor.configuration.parameters.compare.notFound", "removed",
                SERVER_NAME), link.getToolTipText());
    }

    public void testTheLinkIsDisabledWithoutADebugAdapter() {
        var withoutDebugAdapter = DAPFragmentedEditorFixture.newConfiguration(getProject());
        withoutDebugAdapter.setDapParameters(OWN);
        var withRemovedDebugAdapter = DAPFragmentedEditorFixture.newConfiguration(getProject());
        withRemovedDebugAdapter.setServerId("removed-debug-adapter");
        withRemovedDebugAdapter.setDapParameters(OWN);

        for (var configuration : List.of(withoutDebugAdapter, withRemovedDebugAdapter)) {
            editor.resetFrom(configuration);

            var link = compareLink();
            assertTrue(isShown(link));
            assertFalse(link.isEnabled());
            assertEquals(DAPBundle.message("dap.settings.editor.configuration.parameters.compare.noDebugAdapter"),
                    link.getToolTipText());
        }
    }

    // Helpers

    /**
     * Returns a run configuration which launches with the debug configuration of the given id of the debug adapter.
     */
    private @NotNull DAPRunConfiguration launch(@NotNull String debugConfigurationId) {
        var configuration = DAPFragmentedEditorFixture.newConfiguration(getProject());
        configuration.setServerId(SERVER_ID);
        configuration.setDebugConfigurationId(debugConfigurationId);
        return configuration;
    }

    /**
     * Clicks the link, and returns the diff request which the diff viewer shows.
     */
    private @NotNull SimpleDiffRequest compare() {
        var link = compareLink();
        assertTrue(isShown(link));
        assertTrue(link.isEnabled());
        link.doClick(0);
        var shown = diffViewers.getShown();
        assertSize(1, shown);
        return (SimpleDiffRequest) shown.get(0);
    }

    private void setText(@NotNull Document document, @NotNull String text) {
        WriteCommandAction.runWriteCommandAction(getProject(), () -> document.setText(text));
    }

    private static @NotNull DocumentContent debugConfigurationSide(@NotNull SimpleDiffRequest request) {
        return (DocumentContent) request.getContents().get(0);
    }

    private static @NotNull DocumentContent ownSide(@NotNull SimpleDiffRequest request) {
        return (DocumentContent) request.getContents().get(1);
    }

    private @NotNull ActionLink compareLink() {
        var texts = ownCopyLinkTexts("dap.settings.editor.configuration.parameters.compare", "Launch", "Other launch",
                "Attach");
        var links = UIUtil.findComponentsOfType(editor.getComponent(), ActionLink.class).stream()
                .filter(link -> texts.contains(link.getText()))
                .toList();
        assertEquals("one link " + texts, 1, links.size());
        return links.get(0);
    }

    private @NotNull HyperlinkLabel resetLink(@NotNull String @NotNull ... names) {
        var texts = ownCopyLinkTexts("dap.settings.editor.configuration.parameters.reset", names);
        var links = UIUtil.findComponentsOfType(editor.getComponent(), HyperlinkLabel.class).stream()
                .filter(link -> texts.contains(link.getText()))
                .toList();
        assertEquals("one link " + texts, 1, links.size());
        return links.get(0);
    }

    /**
     * Returns the texts which the given link of the own DAP parameters can have: the one which names one of the given
     * debug configurations of the debug adapter of the tests, and the one without a debug configuration to name
     * (#2756).
     */
    private static @NotNull List<String> ownCopyLinkTexts(@NotNull String key, @NotNull String @NotNull ... names) {
        var texts = new ArrayList<String>();
        texts.add(DAPBundle.message(key));
        for (String name : names) {
            texts.add(DAPBundle.message(key + ".named", name, SERVER_NAME));
        }
        return texts;
    }

    /**
     * Returns the texts, without their markup, of the comments of the editor which say that the DAP parameters are an
     * own copy.
     */
    private @NotNull List<String> ownCopyComments() {
        return UIUtil.findComponentsOfType(editor.getComponent(), JEditorPane.class).stream()
                .map(pane -> StringUtil.unescapeXmlEntities(StringUtil.removeHtmlTags(pane.getText(), true)).trim())
                .filter(text -> text.startsWith("Own copy"))
                .toList();
    }

    private @NotNull HyperlinkLabel link(@NotNull String key) {
        String text = DAPBundle.message(key);
        var links = UIUtil.findComponentsOfType(editor.getComponent(), HyperlinkLabel.class).stream()
                .filter(link -> text.equals(link.getText()))
                .toList();
        assertEquals("one link " + text, 1, links.size());
        return links.get(0);
    }

    private @NotNull JsonTextField parameters() {
        String text = DAPBundle.message("dap.settings.editor.configuration.parameters.field");
        return UIUtil.findComponentsOfType(editor.getComponent(), JLabel.class).stream()
                .filter(label -> text.equals(label.getText()) && label.getLabelFor() instanceof JsonTextField)
                .map(label -> (JsonTextField) label.getLabelFor())
                .findFirst()
                .orElseThrow(() -> new AssertionError("No field labeled " + text));
    }

    /**
     * Returns true if the given component is visible, as each of its parents up to the page.
     */
    private boolean isShown(@NotNull JComponent component) {
        for (Component current = component; current != null && current != editor.getComponent();
             current = current.getParent()) {
            if (!current.isVisible()) {
                return false;
            }
        }
        return true;
    }

    /**
     * The diff viewer of the IDE in the test: it keeps the requests which it is asked to show, rather than showing a
     * window, which a test can't.
     */
    private static final class DiffViewers extends DiffManager {

        private final List<DiffRequest> shown = new ArrayList<>();

        static @NotNull DiffViewers install(@NotNull Disposable disposable) {
            var viewers = new DiffViewers();
            ServiceContainerUtil.replaceService(ApplicationManager.getApplication(), DiffManager.class, viewers,
                    disposable);
            return viewers;
        }

        @NotNull List<DiffRequest> getShown() {
            return shown;
        }

        @Override
        public void showDiff(@Nullable Project project, @NotNull DiffRequest request) {
            shown.add(request);
        }

        @Override
        public void showDiff(@Nullable Project project, @NotNull DiffRequest request, @NotNull DiffDialogHints hints) {
            shown.add(request);
        }

        @Override
        public void showDiff(@Nullable Project project, @NotNull DiffRequestChain requests,
                             @NotNull DiffDialogHints hints) {
            for (var producer : requests.getRequests()) {
                shown.add(((SimpleDiffRequestChain.DiffRequestProducerWrapper) producer).getRequest());
            }
        }

        @Override
        public void showMerge(@Nullable Project project, @NotNull MergeRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public @NotNull DiffRequestPanel createRequestPanel(@Nullable Project project,
                                                            @NotNull Disposable parent,
                                                            @Nullable Window window) {
            throw new UnsupportedOperationException();
        }
    }
}
