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
package com.redhat.devtools.lsp4ij.features.signatureHelp;

import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiFile;
import com.intellij.ui.scale.JBUIScale;
import com.intellij.xml.util.XmlStringUtil;
import com.redhat.devtools.lsp4ij.features.documentation.MarkdownConverter;
import com.vladsch.flexmark.ast.Paragraph;
import com.vladsch.flexmark.parser.Parser;
import org.eclipse.lsp4j.MarkupContent;
import org.eclipse.lsp4j.MarkupKind;
import org.eclipse.lsp4j.ParameterInformation;
import org.eclipse.lsp4j.SignatureInformation;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JLabel;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The documentation that parameter info shows under the current signature: the first paragraph of the current
 * parameter's documentation, then the first paragraph of the signature's. Parameter info is a small popup shown while
 * typing, so it shows no more than that.
 */
final class LSPSignatureHelpDocumentation {

    /**
     * The width, in unscaled pixels, at which the documentation wraps instead of widening the popup.
     */
    static final int MAX_WIDTH = 500;

    private static final Pattern BLANK_LINE = Pattern.compile("\\R\\s*\\R");

    private static final Parser MARKDOWN_PARSER = Parser.builder().build();

    private LSPSignatureHelpDocumentation() {
    }

    /**
     * Returns the documentation to show under the given signature, as HTML, or null when neither the current parameter
     * nor the signature has any.
     *
     * @param signature        the signature shown.
     * @param currentParameter the index of the current parameter of the signature.
     * @param file             the file of the parameter info, which Markdown links and code are resolved for.
     * @return the documentation to show under the given signature, as HTML, or null.
     */
    static @Nullable String toHtml(@NotNull SignatureInformation signature,
                                   int currentParameter,
                                   @NotNull PsiFile file) {
        List<ParameterInformation> parameters = signature.getParameters();
        ParameterInformation parameter = parameters != null && currentParameter >= 0 && currentParameter < parameters.size()
                ? parameters.get(currentParameter) : null;
        String html = Stream.of(parameter != null ? parameter.getDocumentation() : null, signature.getDocumentation())
                .map(documentation -> getFirstParagraph(documentation, file))
                .filter(Objects::nonNull)
                .map(paragraph -> "<div style=\"margin-top: 4pt\">" + paragraph + "</div>")
                .collect(Collectors.joining());
        return html.isEmpty() ? null : wrap(html);
    }

    private static @Nullable String getFirstParagraph(@Nullable Either<String, MarkupContent> documentation,
                                                      @NotNull PsiFile file) {
        if (documentation == null) {
            return null;
        }
        if (documentation.isLeft()) {
            return getFirstPlainTextParagraph(documentation.getLeft());
        }
        MarkupContent content = documentation.getRight();
        if (content == null || content.getValue() == null) {
            return null;
        }
        return MarkupKind.MARKDOWN.equals(content.getKind())
                ? getFirstMarkdownParagraph(content.getValue(), file)
                : getFirstPlainTextParagraph(content.getValue());
    }

    private static @Nullable String getFirstPlainTextParagraph(@Nullable String text) {
        if (text == null) {
            return null;
        }
        return BLANK_LINE.splitAsStream(text)
                .map(String::strip)
                .filter(paragraph -> !paragraph.isEmpty())
                .findFirst()
                .map(StringUtil::escapeXmlEntities)
                .orElse(null);
    }

    /**
     * Returns the first paragraph of the given Markdown as HTML. Code blocks, headings and lists before it are skipped:
     * a code block often repeats the signature, which the popup already shows.
     */
    private static @Nullable String getFirstMarkdownParagraph(@NotNull String markdown, @NotNull PsiFile file) {
        var paragraph = MARKDOWN_PARSER.parse(markdown).getFirstChildAny(Paragraph.class);
        if (paragraph == null) {
            return null;
        }
        String html = MarkdownConverter.getInstance(file.getProject())
                .toHtml(paragraph.getChars().toString(), file)
                .strip();
        return html.startsWith("<p>") && html.endsWith("</p>") ? html.substring(3, html.length() - 4) : html;
    }

    /**
     * Wraps the documentation at {@link #MAX_WIDTH} when it is wider. Below it, the documentation keeps its own width,
     * so that a short documentation doesn't widen the popup.
     */
    private static @NotNull String wrap(@NotNull String html) {
        int maxWidth = JBUIScale.scale(MAX_WIDTH);
        if (new JLabel(XmlStringUtil.wrapInHtml(html)).getPreferredSize().width <= maxWidth) {
            return html;
        }
        // Swing's HTML takes pt as pixels, while it scales px by 1.3
        return "<div style=\"width: " + maxWidth + "pt\">" + html + "</div>";
    }
}
