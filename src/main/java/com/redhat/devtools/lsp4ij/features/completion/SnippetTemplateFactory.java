/*******************************************************************************
 * Copyright (c) 2023 Red Hat Inc. and others.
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

package com.redhat.devtools.lsp4ij.features.completion;

import com.intellij.codeInsight.template.Expression;
import com.intellij.codeInsight.template.Result;
import com.intellij.codeInsight.template.Template;
import com.intellij.codeInsight.template.TemplateManager;
import com.intellij.codeInsight.template.impl.Variable;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiFile;
import com.intellij.util.containers.ContainerUtil;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.features.completion.snippet.LspSnippetIndentOptions;
import com.redhat.devtools.lsp4ij.features.completion.snippet.LspSnippetParser;
import org.eclipse.lsp4j.Range;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.List;
import java.util.function.Function;

import static com.redhat.devtools.lsp4ij.features.completion.snippet.LspSnippetVariableConstants.*;

/**
 * Intellij {@link Template} factory to create the proper template structure (text segment, variables, etc) according the LSP snippet content.
 *
 * @author Angelo ZERR
 * @see <a href="https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#snippet_syntax>https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#snippet_syntax</a>
 */
public class SnippetTemplateFactory {

    private static final Logger LOGGER = LoggerFactory.getLogger(SnippetTemplateFactory.class);

    /**
     * Returns an Intellij Template instanced loaded from the given LSP snippet content.
     *
     * @param snippetContent                      the LSP snippet content
     * @param project                             the project.
     * @param variableResolver                    the LSP variable resolvers (ex to resolve ${TM_SELECTED_TEXT}).
     * @param useTemplateForInvocationOnlySnippet whether or not a template should be used for an invocation-only snippet
     * @return an Intellij Template instanced loaded from the given LSP snippet content.
     */
    public static @NotNull Template createTemplate(@NotNull String snippetContent,
                                                   @NotNull Project project,
                                                   @NotNull Function<String, String> variableResolver,
                                                   LspSnippetIndentOptions indentOptions,
                                                   boolean useTemplateForInvocationOnlySnippet) {
        Template template = TemplateManager.getInstance(project).createTemplate("", "");
        template.setInline(true);
        LspSnippetParser parser = new LspSnippetParser(new SnippetTemplateLoader(
                template,
                variableResolver,
                indentOptions,
                useTemplateForInvocationOnlySnippet
        ));
        parser.parse(snippetContent);
        return template;
    }

    /**
     * Returns true if the caret must only move to the first tab stop of the given template, whose only variable has no
     * value, rather than start the template.
     *
     * @param template the template.
     * @return true if the caret must only move to the first tab stop of the given template and false otherwise.
     */
    @ApiStatus.Internal
    @Contract("null -> false")
    public static boolean shouldMoveToFirstTabStop(@Nullable Template template) {
        // Move to the first tab stop if there are no template variables or the only template variable has no value
        List<Variable> templateVariables = template != null ? template.getVariables() : Collections.emptyList();
        Variable templateVariable = (templateVariables != null) && (templateVariables.size() == 1)
                ? ContainerUtil.getFirstItem(templateVariables) : null;
        Expression templateVariableExpression = templateVariable != null ? templateVariable.getExpression() : null;
        Result templateVariableResult = templateVariableExpression != null
                ? templateVariableExpression.calculateResult(null) : null;
        String templateVariableValue = templateVariableResult != null ? templateVariableResult.toString() : null;
        return (templateVariableResult != null) && StringUtil.isEmpty(templateVariableValue)
                // A snippet variable without a value, as $TM_CURRENT_WORD, is no tab stop
                && templateVariable.isAlwaysStopAt();
    }

    /**
     * Returns true if the given template must be executed and false otherwise.
     *
     * @param template the template.
     * @return true if the given template must be executed and false otherwise.
     */
    @ApiStatus.Internal
    @Contract("null -> false")
    public static boolean shouldStartTemplate(@Nullable Template template) {
        return template != null // The item is a snippet
                && (template.getSegmentsCount() > 0 // There are some tabstops, e.g. $0, $1
                || !template.getVariables().isEmpty()); // There are some placeholders, e.g ${1:name}
    }

    /**
     * Return the response of the resolved LSP variable and null otherwise.
     *
     * @param variableName the variable name to resolve.
     * @param range        the range which the item with the snippet replaces.
     * @param document     the document.
     * @param file         the Psi file.
     * @return the response of the resolved LSP variable and null otherwise.
     */
    @ApiStatus.Internal
    public static @Nullable String getVariableValue(@NotNull String variableName,
                                                    Range range,
                                                    @NotNull Document document,
                                                    @NotNull PsiFile file) {
        if (!variableName.isEmpty() && variableName.charAt(0) == '$') {
            // Remove $
            variableName = variableName.substring(1);
        }
        switch (variableName) {
            case TM_FILENAME_BASE:
                String fileName = LSPIJUtils.getFile(document, file.getProject()).getNameWithoutExtension();
                return fileName != null ? fileName : ""; //$NON-NLS-1$
            case TM_FILENAME:
                return LSPIJUtils.getFile(document, file.getProject()).getName();
            case TM_FILEPATH:
                return LSPIJUtils.getFile(document, file.getProject()).getPath();
            case TM_DIRECTORY:
                return LSPIJUtils.getFile(document, file.getProject()).getParent().getPath();
            case TM_LINE_INDEX:
                int lineIndex = range.getStart().getLine();
                return Integer.toString(lineIndex);
            case TM_LINE_NUMBER:
                int lineNumber = range.getStart().getLine();
                return Integer.toString(lineNumber + 1);
            case TM_CURRENT_LINE:
                int currentLineIndex = range.getStart().getLine();
                try {
                    int lineOffsetStart = document.getLineStartOffset(currentLineIndex);
                    int lineOffsetEnd = document.getLineEndOffset(currentLineIndex);
                    String line = document.getText(new TextRange(lineOffsetStart, lineOffsetEnd));
                    return line;
                } catch (RuntimeException e) {
                    LOGGER.warn(e.getMessage(), e);
                    return ""; //$NON-NLS-1$
                }
            case TM_SELECTED_TEXT:
                try {
                    int startOffset = LSPIJUtils.toOffset(range.getStart(), document);
                    int endOffset = LSPIJUtils.toOffset(range.getEnd(), document);
                    String selectedText = document.getText(new TextRange(startOffset, endOffset));
                    return selectedText;
                } catch (RuntimeException e) {
                    LOGGER.warn(e.getMessage(), e);
                    return ""; //$NON-NLS-1$
                }
            case TM_CURRENT_WORD:
                return ""; //$NON-NLS-1$
            default:
                return null;
        }
    }
}
