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
package com.redhat.devtools.lsp4ij.features.moniker;

import com.intellij.codeInsight.hint.EditorHintListener;
import com.intellij.codeInsight.hint.HintUtil;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.Presentation;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.ui.HintHint;
import com.intellij.ui.LightweightHint;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LSPRequestConstants;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.features.LSPMonikerFeature;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.internal.CancellationSupport;
import com.redhat.devtools.lsp4ij.mock.MockConnectionProvider;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.mock.MockTextDocumentService;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.eclipse.lsp4j.DefinitionParams;
import org.eclipse.lsp4j.DidCloseTextDocumentParams;
import org.eclipse.lsp4j.DidOpenTextDocumentParams;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.LocationLink;
import org.eclipse.lsp4j.Moniker;
import org.eclipse.lsp4j.MonikerParams;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.Registration;
import org.eclipse.lsp4j.RegistrationParams;
import org.eclipse.lsp4j.UniquenessLevel;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * {@code Copy LSP Qualified Name} copies the moniker which the language server gives the definition of the symbol at
 * the caret.
 */
public class CopyLSPQualifiedNameTest extends LSPCodeInsightFixtureTestCase {

    private static final String BEFORE = "copied before";
    private static final Position GREET = new Position(1, 9);

    private final Set<String> openFiles = ConcurrentHashMap.newKeySet();
    private final List<String> hints = new CopyOnWriteArrayList<>();
    // The monikers which the language server gives, by the name of the file and the line, only while the file is open
    private final Map<String, List<Moniker>> monikers = new ConcurrentHashMap<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private volatile Location definition;
    private volatile boolean enabled = true;
    private volatile boolean schemeInText;
    private volatile boolean failing;
    private final AtomicInteger failedRequests = new AtomicInteger();

    public CopyLSPQualifiedNameTest() {
        super("*.foo");
    }

    @Override
    protected @NotNull MockLanguageServerDefinition createServerDefinition(boolean clientConfigurable) {
        return new MockLanguageServerDefinition(clientConfigurable, true) {
            @Override
            public @NotNull LSPClientFeatures createClientFeatures() {
                return new LSPClientFeatures().setMonikerFeature(new LSPMonikerFeature() {
                    @Override
                    public boolean isEnabled(@NotNull PsiFile file) {
                        return enabled;
                    }

                    @Override
                    public String getText(@NotNull Moniker moniker) {
                        String text = super.getText(moniker);
                        return schemeInText ? moniker.getScheme() + ":" + text : text;
                    }
                });
            }
        };
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        CopyPasteManager.getInstance().setContents(new StringSelection(BEFORE));
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(EditorHintListener.TOPIC, new EditorHintListener() {
                    @Override
                    public void hintShown(@NotNull Editor editor, @NotNull LightweightHint hint, int flags,
                                          @NotNull HintHint hintInfo) {
                        var component = hint.getComponent();
                        hints.add(StringUtil.removeHtmlTags(component instanceof HintUtil.HintLabel label
                                ? label.getText() : component.toString(), true).trim());
                    }
                });
    }

    public void testTheNameOfACallIsTheOneOfItsDefinitionInAFileWhichIsNotOpen() throws Exception {
        var mailer = myFixture.addFileToProject("mailer.foo", "class Mailer\nfunction greet\n");
        open(true, true);
        definition = new Location(LSPIJUtils.toUriAsString(mailer), new Range(GREET, new Position(1, 14)));
        monikers.put("mailer.foo:1", List.of(moniker("App.Mailer.greet", UniquenessLevel.Project)));
        // As php-lsp, which gives the word of a call
        monikers.put("main.foo:0", List.of(moniker("greet", UniquenessLevel.Project)));

        assertTrue(perform().isEnabledAndVisible());

        assertEquals("App.Mailer.greet", copied());
        assertEquals(List.of("mailer.foo:1"), requests);
        PlatformTestUtil.waitWithEventsDispatching(() -> "The file of the definition is closed again: " + openFiles,
                () -> openFiles.equals(Set.of("main.foo")), IN_MEMORY_TIMEOUT_SECONDS);
    }

    public void testWithoutADefinitionThereIsNoName() throws Exception {
        open(true, true);
        monikers.put("main.foo:0", List.of(moniker("return", UniquenessLevel.Project)));

        perform();

        assertEquals(BEFORE, copied());
        assertEmpty(requests);
        assertEquals(List.of(LanguageServerBundle.message("lsp.qualified.name.none")), hints);
    }

    public void testALanguageServerWithoutDefinitionsIsAskedAtTheCaret() throws Exception {
        open(true, false);
        monikers.put("main.foo:0", List.of(moniker("App.Mailer.greet", UniquenessLevel.Project)));

        perform();

        assertEquals("App.Mailer.greet", copied());
    }

    public void testADefinitionWithoutANameIsAskedForAtTheCaret() throws Exception {
        open(true, true);
        definition = new Location(LSPIJUtils.toUriAsString(myFixture.getFile()),
                new Range(new Position(1, 0), new Position(1, 3)));
        monikers.put("main.foo:0", List.of(moniker("npm:mailer:greet", UniquenessLevel.Scheme)));

        perform();

        assertEquals("npm:mailer:greet", copied());
        assertEquals(List.of("main.foo:1", "main.foo:0"), requests);
    }

    public void testTheWordAtTheCaretIsNoNameOfADefinitionWithoutOne() throws Exception {
        // As php-lsp, for the use of a promoted property
        open(true, true);
        definition = new Location(LSPIJUtils.toUriAsString(myFixture.getFile()),
                new Range(new Position(1, 0), new Position(1, 3)));
        // LSP requires its 'unique', which a language server can leave out all the same
        var withoutScope = new Moniker();
        withoutScope.setScheme("test");
        withoutScope.setIdentifier("end");
        monikers.put("main.foo:1", List.of(withoutScope));
        monikers.put("main.foo:0", List.of(moniker("greet", UniquenessLevel.Project)));

        perform();

        assertEquals(BEFORE, copied());
        assertEquals(List.of(LanguageServerBundle.message("lsp.qualified.name.none")), hints);
    }

    public void testAFailedRequestIsReportedOnceAndNotSaidToBeNone() throws Exception {
        open(true, true);
        definition = new Location(LSPIJUtils.toUriAsString(myFixture.getFile()),
                new Range(new Position(1, 0), new Position(1, 3)));
        failing = true;

        perform();

        assertEquals(BEFORE, copied());
        assertEquals("it isn't asked again at the caret", List.of("main.foo:1"), requests);
        assertEmpty(hints);
    }

    public void testALanguageServerWhichFailsKeepsNoOtherOneFromItsName() throws Exception {
        var other = addAServerWhichFails();
        try {
            open(true, true);
            definition = new Location(LSPIJUtils.toUriAsString(myFixture.getFile()),
                    new Range(new Position(1, 0), new Position(1, 3)));
            // Of the caret, as the definition has none
            monikers.put("main.foo:0", List.of(moniker("npm:mailer:greet", UniquenessLevel.Scheme)));
            var file = myFixture.getFile();
            var servers = LanguageServiceAccessor.getInstance(myFixture.getProject())
                    .getLanguageServers(file, null, null).get(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            assertSize(2, servers);
            // Both orders, as the one of the action is the one in which the language servers started
            var failingFirst = servers.stream()
                    .sorted(Comparator.comparing(server -> server.getServerDefinition() != other))
                    .toList();
            assertSame(other, failingFirst.get(0).getServerDefinition());

            assertEquals("npm:mailer:greet", findName(failingFirst));
            assertEquals("The one which fails was asked", 1, failedRequests.get());
            assertEquals("npm:mailer:greet", findName(List.of(failingFirst.get(1), failingFirst.get(0))));
        } finally {
            other.getServer().waitBeforeTearDown();
            LanguageServersRegistry.getInstance().removeServerDefinition(myFixture.getProject(), other);
        }
    }

    private @Nullable String findName(@NotNull List<LanguageServerItem> servers) throws Exception {
        var names = new LSPQualifiedNames(myFixture.getFile(), new CancellationSupport());
        var name = ApplicationManager.getApplication().executeOnPooledThread(
                () -> names.find(servers, new Position(0, 9)));
        PlatformTestUtil.waitWithEventsDispatching("The name is looked for", name::isDone, IN_MEMORY_TIMEOUT_SECONDS);
        return name.get();
    }

    public void testTheNameOfTheWidestScopeIsCopied() throws Exception {
        open(true, false);
        monikers.put("main.foo:0", List.of(moniker("main.foo#greet", UniquenessLevel.Document),
                moniker("Mailer.greet", UniquenessLevel.Project),
                moniker("shop:Mailer.greet", UniquenessLevel.Scheme),
                moniker("group:Mailer.greet", UniquenessLevel.Group)));

        perform();

        assertEquals("shop:Mailer.greet", copied());
    }

    public void testANameOfTheDocumentOnlyIsNone() throws Exception {
        open(true, false);
        monikers.put("main.foo:0", List.of(moniker("main.foo#greet", UniquenessLevel.Document)));

        perform();

        assertEquals(BEFORE, copied());
        assertEquals(List.of(LanguageServerBundle.message("lsp.qualified.name.none")), hints);
    }

    public void testAPluginChangesTheTextAndTurnsTheActionOff() throws Exception {
        schemeInText = true;
        open(true, false);
        monikers.put("main.foo:0", List.of(moniker("App.Mailer.greet", UniquenessLevel.Project)));

        perform();
        assertEquals("test:App.Mailer.greet", copied());

        enabled = false;
        assertFalse(perform().isVisible());
    }

    public void testTheActionShowsOnceTheLanguageServerRegistersMonikers() throws Exception {
        var server = open(false, false);
        assertFalse("not supported", perform().isVisible());

        MockLanguageServer.INSTANCE.getRemoteProxies().get(0).registerCapability(new RegistrationParams(List.of(
                new Registration("moniker", LSPRequestConstants.TEXT_DOCUMENT_MONIKER))));
        PlatformTestUtil.waitWithEventsDispatching("The monikers are registered",
                () -> server.getClientFeatures().getMonikerFeature().isSupported(myFixture.getFile()),
                IN_MEMORY_TIMEOUT_SECONDS);
        monikers.put("main.foo:0", List.of(moniker("App.Mailer.greet", UniquenessLevel.Project)));

        assertTrue(perform().isEnabledAndVisible());
        assertEquals("App.Mailer.greet", copied());
    }

    private @NotNull LanguageServerItem open(boolean supportsMonikers, boolean supportsDefinitions) throws Exception {
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            capabilities.setMonikerProvider(supportsMonikers);
            capabilities.setDefinitionProvider(supportsDefinitions);
            return capabilities;
        });
        var service = new MockTextDocumentService(CompletableFuture::completedFuture) {
            @Override
            public void didOpen(DidOpenTextDocumentParams params) {
                openFiles.add(nameOf(params.getTextDocument().getUri()));
                super.didOpen(params);
            }

            @Override
            public void didClose(DidCloseTextDocumentParams params) {
                openFiles.remove(nameOf(params.getTextDocument().getUri()));
                super.didClose(params);
            }

            @Override
            public CompletableFuture<Either<List<? extends Location>, List<? extends LocationLink>>> definition(
                    DefinitionParams params) {
                return CompletableFuture.completedFuture(Either.forLeft(
                        definition != null ? List.of(definition) : List.of()));
            }

            @Override
            public CompletableFuture<List<Moniker>> moniker(MonikerParams params) {
                String name = nameOf(params.getTextDocument().getUri());
                String place = name + ":" + params.getPosition().getLine();
                requests.add(place);
                if (failing) {
                    return CompletableFuture.failedFuture(new ResponseErrorException(
                            new ResponseError(ResponseErrorCode.InternalError, "Cannot compute the moniker", null)));
                }
                return CompletableFuture.completedFuture(openFiles.contains(name) ? monikers.get(place) : null);
            }
        };
        MockLanguageServer.INSTANCE.setTextDocumentService(service);
        var file = myFixture.configureByText("main.foo", "mailer.gr<caret>eet()\nend\n");
        var servers = LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(file, null, null).get(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        // The first change of the visible area of the new editor comes in a later event, and would hide a hint
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        return servers.get(0);
    }

    /**
     * Adds a second language server for the file of the test, whose request for the definition fails.
     */
    private @NotNull MockLanguageServerDefinition addAServerWhichFails() {
        var server = new MockLanguageServer(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            capabilities.setMonikerProvider(true);
            capabilities.setDefinitionProvider(true);
            return capabilities;
        });
        server.setTextDocumentService(new MockTextDocumentService(CompletableFuture::completedFuture) {
            @Override
            public CompletableFuture<Either<List<? extends Location>, List<? extends LocationLink>>> definition(
                    DefinitionParams params) {
                failedRequests.incrementAndGet();
                return CompletableFuture.failedFuture(new ResponseErrorException(
                        new ResponseError(ResponseErrorCode.InternalError, "Cannot compute the definition", null)));
            }
        });
        var other = new MockLanguageServerDefinition("mock-server-other", true) {
            @Override
            public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
                return new MockConnectionProvider(server);
            }

            @Override
            public @NotNull MockLanguageServer getServer() {
                return server;
            }
        };
        LanguageServersRegistry.getInstance().addServerDefinition(myFixture.getProject(), other,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.foo"), null)));
        return other;
    }

    private static @NotNull String nameOf(@NotNull String uri) {
        return uri.substring(uri.lastIndexOf('/') + 1);
    }

    private static @NotNull Moniker moniker(@NotNull String identifier, @NotNull String unique) {
        var moniker = new Moniker();
        moniker.setScheme("test");
        moniker.setIdentifier(identifier);
        moniker.setUnique(unique);
        return moniker;
    }

    private @NotNull Presentation perform() {
        var presentation = myFixture.testAction(ActionManager.getInstance().getAction("LSP.CopyQualifiedName"));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        return presentation;
    }

    private static String copied() {
        return CopyPasteManager.getInstance().getContents(DataFlavor.stringFlavor);
    }
}
