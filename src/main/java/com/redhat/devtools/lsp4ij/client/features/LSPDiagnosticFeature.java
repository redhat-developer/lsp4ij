/*******************************************************************************
 * Copyright (c) 2024 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.client.features;

import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.codeInspection.LocalInspectionTool;
import com.intellij.codeInspection.ProblemHighlightType;
import com.intellij.lang.annotation.AnnotationBuilder;
import com.intellij.lang.annotation.AnnotationHolder;
import com.intellij.lang.annotation.HighlightSeverity;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.features.diagnostics.SeverityMapping;
import com.redhat.devtools.lsp4ij.features.documentation.MarkdownConverter;
import com.redhat.devtools.lsp4ij.hint.LSPNavigationLinkHandler;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.server.capabilities.DiagnosticCapabilityRegistry;
import org.eclipse.lsp4j.*;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

import static com.redhat.devtools.lsp4ij.inspections.LSPLocalInspectionTool.ID;

/**
 * LSP diagnostic feature.
 * <p>
 * The following code snippet demonstrates how to use this class to allow a language server to ignore some LSP diagnostic:
 * <pre>{@code
 * public class MyLSPDiagnosticFeature extends LSPDiagnosticFeature {
 *      @Override
 *     public @Nullable HighlightSeverity getHighlightSeverity(@NotNull Diagnostic diagnostic) {
 *         if (diagnostic.getCode() != null &&
 *                 diagnostic.getCode().isLeft() &&
 *                 "ignore".equals(diagnostic.getCode().getLeft())) {
 *             // return a null HighlightSeverity when LSP diagnostic code is equals
 *             // to 'ignore' to avoid creating an IntelliJ annotation
 *             return null;
 *         }
 *         return super.getHighlightSeverity(diagnostic);
 *     }
 * }
 * }</pre>
 * See the documentation of {@link #getHighlightSeverity(Diagnostic)} for more details.
 * <p>
 * Additional information is available on <a href="https://github.com/redhat-developer/lsp4ij/blob/main/docs/LSPApi.md#lsp-diagnostic-feature">GitHub</a>
 */
@ApiStatus.Experimental
public class LSPDiagnosticFeature extends AbstractLSPDocumentFeature {

    private DiagnosticCapabilityRegistry diagnosticCapabilityRegistry;
    
    @Override
    public boolean isSupported(@NotNull PsiFile file) {
        return true;
    }

    /**
     * Create an IntelliJ annotation in the given holder by using given LSP diagnostic and fixes.
     *
     * @param diagnostic the LSP diagnostic.
     * @param document   the document.
     * @param fixes      the fixes coming from LSP CodeAction.
     * @param holder     the annotation holder where annotation must be registered.
     */
    public void createAnnotation(@NotNull Diagnostic diagnostic,
                                 @NotNull Document document,
                                 @NotNull List<IntentionAction> fixes,
                                 @NotNull AnnotationHolder holder) {

        // Get the text range from the given LSP diagnostic range.
        // Since IJ cannot highlight an error when the start/end range offset are the same
        // the method LSPIJUtils.toTextRange is called with adjust, in other words when start/end range offset are the same:
        // - when the offset is at the end of the line, the method returns a text range with the same  offset,
        // and annotation must be created with Annotation#setAfterEndOfLine(true).
        // - when the offset is inside the line, the end offset is incremented.
        TextRange range = LSPIJUtils.toTextRange(diagnostic.getRange(), document, null, true);
        if (range == null) {
            // Language server reports invalid diagnostic, ignore it.
            return;
        }

        HighlightSeverity severity = getHighlightSeverity(diagnostic);
        if (severity == null) {
            // Ignore the diagnostic
            return;
        }

        // Collect information required to create Intellij Annotations
        String message = getMessage(diagnostic);

        // Create IntelliJ Annotation from the given LSP diagnostic
        AnnotationBuilder builder = holder
                .newAnnotation(severity, message)
                .tooltip(getTooltip(diagnostic))
                .range(range);
        if (range.getStartOffset() == range.getEndOffset()) {
            // Show the annotation at the end of line.
            builder.afterEndOfLine();
        }

        // Update highlight type from the diagnostic tags
        ProblemHighlightType highlightType = getProblemHighlightType(diagnostic.getTags());
        if (highlightType != null) {
            builder.highlightType(highlightType);
        }

        // Register lazy quick fixes
        for (IntentionAction fix : fixes) {
            builder.withFix(fix);
        }
        builder.create();
    }

    /**
     * Returns the IntelliJ {@link HighlightSeverity} from the given diagnostic and null otherwise.
     *
     * <p>
     * If null is returned, the diagnostic will be ignored.
     * </p>
     *
     * @param diagnostic the LSP diagnostic.
     * @return the IntelliJ {@link HighlightSeverity} from the given diagnostic and null otherwise.
     */
    @Nullable
    public HighlightSeverity getHighlightSeverity(@NotNull Diagnostic diagnostic) {
        return SeverityMapping.toHighlightSeverity(diagnostic.getSeverity());
    }

    /**
     * Returns the IntelliJ {@link ProblemHighlightType} from the given diagnostic and null otherwise.
     *
     * <p>
     * If null is returned, the diagnostic will be ignored.
     * </p>
     *
     * @param diagnostic the LSP diagnostic.
     * @return the IntelliJ {@link ProblemHighlightType} from the given diagnostic and null otherwise.
     */
    public ProblemHighlightType getProblemHighlightType(@NotNull Diagnostic diagnostic) {
        return SeverityMapping.toProblemHighlightType(diagnostic.getSeverity());
    }

    /**
     * Returns the {@link ProblemHighlightType} from the given tags and null otherwise.
     *
     * @param tags the diagnostic tags.
     * @return the {@link ProblemHighlightType} from the given tags and null otherwise.
     */
    @Nullable
    public ProblemHighlightType getProblemHighlightType(@Nullable List<DiagnosticTag> tags) {
        if (tags == null || tags.isEmpty()) {
            return null;
        }
        if (tags.contains(DiagnosticTag.Unnecessary)) {
            return ProblemHighlightType.LIKE_UNUSED_SYMBOL;
        }
        if (tags.contains(DiagnosticTag.Deprecated)) {
            return ProblemHighlightType.LIKE_DEPRECATED;
        }
        return null;
    }

    /**
     * Returns the message of the given diagnostic as plain text. A Markdown message is converted to plain text.
     *
     * @param diagnostic the LSP diagnostic.
     * @return the message of the given diagnostic as plain text.
     */
    @NotNull
    public String getMessage(@NotNull Diagnostic diagnostic) {
        var message = diagnostic.getMessage();
        if (message == null) {
            return "";
        }
        if (message.isLeft()) {
            return message.getLeft();
        }
        // MarkupContent
        MarkupContent content = message.getRight();
        if (!MarkupKind.MARKDOWN.equals(content.getKind())) {
            return content.getValue();
        }
        String html = MarkdownConverter.getInstance(getProject()).toHtml(content.getValue());
        String text = StringUtil.removeHtmlTags(html);
        return StringUtil.unescapeXmlEntities(text).strip();
    }

    /**
     * Returns the annotation tooltip from the given LSP diagnostic. A Markdown message is converted to HTML
     * directly, without calling {@link #getMessage(Diagnostic)}.
     *
     * @param diagnostic the LSP diagnostic.
     * @return the annotation tooltip from the given LSP diagnostic.
     */
    @NotNull
    public String getTooltip(@NotNull Diagnostic diagnostic) {
        // message
        StringBuilder tooltip = new StringBuilder("<html>");
        var diagnosticMessage = diagnostic.getMessage();
        if (diagnosticMessage != null && diagnosticMessage.isRight()
                && MarkupKind.MARKDOWN.equals(diagnosticMessage.getRight().getKind())) {
            // Markdown message: the tooltip can show its HTML
            String html = MarkdownConverter.getInstance(getProject()).toHtml(diagnosticMessage.getRight().getValue());
            tooltip.append(unwrapSingleParagraph(html));
        } else {
            tooltip.append(StringUtil.escapeXmlEntities(getMessage(diagnostic)));
        }
        // source
        tooltip.append("<span style=\"font: italic;\"> ");
        String source = diagnostic.getSource();
        if (StringUtils.isNotBlank(source)) {
            tooltip.append(source);
        }
        // error code
        Either<String, Integer> code = diagnostic.getCode();
        if (code != null) {
            String errorCode = code.isLeft() ? code.getLeft() : code.isRight() ? String.valueOf(code.getRight()) : null;
            if (StringUtils.isNotBlank(errorCode)) {
                tooltip.append("&nbsp(");
                String href = diagnostic.getCodeDescription() != null ? diagnostic.getCodeDescription().getHref() : null;
                addLink(errorCode, href, tooltip);
                tooltip.append(")");
            }
        }
        // Diagnostic related information
        List<DiagnosticRelatedInformation> information = diagnostic.getRelatedInformation();
        if (information != null) {
            tooltip.append("<ul>");
            for (var item : information) {
                String message = item.getMessage();
                tooltip.append("<li>");
                Location location = item.getLocation();
                if (location != null) {
                    String fileName = getFileName(location);
                    String fileUrl = LSPNavigationLinkHandler.toNavigationUrl(location);
                    addLink(fileName, fileUrl, tooltip);
                    tooltip.append(":&nbsp;");
                }
                tooltip.append(message);
                tooltip.append("</li>");
            }
            tooltip.append("</ul>");
        }
        tooltip.append("</span></html>");
        return tooltip.toString();
    }

    /**
     * Returns the given HTML without its paragraph tags if it is a single paragraph, so that the source of the
     * diagnostic stays on the line of a one paragraph message, as it does for a plain text message.
     */
    @NotNull
    private static String unwrapSingleParagraph(@NotNull String html) {
        String trimmed = html.strip();
        if (trimmed.startsWith("<p>") && trimmed.indexOf("</p>") == trimmed.length() - "</p>".length()) {
            return trimmed.substring("<p>".length(), trimmed.length() - "</p>".length());
        }
        return trimmed;
    }

    @NotNull
    private static String getFileName(@NotNull Location location) {
        String fileUri = location.getUri();
        int index = fileUri.lastIndexOf('/');
        String fileName = fileUri.substring(index + 1);
        StringBuilder result = new StringBuilder(fileName);
        Range range = location.getRange();
        if (range != null) {
            result.append("(");
            result.append(range.getStart().getLine());
            result.append(":");
            result.append(range.getStart().getCharacter());
            result.append(", ");
            result.append(range.getEnd().getLine());
            result.append(":");
            result.append(range.getEnd().getCharacter());
            result.append(")");
        }
        return fileName;
    }

    private static void addLink(String text, String href, StringBuilder tooltip) {
        boolean hasHref = StringUtils.isNotBlank(href);
        if (hasHref) {
            tooltip.append("<a href=\"");
            tooltip.append(href);
            tooltip.append("\">");
        }
        tooltip.append(text);
        if (hasHref) {
            tooltip.append("</a>");
        }
    }

    /**
     * Returns true if the local inspection tool is application for the given file and false otherwise.
     *
     * @param file       the file which must be inspected.
     * @param inspection the local inspection tool.
     * @return true if the local inspection tool is application for the given file and false otherwise.
     */
    public boolean isInspectionApplicableFor(@NotNull PsiFile file,
                                             @NotNull LocalInspectionTool inspection) {
        return ID.equals(inspection.getID());
    }

    /**
     * Returns true if the local inspection tool is application for the given diagnostic and false otherwise.
     *
     * @param diagnostic the diagnostic which could be cover by the local inspection tool.
     * @param inspection the local inspection tool.
     * @return true if the local inspection tool is application for the given diagnostic and false otherwise.
     */
    public boolean isInspectionApplicableFor(@NotNull Diagnostic diagnostic,
                                             @NotNull LocalInspectionTool inspection) {
        return true;
    }

    /**
     * Returns true if the file associated with a language server can support pull diagnostic and false otherwise.
     *
     * @param file the file.
     * @return true if the file associated with a language server can support pull diagnostic and false otherwise.
     */
    public boolean isDiagnosticSupported(@NotNull PsiFile file) {
        return getDiagnosticCapabilityRegistry().isDiagnosticSupported(file);
    }

    /**
     * Returns true if the file associated with a language server can support pull diagnostic and false otherwise.
     *
     * @param file the file.
     * @return true if the file associated with a language server can support pull diagnostic and false otherwise.
     */
    public boolean isDiagnosticSupported(@NotNull VirtualFile file) {
        return getDiagnosticCapabilityRegistry().isDiagnosticSupported(file);
    }

    /**
     * Returns the diagnostic identifier and null otherwise.
     *
     * @return the diagnostic identifier and null otherwise.
     */
    public @Nullable String getDiagnosticIdentifier() {
        return getDiagnosticCapabilityRegistry().getDiagnosticIdentifier();
    }

    /**
     * Returns true if the errors of the given file are reported in the Project View, which marks the file as a problem
     * file, and in the Problems window's Project Errors, which lists them, and false otherwise. It is asked at each
     * update of the file's diagnostics.
     * @param file the file or null otherwise
     * @return true if the errors of the given file are reported in the Project View and in Project Errors, and false
     * otherwise.
     */
    public boolean canReportProblem(@NotNull VirtualFile file) {
        return true;
    }

    /**
     * Observes the merged diagnostic cache after a report is processed.
     * Runs synchronously under the document cache lock; implementations must
     * return promptly, leave diagnostics unchanged, and schedule UI work
     * separately.
     * Client lifecycle callbacks must clear retained results when the server
     * stops or is disposed.
     *
     * @param file        the open or closed file whose cache was processed
     * @param diagnostics the read-only diagnostic snapshot; an empty list
     *                    clears problems, and repeated or rejected reports may
     *                    repeat the same snapshot
     */
    public void diagnosticsUpdated(@NotNull VirtualFile file,
                                   @NotNull List<Diagnostic> diagnostics) {
    }

    @ApiStatus.Internal
    public DiagnosticCapabilityRegistry getDiagnosticCapabilityRegistry() {
        if (diagnosticCapabilityRegistry == null) {
            initDiagnosticCapabilityRegistry();
        }
        return diagnosticCapabilityRegistry;
    }

    private synchronized void initDiagnosticCapabilityRegistry() {
        if (diagnosticCapabilityRegistry != null) {
            return;
        }
        var clientFeatures = getClientFeatures();
        diagnosticCapabilityRegistry = new DiagnosticCapabilityRegistry(clientFeatures);
        diagnosticCapabilityRegistry.setServerCapabilities(clientFeatures.getServerWrapper().getServerCapabilitiesSync());
    }

    @Override
    public void setServerCapabilities(@Nullable ServerCapabilities serverCapabilities) {
        if (diagnosticCapabilityRegistry != null) {
            diagnosticCapabilityRegistry.setServerCapabilities(serverCapabilities);
        }
    }

}
