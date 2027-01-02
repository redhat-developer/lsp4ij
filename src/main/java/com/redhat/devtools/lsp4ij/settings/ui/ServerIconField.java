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
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.settings.ui;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.fileChooser.FileChooser;
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.InputValidatorEx;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.openapi.util.io.StreamUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.io.HttpRequests;
import com.intellij.util.ui.JBUI;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.ui.IdeFileChoosers;
import com.redhat.devtools.lsp4ij.ui.ServerIcons;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.BoxLayout;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JPanel;
import java.awt.event.ActionListener;
import java.io.IOException;
import java.util.Objects;

/**
 * The field of the icon of a user-defined language server (#3081): the icon, and links which take another one from an
 * image file or a URL, or go back to the default one. An image of a URL is downloaded once, when the user enters the
 * URL.
 */
@ApiStatus.Internal
public class ServerIconField {

    private final @NotNull Project project;
    private final @NotNull Runnable onChange;
    private final JPanel component = new JPanel();
    private final JBLabel preview = new JBLabel(AllIcons.Webreferences.Server);
    private final ActionLink reset;
    private @Nullable String icon;

    public ServerIconField(@NotNull Project project, @NotNull Runnable onChange) {
        this.project = project;
        this.onChange = onChange;
        component.setLayout(new BoxLayout(component, BoxLayout.X_AXIS));
        component.add(preview);
        addLink(LanguageServerBundle.message("language.server.icon.file"), e -> chooseFile());
        addLink(LanguageServerBundle.message("language.server.icon.url"), e -> enterUrl());
        reset = addLink(LanguageServerBundle.message("language.server.icon.reset"), e -> change(null));
        reset.setVisible(false);
    }

    private @NotNull ActionLink addLink(@NotNull @Nls String text, @NotNull ActionListener action) {
        var link = new ActionLink(text, action);
        link.setBorder(JBUI.Borders.emptyLeft(12));
        component.add(link);
        return link;
    }

    public @NotNull JComponent getComponent() {
        return component;
    }

    /**
     * Returns the icon which the field has.
     *
     * @return the text of an SVG image, or null for the default icon.
     */
    public @Nullable String getIcon() {
        return icon;
    }

    /**
     * Shows the given icon, as the one of the settings.
     *
     * @param icon the text of an SVG image, or null for the default icon.
     */
    public void setIcon(@Nullable String icon) {
        String text = StringUtils.isBlank(icon) ? null : icon;
        if (Objects.equals(this.icon, text)) {
            return;
        }
        this.icon = text;
        Icon loaded = ServerIcons.toIcon(text);
        preview.setIcon(loaded != null ? loaded : AllIcons.Webreferences.Server);
        reset.setVisible(text != null);
    }

    /**
     * Returns the icon which the field shows.
     *
     * @return the icon, the default one for an icon which can't be shown.
     */
    public @NotNull Icon getShownIcon() {
        return preview.getIcon();
    }

    /**
     * Takes the given icon, as the user chose it.
     *
     * @param icon the text of an SVG image, or null for the default icon.
     */
    public void change(@Nullable String icon) {
        setIcon(icon);
        onChange.run();
    }

    private void chooseFile() {
        var descriptor = IdeFileChoosers.inIdeChooser(FileChooserDescriptorFactory.singleFile()
                .withExtensionFilter(LanguageServerBundle.message("language.server.icon.file.filter"), "svg", "png")
                .withTitle(LanguageServerBundle.message("language.server.icon.file.title")));
        VirtualFile file = FileChooser.chooseFile(descriptor, component, project, null);
        if (file != null) {
            take(() -> {
                if (file.getLength() > ServerIcons.MAX_FILE_SIZE) {
                    throw new IOException(LanguageServerBundle.message("language.server.icon.failure.tooLarge"));
                }
                try (var content = file.getInputStream()) {
                    return ServerIcons.fromImage(StreamUtil.readBytes(content));
                }
            }, LanguageServerBundle.message("language.server.icon.file.progress"));
        }
    }

    private void enterUrl() {
        String url = Messages.showInputDialog(component, LanguageServerBundle.message("language.server.icon.url.message"),
                LanguageServerBundle.message("language.server.icon.url.title"), null, null, new InputValidatorEx() {
                    @Override
                    public @Nullable String getErrorText(@Nullable String text) {
                        return StringUtils.isBlank(text) || ServerIcons.isImageUrl(text) ? null
                                : LanguageServerBundle.message("language.server.icon.url.invalid");
                    }

                    @Override
                    public boolean canClose(@Nullable String text) {
                        return ServerIcons.isImageUrl(text);
                    }
                });
        if (url != null) {
            take(() -> ServerIcons.download(url, ProgressManager.getInstance().getProgressIndicator()),
                    LanguageServerBundle.message("language.server.icon.url.progress"));
        }
    }

    /**
     * Takes the icon which the given computation gives, under a progress which the user can cancel, or tells the user
     * why it gives none: the field then keeps its icon.
     */
    private void take(@NotNull ThrowableComputable<@NotNull String, IOException> image, @NotNull String title) {
        try {
            String taken = ProgressManager.getInstance().runProcessWithProgressSynchronously(() -> {
                String made = image.compute();
                // Canceled once the image was read, which keeps the icon too
                ProgressManager.checkCanceled();
                return made;
            }, title, true, project);
            if (taken != null) {
                change(taken);
            }
        } catch (ProcessCanceledException e) {
            // The user canceled it: the field keeps its icon
        } catch (IOException e) {
            String reason = e instanceof HttpRequests.HttpStatusException status
                    ? LanguageServerBundle.message("language.server.icon.url.status", String.valueOf(status.getStatusCode()))
                    : Objects.requireNonNullElse(e.getLocalizedMessage(), e.toString());
            Messages.showErrorDialog(component, reason, LanguageServerBundle.message("language.server.icon.failure.title"));
        }
    }
}
