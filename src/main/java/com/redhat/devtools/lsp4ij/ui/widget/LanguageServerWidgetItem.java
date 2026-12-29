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
package com.redhat.devtools.lsp4ij.ui.widget;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.platform.lang.lsWidget.LanguageServicePopupSection;
import com.intellij.platform.lang.lsWidget.LanguageServiceWidgetItem;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.console.LSPConsoleToolWindowPanel;
import com.redhat.devtools.lsp4ij.console.explorer.actions.EditServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.RestartServerAction;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * A language server of LSP4IJ in the status bar widget "Language Services": a click shows it in the Language Servers
 * tool window, and its buttons restart it and open its settings.
 */
class LanguageServerWidgetItem extends LanguageServiceWidgetItem {

    /**
     * What the widget says of a language server which it shows.
     */
    enum State {
        RUNNING(null),
        STARTING("language.servers.widget.starting"),
        INSTALLING("language.servers.widget.installing"),
        NOT_INSTALLED("language.servers.widget.not.installed"),
        FAILED("language.servers.widget.failed");

        private final @Nullable String messageKey;

        State(@Nullable String messageKey) {
            this.messageKey = messageKey;
        }

        /**
         * Returns the state as the user reads it, or null for a language server which runs, which needs no word.
         */
        @Nullable @Nls String getText() {
            return messageKey != null ? LanguageServerBundle.message(messageKey) : null;
        }

        /**
         * Returns the state of the given language server, or null if the widget doesn't show it: one which is stopped
         * or stopping without an error, as after the last of its files closed, or as the user stopped it, one which
         * the user switched off in its settings, or one which is disposed.
         */
        static @Nullable State of(@NotNull LanguageServerWrapper languageServer) {
            if (languageServer.isDisposed()) {
                return null;
            }
            boolean failed = languageServer.isEnabled() && languageServer.getServerError() != null;
            return switch (languageServer.getServerStatus()) {
                case started -> RUNNING;
                case starting -> STARTING;
                case checking_installed, installing -> INSTALLING;
                // Also while the user is asked whether to install it
                case not_installed -> NOT_INSTALLED;
                case stopping -> failed ? FAILED : null;
                case none, installed, stopped -> failed || isSwitchedOffByFailedStarts(languageServer) ? FAILED : null;
            };
        }

        private static boolean isSwitchedOffByFailedStarts(@NotNull LanguageServerWrapper languageServer) {
            // Its settings, if the user switches it off there later, are the reason then
            return languageServer.isDisabledByFailedStarts()
                    && !languageServer.getServerDefinition().isDisabledInSettings(languageServer.getProject());
        }
    }

    // Without the characters of JSON
    private static final Pattern SINGLE_WORD = Pattern.compile("[^\\s\"{}]+");
    // At the start of a word, so not the one of go1.24.1 or "v0.18.1"
    private static final Pattern VERSION_NUMBER =
            Pattern.compile("(?<![^\\s(])v?\\d+(?:\\.\\d+)+(?:[\\w.+~-]*\\w)?");

    private final @NotNull LanguageServerWrapper languageServer;
    private final @NotNull State state;
    private final @NotNull LanguageServicePopupSection section;
    private final @NotNull String name;
    private final @NotNull Icon icon;
    private final boolean canRestart;

    private LanguageServerWidgetItem(@NotNull LanguageServerWrapper languageServer,
                                     @NotNull State state,
                                     @NotNull LanguageServicePopupSection section) {
        this.languageServer = languageServer;
        this.state = state;
        this.section = section;
        this.name = getName(languageServer);
        // Asked here, where a failure of its plugin only leaves this item out. An icon which the plugin declares, but
        // doesn't have, is null, which would stop the widget
        Icon icon = languageServer.getServerDefinition().getIcon();
        this.icon = icon != null ? icon : AllIcons.Webreferences.Server;
        // Asked here, in the background, as a language server which goes until the popup shows would create its client
        // features again
        this.canRestart = switch (state) {
            case RUNNING, STARTING -> languageServer.getClientFeatures().canStopServerByUser();
            case FAILED -> true;
            case INSTALLING, NOT_INSTALLED -> false;
        };
    }

    /**
     * Returns the item of the given language server in the given section of the widget, or null if the widget doesn't
     * show it, see {@link State#of(LanguageServerWrapper)}.
     */
    static @Nullable LanguageServerWidgetItem create(@NotNull LanguageServerWrapper languageServer,
                                                     @NotNull LanguageServicePopupSection section) {
        var state = State.of(languageServer);
        return state != null ? new LanguageServerWidgetItem(languageServer, state, section) : null;
    }

    /**
     * Returns the name of the given language server with its version, as {@code Metals 1.6.4}, if it says one which the
     * name doesn't have yet, and with its root, as {@code (packages/app)}, if its definition has several.
     */
    private static @NotNull String getName(@NotNull LanguageServerWrapper languageServer) {
        String name = languageServer.getServerDefinition().getDisplayName();
        String version = getVersion(languageServer);
        if (version != null && !name.contains(version)) {
            name += " " + version;
        }
        String instance = languageServer.getInstanceLabel();
        return instance != null ? name + " (" + instance + ")" : name;
    }

    /**
     * Returns the version which the given language server says. Of a longer text, as
     * {@code Apple clangd version 21.0.0 (clang-2100.5.3.3) mac+xpc …}, it is only the number, as the text would set
     * the width of the popup. It is null if there is none, or for JSON, as gopls has it, whose first number is the
     * version of Go.
     */
    private static @Nullable String getVersion(@NotNull LanguageServerWrapper languageServer) {
        var info = languageServer.getServerInfo();
        String version = info != null && info.getVersion() != null ? info.getVersion().trim() : "";
        if (SINGLE_WORD.matcher(version).matches()) {
            return version;
        }
        var number = VERSION_NUMBER.matcher(version);
        return number.find() ? number.group() : null;
    }

    @NotNull String getName() {
        return name;
    }

    @NotNull State getState() {
        return state;
    }

    @Override
    public @NotNull Icon getStatusBarIcon() {
        return icon;
    }

    /**
     * Returns the name with the state, as {@code Metals 1.6.4 | Starting…}, as the items of the IDE's own language
     * servers have it, or only the name of a language server which runs.
     */
    private @NotNull @Nls String getText() {
        String text = state.getText();
        return text != null ? LanguageServerBundle.message("language.servers.widget.text", name, text) : name;
    }

    @Override
    public @NotNull @Nls String getStatusBarTooltip() {
        // The widget joins the tooltips of its items as HTML
        return StringUtil.escapeXmlEntities(getText());
    }

    @Override
    public boolean isError() {
        return state == State.FAILED;
    }

    @Override
    public @NotNull LanguageServicePopupSection getWidgetActionLocation() {
        return section;
    }

    @Override
    protected @NotNull AnAction createWidgetMainAction() {
        return new ShowServerAction(this);
    }

    @Override
    protected @NotNull List<AnAction> createWidgetInlineActions() {
        List<AnAction> actions = new ArrayList<>();
        if (canRestart) {
            actions.add(new RestartAction(languageServer));
        }
        actions.add(new SettingsAction(languageServer.getServerDefinition()));
        return actions;
    }

    /**
     * Shows the language server in the Language Servers tool window. If it failed, its log shows, or its errors if it
     * logged nothing.
     */
    private static final class ShowServerAction extends AnAction implements DumbAware {

        private final @NotNull LanguageServerWrapper languageServer;
        private final boolean failed;

        private ShowServerAction(@NotNull LanguageServerWidgetItem item) {
            this.languageServer = item.languageServer;
            this.failed = item.isError();
            var presentation = getTemplatePresentation();
            // Not a mnemonic: a name can have an underscore
            presentation.setText(item.getText(), false);
            presentation.setIcon(item.getStatusBarIcon());
        }

        @Override
        public void actionPerformed(@NotNull AnActionEvent e) {
            LSPConsoleToolWindowPanel.showServer(languageServer.getServerDefinition(), languageServer.getInstanceRoot(),
                    languageServer.getProject(), failed);
        }

        @Override
        public @NotNull ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.BGT;
        }
    }

    private static final class RestartAction extends AnAction implements DumbAware {

        private final @NotNull LanguageServerWrapper languageServer;

        private RestartAction(@NotNull LanguageServerWrapper languageServer) {
            super(LanguageServerBundle.message("action.lsp.console.explorer.restart.text"), null,
                    AllIcons.Actions.Restart);
            this.languageServer = languageServer;
        }

        @Override
        public void actionPerformed(@NotNull AnActionEvent e) {
            RestartServerAction.restart(languageServer);
        }

        @Override
        public @NotNull ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.BGT;
        }
    }

    /**
     * Opens the settings of the language server, also while the IDE indexes, with the icon which the items of the IDE's
     * own language servers have.
     */
    private static final class SettingsAction extends EditServerAction implements DumbAware {

        private SettingsAction(@NotNull LanguageServerDefinition definition) {
            super(definition);
            getTemplatePresentation().setIcon(AllIcons.General.Settings);
        }
    }
}
