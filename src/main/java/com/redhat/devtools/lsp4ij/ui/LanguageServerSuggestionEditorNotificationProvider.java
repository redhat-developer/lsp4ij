/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.ui;

import com.intellij.ide.util.PropertiesComponent;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.lang.Language;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.ui.EditorNotificationPanel;
import com.intellij.ui.EditorNotificationProvider;
import com.intellij.ui.EditorNotifications;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LSPIJEditorUtils;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.internal.notebook.NotebookSupport;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import com.redhat.devtools.lsp4ij.launching.ui.NewLanguageServerDialog;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;
import org.jetbrains.jps.model.fileTypes.FileNameMatcherFactory;

import javax.swing.*;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * {@code InstallLanguageServerEditorNotificationProvider} is an {@link EditorNotificationProvider}
 * that displays a notification panel above an editor when a file is not currently supported by any
 * installed Language Server, but matching templates are available.
 * <p>
 * This provider allows users to quickly install or configure a Language Server (via LSP4IJ)
 * based on detected file type or patterns.
 */
public class LanguageServerSuggestionEditorNotificationProvider implements EditorNotificationProvider {

    /**
     * Key used in {@link PropertiesComponent}, for the whole IDE, of the ids of the templates whose suggestion the user
     * dismissed (#1173). An LSP4IJ before 0.31.0 stored one flag under another key, which turned off the banner for every
     * template and every file, and which nothing could turn on again: that flag is no longer read.
     */
    private static final @NonNls String DISMISSED_TEMPLATES_KEY = "lsp.install.server.notification.dismissed.templates";

    /**
     * Returns the ids of the templates whose suggestion the user dismissed in the banner of a file, which the banner no
     * longer suggests, in the order they were dismissed.
     *
     * @return the ids of the dismissed templates.
     */
    @ApiStatus.Internal
    public static @NotNull List<String> getDismissedTemplateIds() {
        List<String> ids = PropertiesComponent.getInstance().getList(DISMISSED_TEMPLATES_KEY);
        return ids != null ? List.copyOf(ids) : List.of();
    }

    /**
     * Dismisses the suggestion of the given templates: the banner of a file no longer suggests them, and still suggests
     * the others.
     *
     * @param templateIds the ids of the templates.
     */
    @ApiStatus.Internal
    public static void dismiss(@NotNull Collection<String> templateIds) {
        Set<String> ids = new LinkedHashSet<>(getDismissedTemplateIds());
        ids.addAll(templateIds);
        PropertiesComponent.getInstance().setList(DISMISSED_TEMPLATES_KEY, List.copyOf(ids));
    }

    /**
     * Makes the banner of a file suggest again the templates whose suggestion the user dismissed, in the editors which
     * are open too.
     */
    @ApiStatus.Internal
    public static void suggestDismissedAgain() {
        // A list, which unsetValue doesn't remove
        PropertiesComponent.getInstance().setList(DISMISSED_TEMPLATES_KEY, null);
        for (Project project : ProjectManager.getInstance().getOpenProjects()) {
            EditorNotifications.getInstance(project).updateAllNotifications();
        }
    }

    /**
     * Checks whether a notification should be shown for a given file in the editor.
     * If the file is not currently handled by any registered Language Server and matching
     * templates exist, a panel suggesting installation is provided.
     *
     * @param project     the current project
     * @param virtualFile the file currently opened in an editor
     * @return a function that provides the notification component for the editor,
     * or {@code null} if no notification should be shown
     */
    @Override
    public @Nullable Function<? super @NotNull FileEditor, ? extends @Nullable JComponent> collectNotificationData(
            @NotNull Project project,
            @NotNull VirtualFile virtualFile) {

        if (ApplicationManager.getApplication().isUnitTestMode()) {
            return null;
        }

        Suggestion suggestion = suggest(project, virtualFile);
        if (suggestion == null) {
            return null;
        }

        // Show the LSP4IJ editor notification to suggest installation of matched templates.
        return fileEditor -> buildPanel(String.join(", ", suggestion.patterns()), suggestion.templates(),
                suggestion.notebook() ? virtualFile : null, fileEditor, project);
    }

    /**
     * The templates which the banner suggests for a file.
     *
     * @param templates the templates, in the order of the template list.
     * @param patterns  the file name patterns, file types or languages by which they match the file.
     * @param notebook  true if the file is a Jupyter notebook which the IDE opens with its notebook support: a language
     *                  server created from the banner then maps only the notebooks (#2715).
     */
    record Suggestion(@NotNull List<LanguageServerTemplate> templates, @NotNull Set<String> patterns,
                      boolean notebook) {
    }

    /**
     * Returns the templates which the banner suggests for the given file, and null if it suggests none: for a file that
     * no language server maps, the promotable templates which match it, and which no language server was created from.
     * The file is one that IntelliJ opens as plain text, with TextMate or with a file type of the user, which is no
     * Jupyter notebook, or a Jupyter notebook that the IDE opens with its notebook support, as PyCharm does (#2715).
     *
     * @param project     the project.
     * @param virtualFile the file.
     * @return the templates which the banner suggests for the file, and null if it suggests none.
     */
    @VisibleForTesting
    @Nullable Suggestion suggest(@NotNull Project project, @NotNull VirtualFile virtualFile) {
        // If the registered file type for the given file is not AbstractFileType, PlainTextFileType, or TextMateFileType,
        // LSP4IJ should assume that the file is already handled in a first-class manner and the user should not be prompted.
        PsiFile file = LSPIJUtils.getPsiFile(virtualFile, project);
        if (file == null) {
            return null;
        }
        boolean text = LSPIJEditorUtils.isPlainTextFile(file) || LSPIJEditorUtils.isAbstractFileTypeFile(file)
                || LSPIJEditorUtils.isTextMateFile(file);
        boolean notebook = NotebookSupport.isNotebookFile(virtualFile);
        if (notebook) {
            // A Jupyter notebook which the IDE opens as text, or whose cells it can't read, has no notebook support: a
            // language server created for it would get the JSON of the notebook as a text document, as basedpyright would
            // as Python (#2707). One whose cells the IDE reads, which LSP4IJ synchronizes, can have one (#2715)
            if (text || !NotebookSupport.canReadCells(project, virtualFile)) {
                return null;
            }
        } else if (!text) {
            return null;
        }

        // A language server maps the file already, of the user or of a plugin, from a template or not, enabled or not:
        // the file has its server, so no template is suggested for it, as another Erlang template to a user of erlang-ls
        if (LanguageServersRegistry.getInstance().isFileSupported(virtualFile, project)) {
            return null;
        }

        // Collect language server templates which match the file.
        List<LanguageServerTemplate> matchedTemplates = new ArrayList<>();
        Set<String> patterns = new HashSet<>();
        // Not the templates whose suggestion the user dismissed (#1173)
        var dismissed = getDismissedTemplateIds();
        for (var template : LanguageServerTemplateManager.getInstance().getTemplates()) {
            String filePattern = template.getMatchedMapping(virtualFile, project);
            if (filePattern != null && template.isPromotable() && !isServerExists(template.getId(), project)
                    && !dismissed.contains(template.getId())) {
                matchedTemplates.add(template);
                patterns.add(filePattern);
            }
        }

        // No language server templates which match the file, don't show the LSP4IJ editor notification
        return matchedTemplates.isEmpty() ? null : new Suggestion(matchedTemplates, patterns, notebook);
    }

    /**
     * Returns the text of the banner. The banner of a Jupyter notebook which the IDE opens with its notebook support says
     * that the language servers check it next to the IDE, which checks the Python of its cells itself, as PyCharm does
     * (#2715).
     *
     * @param filePattern textual description of the matched patterns.
     * @param notebook    true if the banner is for a Jupyter notebook which the IDE opens with its notebook support.
     * @return the text of the banner.
     */
    @VisibleForTesting
    static @NotNull String getTitle(@NotNull String filePattern, boolean notebook) {
        return LanguageServerBundle.message(notebook ? "language.server.suggest.install.title.notebook"
                : "language.server.suggest.install.title", filePattern);
    }

    /**
     * Returns the mappings which a language server created from the banner of the given Jupyter notebook gets: those of
     * the given mappings, a template's, which map the notebook, with only the file name patterns which match it. The IDE
     * supports the other files of the template itself, as the Python files in an IDE which opens a notebook with its
     * notebook support, so the language server doesn't map them, as the banner suggests none for them (#2715). The user
     * can add them in the dialog.
     *
     * @param mappings the mappings of the template.
     * @param notebook the Jupyter notebook.
     * @param language the language of the notebook, or null if it is unknown.
     * @return copies of the mappings which map the notebook, in the same order.
     */
    @VisibleForTesting
    static @NotNull List<ServerMappingSettings> getMappingsOfTheNotebook(@NotNull List<ServerMappingSettings> mappings,
                                                                         @NotNull VirtualFile notebook,
                                                                         @Nullable Language language) {
        List<ServerMappingSettings> notebookMappings = new ArrayList<>();
        for (var mapping : mappings) {
            var patterns = mapping.getFileNamePatterns();
            if (patterns != null && !patterns.isEmpty()) {
                var notebookPatterns = patterns.stream()
                        // A blank pattern, which createMatcher refuses, maps nothing
                        .filter(pattern -> !StringUtils.isBlank(pattern)
                                && FileNameMatcherFactory.getInstance().createMatcher(pattern)
                                .acceptsCharSequence(notebook.getName()))
                        .toList();
                if (!notebookPatterns.isEmpty()) {
                    var copy = mapping.copy();
                    copy.setFileNamePatterns(new ArrayList<>(notebookPatterns));
                    notebookMappings.add(copy);
                }
            } else if (mapping.getLanguage() != null) {
                if (language != null && mapping.getLanguage().equals(language.getID())) {
                    notebookMappings.add(mapping.copy());
                }
            } else if (mapping.getFileType() != null && mapping.getFileType().equals(notebook.getFileType().getName())) {
                notebookMappings.add(mapping.copy());
            }
        }
        return notebookMappings;
    }

    /**
     * Returns true if a language server was created from the template of the given id. Its template isn't suggested
     * again, also for a file that it doesn't map, as when the user removed a mapping of the template from it.
     */
    private boolean isServerExists(@Nullable String templateId, @NotNull Project project) {
        if (templateId == null) {
            return false;
        }
        // Of the IDE, or of this project (#2588)
        for(var serverDefinition : LanguageServersRegistry.getInstance().getServerDefinitions(project)) {
            if (serverDefinition instanceof UserDefinedLanguageServerDefinition userDefinedLanguageServerDefinition) {
                if (templateId.equals(userDefinedLanguageServerDefinition.getTemplateId())) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Builds an editor notification panel suggesting installation of one or more
     * Language Server templates that match the current file type or pattern.
     *
     * @param filePattern      textual description of matched patterns (e.g., file extensions)
     * @param matchedTemplates list of {@link LanguageServerTemplate} matching the current file
     * @param notebook         the Jupyter notebook, which the IDE opens with its notebook support, that the banner is
     *                         for, or null for another file
     * @param fileEditor       the file editor
     * @param project          the current project
     * @return an {@link EditorNotificationPanel} to be displayed in the editor
     */
    private EditorNotificationPanel buildPanel(@NotNull String filePattern,
                                               @NotNull List<LanguageServerTemplate> matchedTemplates,
                                               @Nullable VirtualFile notebook,
                                               @NotNull FileEditor fileEditor,
                                               @NotNull Project project) {

        var panel = new EditorNotificationPanel(UIUtil.getEditorPaneBackground(), EditorNotificationPanel.Status.Promo);
        panel.setText(getTitle(filePattern, notebook != null));

        // Add one install button per matched template
        matchedTemplates.forEach(template -> {
            panel.createActionLabel(LanguageServerBundle.message("language.server.suggest.install.template", template.getName()), () -> {
                NewLanguageServerDialog dialog = new NewLanguageServerDialog(project);
                if (dialog.tryLoadFromTemplate(template) && notebook != null) {
                    // The language server of a notebook maps the notebooks only (#2715)
                    dialog.setMappings(getMappingsOfTheNotebook(dialog.getMappings(), notebook,
                            LSPIJUtils.getFileLanguage(notebook, project)));
                }
                dialog.show();
                // Refresh notifications to hide it (deferred to avoid race condition)
                ApplicationManager.getApplication().invokeLater(() -> {
                    EditorNotifications.getInstance(project)
                            .updateAllNotifications();
                });
            });
        });

        // Dismisses the templates which the banner suggests, and not the suggestion of others for other files (#1173),
        // which Settings | Languages & Frameworks | Language Servers can make the banner suggest again
        panel.createActionLabel(LanguageServerBundle.message("language.server.suggest.install.dismiss"), () -> {
            dismiss(matchedTemplates.stream()
                    .map(LanguageServerTemplate::getId)
                    .filter(Objects::nonNull)
                    .toList());
            // Refresh notifications to hide the panel (deferred to avoid race condition)
            ApplicationManager.getApplication().invokeLater(() -> {
                EditorNotifications.getInstance(project)
                        .updateAllNotifications();
            });
        });

        return panel;
    }

}
