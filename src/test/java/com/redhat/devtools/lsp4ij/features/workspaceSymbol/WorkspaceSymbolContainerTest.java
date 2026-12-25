/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.workspaceSymbol;

import com.intellij.ide.util.gotoByName.ChooseByNameModel;
import com.intellij.ide.util.gotoByName.ChooseByNamePopup;
import com.intellij.ide.util.gotoByName.ChooseByNameViewModel;
import com.intellij.ide.util.gotoByName.DefaultChooseByNameItemProvider;
import com.intellij.ide.util.gotoByName.GotoSymbolModel2;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.module.ModuleTypeManager;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LSPWorkspaceSupport;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.SymbolInformation;
import org.eclipse.lsp4j.SymbolKind;
import org.eclipse.lsp4j.WorkspaceSymbol;
import org.eclipse.lsp4j.WorkspaceSymbolLocation;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * The {@code containerName} of a workspace symbol, which the specification gives "for user interface purposes (e.g.
 * to render a qualifier in the user interface if necessary)": Go to Symbol and Go to Class show it before the path of
 * the symbol's file (#2842), and match a qualified query against it (#2843).
 */
public class WorkspaceSymbolContainerTest extends LSPCodeInsightFixtureTestCase {

    private static final String URI = "file:///main.foo";

    public WorkspaceSymbolContainerTest() {
        super("*.foo");
    }

    public void testTheLocationOfASymbolInformationShowsItsContainerBeforeItsPath() throws Exception {
        var items = search(Either.forLeft(List.of(
                symbolInformation("put", "HashMap"),
                symbolInformation("put", "ListMap"),
                symbolInformation("put", null))));

        String path = items.get(2).getLocationString();
        assertNotNull("the path of the file of the symbols", path);
        assertEquals(List.of("put HashMap " + path, "put ListMap " + path, "put " + path), presentations(items));
        assertEquals("HashMap", items.get(0).getContainerName());
        assertNull(items.get(2).getContainerName());
    }

    public void testTheLocationOfAWorkspaceSymbolShowsItsContainerWithOrWithoutARange() throws Exception {
        var withRange = workspaceSymbol("put", "HashMap", Either.forLeft(location()));
        // Resolved when it is opened, see WorkspaceSymbolResolveTest
        var withoutRange = workspaceSymbol("put", "ListMap", Either.forRight(new WorkspaceSymbolLocation(URI)));
        var plain = workspaceSymbol("put", null, Either.forLeft(location()));
        // An empty container is none
        var empty = workspaceSymbol("put", "", Either.forLeft(location()));

        var items = search(Either.forRight(List.of(withRange, withoutRange, plain, empty)));

        String path = items.get(2).getLocationString();
        assertEquals(List.of("put HashMap " + path, "put ListMap " + path, "put " + path, "put " + path),
                presentations(items));
    }

    public void testGoToSymbolListsEachSymbolOnce() throws Exception {
        // Not once per symbol of its name: the names which the contributor gives are each searched for
        answer(uri -> Either.forLeft(List.of(
                symbolInformation("distance", "Point", uri),
                symbolInformation("distance", "Line", uri),
                symbolInformation("distance", null, uri))));

        assertSameElements(gotoSymbol("distance"), "distance in Point", "distance in Line", "distance");
        assertEquals(3, gotoSymbol("dist").size());
    }

    // A qualified query (#2843)

    public void testAQualifiedQueryIsMatchedAgainstTheContainerOfTheSymbol() throws Exception {
        answer(uri -> Either.forLeft(List.of(
                symbolInformation("distance", "Point", uri),
                symbolInformation("distance", "Line", uri),
                symbolInformation("distance", null, uri))));

        assertEquals(List.of("distance in Point"), gotoSymbol("Point.distance"));
        assertEquals(List.of("distance in Line"), gotoSymbol("Line.distance"));
        // Neither the containers nor the path of the file of the symbols
        assertEquals(List.of(), gotoSymbol("Outline.distance"));
    }

    public void testAQualifiedQueryIsMatchedAgainstTheContainerAsTheLanguageServerWritesIt() throws Exception {
        // As the Ecstasy language server writes a container, with a colon after its module
        answer(uri -> Either.forRight(List.of(
                workspaceSymbol("distance", "Outline:Point", Either.forLeft(location(uri))),
                workspaceSymbol("distance", "ecstasy:maps.Map", Either.forLeft(location(uri))))));

        assertEquals(List.of("distance in Outline:Point"), gotoSymbol("Point.distance"));
        assertEquals(List.of("distance in Outline:Point"), gotoSymbol("Outline:Point.distance"));
        assertEquals(List.of("distance in ecstasy:maps.Map"), gotoSymbol("Map.distance"));
        assertEquals(List.of("distance in ecstasy:maps.Map"), gotoSymbol("maps.Map.distance"));
        assertEquals(List.of("distance in ecstasy:maps.Map"), gotoSymbol("ecstasy:maps.Map.distance"));
    }

    public void testAQualifiedQueryIsMatchedAgainstThePathOfASymbolWithoutContainer() throws Exception {
        // As before: IntelliJ qualifies the name of an item without a qualified name with its location string, while a
        // symbol with a container is qualified with its container only
        answer(uri -> Either.forLeft(List.of(symbolInformation("distance", null, uri),
                symbolInformation("distance", "Point", uri))));

        assertEquals(List.of("distance"), gotoSymbol("main.distance"));
    }

    /**
     * Sets the answer of the language server to every 'workspace/symbol' request, with symbols in a file of a module of
     * the project, whose URI the given function takes.
     */
    private void answer(@NotNull Function<String, Either<List<? extends SymbolInformation>, List<? extends WorkspaceSymbol>>> answer) {
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            capabilities.setWorkspaceSymbolProvider(true);
            return capabilities;
        });
        var file = myFixture.configureByText("main.foo", "class Point { distance }\n");
        // The symbols are in the file, which Go to Symbol lists only when it finds it
        MockLanguageServer.INSTANCE.getWorkspaceService().setWorkspaceSymbols(
                answer.apply(LSPIJUtils.toUriAsString(file.getVirtualFile())));
        // A file of a module of the project, which the scope of Go to Symbol accepts
        var root = file.getVirtualFile().getParent();
        Module module = WriteAction.computeAndWait(() -> ModuleManager.getInstance(myFixture.getProject())
                .newModule(root.toNioPath().resolve("symbols.iml"),
                        ModuleTypeManager.getInstance().getDefaultModuleType().getId()));
        PsiTestUtil.addContentRoot(module, root);
        awaitLanguageServers(file);
    }

    /**
     * Returns the items which Go to Symbol lists for the given pattern, with LSP4IJ's contributor only, as IntelliJ
     * filters them: the name of each, and its container when it has one.
     */
    private @NotNull List<String> gotoSymbol(@NotNull String pattern) throws Exception {
        Project project = myFixture.getProject();
        var model = new GotoSymbolModel2(project, List.of(new LSPWorkspaceGotoSymbolContributor()), getTestRootDisposable());
        var viewModel = new ChooseByNameViewModel() {
            @Override
            public Project getProject() {
                return project;
            }

            @Override
            public @NotNull ChooseByNameModel getModel() {
                return model;
            }

            @Override
            public boolean isSearchInAnyPlace() {
                return false;
            }

            @Override
            public @NotNull String transformPattern(@NotNull String pattern) {
                return pattern;
            }

            @Override
            public boolean canShowListForEmptyPattern() {
                return false;
            }

            @Override
            public int getMaximumListSizeLimit() {
                return 100;
            }
        };
        // As the popup of Go to Symbol sets it, for the query of 'workspace/symbol'
        project.putUserData(ChooseByNamePopup.CURRENT_SEARCH_PATTERN, pattern);
        var found = new CopyOnWriteArrayList<String>();
        // In a read action, as Search Everywhere runs the contributors
        var search = ApplicationManager.getApplication().executeOnPooledThread(() ->
                ProgressManager.getInstance().runProcess(() -> ReadAction.run(() -> new DefaultChooseByNameItemProvider(null)
                        .filterElements(viewModel, pattern, true, ProgressManager.getGlobalProgressIndicator(), item -> {
                            var data = (WorkspaceSymbolData) item;
                            found.add(data.getContainerName() != null ?
                                    data.getName() + " in " + data.getContainerName() : data.getName());
                            return true;
                        })), new EmptyProgressIndicator()));
        PlatformTestUtil.waitWithEventsDispatching("Go to Symbol must list the items of " + pattern, search::isDone, 10);
        search.get();
        return List.copyOf(found);
    }

    /**
     * Returns the items of a 'workspace/symbol' request which the language server answers with the given symbols.
     */
    private @NotNull List<WorkspaceSymbolData> search(@NotNull Either<List<? extends SymbolInformation>, List<? extends WorkspaceSymbol>> answer) throws Exception {
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            capabilities.setWorkspaceSymbolProvider(true);
            return capabilities;
        });
        MockLanguageServer.INSTANCE.getWorkspaceService().setWorkspaceSymbols(answer);
        awaitLanguageServers(myFixture.configureByText("main.foo", "class HashMap { put }\n"));

        var items = LSPWorkspaceSupport.getSupport(myFixture.getProject()).getWorkspaceSymbolSupport()
                .getWorkspaceSymbol(new LSPWorkspaceSymbolParams("put"));
        PlatformTestUtil.waitWithEventsDispatching("The language server must answer", items::isDone, 10);
        return items.get(1, TimeUnit.SECONDS);
    }

    /**
     * Returns the presentable text and the location string of each item, as Go to Symbol shows them.
     */
    private static @NotNull List<String> presentations(@NotNull List<WorkspaceSymbolData> items) {
        return items.stream().map(item -> item.getPresentableText() + " " + item.getLocationString()).toList();
    }

    private static @NotNull SymbolInformation symbolInformation(@NotNull String name, @Nullable String containerName) {
        return symbolInformation(name, containerName, URI);
    }

    private static @NotNull SymbolInformation symbolInformation(@NotNull String name,
                                                                @Nullable String containerName,
                                                                @NotNull String uri) {
        var symbol = new SymbolInformation(name, SymbolKind.Method, location(uri));
        symbol.setContainerName(containerName);
        return symbol;
    }

    private static @NotNull WorkspaceSymbol workspaceSymbol(@NotNull String name,
                                                            @Nullable String containerName,
                                                            @NotNull Either<Location, WorkspaceSymbolLocation> location) {
        var symbol = new WorkspaceSymbol(name, SymbolKind.Method, location);
        symbol.setContainerName(containerName);
        return symbol;
    }

    private static @NotNull Location location() {
        return location(URI);
    }

    private static @NotNull Location location(@NotNull String uri) {
        return new Location(uri, new Range(new Position(0, 14), new Position(0, 22)));
    }
}
