/*******************************************************************************
 * Copyright (c) 2020 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/

package com.redhat.devtools.lsp4ij.client.features;

import com.intellij.codeInsight.AutoPopupController;
import com.intellij.codeInsight.completion.CodeCompletionHandlerBase;
import com.intellij.codeInsight.completion.CompletionInitializationContext;
import com.intellij.codeInsight.completion.InsertionContext;
import com.intellij.codeInsight.completion.LookupElementListPresenter;
import com.intellij.codeInsight.lookup.*;
import com.intellij.codeInsight.template.Expression;
import com.intellij.codeInsight.template.Result;
import com.intellij.codeInsight.template.Template;
import com.intellij.codeInsight.template.TemplateManager;
import com.intellij.codeInsight.template.impl.Variable;
import com.intellij.model.Pointer;
import com.intellij.model.Symbol;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorModificationUtil;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.platform.backend.documentation.DocumentationResult;
import com.intellij.platform.backend.documentation.DocumentationTarget;
import com.intellij.platform.backend.presentation.TargetPresentation;
import com.intellij.psi.PsiFile;
import com.intellij.util.containers.ContainerUtil;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LSPRequestConstants;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.commands.CommandExecutor;
import com.redhat.devtools.lsp4ij.commands.LSPCommandContext;
import com.redhat.devtools.lsp4ij.features.completion.CompletionProposalTools;
import com.redhat.devtools.lsp4ij.features.completion.SnippetTemplateFactory;
import com.redhat.devtools.lsp4ij.features.completion.snippet.LspSnippetIndentOptions;
import com.redhat.devtools.lsp4ij.internal.CancellationSupport;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import org.eclipse.lsp4j.*;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static com.redhat.devtools.lsp4ij.features.completion.snippet.LspSnippetVariableConstants.*;
import static com.redhat.devtools.lsp4ij.features.documentation.LSPDocumentationHelper.convertToHtml;
import static com.redhat.devtools.lsp4ij.features.documentation.LSPDocumentationHelper.getValidMarkupContents;

import static com.redhat.devtools.lsp4ij.internal.CompletableFutures.isDoneNormally;
import static com.redhat.devtools.lsp4ij.internal.CompletableFutures.awaitWithCheckCanceled;
import static com.redhat.devtools.lsp4ij.internal.CompletionUtils.computePrefixStartFromInsertText;

/**
 * LSP completion lookup element.
 */
@ApiStatus.Internal
public class LSPCompletionProposal extends LookupElement implements Pointer<LSPCompletionProposal>, Symbol, DocumentationTarget {

    private static final Logger LOGGER = LoggerFactory.getLogger(LSPCompletionProposal.class);

    private CompletionItem item; // can be replaced with resolved
    private final PsiFile file;

    // offset where completion has been triggered
    // ex : string.charA|
    private final int completionOffset;
    private final LSPCompletionFeature.@NotNull LSPCompletionContext completionContext;
    private final @NotNull LSPCompletionFeature completionFeature;

    // offset where prefix completion starts
    // ex : string.|charA
    private volatile int prefixStartOffset;

    private final Editor editor;

    private volatile CompletableFuture<CompletionItem> resolvedCompletionItemFuture;

    // How long the insertion of the item waits on the EDT for its 'completionItem/resolve' (#2434)
    private static final long RESOLVE_ON_APPLY_MILLIS = 250;
    private static volatile long resolveOnApplyMillis = RESOLVE_ON_APPLY_MILLIS;

    // True once the insertion of the item has waited for its 'completionItem/resolve', which it does once
    private boolean resolveWaitedOnApply;

    // The additional text edits that the 'completionItem/resolve' of the item brings once the item is inserted, if it
    // didn't answer in time: where the main edit of the item started, and the text before it then
    private @Nullable LateAdditionalTextEdits lateAdditionalTextEdits;

    // Done once the additional text edits of a resolve which answered after the insertion are applied or dropped
    private volatile @Nullable CompletableFuture<Void> lateAdditionalTextEditsDone;

    private record LateAdditionalTextEdits(@NotNull Position mainEditStart, int mainEditStartOffset,
                                           @NotNull CharSequence textBefore) {
    }

    // true when another item of the same completion result is preselected by the language server
    // and this one is not: the lookup must not select it (see LSPCompletionPreselectSkipper)
    private volatile boolean preselectSkipped;

    // char which accepts the item, set by handleInsert for apply(Document, int), which keeps its signature for the
    // subclasses that override it: Tab replaces the whole word of an InsertReplaceEdit, any other char inserts
    private char completionChar = Lookup.NORMAL_SELECT_CHAR;

    public LSPCompletionProposal(@NotNull CompletionItem item,
                                 @NotNull LSPCompletionFeature.LSPCompletionContext completionContext,
                                 @NotNull LSPCompletionFeature completionFeature) {
        this.file = completionContext.getParameters().getOriginalFile();
        this.item = item;
        this.editor = completionContext.getParameters().getEditor();
        this.completionContext = completionContext;
        this.completionOffset = completionContext.getParameters().getOffset();
        this.prefixStartOffset = getPrefixStartOffset(editor.getDocument(), completionOffset);
        this.completionFeature = completionFeature;
        putUserData(CodeCompletionHandlerBase.DIRECT_INSERTION, true);
    }

    /**
     * Returns true if the lookup must not select this item because the language server preselects another item
     * of the same completion result, and false otherwise.
     *
     * @return true if the lookup must not select this item and false otherwise.
     */
    @ApiStatus.Internal
    public boolean isPreselectSkipped() {
        return preselectSkipped;
    }

    /**
     * Set to true if the lookup must not select this item because the language server preselects another item
     * of the same completion result.
     *
     * @param preselectSkipped true if the lookup must not select this item.
     */
    @ApiStatus.Internal
    public void setPreselectSkipped(boolean preselectSkipped) {
        this.preselectSkipped = preselectSkipped;
    }

    /**
     * Returns true if typing the given character accepts this item when it is selected, and false otherwise.
     *
     * @param character the typed character.
     * @return true if typing the given character accepts this item and false otherwise.
     */
    @ApiStatus.Internal
    public boolean isCommitCharacter(char character) {
        return completionFeature.isCommitCharacter(item, character, file);
    }

    @Override
    public void handleInsert(@NotNull InsertionContext context) {
        // Asked of the item as the completion gave it: its resolve can leave out the commit characters, as those of
        // the defaults of its list
        boolean ofLanguageServer = isCommitCharacter(context.getCompletionChar());
        updateCompletionItemFromResolved();
        Template template = null;
        if (item.getInsertTextFormat() == InsertTextFormat.Snippet) {
            // Insert text has snippet syntax, ex : ${1:name}
            String snippetContent = getInsertText();

            // Use client config to determine how the snippet should be transformed into a template
            boolean useTemplateForInvocationOnlySnippet = completionFeature.useTemplateForInvocationOnlySnippet(file);

            // AsIs preserves the server's indentation, including literal tab characters.
            boolean adjustIndentation = item.getInsertTextMode() != InsertTextMode.AsIs;
            LspSnippetIndentOptions indentOptions = adjustIndentation
                    ? CompletionProposalTools.createLspIndentOptions(snippetContent, file) : null;
            // Load the insert text to build:
            // - an IJ Template instance which will take care of replacement of placeholders
            // - the insert text without placeholders
            template = SnippetTemplateFactory.createTemplate(
                    snippetContent,
                    context.getProject(),
                    this::getVariableValue,
                    indentOptions,
                    useTemplateForInvocationOnlySnippet
            );
            if (!adjustIndentation) {
                template.setToIndent(false);
                template.setToReformat(false);
            }
            // Update the TextEdit with the content snippet content without placeholders
            // ex : ${1:name} --> name
            updateInsertTextForTemplateProcessing(template.getTemplateText());
        }

        // Apply all text edits
        this.completionChar = context.getCompletionChar();
        try {
            apply(context.getDocument(), context.getOffset(CompletionInitializationContext.SELECTION_END_OFFSET));
        } finally {
            this.completionChar = Lookup.NORMAL_SELECT_CHAR;
        }

        // Just move to the first tab stop if there's a single invocation argument with no default value
        boolean movedToTabStop = shouldMoveToFirstTabStop(template);
        if (movedToTabStop) {
            int segmentOffset = template.getSegmentOffset(0);
            EditorModificationUtil.moveCaretRelatively(editor, -template.getTemplateText().length());
            EditorModificationUtil.moveCaretRelatively(editor, segmentOffset);
        } else if (shouldStartTemplate(template)) {
            // LSP completion with snippet syntax, activate the inline template
            context.setAddCompletionChar(false);
            EditorModificationUtil.moveCaretRelatively(editor, -template.getTemplateText().length());
            TemplateManager.getInstance(context.getProject()).startTemplate(context.getEditor(), template);
        }

        // Execute custom command of the completion item if needed
        Command command = item.getCommand();
        if (command != null) {
            executeCustomCommand(command, context.getFile(), context.getEditor(), completionContext.getLanguageServer());
        }

        if (completionContext.isSignatureHelpSupported()) {
            // The language server supports signature help, open the parameter info popup
            AutoPopupController popupController = AutoPopupController.getInstance(context.getProject());
            if (popupController != null) {
                popupController.autoPopupParameterInfo(editor, null);
            }
        }

        applyLateAdditionalTextEdits(context.getDocument());

        // The character which accepted the item, one of the language server or of IntelliJ, is typed after it. IntelliJ
        // doesn't type it, as this item inserts itself (DIRECT_INSERTION). Not at a tab stop of a snippet, where it
        // would be typed in the arguments. Nor a '(' of IntelliJ after an item which brings its own, as "foo()"
        if (isTypedCharacter(context.getCompletionChar()) && !movedToTabStop && context.shouldAddCompletionChar()
                && (ofLanguageServer || !isOpeningParenthesisOfItem(context.getCompletionChar()))) {
            context.setTailOffset(context.getEditor().getCaretModel().getOffset());
            CodeCompletionHandlerBase.addCompletionChar(context, this);
        }
    }

    /**
     * Returns true if the given completion character is a '(' and the inserted text of this item already has one.
     */
    private boolean isOpeningParenthesisOfItem(char completionChar) {
        return completionChar == '(' && getInsertText().indexOf('(') != -1;
    }

    /**
     * Returns true if the given completion character is one which the user typed, and false if it stands for a way to
     * accept an item, as with Enter or Tab.
     */
    private static boolean isTypedCharacter(char completionChar) {
        return completionChar != Lookup.AUTO_INSERT_SELECT_CHAR
                && completionChar != Lookup.NORMAL_SELECT_CHAR
                && completionChar != Lookup.REPLACE_SELECT_CHAR
                && completionChar != Lookup.COMPLETE_STATEMENT_SELECT_CHAR;
    }

    /**
     * Applies the additional text edits that the 'completionItem/resolve' of the item brings once it answers, if it
     * didn't answer while the item was inserted (#2434), as auto-imports: in a command of their own, if each one ends
     * before the main edit of the item, and the text before it hasn't changed since, so that they apply where the
     * language server meant. Otherwise they are dropped.
     */
    private void applyLateAdditionalTextEdits(@NotNull Document document) {
        var late = lateAdditionalTextEdits;
        lateAdditionalTextEdits = null;
        var future = resolvedCompletionItemFuture;
        if (late == null || future == null) {
            return;
        }
        var done = new CompletableFuture<Void>();
        lateAdditionalTextEditsDone = done;
        future.whenComplete((resolved, error) -> {
            List<TextEdit> edits = error == null && resolved != null ? resolved.getAdditionalTextEdits() : null;
            if (edits == null || edits.isEmpty()) {
                done.complete(null);
                return;
            }
            ApplicationManager.getApplication().invokeLater(() -> {
                try {
                    applyLateAdditionalTextEdits(edits, late, document);
                } finally {
                    done.complete(null);
                }
            }, ModalityState.defaultModalityState());
        });
    }

    /**
     * Applies the given additional text edits, which a resolve brought after the insertion of the item, if each one
     * ends before the main edit of the item, and the text before it hasn't changed since.
     */
    private void applyLateAdditionalTextEdits(@NotNull List<TextEdit> edits,
                                              @NotNull LateAdditionalTextEdits late,
                                              @NotNull Document document) {
        if (editor.isDisposed() || file.getProject().isDisposed()) {
            return;
        }
        boolean beforeMainEdit = edits.stream().allMatch(edit -> !isAfter(edit.getRange().getEnd(), late.mainEditStart()));
        boolean textBeforeUnchanged = document.getTextLength() >= late.mainEditStartOffset()
                && StringUtil.equals(document.getImmutableCharSequence().subSequence(0, late.mainEditStartOffset()), late.textBefore());
        if (!beforeMainEdit || !textBeforeUnchanged) {
            LOGGER.debug("The additional text edits of a completion item resolved after its insertion are dropped: {}",
                    !beforeMainEdit ? "one is after the main edit" : "the text before the main edit has changed");
            return;
        }
        WriteCommandAction.runWriteCommandAction(file.getProject(), "Additional Text Edits of Completion", null,
                () -> LSPIJUtils.applyEdits(editor, document, edits));
    }

    /**
     * Returns the future done once the additional text edits of a resolve which answered after the insertion of the
     * item are applied or dropped, and null if the insertion left none to come.
     */
    @TestOnly
    public @Nullable CompletableFuture<Void> getLateAdditionalTextEditsDone() {
        return lateAdditionalTextEditsDone;
    }

    private static boolean isAfter(@NotNull Position position, @NotNull Position other) {
        return position.getLine() > other.getLine()
                || (position.getLine() == other.getLine() && position.getCharacter() > other.getCharacter());
    }

    private void updateCompletionItemFromResolved() {
        if (!completionContext.isResolveCompletionSupported() ||
                !completionFeature.shouldResolveOnApply(item, file)) {
            return;
        }
        CompletionItem resolved = getResolvedCompletionItemToApply();
        if (resolved == null) {
            return;
        }
        // Update completion item with resolved completion item.
        // A sample use case is with typescript-language-server which updates insertText on resolve completion
        // to insert function/method signature with snippet.
        // Before resolve -> bar
        // After resolve -> bar()$0
        this.item = resolved;
    }

    @Contract("null -> false")
    private boolean shouldMoveToFirstTabStop(@Nullable Template template) {
        // Move to the first tab stop if there are no template variables or the only template variable has no value
        List<Variable> templateVariables = template != null ? template.getVariables() : Collections.emptyList();
        Variable templateVariable = (templateVariables != null) && (templateVariables.size() == 1) ? ContainerUtil.getFirstItem(templateVariables) : null;
        Expression templateVariableExpression = templateVariable != null ? templateVariable.getExpression() : null;
        Result templateVariableResult = templateVariableExpression != null ? templateVariableExpression.calculateResult(null) : null;
        String templateVariableValue = templateVariableResult != null ? templateVariableResult.toString() : null;
        return (templateVariableResult != null) && StringUtil.isEmpty(templateVariableValue);
    }

    /**
     * Returns true if the given template must be executed and false otherwise.
     *
     * @param template the template.
     * @return true if the given template must be executed and false otherwise.
     */
    @Contract("null -> false")
    private static boolean shouldStartTemplate(@Nullable Template template) {
        return template != null // Completion item is a Snippet (InsertTextFormat.Snippet)
                && (template.getSegmentsCount() > 0 // There are some tabstops, e.g. $0, $1
                || !template.getVariables().isEmpty()); // There are some placeholders, e.g ${1:name}
    }

    /**
     * Update the insert text with the given new value <code>newText</code>.
     *
     * <p>
     * This method is called when a completion insert text uses snippet syntax (ex : ${0:var}) and
     * the insert text must remove this snippet syntax (ex : var) to process after the IntelliJ template.
     * </p>
     *
     * @param newText the new text (without snippet syntax)
     */
    private void updateInsertTextForTemplateProcessing(String newText) {
        Either<TextEdit, InsertReplaceEdit> textEdit = this.item.getTextEdit();
        if (textEdit != null) {
            if (textEdit.isLeft()) {
                textEdit.getLeft().setNewText(newText);
            } else {
                textEdit.getRight().setNewText(newText);
            }
        } else {
            if (item.getInsertText() != null) {
                item.setInsertText(newText);
            }
        }
    }

    /**
     * Returns the text content to insert coming from the LSP CompletionItem.
     *
     * @return the text content to insert coming from the LSP CompletionItem.
     */
    private String getInsertText() {
        Either<TextEdit, InsertReplaceEdit> textEdit = this.item.getTextEdit();
        if (textEdit != null) {
            if (textEdit.isLeft()) {
                return textEdit.getLeft().getNewText();
            } else {
                return textEdit.getRight().getNewText();
            }
        }

        String insertText = this.item.getInsertText();
        if (insertText != null) {
            return insertText;
        }
        return this.item.getLabel();
    }

    @Override
    public Set<String> getAllLookupStrings() {
        if (StringUtils.isBlank(item.getFilterText())) {
            return super.getAllLookupStrings();
        }
        return new HashSet<>(Arrays.asList(item.getFilterText(), item.getLabel()));
    }

    @NotNull
    @Override
    public String getLookupString() {
        return item.getLabel();
    }

    @Override
    public void renderElement(LookupElementPresentation presentation) {
        completionFeature.renderLookupElement(presentation, item);
    }

    @Override
    public @Nullable LookupElementRenderer<? extends LookupElement> getExpensiveRenderer() {
        if (!isSelectedCompletionItem()) {
            // The lookup item is not selected ignore it
            return null;
        }
        // Here the IJ lookup item is selected.
        if (needToResolveCompletionDetail()) {
            // The LSP completion item 'detail' is not filled, resolve it in the returned renderer.
            // IntelliJ calls getExpensiveRenderer() on the EDT, possibly inside the write action of a typed
            // character, and only the renderer runs in the background, in a read action that a pending
            // write action cancels: waiting for the language server here would block the EDT on it.
            return new LookupElementRenderer<LookupElement>() {
                @Override
                public void renderElement(LookupElement element, LookupElementPresentation presentation) {
                    CompletionItem resolved = getResolvedCompletionItem();
                    if (resolved != null && resolved.getDetail() != null) {
                        item.setDetail(resolved.getDetail());
                    } else if (item.getDetail() == null) {
                        // The detail cannot be resolved, set empty string to avoid trying to resolve again the completion item
                        item.setDetail("");
                    }
                    LSPCompletionProposal.this.renderElement(presentation);
                }
            };
        }
        if (item.getDetail() == null) {
            // The detail cannot be resolved, set empty string to avoid trying to resolve again the completion item
            item.setDetail("");
        }
        return null;
    }

    /**
     * Returns true if the LSP completion item 'detail' must be resolved and false otherwise.
     *
     * @return true if the LSP completion item 'detail' must be resolved and false otherwise.
     */
    public boolean needToResolveCompletionDetail() {
        return item.getDetail() == null && completionContext.isResolveCompletionSupported();
    }

    protected void apply(Document document, int offset) {
        String insertText = null;
        Either<TextEdit, InsertReplaceEdit> eitherTextEdit = item.getTextEdit();
        TextEdit textEdit = null;
        if (eitherTextEdit != null) {
            if (eitherTextEdit.isLeft()) {
                textEdit = eitherTextEdit.getLeft();
            } else {
                // InsertReplaceEdit from LSP 3.16: the 'replace' range covers the whole word, including the text after the
                // caret, and is used when the item is accepted with Tab. Any other completion char uses the 'insert'
                // range, which stops at the caret. Then reuse the code for TextEdit.
                InsertReplaceEdit insertReplaceEdit = eitherTextEdit.getRight();
                Range range = completionChar == Lookup.REPLACE_SELECT_CHAR ? insertReplaceEdit.getReplace() : insertReplaceEdit.getInsert();
                textEdit = new TextEdit(range, insertReplaceEdit.getNewText());
            }
        }
        try {
            if (textEdit == null) {
                // ex:
                // {
                //    "label": "let",
                //    "kind": 15,
                //    "detail": "Insert let",
                //    "insertText": "(let [${1:binding} ${2:value}])",
                //    "insertTextFormat": 2

                insertText = getInsertText();
                int startOffset = this.prefixStartOffset;
                int endOffset = offset;
                // Try to get the text range to replace it.
                // foo.b|ar --> foo.[bar]
                Position start = LSPIJUtils.toPosition(startOffset, document);
                Position end = LSPIJUtils.toPosition(endOffset, document); // need 2 distinct objects
                textEdit = new TextEdit(new Range(start, end), insertText);
            } else if (offset > this.completionOffset) {
                // characters were added after completion was activated
                int shift = offset - this.completionOffset;
                textEdit.getRange().getEnd().setCharacter(textEdit.getRange().getEnd().getCharacter() + shift);
            }
            { // workaround https://github.com/Microsoft/vscode/issues/17036
                Position start = textEdit.getRange().getStart();
                Position end = textEdit.getRange().getEnd();
                if (start.getLine() > end.getLine() || (start.getLine() == end.getLine() && start.getCharacter() > end.getCharacter())) {
                    textEdit.getRange().setEnd(start);
                    textEdit.getRange().setStart(end);
                }
            }
            { // allow completion items to be wrong with a too wide range
                Position documentEnd = LSPIJUtils.toPosition(document.getTextLength(), document);
                Position textEditEnd = textEdit.getRange().getEnd();
                if (documentEnd.getLine() < textEditEnd.getLine()
                        || (documentEnd.getLine() == textEditEnd.getLine() && documentEnd.getCharacter() < textEditEnd.getCharacter())) {
                    textEdit.getRange().setEnd(documentEnd);
                }
            }

            if (insertText != null) {
                // try to reuse existing characters after completion location
                int shift = offset - this.prefixStartOffset;
                int commonSize = 0;
                while (commonSize < insertText.length() - shift
                        && document.getTextLength() > offset + commonSize
                        && document.getText().charAt(this.prefixStartOffset + shift + commonSize) == insertText.charAt(commonSize + shift)) {
                    commonSize++;
                }
                textEdit.getRange().getEnd().setCharacter(textEdit.getRange().getEnd().getCharacter() + commonSize);
            }

            List<TextEdit> additionalEdits = item.getAdditionalTextEdits();
            if ((additionalEdits == null || additionalEdits.isEmpty()) && completionContext.isResolveCompletionSupported()
                    && completionFeature.shouldResolveOnApply(item, file)) {
                // The LSP completion item 'additionalEdits' is not filled, try to resolve it, unless the client says
                // that the item is inserted unresolved, as for a language server which resolves only documentation
                CompletionItem resolved = getResolvedCompletionItemToApply();
                if (resolved != null) {
                    additionalEdits = resolved.getAdditionalTextEdits();
                } else {
                    // Apply the additional text edits that it brings once it answers, where the main edit starts now,
                    // also if it answered just now: those of a resolve which failed, or answered nothing, are none
                    Position start = textEdit.getRange().getStart();
                    int startOffset = LSPIJUtils.toOffset(start, document);
                    lateAdditionalTextEdits = new LateAdditionalTextEdits(new Position(start.getLine(), start.getCharacter()),
                            startOffset, document.getImmutableCharSequence().subSequence(0, startOffset));
                }
            }
            if (additionalEdits != null && !additionalEdits.isEmpty()) {
                List<TextEdit> allEdits = new ArrayList<>();
                allEdits.add(textEdit);
                allEdits.addAll(additionalEdits);
                LSPIJUtils.applyEdits(editor, document, allEdits);
            } else {
                LSPIJUtils.applyEdits(editor, document, Collections.singletonList(textEdit));
            }


        } catch (RuntimeException ex) {
            LOGGER.warn(ex.getLocalizedMessage(), ex);
        }
    }


    /**
     * Execute custom command of the completion item.
     *
     * @param command        the command.
     * @param file           the Psi file.
     * @param editor         the editor.
     * @param languageServer the language server.
     */
    private static void executeCustomCommand(@NotNull Command command,
                                             PsiFile file,
                                             Editor editor,
                                             LanguageServerItem languageServer) {
        // Execute custom command of the completion item.
        CommandExecutor.executeCommand(new LSPCommandContext(command, file, LSPCommandContext.ExecutedBy.COMPLETION, editor, languageServer));
    }

    public @Nullable Range getTextEditRange() {
        Either<TextEdit, InsertReplaceEdit> textEdit = item.getTextEdit();
        if (textEdit == null) {
            return null;
        }
        if (item.getTextEdit().isLeft()) {
            return item.getTextEdit().getLeft().getRange();
        } else {
            // the insert range stops at the caret, which is what the completion prefix is computed from, whether the
            // item is accepted with Tab (replace range) or not (insert range)
            return item.getTextEdit().getRight().getInsert();
        }
    }

    public CompletionItem getItem() {
        return item;
    }

    /**
     * Return the response of the resolved LSP variable and null otherwise.
     *
     * @param variableName the variable name to resolve.
     * @return the response of the resolved LSP variable and null otherwise.
     */
    private @Nullable String getVariableValue(String variableName) {
        if (!variableName.isEmpty() && variableName.charAt(0) == '$') {
            // Remove $
            variableName = variableName.substring(1);
        }
        Document document = editor.getDocument();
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
                int lineIndex = getTextEditRange().getStart().getLine();
                return Integer.toString(lineIndex);
            case TM_LINE_NUMBER:
                int lineNumber = getTextEditRange().getStart().getLine();
                return Integer.toString(lineNumber + 1);
            case TM_CURRENT_LINE:
                int currentLineIndex = getTextEditRange().getStart().getLine();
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
                Range selectedRange = getTextEditRange();
                try {
                    int startOffset = LSPIJUtils.toOffset(selectedRange.getStart(), document);
                    int endOffset = LSPIJUtils.toOffset(selectedRange.getEnd(), document);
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

    /**
     * Returns the resolved completion item and null otherwise.
     *
     * @return the resolved completion item and null otherwise.
     */
    private CompletionItem getResolvedCompletionItem() {
        var future = getResolvedCompletionItemFuture();
        try {
            awaitWithCheckCanceled(future);
        } catch (ProcessCanceledException e) {
            throw e;
        } catch (CancellationException e) {
            return null;
        }

        ProgressManager.checkCanceled();
        if (isDoneNormally(future)) {
            return future.getNow(null);
        }
        return null;
    }

    /**
     * Returns the resolved completion item to insert, and null if the language server hasn't answered its
     * 'completionItem/resolve' within {@value #RESOLVE_ON_APPLY_MILLIS} ms, or has failed. The insertion runs on the
     * EDT, which a slow resolve would freeze for as long as the language server takes (#2434): it waits once, and the
     * item is otherwise inserted as it is, the additional text edits that its resolve brings later applied once they
     * come (see {@link #applyLateAdditionalTextEdits(Document)}).
     *
     * @return the resolved completion item to insert, and null otherwise.
     */
    private @Nullable CompletionItem getResolvedCompletionItemToApply() {
        var future = getResolvedCompletionItemFuture();
        if (!resolveWaitedOnApply) {
            resolveWaitedOnApply = true;
            try {
                future.get(resolveOnApplyMillis, TimeUnit.MILLISECONDS);
            } catch (TimeoutException | ExecutionException | CancellationException e) {
                // Not answered in time, or failed: CancellationSupport has reported the failure
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        return isDoneNormally(future) ? future.getNow(null) : null;
    }

    /**
     * Sets how long the insertion of a completion item waits for its 'completionItem/resolve', or the default with a
     * negative value.
     *
     * @param millis the bound in milliseconds, or a negative value for the default.
     */
    @TestOnly
    public static void setResolveOnApplyMillis(long millis) {
        resolveOnApplyMillis = millis >= 0 ? millis : RESOLVE_ON_APPLY_MILLIS;
    }

    /**
     * Returns the LSP 'completionItem/resolve' request of the completion item, sent on the first call.
     * The EDT (apply) and background threads (expensive renderer, documentation) can both reach it.
     * An error of the language server is reported like other LSP errors, and the request then completes
     * with null, so that the completion item is used unresolved.
     *
     * @return the LSP 'completionItem/resolve' request of the completion item.
     */
    private synchronized CompletableFuture<CompletionItem> getResolvedCompletionItemFuture() {
        if (resolvedCompletionItemFuture == null) {
            LanguageServerItem languageServer = completionContext.getLanguageServer();
            resolvedCompletionItemFuture = new CancellationSupport().execute(
                    languageServer.getTextDocumentService().resolveCompletionItem(item),
                    languageServer,
                    LSPRequestConstants.COMPLETION_ITEM_RESOLVE);
        }
        return resolvedCompletionItemFuture;
    }

    /**
     * Returns true if the LSP completion item is selected and false otherwise.
     *
     * @return true if the LSP completion item is selected and false otherwise.
     */
    private boolean isSelectedCompletionItem() {
        Lookup lookup = LookupManager.getActiveLookup(editor);
        if (lookup instanceof LookupElementListPresenter lookupElementListPresenter) {
            var selectedItem = lookupElementListPresenter.getCurrentItem() != null ? lookupElementListPresenter.getCurrentItem().getObject() : null;
            return this == selectedItem;
        }
        return false;
    }

    // --------------- Prefix start offset

    /**
     * Sets the offset where the prefix that this item completes starts, which its insertion replaces up to the
     * completion offset, when the item was matched against another prefix than the PSI element at the completion
     * offset (#1220).
     *
     * @param prefixStartOffset the offset where the prefix starts.
     */
    @ApiStatus.Internal
    public void setPrefixStartOffset(int prefixStartOffset) {
        this.prefixStartOffset = prefixStartOffset;
    }


    private int getPrefixStartOffset(@NotNull Document document, int completionOffset) {
        Either<TextEdit, InsertReplaceEdit> textEdit = this.item.getTextEdit();
        if (textEdit != null) {
            // case 1: text edit is defined,
            // return the range / insert start as prefix completion offset
            return getPrefixStartOffsetFromTextEdit(document, textEdit);
        }

        // case 2: text edit is undefined, try to compute the prefix start offset by using insertText
        String insertText = getInsertText();
        Integer prefixStartOffset = computePrefixStartFromInsertText(document, file, completionOffset, insertText);
        return Objects.requireNonNullElse(prefixStartOffset, completionOffset);
    }


    /**
     * Returns the defined start prefix offset in the given text edit.
     *
     * @param document the document
     * @param textEdit the text edit.
     * @return
     */
    private static int getPrefixStartOffsetFromTextEdit(@NotNull Document document,
                                                        @NotNull Either<TextEdit, InsertReplaceEdit> textEdit) {
        if (textEdit.isLeft()) {
            return LSPIJUtils.toOffset(textEdit.getLeft().getRange().getStart(), document);
        }
        return LSPIJUtils.toOffset(textEdit.getRight().getInsert().getStart(), document);
    }


    @Override
    public @Nullable LSPCompletionProposal dereference() {
        return this;
    }

    @Override
    public @NotNull Pointer<LSPCompletionProposal> createPointer() {
        return Pointer.hardPointer(this);
    }

    @Nullable
    @Override
    public DocumentationResult computeDocumentation() {
        var documentation = item.getDocumentation();
        if (documentation != null) {
            var contents = getValidMarkupContents(item);
            if (contents.isEmpty()) {
                return null;
            }
            return DocumentationResult.documentation(convertToHtml(contents, null, file));
        } else if (completionContext.isResolveCompletionSupported()) {
            if (resolvedCompletionItemFuture != null && resolvedCompletionItemFuture.isDone()) {
                CompletionItem resolved = getResolvedCompletionItem();
                if (resolved != null) {
                    item.setDocumentation(resolved.getDocumentation());
                }
                var contents = getValidMarkupContents(item);
                if (contents.isEmpty()) {
                    return null;
                }
                return DocumentationResult.documentation(convertToHtml(contents, null, file));
            } else {
                return DocumentationResult.asyncDocumentation(() -> {
                    // The LSP completion item 'documentation' is not filled, try to resolve it
                    // As documentation is computed in a Thread it should not impact performance.
                    CompletionItem resolved = getResolvedCompletionItem();
                    if (resolved != null) {
                        item.setDocumentation(resolved.getDocumentation());
                    }
                    var contents = getValidMarkupContents(item);
                    if (contents.isEmpty()) {
                        return null;
                    }
                    return DocumentationResult.documentation(convertToHtml(contents, null, file));
                });
            }
        }
        return null;
    }

    @NotNull
    @Override
    public TargetPresentation computePresentation() {
        return TargetPresentation
                .builder(getItem().getLabel())
                .presentation();
    }

    @Override
    public boolean isWorthShowingInAutoPopup() {
        // leaves the completion popup open all the time when there is only one item
        return true;
    }

}
