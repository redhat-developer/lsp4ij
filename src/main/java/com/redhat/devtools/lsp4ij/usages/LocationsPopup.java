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
package com.redhat.devtools.lsp4ij.usages;

import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.awt.RelativePoint;
import com.intellij.ui.dsl.listCellRenderer.BuilderKt;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.client.features.FileUriSupport;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.awt.Component;
import java.awt.event.MouseEvent;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Consumer;

/**
 * A list of locations to choose one from, for the time in which the IDE indexes: IntelliJ doesn't show its popup of
 * usages then.
 */
final class LocationsPopup {

    private static final int MAX_LINE_LENGTH = 100;

    /**
     * A location of the list.
     *
     * @param location the location.
     * @param text     the name of its file, its line number and the text of its line.
     */
    record Item(@NotNull LocationData location, @NotNull @NlsSafe String text) {
    }

    private LocationsPopup() {
    }

    /**
     * Shows the given locations, and opens the one which the user chooses.
     *
     * @param locations the locations.
     * @param project   the project.
     * @param editor    the editor in which the locations were asked for.
     * @param event     the click which asked for them, or null.
     * @param open      opens the chosen location.
     */
    static void show(@NotNull List<LocationData> locations,
                     @NotNull Project project,
                     @NotNull Editor editor,
                     @Nullable MouseEvent event,
                     @NotNull Consumer<LocationData> open) {
        // In the background, as it loads the files of the locations
        ReadAction.nonBlocking(() -> toItems(locations))
                .expireWhen(() -> project.isDisposed() || editor.isDisposed())
                .finishOnUiThread(ModalityState.defaultModalityState(), items -> {
                    if (items.size() == 1) {
                        open.accept(items.get(0).location());
                        return;
                    }
                    var popup = JBPopupFactory.getInstance()
                            .createPopupChooserBuilder(items)
                            .setTitle(LanguageServerBundle.message("lsp.goto.locations.popup.title"))
                            .setRenderer(BuilderKt.<Item>textListCellRenderer(item -> item != null ? item.text() : ""))
                            .setNamerForFiltering(Item::text)
                            .setItemChosenCallback(item -> open.accept(item.location()))
                            .createPopup();
                    if (event != null && isShowing(event.getComponent())) {
                        popup.show(new RelativePoint(event));
                    } else if (isShowing(editor.getContentComponent())) {
                        popup.showInBestPositionFor(editor);
                    } else {
                        // The user has chosen another tab since, or a command has opened another file
                        popup.showCenteredInCurrentWindow(project);
                    }
                })
                .submit(AppExecutorUtil.getAppExecutorService());
    }

    private static boolean isShowing(@Nullable Component component) {
        return component != null && component.isShowing();
    }

    /**
     * Returns the items of the given locations, in their order, with one item for a location which several language
     * servers gave.
     *
     * @param locations the locations.
     * @return the items.
     */
    static @NotNull List<Item> toItems(@NotNull List<LocationData> locations) {
        var items = new LinkedHashMap<Object, Item>();
        locations.forEach(location -> items.computeIfAbsent(location.location(),
                key -> new Item(location, toText(location))));
        return List.copyOf(items.values());
    }

    private static @NotNull String toText(@NotNull LocationData data) {
        var location = data.location();
        int line = location.getRange().getStart().getLine();
        VirtualFile file = FileUriSupport.findFileByUri(location.getUri(), data.languageServer().getClientFeatures());
        String name = file != null ? file.getName() : location.getUri();
        Document document = file != null ? LSPIJUtils.getDocument(file) : null;
        String text = document != null && line < document.getLineCount()
                ? document.getImmutableCharSequence()
                .subSequence(document.getLineStartOffset(line), document.getLineEndOffset(line)).toString().trim()
                : "";
        String place = name + ":" + (line + 1);
        return text.isEmpty() ? place : place + "  " + StringUtil.shortenTextWithEllipsis(text, MAX_LINE_LENGTH, 0);
    }
}
