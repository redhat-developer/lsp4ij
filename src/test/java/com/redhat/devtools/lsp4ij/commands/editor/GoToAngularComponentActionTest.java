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
package com.redhat.devtools.lsp4ij.commands.editor;

import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.commands.CommandExecutor;
import com.redhat.devtools.lsp4ij.commands.LSPCommandContext;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServer;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import org.eclipse.lsp4j.Command;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * The {@code angular.goToComponentWithTemplateFile} command of the code lens of the Angular Language Server, which has
 * no arguments, asks the language server for the component of the template, and opens it (#3030).
 */
public class GoToAngularComponentActionTest extends LSPCodeInsightFixtureTestCase {

    private static final String COMPONENT = "import x\nclass App";
    private static final Range APP = new Range(new Position(1, 6), new Position(1, 9));

    public GoToAngularComponentActionTest() {
        super("*.foo");
        // As a language server which was created from the template: LSP4IJ knows the request of its server only
        setClientConfigurable(true);
    }

    public void testTheComponentOfTheTemplateIsOpened() throws Exception {
        MockLanguageServer.reset();
        PsiFile component = myFixture.addFileToProject("app.foo", COMPONENT);
        PsiFile template = myFixture.configureByText("template.foo", "<h1></h1>");
        MockLanguageServer.INSTANCE.setAngularComponents(CompletableFuture.completedFuture(
                List.of(new Location(LSPIJUtils.toUriAsString(component), APP))));

        goToComponent(template);

        PlatformTestUtil.waitWithEventsDispatching("the component is opened", () -> {
            var editor = FileEditorManager.getInstance(myFixture.getProject()).getSelectedTextEditor();
            return editor != null && component.getVirtualFile().equals(editor.getVirtualFile())
                    && editor.getCaretModel().getOffset() == COMPONENT.indexOf("App");
        }, 10);
        assertTheTemplateIsAskedFor(template);
    }

    public void testATemplateWithoutAComponentOpensNothing() throws Exception {
        MockLanguageServer.reset();
        PsiFile template = myFixture.configureByText("template.foo", "<h1></h1>");
        // As the server answers in a project without Angular
        MockLanguageServer.INSTANCE.setAngularComponents(CompletableFuture.completedFuture(null));

        goToComponent(template);

        PlatformTestUtil.waitWithEventsDispatching("the language server is asked",
                () -> !MockLanguageServer.INSTANCE.getAngularComponentRequests().isEmpty(), 10);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertTheTemplateIsAskedFor(template);
        assertEquals(List.of(template.getVirtualFile()),
                List.of(FileEditorManager.getInstance(myFixture.getProject()).getSelectedFiles()));
    }

    public void testALanguageServerOfTheTemplateDeclaresTheRequest() {
        // The mock declares it itself; LSP4J drops the answer to a request which the interface doesn't declare
        var definition = new UserDefinedLanguageServerDefinition("angular", "angular-language-server", "Angular", null,
                null, "ngserver", null, Map.of(), false, null, false, null, null, null, null, null, null);

        assertEquals(UserDefinedLanguageServer.class, definition.getServerInterface());
    }

    private void goToComponent(PsiFile template) throws Exception {
        var languageServers = LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(template, null, null)
                .get(30, TimeUnit.SECONDS);
        assertEquals(1, languageServers.size());
        // As the codeLens/resolve of the Angular Language Server gives it, without arguments
        var context = new LSPCommandContext(
                new Command("Go to component", "angular.goToComponentWithTemplateFile"), myFixture.getProject())
                .setPsiFile(template)
                .setEditor(myFixture.getEditor())
                .setPreferredLanguageServer(languageServers.get(0))
                .setShowNotificationError(false);
        assertTrue("the command runs an action", CommandExecutor.executeCommand(context).exists());
    }

    private static void assertTheTemplateIsAskedFor(PsiFile template) {
        var requests = MockLanguageServer.INSTANCE.getAngularComponentRequests();
        assertEquals(1, requests.size());
        assertEquals(LSPIJUtils.toUriAsString(template),
                requests.get(0).getAsJsonObject("textDocument").get("uri").getAsString());
    }
}
