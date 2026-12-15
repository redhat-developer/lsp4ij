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
package com.redhat.devtools.lsp4ij.internal;

import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Shows the UI texts of LSP4IJ's bundles, which mark code between backticks, as VS Code's texts do: a placeholder such
 * as {@code `${port}`}, a LSP or DAP request name, a JSON key or an environment variable (#2625). The bundles keep
 * plain text, with no HTML, and this class shows their code one way wherever a text is shown as HTML, in
 * {@code <b><code>}, or drops the backticks where a text is shown as plain text.
 * <p>
 * A value filled in a text, such as a command name, which may contain a backtick, goes through {@link #value(Object)}
 * first, so that its backticks show as they are.
 */
public final class UiTexts {

    // What a backtick of a value filled in a text stands as until the text is shown: a character of Unicode's private
    // use area, which no text of LSP4IJ has
    private static final char LITERAL_BACKTICK = '';

    private static final String CODE_START = "<b><code>";
    private static final String CODE_END = "</code></b>";

    private UiTexts() {
    }

    /**
     * Returns the given text of a bundle as HTML, for a tooltip or a label, which show a text as HTML when it starts
     * with {@code <html>}: see {@link #body(String)}.
     *
     * @param text the text, whose code is between backticks.
     * @return the text as HTML, in {@code <html>}.
     */
    public static @NotNull @Nls String html(@NotNull String text) {
        return "<html>" + body(text) + "</html>";
    }

    /**
     * Returns the given text of a bundle as the body of HTML, for a notification, a validation message or a comment of
     * the Kotlin UI DSL, which show their text as HTML without {@code <html>}: the text escaped, each code between
     * backticks in {@code <b><code>}, and each line break as {@code <br>}. A backtick without its closing one shows as
     * it is.
     *
     * @param text the text, whose code is between backticks.
     * @return the text as the body of HTML.
     */
    public static @NotNull @Nls String body(@NotNull String text) {
        var html = new StringBuilder(text.length() + 32);
        int i = 0;
        while (i < text.length()) {
            int start = text.indexOf('`', i);
            int end = start < 0 ? -1 : text.indexOf('`', start + 1);
            if (end < 0) {
                appendEscaped(html, text.substring(i));
                break;
            }
            appendEscaped(html, text.substring(i, start));
            html.append(CODE_START);
            appendEscaped(html, text.substring(start + 1, end));
            html.append(CODE_END);
            i = end + 1;
        }
        return html.toString();
    }

    /**
     * Returns the given text of a bundle as plain text, for a place which shows plain text only: the text, without the
     * backticks around its code.
     *
     * @param text the text, whose code is between backticks.
     * @return the text, without the backticks around its code.
     */
    public static @NotNull @Nls String plain(@NotNull String text) {
        var plain = new StringBuilder(text.length());
        int i = 0;
        while (i < text.length()) {
            int start = text.indexOf('`', i);
            int end = start < 0 ? -1 : text.indexOf('`', start + 1);
            if (end < 0) {
                plain.append(text, i, text.length());
                break;
            }
            plain.append(text, i, start).append(text, start + 1, end);
            i = end + 1;
        }
        return plain.toString().replace(LITERAL_BACKTICK, '`');
    }

    /**
     * Returns the given value, to fill in a text of a bundle, so that its backticks show as they are rather than marking
     * code.
     *
     * @param value the value, such as a command name or a value of the user.
     * @return the value, whose backticks show as they are once the text is shown.
     */
    public static @NotNull String value(@Nullable Object value) {
        return String.valueOf(value).replace('`', LITERAL_BACKTICK);
    }

    private static void appendEscaped(@NotNull StringBuilder html, @NotNull String text) {
        // Not the quotes, which the text of HTML doesn't need escaped
        html.append(text.replace(LITERAL_BACKTICK, '`')
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\n", "<br>"));
    }
}
