/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc. and others.
 * This program is made available under the terms of the Eclipse Public License
 * v2.0 which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij;

import com.intellij.BundleBase;
import com.intellij.openapi.util.text.HtmlChunk;
import com.intellij.testFramework.LoggedErrorProcessor;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import org.junit.Test;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Date;
import java.util.EnumSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class UiTextBundleTest {

    private final UiTextBundle bundle = new UiTextBundle(UiTextBundleTest.class, "messages.UiTextBundleTestBundle");

    @Test
    public void preservesOrdinaryMessagesAndLazyMessages() {
        String text = "Cannot execute `my`command<&>`. Check `PATH`.";
        assertEquals(text, bundle.message("command", "my`command<&>"));
        assertEquals(text, bundle.messagePointer("command", "my`command<&>").get());
    }

    @Test
    public void htmlAndPlainPointersDeferRenderingAndDoNotMemoize() {
        AtomicInteger evaluations = new AtomicInteger();
        Object parameter = new Object() {
            @Override
            public String toString() {
                return "<value`" + evaluations.incrementAndGet() + ">";
            }
        };
        var html = bundle.messageHtmlPointer("objects", parameter, "suffix");
        var plain = bundle.messagePlainPointer("objects", parameter, "suffix");
        var body = bundle.messageHtmlBodyPointer("objects", parameter, "suffix");
        assertEquals(0, evaluations.get());

        assertEquals("<html><b><code>&lt;value`1&gt;</code></b>: suffix</html>", html.get());
        assertEquals("<html><b><code>&lt;value`2&gt;</code></b>: suffix</html>", html.get());
        assertEquals("<value`3>: suffix", plain.get());
        assertEquals("<value`4>: suffix", plain.get());
        assertEquals("<b><code>&lt;value`5&gt;</code></b>: suffix", body.get());
        assertEquals("<b><code>&lt;value`6&gt;</code></b>: suffix", body.get());
        assertEquals(6, evaluations.get());
    }

    @Test
    public void htmlBodyIsAnEscapedFragmentWithoutAnHtmlWrapper() {
        assertEquals("Cannot execute <b><code>my`command&lt;&amp;&gt;</code></b>. Check <b><code>PATH</code></b>.",
                bundle.messageHtmlBody("command", "my`command<&>"));
    }

    @Test
    public void explicitHtmlChunksKeepLinksAndTextParametersAreEscaped() {
        HtmlChunk link = HtmlChunk.link("https://example.com/docs", "<label`>");
        String fragment = bundle.messageHtmlBody("objects", link, "<a>plain</a>");
        assertTrue(fragment, fragment.contains("<b><code><a href=\"https://example.com/docs\">"));
        assertTrue(fragment, fragment.contains("&lt;label`&gt;</a></code></b>"));
        assertTrue(fragment, fragment.endsWith(": &lt;a&gt;plain&lt;/a&gt;"));
        assertFalse(fragment, fragment.contains("&amp;lt;"));
    }

    @Test
    public void onlyPatternBackticksAreMarkup() {
        Object[] params = {"my`command<&>"};
        assertEquals("<html>Cannot execute <b><code>my`command&lt;&amp;&gt;</code></b>. "
                        + "Check <b><code>PATH</code></b>.</html>", bundle.messageHtml("command", params));
        assertEquals("Cannot execute my`command<&>. Check PATH.", bundle.messagePlain("command", params));
        assertEquals("my`command<&>", params[0]);
    }

    @Test
    public void escapesPatternTextWithoutBreakingEntitiesOrApostrophes() {
        assertEquals("<html>It's &lt;safe&gt; &amp; <b><code>&lt;code&gt;</code></b>: &lt;arg&gt;</html>",
                bundle.messageHtml("escaping", "<arg>"));
        assertEquals("It's <safe> & <code>: <arg>", bundle.messagePlain("escaping", "<arg>"));
    }

    @Test
    public void preservesMnemonicAndEscapedAmpersandTogether() {
        String expected = BundleBase.replaceMnemonicAmpersand("&Open \\& ");
        assertEquals("<html>" + expected.replace("&", "&amp;") + "<b><code>&lt;file&gt;</code></b></html>",
                bundle.messageHtml("mnemonic", "<file>"));
    }

    @Test
    public void retainsNumericDateAndOrdinalFormats() {
        assertEquals("<html><b><code>12.50</code></b> / 1970 / 2nd</html>",
                bundle.messageHtml("typed", 12.5, new Date(86400000), 2));
        assertEquals("12.50 / 1970 / 2nd", bundle.messagePlain("typed", 12.5, new Date(86400000), 2));
    }

    @Test
    public void rendersChoiceTextAndNestedParameters() {
        assertEquals("<html>no <b><code>&lt;files&gt;</code></b></html>", bundle.messageHtml("choice", 0, "x"));
        assertEquals("<html><b><code>2</code></b> files: &lt;name&gt;</html>",
                bundle.messageHtml("choice", 2, "<name>"));
        assertEquals("2 files: my`file", bundle.messagePlain("choice", 2, "my`file"));
    }

    @Test
    public void preservesQuotedPlaceholdersUnmatchedBackticksAndParameterOrder() {
        assertEquals("<html>Literal {0}, <b><code>second</code></b>, first and unmatched `</html>",
                bundle.messageHtml("quoted", "first", "second"));
        assertEquals("Literal {0}, second, first and unmatched `", bundle.messagePlain("quoted", "first", "second"));
    }

    @Test
    public void leavesApostrophesUnformattedWithoutParameters() {
        assertEquals("<html>Don't change <b><code>${key}</code></b>.</html>", bundle.messageHtml("noParams"));
        assertEquals("Don't change ${key}.", bundle.messagePlain("noParams"));
    }

    @Test
    public void escapesObjectParametersAndAcceptsNullValues() {
        Object text = new Object() {
            @Override
            public String toString() {
                return "<object`>";
            }
        };
        assertEquals("<html><b><code>&lt;object`&gt;</code></b>: null</html>",
                bundle.messageHtml("objects", text, null));
    }

    @Test
    public void retainsPlatformMissingKeyAndInvalidFormatHandling() {
        // Platform fixture tests enable missing-key assertions for the whole JVM.
        // Suppress only the deliberate missing key, regardless of test ordering.
        LoggedErrorProcessor.executeWith(new LoggedErrorProcessor() {
            @Override
            public @NotNull Set<Action> processError(@NotNull String category, @NotNull String message,
                                                     String @NotNull [] details, @Nullable Throwable t) {
                return message.contains("'missing.key' is not found") ? EnumSet.noneOf(Action.class)
                        : super.processError(category, message, details, t);
            }
        }, () -> {
            assertEquals("!missing.key!", bundle.messageHtml("missing.key"));
            assertEquals("!missing.key!", bundle.messagePlain("missing.key"));
        });
        assertTrue(bundle.messageHtml("invalid", "value").startsWith("!invalid format:"));
    }

    @Test
    public void migratedTooltipRetainsLineBreaksAndCode() {
        String tooltip = LanguageServerBundle.messageHtml("language.server.fileOperations.timeout.tooltip");
        assertTrue(tooltip, tooltip.contains("<br>"));
        assertTrue(tooltip, tooltip.contains("<b><code>workspace/will*</code></b>"));
        assertFalse(tooltip, tooltip.contains("&lt;html&gt;"));
    }

    @Test
    public void usesTheRealBundleFacades() {
        String key = "dap.settings.editor.configuration.attach.port.tooltip";
        assertTrue(DAPBundle.message(key).contains("`$port`"));
        assertTrue(DAPBundle.messageHtml(key).contains("<b><code>$port</code></b>"));
        assertFalse(DAPBundle.messagePlain(key).contains("`"));
        assertEquals(DAPBundle.messageHtml(key), DAPBundle.messageHtmlPointer(key).get());
        assertEquals(DAPBundle.messagePlain(key), DAPBundle.messagePlainPointer(key).get());
        assertEquals(DAPBundle.messageHtmlBody(key), DAPBundle.messageHtmlBodyPointer(key).get());
        String label = LanguageServerBundle.messagePlain("language.server.github.token.comment");
        assertEquals(LanguageServerBundle.messageHtml("language.server.github.token.comment"),
                LanguageServerBundle.messageHtmlPointer("language.server.github.token.comment").get());
        assertEquals(label, LanguageServerBundle.messagePlainPointer("language.server.github.token.comment").get());
        assertEquals(LanguageServerBundle.messageHtmlBody("language.server.github.token.comment"),
                LanguageServerBundle.messageHtmlBodyPointer("language.server.github.token.comment").get());
    }
}
