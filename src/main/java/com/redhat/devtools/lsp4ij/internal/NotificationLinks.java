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

import com.intellij.notification.BrowseNotificationAction;
import com.intellij.openapi.util.text.StringUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Turns the links of the message of a notification, in HTML, into actions under the notification (#2655). A balloon
 * makes a link of its text clickable only with a {@code NotificationListener}, and {@code Notification.setListener}
 * is deprecated since IntelliJ 2025.3. The message keeps the text of each link, as text, and an action labelled with
 * that text opens the link, as the listener which opened URLs did.
 * <p>
 * Only the links which that listener opened become actions: a web page, a mail address and a local file, which
 * IntelliJ opens in the browser, the mail application and the application of the system. It couldn't open the others,
 * as a command URI of VS Code, a file of another host, or a relative link, which a notification has nothing to resolve
 * against: they stay text, without an action.
 */
@ApiStatus.Internal
public final class NotificationLinks {

    /**
     * The most links of a message which become actions. A balloon shows the actions which fit in its width, often two
     * or three, and folds the others into its {@code More} dropdown, whatever their number; but a dropdown which lists
     * more links than this would bury the other actions of the notification. A link past these keeps its URL in the
     * text, where it can be read and copied.
     */
    static final int MAX_ACTIONS = 5;

    /**
     * The longest label of an action, beyond which its middle is cut, as for a link whose text is its URL.
     */
    static final int MAX_LABEL_LENGTH = 50;

    // The opening tag of a link, whose quoted attribute values may hold a '>'. Its loop is possessive because a loop
    // which may backtrack recurses once for each character, and a tag of a few thousand characters overflowed the stack
    // of the thread which shows the message. A tag doesn't cross a '<', which an attribute value escapes, so that each
    // opening tag which doesn't end is scanned up to the next tag only, rather than up to the end of the message.
    private static final Pattern OPEN = Pattern.compile("<a\\b((?:[^<>\"']|\"[^<\"]*\"|'[^<']*')*+)>",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern CLOSE = Pattern.compile("</a\\s*>", Pattern.CASE_INSENSITIVE);
    // A tag of a link which is left once the links are text, as the inner one of nested links, or one which isn't
    // closed, would be a link which nothing opens, since a balloon opens no link of its text.
    private static final Pattern LEFTOVER = Pattern.compile("</?a\\b[^<>]*>", Pattern.CASE_INSENSITIVE);
    // The attributes of a tag are read one after the other, from where the last one ends, so that a value which holds
    // " href=", as a title, is never read as the URL of the link.
    private static final Pattern ATTRIBUTE = Pattern.compile(
            "\\G\\s*([^\\s\"'=]+)(?:\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"']+)))?");
    // The text of a link drops its tags with this rather than StringUtil.removeHtmlTags, which drops the escapes of
    // HTML too, as the &amp; of "Tom &amp; Jerry". It doesn't cross a '<' either, so that it scans each tag once.
    private static final Pattern TAG = Pattern.compile("<[^<>]*>");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private NotificationLinks() {
    }

    /**
     * The message of a notification, in HTML, whose links are text, and the actions which open them, in the order of
     * the links, one for each URL.
     *
     * @param html    the message, in HTML.
     * @param actions the actions which open its links.
     */
    public record Content(@NotNull String html, @NotNull List<LinkAction> actions) {

        public Content {
            actions = List.copyOf(actions);
        }
    }

    /**
     * Returns the given message of a notification, in HTML, with the text of each of its links in place of the link,
     * and the actions which open them, labelled with their text: a message without links is returned as it is, without
     * actions.
     *
     * @param html the message, in HTML, as a language server or an installer gives it.
     * @return the message without its links, and the actions which open them.
     */
    public static @NotNull Content extract(@NotNull String html) {
        // A URL which several links have gets one action, of the first one, since two actions which open the same page
        // would only take room under the notification; the order of the actions is the one of the links.
        Map<String, LinkAction> actions = new LinkedHashMap<>();
        var message = new StringBuilder(html.length());
        Matcher open = OPEN.matcher(html);
        Matcher close = CLOSE.matcher(html);
        // A link ends at the first closing tag after its opening tag, which is the same one for all the opening tags
        // before it: the closing tags are found once, in order, so that many links which don't end cost no more than
        // one, rather than a scan up to the end of the message each.
        boolean closed = close.find();
        int position = 0;
        while (closed && open.find(position)) {
            while (closed && close.start() < open.end()) {
                closed = close.find();
            }
            if (!closed) {
                break;
            }
            message.append(html, position, open.start())
                    .append(toText(open.group(1), html.substring(open.end(), close.start()), actions));
            position = close.end();
        }
        message.append(html, position, html.length());
        return new Content(LEFTOVER.matcher(message).replaceAll(""), List.copyOf(actions.values()));
    }

    /**
     * Returns the text of a link with the given attributes and content, in HTML, and adds the action which opens it to
     * the given ones, when it is one which an action can open and there is room for it.
     */
    private static @NotNull String toText(@NotNull String attributes, @NotNull String content,
                                          @NotNull Map<String, LinkAction> actions) {
        String url = getUrl(attributes);
        if (url == null || !isOpenable(url)) {
            return content;
        }
        String text = getText(content);
        if (actions.containsKey(url) || actions.size() < MAX_ACTIONS) {
            // A link without text, as an image, is labelled with its URL
            actions.computeIfAbsent(url, key -> new LinkAction(
                    StringUtil.trimMiddle(text.isEmpty() ? key : text, MAX_LABEL_LENGTH), key));
            return content;
        }
        return text.equals(url) ? content : content + " (" + StringUtil.escapeXmlEntities(url) + ")";
    }

    /**
     * Returns the URL of a link with the given attributes, without its HTML escapes, or null if it has none.
     */
    private static @Nullable String getUrl(@NotNull String attributes) {
        Matcher attribute = ATTRIBUTE.matcher(attributes);
        while (attribute.find()) {
            if (attribute.group(1).equalsIgnoreCase("href")) {
                String value = Stream.of(attribute.group(2), attribute.group(3), attribute.group(4))
                        .filter(Objects::nonNull)
                        .findFirst()
                        .map(escaped -> StringUtil.unescapeXmlEntities(escaped).strip())
                        .orElse("");
                return value.isEmpty() ? null : value;
            }
        }
        return null;
    }

    /**
     * Returns true if the given URL is one which the listener that opened URLs opened: a web page, a mail address or a
     * local file.
     */
    private static boolean isOpenable(@NotNull String url) {
        int colon = url.indexOf(':');
        String scheme = colon > 0 ? url.substring(0, colon).toLowerCase(Locale.ROOT) : "";
        return switch (scheme) {
            case "http", "https", "mailto" -> true;
            case "file" -> isLocalFile(url);
            default -> false;
        };
    }

    /**
     * Returns true if the given {@code file:} URL is a file of this machine. A file of another host, as
     * {@code file://host/share/x}, or {@code file:////host/share/x}, which {@code LSPLinkResolver} makes of the former,
     * is a UNC path on Windows, which opens over SMB and sends the hash of the user's password to that host. A URL
     * which doesn't parse isn't one either, since what it would open can't be told.
     */
    private static boolean isLocalFile(@NotNull String url) {
        try {
            var uri = new URI(url);
            String path = uri.getPath();
            // A backslash is a separator on Windows, where the path /\\host is the host too
            return uri.getRawAuthority() == null && path != null && !path.replace('\\', '/').startsWith("//");
        } catch (URISyntaxException e) {
            return false;
        }
    }

    /**
     * Returns the given content of a link, in HTML, as text on one line, as the label of an action shows it.
     */
    private static @NotNull String getText(@NotNull String content) {
        String text = StringUtil.unescapeXmlEntities(TAG.matcher(content).replaceAll(""));
        return WHITESPACE.matcher(text).replaceAll(" ").strip();
    }

    /**
     * An action under a notification which answers nothing: it shows something, as a link opens a page, so that the
     * balloon of a notification whose only actions are such fades, and one of them leaves the actions which answer
     * the notification, as those of an installer which waits for a choice, as they were (#2655, #2772).
     */
    public interface ShowingAction {
    }

    /**
     * An action under a notification which opens a URL: a web page in the browser, a mail address in the mail
     * application, a local file in the application of the system.
     */
    public static final class LinkAction extends BrowseNotificationAction implements ShowingAction {

        private final @NotNull String url;

        /**
         * Creates an action with the given label which opens the given URL.
         *
         * @param text the label of the action.
         * @param url  the URL which it opens.
         */
        public LinkAction(@NotNull String text, @NotNull String url) {
            super(text, url);
            // The text of a link, as "Tom & Jerry", has no mnemonic, whose marker would drop its '&'
            getTemplatePresentation().setText(text, false);
            this.url = url;
        }

        /**
         * Returns the URL which this action opens.
         *
         * @return the URL which this action opens.
         */
        public @NotNull String getUrl() {
            return url;
        }
    }
}
