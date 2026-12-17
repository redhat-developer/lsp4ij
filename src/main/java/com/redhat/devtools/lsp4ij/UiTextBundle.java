/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc. and others.
 * This program is made available under the terms of the Eclipse Public License
 * v2.0 which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij;

import com.intellij.BundleBase;
import com.intellij.DynamicBundle;
import com.intellij.openapi.util.text.HtmlChunk;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;

import java.text.ChoiceFormat;
import java.util.Date;
import java.util.Enumeration;
import java.util.Locale;
import java.util.ResourceBundle;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * Shared bundle access with optional rendering of paired backticks as code.
 * Patterns are processed before the platform substitutes parameters, so literal
 * backticks in parameter values never become formatting instructions.
 * HTML methods escape text parameters; an explicit {@link HtmlChunk} parameter
 * supplies prepared markup, such as a documentation link.
 */
@ApiStatus.Internal
public final class UiTextBundle {

    private final DynamicBundle delegate;
    private final ClassLoader classLoader;
    private final String bundleName;

    public UiTextBundle(@NotNull Class<?> bundleClass, @NotNull String bundleName) {
        delegate = new DynamicBundle(bundleClass, bundleName);
        classLoader = bundleClass.getClassLoader();
        this.bundleName = bundleName;
    }

    public @NotNull @Nls String message(@NotNull String key, Object @NotNull ... params) {
        return delegate.getMessage(key, params);
    }

    public @NotNull @Nls String messageHtml(@NotNull String key, Object @NotNull ... params) {
        return BundleBase.message(new ProcessedResourceBundle(resourceBundle(), MessageRenderer::html),
                key, MessageRenderer.htmlSafeParams(params));
    }

    /** Returns an HTML fragment for notifications, validation and UI DSL comments. */
    public @NotNull @Nls String messageHtmlBody(@NotNull String key, Object @NotNull ... params) {
        return BundleBase.message(new ProcessedResourceBundle(resourceBundle(), MessageRenderer::body),
                key, MessageRenderer.htmlSafeParams(params));
    }

    public @NotNull @Nls String messagePlain(@NotNull String key, Object @NotNull ... params) {
        return BundleBase.message(new ProcessedResourceBundle(resourceBundle(), MessageRenderer::plain), key, params);
    }

    public @NotNull Supplier<@Nls String> messagePointer(@NotNull String key, Object @NotNull ... params) {
        return delegate.getLazyMessage(key, params);
    }

    public @NotNull Supplier<@Nls String> messageHtmlPointer(@NotNull String key, Object @NotNull ... params) {
        return () -> messageHtml(key, params);
    }

    public @NotNull Supplier<@Nls String> messageHtmlBodyPointer(@NotNull String key, Object @NotNull ... params) {
        return () -> messageHtmlBody(key, params);
    }

    public @NotNull Supplier<@Nls String> messagePlainPointer(@NotNull String key, Object @NotNull ... params) {
        return () -> messagePlain(key, params);
    }

    private ResourceBundle resourceBundle() {
        return DynamicBundle.getResourceBundle(classLoader, bundleName);
    }

    /** Renders bundle patterns before parameter substitution and escapes HTML text parameters. */
    private static final class MessageRenderer {

        // Could move to a non-localized properties file to change layouts/colors without Java code changes.
        private static final @NonNls String CODE_OPEN = "<b><code>";
        private static final @NonNls String CODE_CLOSE = "</code></b>";

        private static String html(String pattern) {
            return "<html>" + body(pattern) + "</html>";
        }

        private static String body(String pattern) {
            // Resolve source mnemonics first. The platform will run this step again
            // on the generated pattern: protect entity ampersands unless its mnemonic
            // sentinel already makes that second pass a no-op.
            String text = BundleBase.replaceMnemonicAmpersand(pattern);
            boolean protectEntities = text.indexOf(BundleBase.MNEMONIC) < 0;
            return renderPattern(text, true, protectEntities);
        }

        private static String plain(String pattern) {
            return renderPattern(pattern, false, false);
        }

        /** Keeps MessageFormat elements intact, rendering the text of choice branches recursively. */
        private static String renderPattern(String pattern, boolean html, boolean protectEntities) {
            StringBuilder result = new StringBuilder(pattern.length());
            boolean code = false;
            boolean quoted = false;
            for (int i = 0; i < pattern.length(); i++) {
                char c = pattern.charAt(i);
                if (c == '\'') {
                    result.append(c);
                    if (i + 1 < pattern.length() && pattern.charAt(i + 1) == '\'') {
                        result.append(pattern.charAt(++i));
                    } else {
                        quoted = !quoted;
                    }
                } else if (c == '{' && !quoted && i + 1 < pattern.length()
                        && Character.isDigit(pattern.charAt(i + 1))) {
                    int end = formatEnd(pattern, i);
                    if (end < 0) {
                        // Leave malformed formats to the platform's usual error handling.
                        result.append(pattern.substring(i));
                        break;
                    }
                    result.append(renderFormat(pattern.substring(i, end + 1), html, protectEntities));
                    i = end;
                } else if (c == '`' && (code || pattern.indexOf('`', i + 1) >= 0)) {
                    if (html) {
                        result.append(code ? CODE_CLOSE : CODE_OPEN);
                    }
                    code = !code;
                } else if (html) {
                    appendHtml(result, c, protectEntities);
                } else {
                    result.append(c);
                }
            }
            return result.toString();
        }

        private static int formatEnd(String pattern, int start) {
            int depth = 0;
            boolean quoted = false;
            for (int i = start; i < pattern.length(); i++) {
                char c = pattern.charAt(i);
                if (c == '\'') {
                    if (i + 1 < pattern.length() && pattern.charAt(i + 1) == '\'') {
                        i++;
                    } else {
                        quoted = !quoted;
                    }
                } else if (!quoted) {
                    if (c == '{') depth++;
                    if (c == '}' && --depth == 0) return i;
                }
            }
            return -1;
        }

        private static String renderFormat(String format, boolean html, boolean protectEntities) {
            int firstComma = format.indexOf(',');
            int secondComma = firstComma < 0 ? -1 : format.indexOf(',', firstComma + 1);
            if (secondComma < 0 || !format.substring(firstComma + 1, secondComma).trim().equals("choice")) {
                return format;
            }
            try {
                ChoiceFormat choices = new ChoiceFormat(format.substring(secondComma + 1, format.length() - 1));
                Object[] branches = choices.getFormats();
                String[] processed = new String[branches.length];
                for (int i = 0; i < branches.length; i++) {
                    processed[i] = renderPattern((String) branches[i], html, protectEntities);
                }
                // ChoiceFormat quotes '<', '#', etc. in generated HTML so they are
                // not mistaken for choice operators when MessageFormat parses it.
                String style = new ChoiceFormat(choices.getLimits(), processed).toPattern();
                return format.substring(0, secondComma + 1) + style + "}";
            } catch (IllegalArgumentException e) {
                // Retain the platform's handling of an invalid choice pattern.
                return format;
            }
        }

        private static void appendHtml(StringBuilder result, char c, boolean protectEntities) {
            if (c == '\n') {
                result.append("<br>");
                return;
            }
            String entity = switch (c) {
                case '&' -> "&amp;";
                case '<' -> "&lt;";
                case '>' -> "&gt;";
                default -> null;
            };
            if (entity == null) {
                result.append(c);
            } else {
                if (protectEntities) result.append('\\');
                result.append(entity);
            }
        }

        private static Object[] htmlSafeParams(Object[] params) {
            Object[] safeParams = params.clone();
            for (int i = 0; i < safeParams.length; i++) {
                Object value = safeParams[i];
                // HtmlChunk is an explicit, already escaped fragment, for example a
                // documentation link or a list of individually rendered commands.
                if (value != null && !(value instanceof Number) && !(value instanceof Date)
                        && !(value instanceof HtmlChunk)) {
                    StringBuilder escaped = new StringBuilder();
                    String text = value.toString();
                    for (int j = 0; j < text.length(); j++) appendHtml(escaped, text.charAt(j), false);
                    safeParams[i] = escaped.toString();
                }
            }
            return safeParams;
        }
    }

    private static final class ProcessedResourceBundle extends ResourceBundle {

        private final ResourceBundle original;
        private final UnaryOperator<String> processor;

        private ProcessedResourceBundle(ResourceBundle original, UnaryOperator<String> processor) {
            this.original = original;
            this.processor = processor;
        }

        @Override
        protected Object handleGetObject(@NotNull String key) {
            return original.containsKey(key) ? processor.apply(original.getString(key)) : null;
        }

        @Override
        public @NotNull Enumeration<String> getKeys() {
            return original.getKeys();
        }

        @Override
        public Locale getLocale() {
            return original.getLocale();
        }

        @Override
        public String getBaseBundleName() {
            return original.getBaseBundleName();
        }
    }
}
