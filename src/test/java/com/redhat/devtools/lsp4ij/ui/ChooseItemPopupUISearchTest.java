/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.ui;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.ui.popup.JBPopup;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.speedSearch.ListWithFilter;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import com.redhat.devtools.lsp4ij.dap.settings.ui.ChooseDebugServerTemplatePopupUI;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.ui.ChooseLanguageServerTemplatePopupUI;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.IntStream;

/**
 * The search of the popup of Choose template... finds a template by its name, its id, or the languages, file types and
 * file name patterns of its mappings, as a template whose name doesn't say its language (#2761).
 */
public class ChooseItemPopupUISearchTest extends BasePlatformTestCase {

    public void testALanguageServerTemplateIsFoundByTheLanguageOfItsMappings() {
        assertContainsElements("SourceKit-LSP, by its file type mapping of *.swift files to swift",
                searchLanguageServers("swift"), "sourcekit-lsp");
        assertContainsElements("basedpyright, by the language id of its mappings",
                searchLanguageServers("python"), "basedpyright");
        assertContainsElements("the Ecstasy Language Server, by the file name pattern of its mapping",
                searchLanguageServers("*.x"), "xtc-lsp");
    }

    public void testALanguageServerTemplateIsStillFoundByItsNameAndByItsId() {
        assertContainsElements("by its name", searchLanguageServers("Metals"), "metals");
        assertContainsElements("by its id, which the list shows after its name", searchLanguageServers("gopls"), "gopls");
    }

    public void testADebugAdapterTemplateIsFoundByTheLanguageOfItsMappings() {
        assertContainsElements("CodeLLDB, by its Rust file type", searchDebugAdapters("rust"), "codelldb");
        assertContainsElements("VSCode JS Debug, by its TypeScript file type",
                searchDebugAdapters("typescript"), "vscode-js-debug");
        assertContainsElements("by its name", searchDebugAdapters("Swift"), "swift-lldb");
    }

    public void testAMatchDoesNotGoOnFromOneTermIntoTheNext() {
        // The letters of "go" are in "Groovy" and at the start of "objective-c", but the search matches each on its own
        var groovy = "groovy";
        var go = "go";
        var popup = new ChooseItemPopupUI<>("Choose", List.of(groovy, go), Function.identity(),
                Map.of(groovy, "Groovy", go, "Go")::get,
                item -> item.equals(groovy) ? List.of("objective-c") : List.of(),
                item -> {});

        assertEquals(List.of(go), search(getTestRootDisposable(), popup, "go", Function.identity()));
        assertEquals("a term is found", List.of(groovy),
                search(getTestRootDisposable(), popup, "objective", Function.identity()));
    }

    private @NotNull List<String> searchLanguageServers(@NotNull String text) {
        return search(getTestRootDisposable(), new ChooseLanguageServerTemplatePopupUI(template -> {}), text,
                LanguageServerTemplate::getId);
    }

    private @NotNull List<String> searchDebugAdapters(@NotNull String text) {
        return search(getTestRootDisposable(), new ChooseDebugServerTemplatePopupUI(template -> {}), text,
                DAPTemplate::getId);
    }

    /**
     * Types the given text in the search of the given popup, as the user does, and returns the ids of the items which
     * the list then shows.
     */
    static <T> @NotNull List<String> search(@NotNull Disposable parent,
                                            @NotNull ChooseItemPopupUI<T> ui,
                                            @NotNull String text,
                                            @NotNull Function<T, String> id) {
        JBPopup popup = ui.createPopup();
        Disposer.register(parent, popup);
        @SuppressWarnings("unchecked")
        ListWithFilter<T> filter = UIUtil.findComponentOfType(popup.getContent(), ListWithFilter.class);
        assertNotNull("the popup's list has a search", filter);
        int all = filter.getList().getModel().getSize();
        // As a key typed in the list: the speed search takes the text, then filters the list
        filter.getSpeedSearch().type(text);
        filter.getSpeedSearch().update();
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        ListModel<T> shown = filter.getList().getModel();
        assertTrue("the search for " + text + " leaves out some items", shown.getSize() < all || all <= 2);
        return IntStream.range(0, shown.getSize()).mapToObj(i -> id.apply(shown.getElementAt(i))).toList();
    }
}
