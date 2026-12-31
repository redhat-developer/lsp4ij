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

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.HtmlBuilder;
import com.intellij.openapi.util.text.HtmlChunk;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.ColorUtil;
import com.intellij.ui.Gray;
import com.intellij.ui.JBColor;
import com.intellij.ui.SimpleColoredComponent;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.speedSearch.SpeedSearchSupply;
import com.intellij.ui.speedSearch.SpeedSearchUtil;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.templates.ServerTemplate;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Insets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * The popup of Choose template..., of a language server or a debug adapter (#2762). Each row shows the languages of a
 * template, the name of its server and its id, in three columns, sorted by the languages, so that the templates of a
 * language stand together, rather than the name of the template, which says its language anywhere or not at all.
 * The tooltip of a row has the name and the description of the template, and a table of its languages, its files and
 * how it is installed, with what the search matched highlighted, and the bottom of the popup says that typing searches,
 * and how many templates the search finds.
 * <p>
 * A template without {@code language}, as one of a plugin, shows its name and its id, as before, and is sorted by its
 * name.
 *
 * @param <T> the kind of template.
 */
@ApiStatus.Internal
public class ChooseServerTemplatePopupUI<T extends ServerTemplate> extends ChooseItemPopupUI<T> {

    /**
     * The space between two columns, unscaled.
     */
    private static final int COLUMN_GAP = 16;

    /**
     * What a row shows between the id and the hint which says why the search finds it.
     */
    private static final String HINT_GAP = "  ";

    /**
     * What a row shows at the end of a hint which is too wide for the list.
     */
    private static final String ELLIPSIS = "\u2026";

    /**
     * The most files which the tooltip names: some templates have dozens of patterns.
     */
    private static final int TOOLTIP_FILES = 10;

    /**
     * The width of the tooltip, unscaled, which is the same for every template, so that a long list of files wraps in
     * its column rather than making the tooltip wider (#2875).
     */
    private static final int TOOLTIP_WIDTH = 360;

    /**
     * The space between a label of the tooltip and its value, and above the table of the tooltip, unscaled.
     */
    private static final int TOOLTIP_LABEL_GAP = 8;

    /**
     * The color of the text which the search matched, on the background of a match, as SimpleColoredComponent has it.
     */
    private static final JBColor MATCH_FOREGROUND = new JBColor(Gray._50, Gray._0);

    private static final String RUN_JSON_PROPERTY = "run";
    private static final String CONFIGURE_SERVER_JSON_PROPERTY = "configureServer";
    private static final String ON_SUCCESS_JSON_PROPERTY = "onSuccess";
    private static final String ON_FAIL_JSON_PROPERTY = "onFail";
    // The tasks of LSP4IJ which don't install the server: they check what it needs, set its command or an input,
    // start it, tell the user something, or install the colors of its files. The tasks which follow them may install
    // it, as may a task of another plugin
    private static final Set<String> NOT_INSTALLING_TASKS = Set.of(CONFIGURE_SERVER_JSON_PROPERTY, "showMessage",
            "checkRuntime", "fileExists", "setInput", "replaceTemplateCommand", "initialize", "textMateBundle");

    // The ranks of a template for a search, by where it finds the template, the first first (#2875): the first of its
    // languages, which is the search, another one which is, one which has the search, the name of its server, its id
    // or its name, and else only the terms of its mappings, as the file name patterns which Harper has of most
    // languages
    private static final int FIRST_LANGUAGE = 0;
    private static final int LANGUAGE = 1;
    private static final int PART_OF_A_LANGUAGE = 2;
    private static final int SERVER_ID_OR_NAME = 3;
    private static final int MAPPINGS_ONLY = 4;

    /**
     * Where the columns of the name of the server and of the id start, and where the room for a hint after the id
     * ends, for the font which they were measured in.
     */
    private record Columns(@NotNull Font font, int type, int id, int end) {
    }

    /**
     * The columns, measured for the font of the list when a row is first shown in it. Only the UI thread uses them.
     */
    private @Nullable Columns columns;

    /**
     * Creates the popup.
     *
     * @param title              the title of the popup.
     * @param templates          the templates to choose from, in any order.
     * @param onTemplateSelected called with the template that is chosen.
     */
    public ChooseServerTemplatePopupUI(@NotNull String title,
                                       @NotNull List<T> templates,
                                       @NotNull Consumer<T> onTemplateSelected) {
        super(title,
                sorted(templates),
                ServerTemplate::getId,
                ServerTemplate::getName,
                ChooseServerTemplatePopupUI::getSearchTerms,
                onTemplateSelected);
    }

    /**
     * Returns the given templates sorted by their languages, else their names, ignoring case, then by the names of
     * their servers and their ids.
     */
    private static <T extends ServerTemplate> @NotNull List<T> sorted(@NotNull List<T> templates) {
        Function<T, String> sortKey = ChooseServerTemplatePopupUI::getSortKey;
        Function<T, String> type = template -> Objects.requireNonNullElse(template.getType(), "");
        Function<T, String> id = template -> Objects.requireNonNullElse(template.getId(), "");
        return templates.stream()
                .sorted(Comparator.comparing(sortKey, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(type, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(id))
                .toList();
    }

    private static @NotNull String getSortKey(@NotNull ServerTemplate template) {
        String language = getLanguage(template);
        return language != null ? language : Objects.requireNonNullElse(template.getName(), "");
    }

    /**
     * Returns the terms by which the search finds a template besides its name and its id: its languages, the name of
     * its server and the terms of its mappings.
     */
    private static @NotNull Collection<String> getSearchTerms(@NotNull ServerTemplate template) {
        return Stream.concat(Stream.of(template.getLanguage(), template.getType()),
                        template.getMappingSearchTerms().stream())
                .filter(Objects::nonNull)
                .toList();
    }

    private static @Nullable String getLanguage(@NotNull ServerTemplate template) {
        String language = template.getLanguage();
        return language == null || language.isBlank() ? null : language;
    }

    /**
     * Returns the languages of the first column of the given template, the first first: those of its languages, else
     * its name, which the column shows then.
     */
    private static @NotNull List<String> getLanguages(@NotNull ServerTemplate template) {
        return Stream.of(getSortKey(template).split(","))
                .map(String::trim)
                .filter(part -> !part.isEmpty())
                .toList();
    }

    @Override
    protected int getSearchRank(@NotNull T template, @NotNull String search, @NotNull Predicate<String> matches) {
        String wanted = search.trim();
        List<String> languages = getLanguages(template);
        if (!languages.isEmpty() && languages.get(0).equalsIgnoreCase(wanted)) {
            return FIRST_LANGUAGE;
        }
        if (languages.stream().anyMatch(language -> language.equalsIgnoreCase(wanted))) {
            return LANGUAGE;
        }
        // Or several of them, as "java kotlin" finds Candor
        if (languages.stream().anyMatch(matches) || matches.test(getSortKey(template))) {
            return PART_OF_A_LANGUAGE;
        }
        if (Stream.of(template.getType(), template.getId(), template.getName())
                .filter(Objects::nonNull)
                .anyMatch(matches)) {
            return SERVER_ID_OR_NAME;
        }
        return MAPPINGS_ONLY;
    }

    /**
     * Returns why the search of the given list finds the given template, if the row, which shows the given language,
     * the name of the server and the id, doesn't show what it matched: the name of the template, as
     * {@code C# Language Server (OmniSharp)} for {@code css}, else the shortest file name pattern of its mappings which
     * the search matches, as {@code *.swift} rather than {@code *.swiftinterface}, else the first other term of its
     * mappings which it matches, as a language. Null if the row shows what the search matched, or without a search.
     */
    private static @Nullable String getHint(@NotNull JList<?> list,
                                            @NotNull ServerTemplate template,
                                            @NotNull String language) {
        SpeedSearchSupply search = SpeedSearchSupply.getSupply(list);
        String text = search != null ? search.getEnteredPrefix() : null;
        if (text == null || text.isBlank()) {
            return null;
        }
        Predicate<String> matches = term -> search.matchingFragments(term) != null;
        if (Stream.of(language, template.getType(), template.getId())
                .filter(Objects::nonNull)
                .anyMatch(matches)) {
            return null;
        }
        String name = template.getName();
        if (name != null && matches.test(name)) {
            return name;
        }
        return getShortestFileNamePattern(template, matches)
                .or(() -> template.getMappingSearchTerms().stream()
                        .filter(Objects::nonNull)
                        .filter(matches)
                        .findFirst())
                .orElse(null);
    }

    /**
     * Returns the shortest file name pattern of the mappings of the given template which the given predicate accepts.
     */
    private static @NotNull Optional<String> getShortestFileNamePattern(@NotNull ServerTemplate template,
                                                                        @NotNull Predicate<String> accepted) {
        return template.getAllMappings().stream()
                .map(mapping -> mapping.getFileNamePatterns())
                .filter(Objects::nonNull)
                .flatMap(List::stream)
                .filter(Objects::nonNull)
                .filter(accepted)
                .min(Comparator.comparingInt(String::length));
    }

    /**
     * A hint as a row shows it: its text, and how many characters of the hint it keeps, before the ellipsis if it is
     * shortened.
     */
    private record Shortened(@NotNull String text, int kept) {
    }

    /**
     * Appends the given hint to the given row, after a gap, with what the search matched in it highlighted, shortened
     * if it doesn't fit ({@link #fitHint}).
     */
    private static void appendHint(@NotNull SimpleColoredComponent row,
                                   @NotNull JList<?> list,
                                   @NotNull String hint,
                                   boolean selected) {
        Shortened shown = fitHint(row, list, hint);
        if (shown == null) {
            return;
        }
        row.append(HINT_GAP, SimpleTextAttributes.GRAY_ATTRIBUTES);
        // The matches in the whole hint, which the search may no longer match once it is shortened, as "css" in
        // "C# Language Ser…", in the part which the row keeps
        List<TextRange> matches = getMatches(list, hint);
        if (matches == null) {
            row.append(shown.text(), SimpleTextAttributes.GRAY_ITALIC_ATTRIBUTES);
            return;
        }
        List<TextRange> kept = matches.stream()
                .filter(match -> match.getStartOffset() < shown.kept())
                .map(match -> new TextRange(match.getStartOffset(), Math.min(match.getEndOffset(), shown.kept())))
                .toList();
        SpeedSearchUtil.appendSpeedSearchColoredFragments(row, shown.text(), kept,
                SimpleTextAttributes.GRAY_ITALIC_ATTRIBUTES, selected);
    }

    /**
     * Returns what the search of the given list matches in the given text, or null if it doesn't match it, or without a
     * search. If the text has the search as it is typed, that is it, rather than the parts of the text which have its
     * letters: {@code c++} matches the {@code C++} of {@code C, C++, CUDA}, not its first {@code C} and the {@code ++}
     * after the second (#2887).
     */
    private static @Nullable List<TextRange> getMatches(@NotNull JList<?> list, @NotNull String text) {
        SpeedSearchSupply search = SpeedSearchSupply.getSupply(list);
        Iterable<TextRange> fragments = search != null ? search.matchingFragments(text) : null;
        if (fragments == null) {
            return null;
        }
        List<TextRange> matches = StreamSupport.stream(fragments.spliterator(), false).toList();
        String typed = Objects.requireNonNullElse(search.getEnteredPrefix(), "").trim();
        int start = matches.size() > 1 && !typed.isEmpty() ? StringUtil.indexOfIgnoreCase(text, typed, 0) : -1;
        return start >= 0 ? List.of(TextRange.from(start, typed.length())) : matches;
    }

    /**
     * Appends the given text to the given row, with what the search matched in it highlighted.
     */
    private static void appendWithMatches(@NotNull SimpleColoredComponent row,
                                          @NotNull JList<?> list,
                                          @NotNull String text,
                                          @NotNull SimpleTextAttributes attributes,
                                          boolean selected) {
        List<TextRange> matches = getMatches(list, text);
        if (matches == null) {
            row.append(text, attributes);
        } else {
            SpeedSearchUtil.appendSpeedSearchColoredFragments(row, text, matches, attributes, selected);
        }
    }

    /**
     * Returns the given text for the tooltip, with what the search matched in it highlighted, in the colors in which a
     * row highlights it.
     */
    private static @NotNull HtmlChunk withMatches(@NotNull JList<?> list, @NotNull String text) {
        List<TextRange> matches = getMatches(list, text);
        if (matches == null) {
            return HtmlChunk.text(text);
        }
        HtmlBuilder highlighted = new HtmlBuilder();
        int end = 0;
        for (TextRange match : matches) {
            highlighted.append(text.substring(end, match.getStartOffset()))
                    .append(HtmlChunk.text(match.substring(text)).wrapWith(HtmlChunk.tag("span")
                            .style("background-color: #" + ColorUtil.toHex(UIUtil.getSearchMatchGradientStartColor())
                                    + "; color: #" + ColorUtil.toHex(MATCH_FOREGROUND))));
            end = match.getEndOffset();
        }
        return highlighted.append(text.substring(end)).toFragment();
    }

    /**
     * Returns the given hint, shortened with an ellipsis to what fits in the list after what the given row shows
     * already, or null if not even the ellipsis fits: no part of it is then out of sight, and the list needs no
     * horizontal scroll bar for it as the search changes. The hint is whole if the list isn't laid out yet.
     */
    private static @Nullable Shortened fitHint(@NotNull SimpleColoredComponent row,
                                               @NotNull JList<?> list,
                                               @NotNull String hint) {
        int visible = list.getVisibleRect().width;
        if (visible <= 0) {
            return new Shortened(hint, hint.length());
        }
        // Without the insets, which have the room of the vertical scroll bar on Windows and Linux, and with that room
        // if the scroll bar doesn't show yet: it shows once the search finds more templates, after the rows have been
        // measured
        Insets insets = list.getInsets();
        visible -= insets.left + insets.right;
        if (SwingUtilities.getAncestorOfClass(JScrollPane.class, list) instanceof JScrollPane scrollPane
                && !scrollPane.getVerticalScrollBar().isVisible()) {
            visible -= scrollPane.getVerticalScrollBar().getPreferredSize().width;
        }
        Font font = Objects.requireNonNullElse(row.getFont(), list.getFont());
        FontMetrics metrics = row.getFontMetrics(font);
        // A pixel less, as the row rounds up the width of its fragments, which these widths round each
        int room = visible - row.getPreferredSize().width - metrics.stringWidth(HINT_GAP) - 1;
        FontMetrics italic = row.getFontMetrics(font.deriveFont(Font.ITALIC));
        if (italic.stringWidth(hint) <= room) {
            return new Shortened(hint, hint.length());
        }
        for (int end = hint.length() - 1; end > 0; end--) {
            if (Character.isLowSurrogate(hint.charAt(end))) {
                continue;
            }
            String kept = hint.substring(0, end).stripTrailing();
            if (italic.stringWidth(kept + ELLIPSIS) <= room) {
                return new Shortened(kept + ELLIPSIS, kept.length());
            }
        }
        return italic.stringWidth(ELLIPSIS) <= room ? new Shortened(ELLIPSIS, 0) : null;
    }

    @Override
    protected void customizeRow(@NotNull SimpleColoredComponent row,
                                @NotNull JList<? extends T> list,
                                @NotNull T template,
                                boolean selected) {
        String language = getLanguage(template);
        if (language == null) {
            super.customizeRow(row, list, template, selected);
            return;
        }
        // Each column is appended with what the search matched in it highlighted, rather than highlighted afterwards,
        // which splits a fragment and leaves the padding of its column on the first part, so that the rest of the text
        // would start in the next column
        Columns columns = getColumns(list);
        appendWithMatches(row, list, language, SimpleTextAttributes.REGULAR_ATTRIBUTES, selected);
        row.appendTextPadding(columns.type());
        if (template.getType() != null) {
            appendWithMatches(row, list, template.getType(), SimpleTextAttributes.REGULAR_ATTRIBUTES, selected);
        }
        row.appendTextPadding(columns.id());
        appendWithMatches(row, list, Objects.requireNonNullElse(template.getId(), ""),
                SimpleTextAttributes.GRAY_ATTRIBUTES, selected);
        // Why the search finds a template whose columns it doesn't match, as Harper by "*.swift"
        String hint = getHint(list, template, language);
        if (hint != null) {
            appendHint(row, list, hint, selected);
        }
        // Room for a hint, in the width of the list as the popup opens, before there are any
        row.appendTextPadding(columns.end());
    }

    /**
     * Returns where the columns start: after the widest languages, and after the widest name of a server, and where the
     * room for a hint ends: after the widest id of a template with room for its shortest file name pattern, for the
     * font of the given list.
     */
    private @NotNull Columns getColumns(@NotNull JList<?> list) {
        Font font = list.getFont();
        Columns current = columns;
        if (current == null || !current.font().equals(font)) {
            FontMetrics metrics = list.getFontMetrics(font);
            int gap = JBUI.scale(COLUMN_GAP);
            int language = getWidth(metrics, ChooseServerTemplatePopupUI::getLanguage);
            int type = getWidth(metrics, ServerTemplate::getType);
            // The id of each template with room for its shortest file name pattern, in italic as the hint shows it,
            // and a pixel more, as the row rounds up the width of its fragments
            FontMetrics italic = list.getFontMetrics(font.deriveFont(Font.ITALIC));
            int hintGap = metrics.stringWidth(HINT_GAP) + 1;
            int idAndHint = getItems().stream()
                    .mapToInt(template -> metrics.stringWidth(Objects.requireNonNullElse(template.getId(), ""))
                            + getShortestFileNamePattern(template, term -> true)
                            .map(pattern -> hintGap + italic.stringWidth(pattern))
                            .orElse(0))
                    .max()
                    .orElse(0);
            int typeColumn = language + gap;
            int idColumn = type > 0 ? typeColumn + type + gap : typeColumn;
            current = new Columns(font, typeColumn, idColumn, idColumn + idAndHint);
            columns = current;
        }
        return current;
    }

    private int getWidth(@NotNull FontMetrics metrics, @NotNull Function<ServerTemplate, String> text) {
        return getItems().stream()
                .map(text)
                .filter(Objects::nonNull)
                .mapToInt(metrics::stringWidth)
                .max()
                .orElse(0);
    }

    @Override
    protected @Nullable String getToolTip(@NotNull JList<? extends T> list, @NotNull T template) {
        // The name and the description above a table with a label before each value, so that the values start in one
        // column, of one width for every template (#2875). Not the page of the template, which the tooltip can't open:
        // the dialog has a link to it once the template is chosen
        List<HtmlChunk> rows = new ArrayList<>();
        rows.add(spanning(withMatches(list, Objects.requireNonNullElse(template.getName(), ""))
                .wrapWith(HtmlChunk.tag("b")), 0));
        String description = template.getShortDescription();
        if (description != null && !description.isBlank()) {
            rows.add(spanning(HtmlChunk.text(description), 0));
        }
        // The labels and their values, in their order
        Map<String, HtmlChunk> values = new LinkedHashMap<>();
        String language = template.getLanguage();
        if (language != null && !language.isBlank()) {
            values.put("choose.template.tooltip.languages", withMatches(list, language));
        }
        List<String> files = getFiles(template);
        if (!files.isEmpty()) {
            // Those which the search matched first, as *.swift, which isn't among the first files of Harper, and of
            // those the shortest, which the row shows as its hint (#2887)
            Predicate<String> matched = file -> getMatches(list, file) != null;
            HtmlBuilder shown = new HtmlBuilder().appendWithSeparators(HtmlChunk.text(", "),
                    Stream.concat(files.stream().filter(matched).sorted(Comparator.comparingInt(String::length)),
                                    files.stream().filter(matched.negate()))
                            .limit(TOOLTIP_FILES)
                            .map(file -> withMatches(list, file))
                            .toList());
            if (files.size() > TOOLTIP_FILES) {
                shown.append(", …");
            }
            values.put("choose.template.tooltip.files", shown.toFragment());
        }
        // How to install, as the template says it briefly: an installer which downloads or runs something installs
        // the server; one which only sets the command, as those of SourceKit-LSP and GDB, finds the server which the
        // user installs; without an installer the user does it all, as its page says
        String installation = switch (getInstallation(template.getInstallerConfiguration())) {
            case INSTALLED -> "choose.template.tooltip.installed";
            case CONFIGURED -> "choose.template.tooltip.configured";
            case MANUAL -> "choose.template.tooltip.manual";
        };
        values.put("choose.template.tooltip.install", HtmlChunk.text(LanguageServerBundle.message(installation)));
        // A space between the description and the table, above its first row
        String first = values.keySet().iterator().next();
        int gap = JBUI.scale(TOOLTIP_LABEL_GAP);
        values.forEach((label, value) -> rows.add(labeled(label, value, label.equals(first) ? gap : 0)));
        return new HtmlBuilder()
                .append(HtmlChunk.tag("table")
                        .attr("width", JBUI.scale(TOOLTIP_WIDTH))
                        .attr("cellspacing", 0)
                        .attr("cellpadding", 0)
                        .children(rows))
                .wrapWithHtmlBody()
                .toString();
    }

    /**
     * Returns a row of the table of the tooltip whose cell spans both columns, with the given space above it.
     */
    private static @NotNull HtmlChunk spanning(@NotNull HtmlChunk content, int top) {
        return HtmlChunk.tag("tr").child(HtmlChunk.tag("td")
                .attr("colspan", 2)
                .style("padding-top: " + top + "px")
                .child(content));
    }

    /**
     * Returns a row of the table of the tooltip with the label of the given key, in the color of the secondary text of
     * a tooltip, as that of a shortcut, which is readable on the background of a tooltip, and the given value, with the
     * given space above it.
     */
    private static @NotNull HtmlChunk labeled(@NotNull String labelKey, @NotNull HtmlChunk value, int top) {
        String padding = "padding-top: " + top + "px";
        return HtmlChunk.tag("tr").children(
                HtmlChunk.tag("td")
                        .attr("valign", "top")
                        .attr("nowrap", "nowrap")
                        .style(padding + "; padding-right: " + JBUI.scale(TOOLTIP_LABEL_GAP) + "px")
                        .child(HtmlChunk.text(LanguageServerBundle.message(labelKey))
                                .wrapWith(HtmlChunk.tag("font")
                                        .attr("color", "#" + ColorUtil.toHex(JBColor.namedColor(
                                                "ToolTip.infoForeground",
                                                JBUI.CurrentTheme.Tooltip.shortcutForeground()))))),
                // All the width which the labels leave, so that the label column is as wide as its longest label,
                // and the values start at one x in the tooltip of every template
                HtmlChunk.tag("td")
                        .attr("valign", "top")
                        .attr("width", "100%")
                        .style(padding)
                        .child(value));
    }

    /**
     * What the installer of a template does to the server.
     */
    enum Installation {
        /**
         * It installs the server, with a task which downloads or runs something.
         */
        INSTALLED,
        /**
         * It installs nothing: it sets the command of the server, or checks what it needs, and the user installs it.
         */
        CONFIGURED,
        /**
         * The template has no installer, or one which runs nothing.
         */
        MANUAL
    }

    /**
     * Returns what the given installer does to the server: it installs it if its {@code run}, or the {@code onSuccess}
     * or {@code onFail} of one of its tasks, has a task which may install it, one other than those of LSP4IJ which
     * install nothing, as {@code configureServer} and {@code checkRuntime}. Without {@code run}, nothing installs it:
     * its {@code check} only checks, and its {@code start} only waits for it as the server starts.
     *
     * @param installerConfiguration the installer of a template, or null if it has none.
     * @return what the installer does.
     */
    static @NotNull Installation getInstallation(@Nullable String installerConfiguration) {
        if (installerConfiguration == null || installerConfiguration.isBlank()) {
            return Installation.MANUAL;
        }
        try {
            JsonElement installer = JsonParser.parseString(installerConfiguration);
            JsonElement run = installer.isJsonObject() ? installer.getAsJsonObject().get(RUN_JSON_PROPERTY) : null;
            if (run == null) {
                return Installation.MANUAL;
            }
            return installs(run) ? Installation.INSTALLED : Installation.CONFIGURED;
        } catch (JsonParseException e) {
            // A bundled installer is valid JSON, which the tests check
            return Installation.INSTALLED;
        }
    }

    private static boolean installs(@NotNull JsonElement tasks) {
        if (!tasks.isJsonObject()) {
            return false;
        }
        for (var task : tasks.getAsJsonObject().entrySet()) {
            JsonElement value = task.getValue();
            if (ON_SUCCESS_JSON_PROPERTY.equals(task.getKey()) || ON_FAIL_JSON_PROPERTY.equals(task.getKey())) {
                if (installs(value)) {
                    return true;
                }
            } else if (value.isJsonObject()) {
                if (!NOT_INSTALLING_TASKS.contains(task.getKey())) {
                    return true;
                }
                // The tasks which follow it
                JsonObject installsNothing = value.getAsJsonObject();
                for (String next : List.of(ON_SUCCESS_JSON_PROPERTY, ON_FAIL_JSON_PROPERTY)) {
                    if (installsNothing.has(next) && installs(installsNothing.get(next))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * Returns the files of the mappings of the given template: their file name patterns, else the names of their file
     * types or their languages, each once.
     */
    private static @NotNull List<String> getFiles(@NotNull ServerTemplate template) {
        return template.getAllMappings().stream()
                .flatMap(mapping -> mapping.getFileNamePatterns() != null && !mapping.getFileNamePatterns().isEmpty()
                        ? mapping.getFileNamePatterns().stream()
                        : Stream.of(mapping.getFileType() != null ? mapping.getFileType() : mapping.getLanguage()))
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(file -> !file.isEmpty())
                .distinct()
                .toList();
    }

    @Override
    protected @Nullable String getAdText(int shown, int total) {
        return shown < total
                ? LanguageServerBundle.message("choose.template.count", shown, total)
                : LanguageServerBundle.message("choose.template.search.hint");
    }
}
