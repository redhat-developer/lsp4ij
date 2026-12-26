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

import com.intellij.ide.IdeTooltipManager;
import com.intellij.openapi.ui.popup.JBPopup;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.HintHint;
import com.intellij.ui.SimpleColoredComponent;
import com.intellij.ui.speedSearch.ListWithFilter;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import com.redhat.devtools.lsp4ij.dap.settings.ui.ChooseDebugServerTemplatePopupUI;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.ui.ChooseLanguageServerTemplatePopupUI;
import com.redhat.devtools.lsp4ij.templates.ServerTemplate;
import com.redhat.devtools.lsp4ij.ui.ChooseServerTemplatePopupUI.Installation;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import javax.swing.JEditorPane;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Insets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.IntStream;

import static com.redhat.devtools.lsp4ij.ui.ChooseServerTemplatePopupUI.getInstallation;

/**
 * The popup of Choose template... shows the languages of each template, the name of its server and its id in columns,
 * sorted by the languages, with a tooltip and a search hint (#2762).
 */
public class ChooseServerTemplatePopupUITest extends BasePlatformTestCase {

    public void testEachRowShowsTheLanguagesTheServerAndTheIdInColumns() {
        JList<LanguageServerTemplate> list = listOf(new ChooseLanguageServerTemplatePopupUI(template -> {}));
        Row metals = row(list, "metals");
        Row gopls = row(list, "gopls");
        assertEquals(List.of("Scala", "Metals", "metals"), metals.fragments());
        assertEquals("a template whose id names its server has no name of a server",
                List.of("Go", "gopls"), gopls.fragments());
        // The ids of both rows start at the same place, after the column of the names of the servers
        int metalsId = metals.starts().get(2);
        assertTrue("the id is after the language and the server: " + metals.starts(),
                metalsId > metals.starts().get(1) && metals.starts().get(1) > metals.starts().get(0));
        assertEquals("the ids are in one column", metalsId, (int) gopls.starts().get(1));
        assertEquals("the servers are in one column", metals.starts().get(1),
                row(list, "omnisharp-roslyn").starts().get(1));
    }

    public void testTheColumnsStayInPlaceWhenTheSearchHighlightsPartOfTheLanguages() {
        JBPopup popup = new ChooseLanguageServerTemplatePopupUI(template -> {}).createPopup();
        Disposer.register(getTestRootDisposable(), popup);
        @SuppressWarnings("unchecked")
        ListWithFilter<LanguageServerTemplate> filter =
                UIUtil.findComponentOfType(popup.getContent(), ListWithFilter.class);
        assertNotNull(filter);
        JList<LanguageServerTemplate> list = filter.getList();
        Row before = row(list, "metals");
        filter.getSpeedSearch().type("Sca");
        filter.getSpeedSearch().update();
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        Row searched = row(list, "metals");
        assertEquals("the search highlights where it matched the languages",
                List.of("Sca", "la", "Metals", "metals"), searched.fragments());
        assertTrue("the rest of the languages stays in their column: " + searched.starts(),
                searched.starts().get(1) < before.starts().get(1));
        assertEquals("the server starts where it did", before.starts().get(1), searched.starts().get(2));
        assertEquals("the id starts where it did", before.starts().get(2), searched.starts().get(3));
    }

    public void testTheTemplatesAreSortedByTheirLanguagesIgnoringCase() {
        List<String> languageServers = ids(listOf(new ChooseLanguageServerTemplatePopupUI(template -> {})));
        List<String> debugAdapters = ids(listOf(new ChooseDebugServerTemplatePopupUI(template -> {})));
        assertAdjacent(languageServers, "omnisharp-roslyn", "roslyn-language-server");
        assertAdjacent(languageServers, "erlang-elp", "erlang-ls");
        assertEquals("Apache Camel before CSS, as the case is ignored",
                List.of("camel-lsp-server", "vscode-css-language-server"),
                languageServers.stream()
                        .filter(id -> id.equals("camel-lsp-server") || id.equals("vscode-css-language-server"))
                        .toList());
        assertTrue("netcoredbg (.NET), C#, is no longer last: " + debugAdapters,
                debugAdapters.indexOf("netcoredbg") < debugAdapters.indexOf("python-debugpy"));
    }

    public void testATemplateWithoutLanguagesShowsItsNameAndItsIdAsBefore() {
        LanguageServerTemplate described = template("described", "A Described Server", "Kotlin", null);
        LanguageServerTemplate plain = template("plain", "Java Server of a Plugin", null, null);
        JList<LanguageServerTemplate> list = listOf(new ChooseServerTemplatePopupUI<>("Choose",
                List.of(described, plain), template -> {}));
        assertEquals("sorted by its name, among the languages of the others", List.of("plain", "described"),
                ids(list));
        assertEquals(List.of("Java Server of a Plugin", " - ", "plain"), row(list, "plain").fragments());
        assertEquals(List.of("Kotlin", "described"), row(list, "described").fragments());
    }

    public void testTheTooltipHasTheNameTheDescriptionAndATableOfTheLanguagesTheFilesAndHowToInstall() {
        JList<LanguageServerTemplate> list = listOf(new ChooseLanguageServerTemplatePopupUI(template -> {}));
        String tooltip = row(list, "metals").tooltip();
        assertNotNull(tooltip);
        assertTrue(tooltip, tooltip.contains("<b>Scala Language Server (Metals)</b>"));
        assertTrue(tooltip, tooltip.contains("The Scala language server of Scalameta"));
        // A label before each value, in the order of the table, of one width for every template (#2875)
        assertTrue(tooltip, tooltip.contains(" width=\"" + JBUI.scale(360) + "\""));
        int languages = tooltip.indexOf(">Languages</font></td>");
        int files = tooltip.indexOf(">Files</font></td>");
        int install = tooltip.indexOf(">Install</font></td>");
        assertTrue("the labels, in their order: " + tooltip, 0 < languages && languages < files && files < install);
        assertTrue(tooltip, tooltip.contains(">Scala</td>"));
        assertTrue(tooltip, tooltip.contains(">*.scala, *.sbt, *.sc"));
        assertTrue("Metals has an installer: " + tooltip, tooltip.contains(">By LSP4IJ, if it is missing</td>"));
        // Not its page, which the tooltip can't open
        assertFalse(tooltip, tooltip.contains("docs/user-defined-ls/metals.md"));

        String julia = row(list, "julia").tooltip();
        assertNotNull(julia);
        assertTrue("the Julia language server has no installer: " + julia,
                julia.contains(">By you, as its instructions say</td>"));

        String sourceKit = row(list, "sourcekit-lsp").tooltip();
        assertNotNull(sourceKit);
        assertTrue("the installer of SourceKit-LSP only sets its command: " + sourceKit,
                sourceKit.contains(">By you: LSP4IJ finds and configures it</td>"));

        String clangd = row(list, "clangd").tooltip();
        assertNotNull(clangd);
        assertTrue("the many patterns of clangd are cut: " + clangd, clangd.contains(", …"));
    }

    public void testTheTooltipHasOneWidthAndWrapsALongListOfFiles() {
        JList<LanguageServerTemplate> list = listOf(new ChooseLanguageServerTemplatePopupUI(template -> {}));
        // As the IDE shows the tooltips: the ten files of clangd, on one line, would be twice as wide as the table
        JEditorPane clangd = rendered(row(list, "clangd").tooltip());
        JEditorPane julia = rendered(row(list, "julia").tooltip());
        Insets insets = clangd.getInsets();
        int width = clangd.getPreferredSize().width - insets.left - insets.right;
        assertEquals("a long list of files wraps in its column rather than widening the tooltip",
                julia.getPreferredSize().width, clangd.getPreferredSize().width);
        assertTrue("the width of the table: " + width, width <= JBUI.scale(360));
    }

    /**
     * Returns the pane which the IDE shows the given tooltip in.
     */
    private static @NotNull JEditorPane rendered(@Nullable String tooltip) {
        assertNotNull(tooltip);
        return IdeTooltipManager.initPane(tooltip, new HintHint().setAwtTooltip(true), null);
    }

    public void testTheTooltipEscapesTheTextOfATemplate() {
        // As one of another plugin, whose text the tooltip shows as it is, not as HTML
        LanguageServerTemplate template = template("escaped", "A <b>Server</b> & Co", "C & <C++>", null);
        JList<LanguageServerTemplate> list = listOf(new ChooseServerTemplatePopupUI<>("Choose", List.of(template),
                chosen -> {}));
        String tooltip = row(list, "escaped").tooltip();
        assertNotNull(tooltip);
        assertTrue(tooltip, tooltip.contains("<b>A &lt;b&gt;Server&lt;/b&gt; &amp; Co</b>"));
        assertTrue(tooltip, tooltip.contains(">C &amp; &lt;C++&gt;</td>"));
    }

    public void testTheSearchHighlightsTheLanguageWhichItIsRatherThanItsLettersInTwoLanguages() {
        // Not the C of "C" and the ++ of "C++" (#2887)
        JList<LanguageServerTemplate> list = searched("c++");
        assertEquals(List.of("C, ", "C++", ", Objective-C, CUDA", "clangd"),
                row(list, "clangd").fragments().subList(0, 4));
        String tooltip = row(list, "clangd").tooltip();
        assertNotNull(tooltip);
        assertEquals(tooltip, "C, [C++], Objective-C, CUDA", highlighted(tooltip, "Languages"));
        // The letters in several words still match, as in the name of OmniSharp, C# Language Server (OmniSharp)
        String omniSharp = row(searched("css"), "omnisharp-roslyn").tooltip();
        assertNotNull(omniSharp);
        assertTrue(omniSharp, marked(omniSharp).contains("[C]# Language [S]erver (Omni[S]harp)"));
    }

    public void testTheTooltipShowsTheFilesWhichTheSearchMatchedFirst() {
        // *.swift isn't among the first ten files of Harper (#2887)
        String all = row(searched(""), "harper-ls").tooltip();
        assertNotNull(all);
        assertFalse(all, all.contains("swift"));
        assertFalse("nothing is highlighted without a search: " + all, all.contains("background-color"));

        String swift = row(searched("swift"), "harper-ls").tooltip();
        assertNotNull(swift);
        String files = highlighted(swift, "Files");
        assertTrue(files, files.startsWith("*.[swift], "));
        assertEquals("ten files, and that there are more: " + files, 11, files.split(", ").length);
        assertTrue(files, files.endsWith(", …"));
    }

    /**
     * Returns the value of the given label in the given tooltip, with what is highlighted in brackets.
     */
    private static @NotNull String highlighted(@NotNull String tooltip, @NotNull String label) {
        String value = marked(tooltip);
        value = value.substring(value.indexOf(">" + label + "</font></td>") + label.length());
        value = value.substring(value.indexOf("<td"));
        return value.substring(value.indexOf('>') + 1, value.indexOf("</td>"));
    }

    private static @NotNull String marked(@NotNull String tooltip) {
        return tooltip.replaceAll("<span style=\"background-color: #[0-9a-f]{6}; color: #[0-9a-f]{6}\">([^<]*)</span>",
                "[$1]");
    }

    public void testAnInstallerWhichOnlySetsTheCommandDoesntInstallTheServer() {
        assertEquals(Installation.MANUAL, getInstallation(null));
        assertEquals(Installation.MANUAL, getInstallation(" "));
        assertEquals(Installation.CONFIGURED,
                getInstallation("{\"run\": {\"configureServer\": {\"command\": \"gdb -i dap\"}}}"));
        assertEquals("a download which follows the command installs", Installation.INSTALLED,
                getInstallation("{\"run\": {\"configureServer\": {\"command\": \"x\","
                        + " \"onFail\": {\"download\": {\"url\": \"https://example.org/x.zip\"}}}}}"));
        assertEquals(Installation.INSTALLED,
                getInstallation("{\"run\": {\"download\": {\"url\": \"https://example.org/x.zip\"}}}"));
    }

    public void testAnInstallerWhoseTasksInstallNothingDoesntInstallTheServer() {
        assertEquals("without run, nothing installs it", Installation.MANUAL,
                getInstallation("{\"check\": {\"exec\": {\"command\": \"x --version\"}}}"));
        assertEquals(Installation.CONFIGURED,
                getInstallation("{\"run\": {\"showMessage\": {\"content\": \"Install x\"}}}"));
        assertEquals("a check of the runtime, which the command follows", Installation.CONFIGURED,
                getInstallation("{\"run\": {\"checkRuntime\": {\"name\": \"java\","
                        + " \"onSuccess\": {\"configureServer\": {\"command\": \"java -jar x.jar\"}}}}}"));
        assertEquals("a command which follows a check of the runtime installs", Installation.INSTALLED,
                getInstallation("{\"run\": {\"checkRuntime\": {\"name\": \"node\","
                        + " \"onSuccess\": {\"exec\": {\"command\": \"npm install x\"}}}}}"));
        assertEquals("a task of another plugin may install it", Installation.INSTALLED,
                getInstallation("{\"run\": {\"installX\": {}}}"));
    }

    public void testTheSearchShowsTheTemplatesOfTheLanguageFirstAndEnterChoosesTheFirst() {
        for (var search : List.of(List.of("swift", "sourcekit-lsp"), List.of("rust", "rust-analyzer"),
                List.of("python", "basedpyright"), List.of("Python", "basedpyright"))) {
            JList<LanguageServerTemplate> list = searched(search.get(0));
            List<String> found = ids(list);
            assertEquals("the template whose first language is " + search.get(0) + " comes first: " + found,
                    search.get(1), found.get(0));
            assertEquals("Enter chooses it", search.get(1), list.getSelectedValue().getId());
            assertTrue("Harper, whose file name patterns have " + search.get(0) + ", comes after: " + found,
                    found.indexOf("harper-ls") > found.indexOf(search.get(1)));
        }
        // The languages before the server: Candor, which has Swift among others, before Harper, found by its files
        List<String> swift = ids(searched("swift"));
        assertTrue(swift.toString(), swift.indexOf("candor-lsp") < swift.indexOf("harper-ls"));
    }

    public void testEnterChoosesTheFirstTemplateAlsoIfTheNameOfALaterOneStartsWithTheSearch() {
        // The platform selects the first template whose name starts with the search, as CSS Language Server for css
        for (String text : List.of("css", "rus", "type", "swift")) {
            JList<LanguageServerTemplate> list = searched(text);
            assertEquals("Enter chooses the first template which " + text + " finds: " + ids(list), 0,
                    list.getSelectedIndex());
        }
        JList<DAPTemplate> debugAdapters = searched(new ChooseDebugServerTemplatePopupUI(template -> {}), "c");
        assertEquals("Enter chooses the first debug adapter which c finds: " + ids(debugAdapters), 0,
                debugAdapters.getSelectedIndex());
    }

    public void testARowWhichTheSearchFindsOnlyByItsFilesShowsTheFileWhichItMatched() {
        JList<LanguageServerTemplate> list = searched("swift");
        assertEquals("after the id, the shortest file name pattern of Harper which the search matched",
                "*.swift", hint(row(list, "harper-ls"), "harper-ls"));
        assertFalse("a row which the search finds by its languages shows no file: " + row(list, "sourcekit-lsp"),
                row(list, "sourcekit-lsp").fragments().stream().anyMatch(fragment -> fragment.contains("*.")));
    }

    public void testARowWhichTheSearchFindsOnlyByItsNameShowsTheName() {
        // The search matches the first letters of the words of the name, which the row doesn't show
        JList<LanguageServerTemplate> list = searched("css");
        assertEquals("after the id, the name of OmniSharp, which the search matched",
                "C# Language Server (OmniSharp)", hint(row(list, "omnisharp-roslyn"), "omnisharp-roslyn"));
        assertNull("a row which shows what the search matched has no hint",
                hint(row(list, "vscode-css-language-server"), "vscode-css-language-server"));
    }

    public void testTheHintsFitInThePopupAsItOpensWithoutAScrollBar() {
        // As the popup opens: as wide as its rows, before there are any hints, which the room after the id is for
        JScrollPane languageServers = searchedAsItShows(new ChooseLanguageServerTemplatePopupUI(template -> {}),
                "swift");
        assertEquals("*.swift", hint(row(list(languageServers), "harper-ls"), "harper-ls"));
        assertHintsFit(languageServers, "swift");
        // OmniSharp's name, shortened, with what the search matched in what it keeps highlighted
        JScrollPane css = searchedAsItShows(new ChooseLanguageServerTemplatePopupUI(template -> {}), "css");
        assertHintsFit(css, "css");
        // After the id and the gap, the hint in several fragments: the matches, highlighted, and the rest
        Row omniSharp = row(list(css), "omnisharp-roslyn");
        assertTrue("the hint of OmniSharp is highlighted where the search matched it: " + omniSharp.fragments(),
                omniSharp.fragments().size() > omniSharp.fragments().indexOf("omnisharp-roslyn") + 3);
        // More templates than the list shows at once, with a vertical scroll bar
        assertHintsFit(searchedAsItShows(new ChooseLanguageServerTemplatePopupUI(template -> {}), "c"), "c");
        // The room which the popup opens with, after its widest row, fits these file name patterns of Perl and Python
        // for c, whatever the font: without it, *.cpy doesn't fit
        List<String> debugAdapters = assertHintsFit(
                searchedAsItShows(new ChooseDebugServerTemplatePopupUI(template -> {}), "c"), "c");
        assertTrue(debugAdapters.toString(), debugAdapters.containsAll(List.of("*.cgi", "*.cpy")));
    }

    /**
     * Asserts that the list of the given scroll pane shows no horizontal scroll bar after the given search, and that
     * each row fits in it, and returns the hints which it shows.
     */
    private <T extends ServerTemplate> @NotNull List<String> assertHintsFit(@NotNull JScrollPane scrollPane,
                                                                           @NotNull String search) {
        JList<T> list = list(scrollPane);
        List<String> hints = ids(list).stream()
                .map(id -> hint(row(list, id), id))
                .filter(Objects::nonNull)
                .toList();
        assertFalse(search + " finds templates with hints", hints.isEmpty());
        assertFalse("no horizontal scroll bar for the hints of " + search + ": " + hints,
                scrollPane.getHorizontalScrollBar().isVisible());
        // Left of the room of the vertical scroll bar, which the insets have on Windows and Linux
        Insets insets = list.getInsets();
        for (int i = 0; i < list.getModel().getSize(); i++) {
            Component row = list.getCellRenderer().getListCellRendererComponent(list, list.getModel().getElementAt(i),
                    i, false, false);
            assertTrue("the row of " + list.getModel().getElementAt(i).getId() + " fits in the list",
                    row.getPreferredSize().width <= list.getVisibleRect().width - insets.left - insets.right);
        }
        return hints;
    }

    /**
     * Returns the hint of the given row: what it shows after the given id, which the highlighting of the search may
     * split in several fragments, or null if nothing.
     */
    private static @Nullable String hint(@NotNull Row row, @NotNull String id) {
        String text = String.join("", row.fragments());
        int index = text.indexOf(id);
        assertTrue(row.fragments().toString(), index >= 0);
        String hint = text.substring(index + id.length()).trim();
        return hint.isEmpty() ? null : hint;
    }

    @SuppressWarnings("unchecked")
    private static <T> @NotNull JList<T> list(@NotNull JScrollPane scrollPane) {
        return (JList<T>) scrollPane.getViewport().getView();
    }

    /**
     * Returns the scroll pane of the list of the given popup after the given search, with the popup laid out as it
     * shows: as wide as it opens, before the search, which doesn't make it wider.
     */
    private <T> @NotNull JScrollPane searchedAsItShows(@NotNull ChooseItemPopupUI<T> ui, @NotNull String text) {
        JBPopup popup = ui.createPopup();
        Disposer.register(getTestRootDisposable(), popup);
        JComponent content = popup.getContent();
        JPanel window = new JPanel(new BorderLayout());
        window.add(content, BorderLayout.CENTER);
        window.addNotify();
        Disposer.register(getTestRootDisposable(), window::removeNotify);
        window.setSize(content.getPreferredSize());
        layOut(window);
        @SuppressWarnings("unchecked")
        ListWithFilter<T> filter = UIUtil.findComponentOfType(content, ListWithFilter.class);
        assertNotNull(filter);
        filter.getSpeedSearch().type(text);
        filter.getSpeedSearch().update();
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        layOut(window);
        JScrollPane scrollPane = UIUtil.findComponentOfType(content, JScrollPane.class);
        assertNotNull(scrollPane);
        return scrollPane;
    }

    private static void layOut(@NotNull Component component) {
        component.doLayout();
        if (component instanceof Container container) {
            for (Component child : container.getComponents()) {
                layOut(child);
            }
        }
    }

    public void testWithoutASearchTheTemplatesAreInTheirOrderAgain() {
        JBPopup popup = new ChooseLanguageServerTemplatePopupUI(template -> {}).createPopup();
        Disposer.register(getTestRootDisposable(), popup);
        @SuppressWarnings("unchecked")
        ListWithFilter<LanguageServerTemplate> filter =
                UIUtil.findComponentOfType(popup.getContent(), ListWithFilter.class);
        assertNotNull(filter);
        List<String> before = ids(filter.getList());
        filter.getSpeedSearch().type("swift");
        filter.getSpeedSearch().update();
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        filter.getSpeedSearch().updatePattern("");
        filter.getSpeedSearch().update();
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertEquals(before, ids(filter.getList()));
    }

    public void testTheBottomOfThePopupSaysToTypeAndHowManyTemplatesTheSearchFinds() {
        JBPopup popup = new ChooseLanguageServerTemplatePopupUI(template -> {}).createPopup();
        Disposer.register(getTestRootDisposable(), popup);
        assertTrue(texts(popup).toString(),
                texts(popup).stream().anyMatch(text -> text.contains("Just type to search")));
        @SuppressWarnings("unchecked")
        ListWithFilter<LanguageServerTemplate> filter =
                UIUtil.findComponentOfType(popup.getContent(), ListWithFilter.class);
        assertNotNull(filter);
        int all = filter.getList().getModel().getSize();
        filter.getSpeedSearch().type("Erlang");
        filter.getSpeedSearch().update();
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertTrue(texts(popup).toString(),
                texts(popup).stream().anyMatch(text -> text.contains("2 of " + all + " templates")));
    }

    public void testTheSearchFindsATemplateByItsLanguagesAndTheNameOfItsServer() {
        var cSharp = ChooseItemPopupUISearchTest.search(getTestRootDisposable(),
                new ChooseLanguageServerTemplatePopupUI(template -> {}), "C#", LanguageServerTemplate::getId);
        assertTrue(cSharp.toString(), cSharp.containsAll(List.of("omnisharp-roslyn", "roslyn-language-server")));
        assertEquals("the language of Harper, which its name doesn't say", List.of("harper-ls"),
                ChooseItemPopupUISearchTest.search(getTestRootDisposable(),
                        new ChooseLanguageServerTemplatePopupUI(template -> {}), "English",
                        LanguageServerTemplate::getId));
        assertEquals("the name of the server, which the name of the template doesn't say", List.of("julia"),
                ChooseItemPopupUISearchTest.search(getTestRootDisposable(),
                        new ChooseLanguageServerTemplatePopupUI(template -> {}), "LanguageServer.jl",
                        LanguageServerTemplate::getId));
        assertEquals(List.of("buildx-dockerfile"), ChooseItemPopupUISearchTest.search(getTestRootDisposable(),
                new ChooseDebugServerTemplatePopupUI(template -> {}), "Buildx", DAPTemplate::getId));
    }

    private static @NotNull LanguageServerTemplate template(@NotNull String id,
                                                            @NotNull String name,
                                                            @Nullable String language,
                                                            @Nullable String type) {
        var template = new LanguageServerTemplate();
        template.setId(id);
        template.setName(name);
        template.setLanguage(language);
        template.setType(type);
        return template;
    }

    @SuppressWarnings("unchecked")
    private <T> @NotNull JList<T> listOf(@NotNull ChooseItemPopupUI<T> ui) {
        JBPopup popup = ui.createPopup();
        Disposer.register(getTestRootDisposable(), popup);
        JList<T> list = UIUtil.findComponentOfType(popup.getContent(), JList.class);
        assertNotNull("the popup has a list", list);
        return list;
    }

    /**
     * Returns the list of a popup of the language server templates, after the given search, as typed in it.
     */
    private @NotNull JList<LanguageServerTemplate> searched(@NotNull String text) {
        return searched(new ChooseLanguageServerTemplatePopupUI(template -> {}), text);
    }

    /**
     * Returns the list of the given popup after the given search, as typed in it, and once what the search does after
     * the platform is done.
     */
    private <T> @NotNull JList<T> searched(@NotNull ChooseItemPopupUI<T> ui, @NotNull String text) {
        JBPopup popup = ui.createPopup();
        Disposer.register(getTestRootDisposable(), popup);
        @SuppressWarnings("unchecked")
        ListWithFilter<T> filter = UIUtil.findComponentOfType(popup.getContent(), ListWithFilter.class);
        assertNotNull(filter);
        filter.getSpeedSearch().type(text);
        filter.getSpeedSearch().update();
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        return filter.getList();
    }

    private static <T extends ServerTemplate> @NotNull List<String> ids(@NotNull JList<T> list) {
        return IntStream.range(0, list.getModel().getSize())
                .mapToObj(i -> list.getModel().getElementAt(i).getId())
                .toList();
    }

    /**
     * A row as the list rendered it: its texts, the x at which each starts, and its tooltip.
     */
    private record Row(@NotNull List<String> fragments, @NotNull List<Integer> starts, @Nullable String tooltip) {
    }

    /**
     * Returns the row of the template of the given id, as the list renders it. The renderer is one component for all
     * rows, so that what it shows is read before the next row is rendered.
     */
    private static <T extends ServerTemplate> @NotNull Row row(@NotNull JList<T> list, @NotNull String id) {
        int index = ids(list).indexOf(id);
        assertTrue(id + " is in the list", index >= 0);
        Component component = list.getCellRenderer()
                .getListCellRendererComponent(list, list.getModel().getElementAt(index), index, false, false);
        assertInstanceOf(component, SimpleColoredComponent.class);
        var row = (SimpleColoredComponent) component;
        // Laid out as wide as the list could make it, so that each fragment has a place
        row.setSize(new Dimension(2000, row.getPreferredSize().height));
        List<String> fragments = new ArrayList<>();
        for (var fragment = row.iterator(); fragment.hasNext(); ) {
            fragments.add(fragment.next());
        }
        List<Integer> starts = IntStream.range(0, fragments.size())
                .mapToObj(fragment -> IntStream.range(0, row.getWidth())
                        .filter(x -> row.findFragmentAt(x) == fragment)
                        .findFirst()
                        .orElseThrow(() -> new AssertionError("fragment " + fragment + " of " + fragments)))
                .toList();
        return new Row(fragments, starts, row.getToolTipText());
    }

    private static void assertAdjacent(@NotNull List<String> ids, @NotNull String first, @NotNull String second) {
        assertEquals(first + " and " + second + " stand together: " + ids, 1,
                Math.abs(ids.indexOf(first) - ids.indexOf(second)));
    }

    /**
     * Returns the texts of the labels of the given popup, as the text at its bottom.
     */
    private static @NotNull List<String> texts(@NotNull JBPopup popup) {
        return UIUtil.findComponentsOfType(popup.getContent(), JLabel.class).stream()
                .map(JLabel::getText)
                .filter(Objects::nonNull)
                .toList();
    }
}
