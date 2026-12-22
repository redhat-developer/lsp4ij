/*******************************************************************************
 * Copyright (c) 2024 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.settings.ui;

import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.ui.components.JBTabbedPane;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.ui.FormPanelBuilder;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;

import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * UI panel which display in a tabbed pane the mappings in three tabs:
 *
 * <ul>
 *     <li>a tab which show list of language mappings.</li>
 *     <li>a tab which show list of file type mappings.</li>
 *     <li>a tab which show list of file name pattern mappings.</li>
 * </ul>
 */
public class ServerMappingsPanel {

    private static final int LANGUAGE_TAB_INDEX = 0;
    private static final int FILE_TYPE_TAB_INDEX = 1;
    private static final int FILE_NAME_PATTERN_TAB_INDEX = 2;

    private LanguageServerMappingTablePanel languageMappingsPanel;
    private FileTypeServerMappingTablePanel fileTypeMappingsPanel;
    private FileNamePatternServerMappingTablePanel fileNamePatternMappingsPanel;
    private JBTabbedPane tabbedPane;

    @ApiStatus.Internal
    public ServerMappingsPanel(@NotNull FormPanelBuilder builder, boolean editable) {
        this(builder, editable, LanguageServerBundle.message("language.server.mappings.title"), true);
    }

    /**
     * Creates the mappings of a server, as the settings page of a language server and the one of a debug adapter show
     * them (#2571): a debug adapter with a title of its own, and without the Language Id column, which only a language
     * server uses (#1837).
     *
     * @param builder        the form which the mappings are added to.
     * @param editable       true if the mappings can be edited.
     * @param title          the title above the mappings.
     * @param withLanguageId true to show the Language Id column.
     */
    @ApiStatus.Internal
    public ServerMappingsPanel(@NotNull FormPanelBuilder builder,
                               boolean editable,
                               @NotNull @Nls String title,
                               boolean withLanguageId) {
        createContent(builder, editable, title, withLanguageId);
    }

    private void createContent(@NotNull FormPanelBuilder builder,
                               boolean editable,
                               @NotNull @Nls String title,
                               boolean withLanguageId) {
        tabbedPane = new JBTabbedPane();
        builder.addLabeledComponentFillVertically(title, tabbedPane);

        // Language mappings
        createLanguageMappingsContent(tabbedPane, editable, withLanguageId);
        // File type mappings
        createFileTypeMappingsContent(tabbedPane, editable, withLanguageId);
        // File name pattern mappings
        createFileNamePatternMappingsContent(tabbedPane, editable, withLanguageId);
    }

    private void createLanguageMappingsContent(JBTabbedPane tabbedPane, boolean editable, boolean withLanguageId) {
        languageMappingsPanel = new LanguageServerMappingTablePanel(editable, withLanguageId);
        languageMappingsPanel.addChangeHandler(() -> updateTabTitleAt(LANGUAGE_TAB_INDEX));
        tabbedPane.add(LanguageServerBundle.message("language.server.mappings.language"), languageMappingsPanel);
    }

    private void createFileTypeMappingsContent(JBTabbedPane tabbedPane, boolean editable, boolean withLanguageId) {
        fileTypeMappingsPanel = new FileTypeServerMappingTablePanel(editable, withLanguageId);
        fileTypeMappingsPanel.addChangeHandler(() -> updateTabTitleAt(FILE_TYPE_TAB_INDEX));
        tabbedPane.add(LanguageServerBundle.message("language.server.mappings.fileType"), fileTypeMappingsPanel);
    }

    private void createFileNamePatternMappingsContent(JBTabbedPane tabbedPane, boolean editable, boolean withLanguageId) {
        fileNamePatternMappingsPanel = new FileNamePatternServerMappingTablePanel(editable, withLanguageId);
        fileNamePatternMappingsPanel.addChangeHandler(() -> updateTabTitleAt(FILE_NAME_PATTERN_TAB_INDEX));
        tabbedPane.add(LanguageServerBundle.message("language.server.mappings.fileNamePattern"), fileNamePatternMappingsPanel);
    }

    /**
     * Refresh the language, file type, file name pattern mappings defined by the language server template.
     *
     * @param template the language server template.
     */
    public void refreshMappings(@NotNull LanguageServerTemplate template) {
        // refresh language mappings list. Copies, which the tables edit, and not the template's own mappings, which
        // the next use of the template, and the values of it which a server created from it stores (#2604), would get
        setLanguageMappings(template.getLanguageMappings().stream()
                .map(ServerMappingSettings::copy)
                .collect(Collectors.toCollection(ArrayList::new)));

        // refresh file type mappings
        List<ServerMappingSettings> fileTypeMappings = new ArrayList<>();
        List<ServerMappingSettings> fileNamePatternMappings = new ArrayList<>();
        collectFileTypeMappings(template.getFileTypeMappings(), fileTypeMappings, fileNamePatternMappings);

        // refresh file type mappings list
        setFileTypeMappings(fileTypeMappings);
        // refresh file name pattern mappings
        setFileNamePatternMappings(fileNamePatternMappings);
    }

    /**
     * Returns the mappings which a language server created from the given template gets in this IDE, as
     * {@link #refreshMappings(LanguageServerTemplate)} shows them: a mapping of the name of a file type which this IDE
     * doesn't know is left out, as the template gives the patterns of that file type as a mapping of their own (#2656).
     *
     * @param template the language server template.
     * @return copies of the mappings, languages first, as {@link #getAllMappings()} returns them.
     */
    public static @NotNull List<ServerMappingSettings> getMappingsOf(@NotNull LanguageServerTemplate template) {
        return getMappingsOf(template.getLanguageMappings(), template.getFileTypeMappings());
    }

    /**
     * Returns the mappings which a language server created from a template with the given mappings gets in this IDE,
     * as {@link #getMappingsOf(LanguageServerTemplate)} does: also those of the base of a language server, which has
     * the mappings of its template, so that an update from the template compares them with those which the language
     * server got (#2589).
     *
     * @param languageMappings the mappings of languages of the template.
     * @param fileTypeMappings the mappings of file types and of file name patterns of the template.
     * @return copies of the mappings, languages first.
     */
    @ApiStatus.Internal
    public static @NotNull List<ServerMappingSettings> getMappingsOf(@NotNull List<ServerMappingSettings> languageMappings,
                                                                     @NotNull List<ServerMappingSettings> fileTypeMappings) {
        List<ServerMappingSettings> mappings = languageMappings.stream()
                .map(ServerMappingSettings::copy)
                .collect(Collectors.toCollection(ArrayList::new));
        List<ServerMappingSettings> fileNamePatternMappings = new ArrayList<>();
        collectFileTypeMappings(fileTypeMappings, mappings, fileNamePatternMappings);
        mappings.addAll(fileNamePatternMappings);
        return mappings;
    }

    /**
     * Adds copies of the given file type mappings of a template, which this IDE keeps, to the given lists.
     */
    private static void collectFileTypeMappings(@NotNull List<ServerMappingSettings> templateMappings,
                                                @NotNull List<ServerMappingSettings> fileTypeMappings,
                                                @NotNull List<ServerMappingSettings> fileNamePatternMappings) {
        // File type and file name patterns are defined in the same "fileType" object.
        // {
        //  "fileType": {
        //    "name": "LESS",
        //    "patterns": [
        //      "*.less"
        //    ]
        //  },
        //  "languageId": "less"
        //}

        // Collect them by following this strategy:
        // - case 1: if fileType can be retrieved by the name, create a fileType mapping.
        // - case 2: if fileType cannot be retrieved, create file name pattern mapping.
        for (var mapping : templateMappings) {
            boolean add = false;
            String fileType = mapping.getFileType();
            if (!StringUtils.isEmpty(fileType)) {
                if (FileTypeManager.getInstance().findFileTypeByName(fileType) != null) {
                    // The fileType exists, create a file type mapping
                    fileTypeMappings.add(mapping.copy());
                    add = true;
                }
            }
            if (!add) {
                // The fileType doesn't exist, create a file name pattern mapping
                List<String> patterns = mapping.getFileNamePatterns();
                if (patterns != null) {
                    fileNamePatternMappings.add(mapping.copy());
                }
            }
        }
    }

    /**
     * Shows each mapping in exactly one table, as a copy: {@link #getAllMappings()} appends the tables, so a mapping
     * shown in two tables would be saved twice, and doubled again at each reopening and saving.
     * <p>
     * File type and file name patterns are defined in the same "fileType" object, as
     * {@code {"fileType": {"name": "Go", "patterns": ["*.go"]}}}. Such a mapping goes into:
     * <ul>
     *     <li>the language table, if it has a language,</li>
     *     <li>the file type table, if its file type is known, or unknown and without patterns (it is shown as
     *     unknown rather than lost),</li>
     *     <li>the file name pattern table otherwise, if it has patterns.</li>
     * </ul>
     *
     * @param mappings all the mappings, as {@link #getAllMappings()} returns them.
     */
    public void setMappings(@NotNull List<ServerMappingSettings> mappings) {
        // Copies, so that an edit in a table changes the given mapping only when it is saved
        var tables = Tables.of(mappings.stream().map(ServerMappingSettings::copy).toList());
        setLanguageMappings(tables.languages());
        setFileTypeMappings(tables.fileTypes());
        setFileNamePatternMappings(tables.fileNamePatterns());
    }

    /**
     * Returns the given mappings in the order in which {@link #getAllMappings()} returns them once
     * {@link #setMappings} showed them: those of the language table, then those of the file type table, then those of
     * the file name pattern table, each in the given order, without one which none of the tables shows. Settings which
     * store them so compare equal to those of the page which shows them, which isn't modified then.
     *
     * @param mappings the mappings, in any order.
     * @return the mappings, in the order of the tables.
     */
    public static @NotNull List<ServerMappingSettings> inTableOrder(@NotNull List<ServerMappingSettings> mappings) {
        var tables = Tables.of(mappings);
        return Stream.of(tables.languages(), tables.fileTypes(), tables.fileNamePatterns())
                .flatMap(List::stream)
                .toList();
    }

    /**
     * The mappings of each table, each in the order in which they were given.
     *
     * @param languages        the mappings of the language table.
     * @param fileTypes        the mappings of the file type table.
     * @param fileNamePatterns the mappings of the file name pattern table.
     */
    private record Tables(@NotNull List<ServerMappingSettings> languages,
                          @NotNull List<ServerMappingSettings> fileTypes,
                          @NotNull List<ServerMappingSettings> fileNamePatterns) {

        /**
         * Returns the mappings of each table which the given mappings go into, without one which none of them shows.
         */
        static @NotNull Tables of(@NotNull List<ServerMappingSettings> mappings) {
            var tables = new Tables(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
            for (var mapping : mappings) {
                if (!StringUtils.isEmpty(mapping.getLanguage())) {
                    tables.languages().add(mapping);
                } else if (isFileTypeMapping(mapping)) {
                    tables.fileTypes().add(mapping);
                } else if (mapping.getFileNamePatterns() != null) {
                    tables.fileNamePatterns().add(mapping);
                }
            }
            return tables;
        }
    }

    private static boolean isFileTypeMapping(@NotNull ServerMappingSettings mapping) {
        String fileType = mapping.getFileType();
        if (StringUtils.isEmpty(fileType)) {
            return false;
        }
        return FileTypeManager.getInstance().findFileTypeByName(fileType) != null
                || mapping.getFileNamePatterns() == null;
    }

    public List<ServerMappingSettings> getLanguageMappings() {
        return languageMappingsPanel.getServerMappings();
    }

    public List<ServerMappingSettings> getFileTypeMappings() {
        return fileTypeMappingsPanel.getServerMappings();
    }

    public List<ServerMappingSettings> getFileNamePatternMappings() {
        return fileNamePatternMappingsPanel.getServerMappings();
    }

    public void setLanguageMappings(List<ServerMappingSettings> mappings) {
        languageMappingsPanel.refresh(mappings);
        updateSelectedTab();
    }

    public void setFileTypeMappings(List<ServerMappingSettings> mappings) {
        fileTypeMappingsPanel.refresh(mappings);
        updateSelectedTab();
    }

    public void setFileNamePatternMappings(List<ServerMappingSettings> mappings) {
        fileNamePatternMappingsPanel.refresh(mappings);
        updateSelectedTab();
    }

    /**
     * Select and show the mapping tab (language, file type, file name pattern) which defines the most mappings.
     */
    private void updateSelectedTab() {
        int tabIndex = 0;
        Map<Integer, Integer> mappingsSize = new HashMap<>();
        mappingsSize.put(fileNamePatternMappingsPanel.getServerMappings().size(), FILE_NAME_PATTERN_TAB_INDEX);
        mappingsSize.put(fileTypeMappingsPanel.getServerMappings().size(), FILE_TYPE_TAB_INDEX);
        mappingsSize.put(languageMappingsPanel.getServerMappings().size(), LANGUAGE_TAB_INDEX);

        Optional<Integer> max = mappingsSize
                .keySet()
                .stream()
                .max(Integer::compare);
        if (!max.isEmpty()) {
            tabIndex = mappingsSize.get(max.get());
        }
        tabbedPane.setSelectedIndex(tabIndex);
    }

    /**
     * Update the tab title from the given index with the number of mappings (ex : "Language (3)").
     *
     * @param tabIndex the tab index.
     */
    private void updateTabTitleAt(int tabIndex) {
        String baseTabTitle = null;
        List<ServerMappingSettings> mappings = null;
        switch (tabIndex) {
            case LANGUAGE_TAB_INDEX:
                baseTabTitle = LanguageServerBundle.message("language.server.mappings.language");
                mappings = languageMappingsPanel.getServerMappings();
                break;
            case FILE_TYPE_TAB_INDEX:
                baseTabTitle = LanguageServerBundle.message("language.server.mappings.fileType");
                mappings = fileTypeMappingsPanel.getServerMappings();
                break;
            case FILE_NAME_PATTERN_TAB_INDEX:
                baseTabTitle = LanguageServerBundle.message("language.server.mappings.fileNamePattern");
                mappings = fileNamePatternMappingsPanel.getServerMappings();
                break;
        }
        String tabTitle = mappings.isEmpty() ? baseTabTitle : baseTabTitle + " (" + mappings.size() + ")";
        tabbedPane.setTitleAt(tabIndex, tabTitle);
    }

    /**
     * Returns a list of language, file type, file name pattern mappings.
     *
     * @return a list of language, file type, file name pattern mappings.
     */
    public @NotNull List<ServerMappingSettings> getAllMappings() {
        List<ServerMappingSettings> mappingSettings = new ArrayList<>(getLanguageMappings());
        mappingSettings.addAll(getFileTypeMappings());
        mappingSettings.addAll(getFileNamePatternMappings());
        return mappingSettings;
    }

}
