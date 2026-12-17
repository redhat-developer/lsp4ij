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

import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * The links of the message of a notification become actions under it, labelled with their text, which stays in the
 * message (#2655): a balloon makes no link of its text clickable without the deprecated listener.
 */
public class NotificationLinksTest extends BasePlatformTestCase {

    private static final int TIMEOUT = 10;

    public void testAMessageWithoutLinksIsKeptAsItIsWithoutActions() {
        String html = "<p>The server <abbr title=\"Language Server Protocol\">LSP</abbr> failed: <code>a &lt; b</code>.</p>";

        var content = NotificationLinks.extract(html);

        assertEquals(html, content.html());
        assertEmpty(content.actions());
    }

    public void testALinkBecomesAnActionLabelledWithItsTextWhichStaysInTheMessage() {
        // As the Markdown of a window/showMessage of rust-analyzer gives it
        var content = NotificationLinks.extract("<p>Add it to the <a href=\"https://rust-analyzer.github.io/manual.html"
                + "#rust-analyzer.linkedProjects\"><code>linkedProjects</code></a> setting.</p>");

        assertEquals("<p>Add it to the <code>linkedProjects</code> setting.</p>", content.html());
        assertEquals(List.of(new Link("linkedProjects",
                "https://rust-analyzer.github.io/manual.html#rust-analyzer.linkedProjects")), links(content));
    }

    public void testTheLabelIsTheTextOfTheLinkOnOneLineAndItsUrlIsWithoutTheEscapesOfHtml() {
        var content = NotificationLinks.extract("See <a class=\"external\" title=\"a > b\" "
                + "href=\"https://example.com/search?q=a&amp;page=2\">Tom &amp; <b>Jerry</b>\n   docs &lt;2&gt;</a>.");

        assertEquals("See Tom &amp; <b>Jerry</b>\n   docs &lt;2&gt;.", content.html());
        assertEquals(List.of(new Link("Tom & Jerry docs <2>", "https://example.com/search?q=a&page=2")),
                links(content));
    }

    public void testAUrlQuotedWithApostrophesOrNotQuotedIsTheOneOfTheLink() {
        var content = NotificationLinks.extract("<A target=\"_blank\" HREF='https://example.com/a'>A</A> and "
                + "<a href=https://example.com/b>B</a >");

        assertEquals("A and B", content.html());
        assertEquals(List.of(new Link("A", "https://example.com/a"), new Link("B", "https://example.com/b")),
                links(content));
    }

    public void testALinkWithoutTextIsLabelledWithItsUrl() {
        var content = NotificationLinks.extract("<a href=\"https://example.com/logo\"><img src=\"logo.png\"></a>");

        assertEquals("<img src=\"logo.png\">", content.html());
        assertEquals(List.of(new Link("https://example.com/logo", "https://example.com/logo")), links(content));
    }

    public void testALongLabelIsCutInItsMiddle() {
        String url = "https://example.com/" + "a".repeat(100) + "/end";

        var content = NotificationLinks.extract("<a href=\"" + url + "\">" + url + "</a>");

        assertEquals(url, content.html());
        String label = content.actions().get(0).getTemplateText();
        assertEquals(label, NotificationLinks.MAX_LABEL_LENGTH, label.length());
        assertTrue(label, label.startsWith("https://example.com/"));
        assertTrue(label, label.endsWith("/end"));
        assertEquals(url, content.actions().get(0).getUrl());
    }

    public void testWebPagesMailAddressesAndLocalFilesBecomeActions() {
        // What the listener which opened URLs opened: the browser, the mail application, the application of the system
        var content = NotificationLinks.extract("<a href=\"http://example.com\">page</a> "
                + "<a href=\"HTTPS://example.com/secure\">secure page</a> "
                + "<a href=\"mailto:support@example.com\">support</a> "
                + "<a href=\"file:///tmp/server.log\">log</a> "
                + "<a href=\"file:/tmp/trace.log\">trace</a>");

        assertEquals("page secure page support log trace", content.html());
        assertEquals(List.of(new Link("page", "http://example.com"),
                new Link("secure page", "HTTPS://example.com/secure"),
                new Link("support", "mailto:support@example.com"),
                new Link("log", "file:///tmp/server.log"),
                new Link("trace", "file:/tmp/trace.log")), links(content));
    }

    public void testTheOtherLinksStayTextWithoutAnAction() {
        // A command of VS Code, a link relative to nothing, a file of another host, an archive, a script, and links
        // without a URL: none of them did open
        var content = NotificationLinks.extract("<a href=\"command:java.show.server.task.status\">status</a>, "
                + "<a href=\"docs/setup.md\">setup</a>, "
                + "<a href=\"#top\">top</a>, "
                + "<a href=\"file://server/share/server.log\">shared log</a>, "
                + "<a href=\"jar:file:/server.jar!/README.md\">readme</a>, "
                + "<a href=\"javascript:alert(1)\">script</a>, "
                + "<a name=\"anchor\">anchor</a>, "
                + "<a href=\"\">empty</a>");

        assertEquals("status, setup, top, shared log, readme, script, anchor, empty", content.html());
        assertEmpty(content.actions());
    }

    public void testAUrlOfSeveralLinksGetsOneActionLabelledWithTheTextOfTheFirst() {
        var content = NotificationLinks.extract("<a href=\"https://example.com/docs\">the docs</a> say it, "
                + "<a href=\"https://example.com/docs\">see there</a>.");

        assertEquals("the docs say it, see there.", content.html());
        assertEquals(List.of(new Link("the docs", "https://example.com/docs")), links(content));
    }

    public void testTheLinksPastTheMostActionsKeepTheirUrlInTheText() {
        int count = NotificationLinks.MAX_ACTIONS + 2;
        String html = IntStream.range(0, count)
                .mapToObj(i -> "<a href=\"https://example.com/" + i + "\">link " + i + "</a>")
                .collect(Collectors.joining(", "))
                // A link whose text is its URL, and one to the URL of an action
                + ", <a href=\"https://example.com/last\">https://example.com/last</a>"
                + ", <a href=\"https://example.com/0\">again</a>";

        var content = NotificationLinks.extract(html);

        assertEquals(IntStream.range(0, NotificationLinks.MAX_ACTIONS).mapToObj(i -> new Link("link " + i,
                "https://example.com/" + i)).toList(), links(content));
        String expected = IntStream.range(0, count)
                .mapToObj(i -> i < NotificationLinks.MAX_ACTIONS ? "link " + i
                        : "link " + i + " (https://example.com/" + i + ")")
                .collect(Collectors.joining(", "))
                + ", https://example.com/last, again";
        assertEquals(expected, content.html());
    }

    public void testTheTextOfALinkIsKeptLiterally() {
        // A '$' or a '\' would be a group reference or an escape in a replacement
        var content = NotificationLinks.extract("<a href=\"https://example.com/price\">$1 \\ more</a>");

        assertEquals("$1 \\ more", content.html());
        assertEquals(List.of(new Link("$1 \\ more", "https://example.com/price")), links(content));
    }

    public void testAFileOfAnotherHostStaysTextWithoutAnAction() {
        // A file of another host is a UNC path on Windows, which opens over SMB and sends the hash of the user's
        // password to that host: LSPLinkResolver makes file:////host/x of the file://host/x of Markdown
        var content = NotificationLinks.extract("<a href=\"file://host/share/a.log\">a</a> "
                + "<a href=\"file:////host/share/b.log\">b</a> "
                + "<a href=\"file:/%2F%2Fhost/share/c.log\">c</a> "
                + "<a href=\"file:/%5C%5Chost/share/d.log\">d</a> "
                + "<a href=\"file:///C:/My Logs/e.log\">e</a> "
                + "<a href=\"file:///C:/logs/f.log\">f</a> "
                + "<a href=\"file:/tmp/g.log\">g</a>");

        assertEquals("a b c d e f g", content.html());
        // A URL which doesn't parse, as one with a space, opens nothing either
        assertEquals(List.of(new Link("f", "file:///C:/logs/f.log"), new Link("g", "file:/tmp/g.log")),
                links(content));
    }

    public void testAnHrefInTheValueOfAnotherAttributeIsNotTheUrlOfTheLink() {
        var content = NotificationLinks.extract("<a title=\" href=https://example.com/title\" "
                + "href=\"https://example.com/real\">real</a>");

        assertEquals("real", content.html());
        assertEquals(List.of(new Link("real", "https://example.com/real")), links(content));
    }

    public void testNestedOrUnclosedLinksLeaveNoTagOfALink() {
        // A link ends at the first closing tag after it, so that the inner one of nested links is text of the outer one
        var content = NotificationLinks.extract("<a href=\"https://example.com/x\">A "
                + "<a href=\"https://example.com/y\">B</a> C</a>, stray</A >, <a href=\"https://example.com/z\">unclosed");

        assertEquals("A B C, stray, unclosed", content.html());
        assertEquals(List.of(new Link("A B", "https://example.com/x")), links(content));
    }

    public void testALongOpeningTagDoesNotOverflowTheStack() throws Exception {
        // Each character of an attribute was a recursion of the engine of regular expressions, and a few thousand
        // overflowed the stack, which lost the message
        String attribute = " data-x=" + "y".repeat(1_000_000);

        var content = extractInAThreadOfLsp4j("<a" + attribute + " href=\"https://example.com/long\">long</a>");

        assertEquals("long", content.html());
        assertEquals(List.of(new Link("long", "https://example.com/long")), links(content));

        String unended = "See <a href=\"https://example.com/long\"" + attribute;
        content = extractInAThreadOfLsp4j(unended);

        assertEquals(unended, content.html());
        assertEmpty(content.actions());
    }

    public void testManyLinksWhichDontEndAreScannedOnce() throws Exception {
        // Each of them was scanned up to the end of the message for its closing tag: 20,000 took seconds
        int count = 100_000;
        String html = IntStream.range(0, count)
                .mapToObj(i -> "<a href=\"https://example.com/" + i + "\">" + i + " ")
                .collect(Collectors.joining());

        var content = extractInAThreadOfLsp4j(html);

        assertEquals(IntStream.range(0, count).mapToObj(i -> i + " ").collect(Collectors.joining()), content.html());
        assertEmpty(content.actions());
    }

    /**
     * Returns the content which {@link NotificationLinks#extract} gives for the given message in a thread with a stack
     * of 1 MB, the default size of the stack of a thread of the JVM, as the one of LSP4J which shows a
     * window/showMessage, and fails unless it gives it in time.
     */
    private static @NotNull NotificationLinks.Content extractInAThreadOfLsp4j(@NotNull String html) throws Exception {
        var result = new CompletableFuture<NotificationLinks.Content>();
        var thread = new Thread(null, () -> {
            try {
                result.complete(NotificationLinks.extract(html));
            } catch (Throwable e) {
                result.completeExceptionally(e);
            }
        }, "NotificationLinksTest", 1024 * 1024);
        // A daemon, which can't keep the JVM of the tests from ending if it doesn't end in time
        thread.setDaemon(true);
        thread.start();
        return result.get(TIMEOUT, TimeUnit.SECONDS);
    }

    /**
     * Returns the label and the URL of each action of the given content, in order.
     */
    private static @NotNull List<Link> links(@NotNull NotificationLinks.Content content) {
        return content.actions().stream()
                .map(action -> new Link(action.getTemplateText(), action.getUrl()))
                .toList();
    }

    private record Link(String label, String url) {
    }
}
