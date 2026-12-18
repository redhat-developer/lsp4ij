/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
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
package com.redhat.devtools.lsp4ij.templates;

import com.intellij.diff.DiffContentFactory;
import com.intellij.diff.DiffDialogHints;
import com.intellij.diff.DiffManager;
import com.intellij.diff.chains.SimpleDiffRequestChain;
import com.intellij.diff.contents.DocumentContent;
import com.intellij.diff.requests.SimpleDiffRequest;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.components.ActionLink;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.settings.ui.JsonTextField;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import java.awt.event.ActionListener;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Compare with template: shows the values of a user-defined server against those which its template has now, in the
 * diff viewer of the IDE, one part of the server after the other, each part which differs (#2604). It works for every
 * server created from a template, also one created before servers stored the values of their template.
 * <p>
 * The template is on the left, read only, and the server on the right, as its settings page shows it. The diff viewer
 * edits a part which the page edits in a JSON editor through the document of that editor, so that what the user takes
 * over from the template changes the page, which Apply saves and Cancel drops, as any change of the page: nothing
 * changes by itself. A part which the page doesn't edit as a text, as the mappings, is shown read only.
 */
public final class TemplateComparison {

    private TemplateComparison() {
    }

    /**
     * A part of a server which its template has too.
     *
     * @param title         the name of the part, as the diff viewer titles it.
     * @param template      the value of the template, or null if the template has none.
     * @param server        the value of the server, or null if it has none.
     * @param serverContent creates the value of the server for the diff viewer, which edits it if its document is
     *                      writable, only for a part which differs.
     */
    public record Part(@NotNull String title,
                       @Nullable String template,
                       @Nullable String server,
                       @NotNull Supplier<DocumentContent> serverContent) {

        /**
         * Returns a part of the server which the given JSON editor of its settings page has, which the diff viewer
         * edits through the document of that editor, as the editor does.
         *
         * @param project  the project.
         * @param title    the name of the part.
         * @param template the value of the template, or null if the template has none.
         * @param field    the JSON editor of the settings page.
         * @return the part, which the diff viewer edits.
         */
        public static @NotNull Part edited(@NotNull Project project,
                                           @NotNull String title,
                                           @Nullable String template,
                                           @NotNull JsonTextField field) {
            return new Part(title, template, field.getText(),
                    () -> DiffContentFactory.getInstance().create(project, field.getDocument()));
        }

        /**
         * Returns a part of the server which its settings page doesn't edit in an editor, as the JSON Schema of the
         * configuration of a language server: the diff viewer edits a document of its own, and gives its value to the
         * given consumer after each edit.
         *
         * @param project  the project.
         * @param title    the name of the part.
         * @param template the value of the template, or null if the template has none.
         * @param server   the value of the server, or null if it has none.
         * @param onEdit   takes the value after each edit.
         * @param parent   the settings page, whose disposal ends the edits.
         * @return the part, which the diff viewer edits.
         */
        public static @NotNull Part edited(@NotNull Project project,
                                           @NotNull String title,
                                           @Nullable String template,
                                           @Nullable String server,
                                           @NotNull Consumer<String> onEdit,
                                           @NotNull Disposable parent) {
            return new Part(title, template, server, () -> {
                var content = DiffContentFactory.getInstance().createEditable(project, nonNull(server),
                        getJsonFileType());
                var document = content.getDocument();
                document.addDocumentListener(new DocumentListener() {
                    @Override
                    public void documentChanged(@NotNull DocumentEvent event) {
                        // Once the edit is done, as the consumer may change other documents than the one which changes
                        ApplicationManager.getApplication().invokeLater(() -> onEdit.accept(document.getText()),
                                ModalityState.current());
                    }
                }, parent);
                return content;
            });
        }

        /**
         * Returns a part of the server which the diff viewer shows read only, as one which its settings page edits in
         * tables, or doesn't keep changes of.
         *
         * @param project  the project.
         * @param title    the name of the part.
         * @param template the value of the template, or null if the template has none.
         * @param server   the value of the server, or null if it has none.
         * @return the part, read only.
         */
        public static @NotNull Part readOnly(@NotNull Project project,
                                             @NotNull String title,
                                             @Nullable String template,
                                             @Nullable String server) {
            return new Part(title, template, server, () -> TemplateComparison.readOnly(project, server));
        }

        /**
         * Returns true if the server has the value of the template, the line separators aside.
         *
         * @return true if the server has the value of the template.
         */
        public boolean isSame() {
            return StringUtil.convertLineSeparators(nonNull(template))
                    .equals(StringUtil.convertLineSeparators(nonNull(server)));
        }
    }

    /**
     * Returns the diff requests which show the given parts of a server against its template, in their order: one for
     * each part which differs, none for a server which has the values of its template.
     *
     * @param project     the project.
     * @param template    the template which the server was created from.
     * @param serverName  the name of the server.
     * @param serverTitle the title of the server above its values, as "Language server 'name'".
     * @param parts       the parts of the server.
     * @return the diff requests of the parts which differ.
     */
    public static @NotNull List<SimpleDiffRequest> createRequests(@NotNull Project project,
                                                                  @NotNull ServerTemplate template,
                                                                  @NotNull String serverName,
                                                                  @NotNull String serverTitle,
                                                                  @NotNull List<Part> parts) {
        String templateTitle = LanguageServerBundle.message("template.compare.content.template", template.getName());
        return parts.stream()
                .filter(part -> !part.isSame())
                .map(part -> createRequest(project,
                        LanguageServerBundle.message("template.compare.request.title", serverName, part.title()),
                        part,
                        templateTitle,
                        serverTitle))
                .toList();
    }

    /**
     * Returns the diff request which shows the given part against the value which it was made from: that value on the
     * left, read only, and the part on the right, which the diff viewer edits if the part is edited. Compare with
     * template shows a part of a server against its template so, and Compare with debug configuration the own DAP
     * parameters of a run configuration against those of its debug configuration (#2736).
     *
     * @param project       the project.
     * @param title         the title of the diff viewer.
     * @param part          the part, whose template is the value which it was made from.
     * @param templateTitle the title of that value, above it.
     * @param serverTitle   the title of the part, above it.
     * @return the diff request.
     */
    public static @NotNull SimpleDiffRequest createRequest(@NotNull Project project,
                                                           @NotNull @Nls String title,
                                                           @NotNull Part part,
                                                           @NotNull @Nls String templateTitle,
                                                           @NotNull @Nls String serverTitle) {
        return new SimpleDiffRequest(title, readOnly(project, part.template()), part.serverContent().get(),
                templateTitle, serverTitle);
    }

    /**
     * Shows the given diff requests in the diff viewer, which can go from one to the next, or says that the server has
     * the values of its template if there are none.
     *
     * @param project    the project.
     * @param parent     the component which the diff viewer, or the message, opens over.
     * @param template   the template which the server was created from.
     * @param serverName the name of the server.
     * @param requests   the diff requests of the parts which differ.
     */
    public static void show(@NotNull Project project,
                            @NotNull JComponent parent,
                            @NotNull ServerTemplate template,
                            @NotNull String serverName,
                            @NotNull List<SimpleDiffRequest> requests) {
        show(project, parent, requests,
                LanguageServerBundle.message("template.compare.same", serverName, template.getName()),
                LanguageServerBundle.message("template.compare.title"));
    }

    /**
     * Shows the given diff requests in the diff viewer, which can go from one to the next, or the given message if
     * there are none, as nothing differs.
     *
     * @param project  the project.
     * @param parent   the component which the diff viewer, or the message, opens over.
     * @param requests the diff requests of the parts which differ.
     * @param same     the message which says that nothing differs.
     * @param title    the title of that message.
     */
    public static void show(@NotNull Project project,
                            @NotNull JComponent parent,
                            @NotNull List<SimpleDiffRequest> requests,
                            @NotNull @Nls String same,
                            @NotNull @Nls String title) {
        if (requests.isEmpty()) {
            Messages.showInfoMessage(parent, same, title);
            return;
        }
        // Modal over a modal dialog, as the settings, and a window of its own otherwise, as from the LSP console. A
        // copy, as the chain looks for null in the list, which a list of List.of() doesn't let it do
        DiffManager.getInstance().showDiff(project, new SimpleDiffRequestChain(new ArrayList<>(requests)),
                new DiffDialogHints(null, parent));
    }

    /**
     * Creates the link of Compare with template on the settings page of a server created from a template: enabled if
     * the template is found, and otherwise disabled, with a tooltip which says that LSP4IJ has no such template, as one
     * which was imported, or which a later LSP4IJ removed.
     *
     * @param templateId the id of the template which the server was created from.
     * @param template   the template of that id, or null if it isn't found.
     * @param tooltip    the tooltip of the link, when the template is found.
     * @param compare    shows the comparison.
     * @return the link.
     */
    public static @NotNull ActionLink createLink(@NotNull String templateId,
                                                 @Nullable ServerTemplate template,
                                                 @NotNull String tooltip,
                                                 @NotNull Runnable compare) {
        var link = createLink(LanguageServerBundle.message("template.compare.action"), compare);
        setAvailable(link, tooltip, template != null
                ? null
                : LanguageServerBundle.message("template.compare.action.notFound", templateId));
        return link;
    }

    /**
     * Creates the link of a comparison, which {@link #setAvailable} enables or disables.
     *
     * @param text    the text of the link.
     * @param compare shows the comparison.
     * @return the link.
     */
    public static @NotNull ActionLink createLink(@NotNull @Nls String text, @NotNull Runnable compare) {
        ActionListener listener = e -> compare.run();
        return new ActionLink(text, listener);
    }

    /**
     * Enables the given link of a comparison, with a tooltip which says what it shows, or disables it, with a tooltip
     * which says why there is nothing to compare with.
     *
     * @param link        the link.
     * @param tooltip     the tooltip of the link, while it is enabled.
     * @param unavailable why there is nothing to compare with, or null if there is.
     */
    public static void setAvailable(@NotNull ActionLink link,
                                    @NotNull String tooltip,
                                    @Nullable @Nls String unavailable) {
        link.setEnabled(unavailable == null);
        link.setToolTipText(unavailable == null ? tooltip : unavailable);
    }

    /**
     * Returns a value which the diff viewer shows read only, as JSON.
     */
    private static @NotNull DocumentContent readOnly(@NotNull Project project, @Nullable String value) {
        return DiffContentFactory.getInstance().create(project, nonNull(value), getJsonFileType());
    }

    static @NotNull FileType getJsonFileType() {
        // The JSON support of the IDE is optional: plain text without it
        return FileTypeManager.getInstance().getStdFileType("JSON");
    }

    private static @NotNull String nonNull(@Nullable String value) {
        return Objects.requireNonNullElse(value, "");
    }
}
