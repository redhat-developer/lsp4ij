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
package com.redhat.devtools.lsp4ij.features.codeAction;

import com.intellij.codeInsight.hint.HintManager;
import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.codeInsight.intention.PriorityAction;
import com.intellij.codeInspection.util.IntentionFamilyName;
import com.intellij.codeInspection.util.IntentionName;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiFile;
import com.intellij.util.ExceptionUtil;
import com.intellij.util.IncorrectOperationException;
import com.redhat.devtools.lsp4ij.ChangeAnnotations;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.WorkspaceEditSnapshot;
import com.redhat.devtools.lsp4ij.client.ExecuteLSPFeatureStatus;
import com.redhat.devtools.lsp4ij.client.indexing.ProjectIndexingManager;
import com.redhat.devtools.lsp4ij.commands.CommandExecutor;
import com.redhat.devtools.lsp4ij.commands.LSPCommandContext;
import com.redhat.devtools.lsp4ij.internal.CancellationUtil;
import org.eclipse.lsp4j.CodeAction;
import org.eclipse.lsp4j.Command;
import org.eclipse.lsp4j.WorkspaceEdit;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * The lazy IJ Quick fix / Intention.
 * <p>
 * It is {@link DumbAware}, so that IntelliJ 2025.3 and later offer it in files outside the project's content, which
 * they don't index. IntelliJ asks it while indexing too, when LSP features don't run: it loads no code action then, and
 * is not available, except for an intention which the user chose while the editor still offers it (#3036).
 */
public class LSPLazyCodeActionIntentionAction implements IntentionAction, PriorityAction, DumbAware {

    private static final Logger LOGGER = LoggerFactory.getLogger(LSPLazyCodeActionIntentionAction.class);

    private LSPLazyCodeActionProvider lazyCodeActions;

    private final int index;
    private Either<CodeActionData, Boolean> action;
    private CodeAction codeAction;

    private String title;
    private String familyName;
    // True if the command is the one of the documentation that the language server gives for a kind of code actions
    private boolean documentation;

    public LSPLazyCodeActionIntentionAction(int index) {
        this.index = index;
        this.familyName = LanguageServerBundle.message("lsp.intention.code.action.kind.empty");
    }

    public void setLazyCodeActions(LSPLazyCodeActionProvider lazyCodeActions) {
        action = null;
        // The slot is reused: the code action which it held must not show for the next one
        codeAction = null;
        documentation = false;
        this.lazyCodeActions = lazyCodeActions;
    }

    @Override
    public @IntentionName @NotNull String getText() {
        loadCodeActionIfNeeded();
        return title != null? title : "";
    }

    @Override
    public @NotNull @IntentionFamilyName String getFamilyName() {
        loadCodeActionIfNeeded();
        return familyName != null ? familyName :  LanguageServerBundle.message("lsp.intention.code.action.kind.empty");
    }

    @Override
    public boolean isAvailable(@NotNull Project project, Editor editor, PsiFile file) {
        // Asked while indexing too, as this action is DumbAware
        if (ProjectIndexingManager.canExecuteLSPFeature(file) != ExecuteLSPFeatureStatus.NOW) {
            return false;
        }
        loadCodeActionIfNeeded();
        return isValidCodeAction(this.action);
    }

    @Override
    public void invoke(@NotNull Project project, Editor editor, PsiFile file) throws IncorrectOperationException {
        // The code action that the intention offered where it is invoked, which the deferred steps below apply: an
        // intention can be shared, and checked again, for the same file or another one, between being offered and
        // invoked, and when it gets the code actions of a new highlighting, before the deferred steps run
        var offered = getOfferedCodeAction(editor, file);
        if (offered == null) {
            // Nothing is applied: the intention says so, rather than do nothing
            if (editor != null) {
                HintManager.getInstance().showErrorHint(editor,
                        LanguageServerBundle.message("lsp.intention.code.action.unavailable"));
            }
            return;
        }
        var languageServer = offered.languageServer();
        var codeAction = offered.codeAction().isRight() ? offered.codeAction().getRight() : null;
        if (codeAction != null && codeAction.getDisabled() != null) {
            // A disabled code action is listed, but neither resolved nor applied: only its reason is shown
            HintManager.getInstance().showErrorHint(editor,
                    StringUtil.escapeXmlEntities(codeAction.getDisabled().getReason()));
            return;
        }
        if (codeAction != null) {
            if (codeAction.getEdit() == null
                    && languageServer.getClientFeatures().getCodeActionFeature().isResolveCodeActionSupported(file)) {
                // Unresolved code action "edit" property. Resolve it, also when the code action has a command:
                // the language server may compute the edit lazily and still give the command to execute after it,
                // as LSP says ("first the edit is executed and then the command"), and as VS Code resolves it.
                // The reply arrives after this intention's command has ended, so capture the documents now: the
                // edit is applied only to the text it was made for, in a command of its own that Undo reverts.
                // The resolved code action's command is executed after its edit.
                var snapshot = getSnapshot(languageServer);
                // Resolved asynchronously to avoid freezing the IDE
                var applied = resolve(codeAction, languageServer).handle((resolved, error) -> {
                    ApplicationManager.getApplication().invokeLater(() -> {
                        if (error != null) {
                            showResolveError(codeAction, error, editor, languageServer);
                        } else {
                            applyResolved(resolved != null ? resolved : codeAction, snapshot, project, file, editor,
                                    languageServer);
                        }
                    }, project.getDisposed());
                    return null;
                });
                if (ApplicationManager.getApplication().isUnitTestMode()) {
                    // In Test mode, wait for the answer, otherwise tests will fail
                    try {
                        applied.get(10000, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }
            } else if (codeAction.getEdit() != null && ChangeAnnotations.needsConfirmation(codeAction.getEdit())) {
                // The user confirms the changes whose change annotation needs confirmation in a dialog, which doesn't
                // open in this intention's write action: the edit is applied later, in a command of its own, and only
                // to the text it was made for
                var snapshot = getSnapshot(languageServer);
                ApplicationManager.getApplication().invokeLater(() ->
                        applyResolved(codeAction, snapshot, project, file, editor, languageServer), project.getDisposed());
            } else if (!isNothingToApply(codeAction, editor, languageServer)) {
                apply(codeAction, file, editor, languageServer);
            }
        } else {
            executeCommand(offered.codeAction().getLeft(), file, editor, languageServer);
        }
    }

    /**
     * Resolves the given code action. The returned future is cancelled if the language server is disabled, or stops
     * before it answers, and fails with the error of its start if it can't start.
     */
    private static @NotNull CompletableFuture<CodeAction> resolve(@NotNull CodeAction codeAction,
                                                                  @NotNull LanguageServerItem languageServer) {
        return languageServer.getInitializedServer().thenCompose(server -> {
            if (server == null) {
                // A language server that cannot start, as one that is disposed, resolves nothing
                throw new CancellationException();
            }
            var request = server.getTextDocumentService().resolveCodeAction(codeAction);
            languageServer.getServerWrapper().cancelOnStop(server, request);
            return request;
        });
    }

    /**
     * Tells the user that the given code action, which they chose, isn't applied as it couldn't be resolved.
     */
    private static void showResolveError(@NotNull CodeAction codeAction,
                                         @NotNull Throwable error,
                                         @NotNull Editor editor,
                                         @NotNull LanguageServerItem languageServer) {
        var cause = ExceptionUtil.getRootCause(error);
        String name = languageServer.getServerDefinition().getDisplayName();
        // The stop of the language server cancels the request, whose answer to that can come first (#3060)
        if (cause instanceof CancellationException
                || cause instanceof ResponseErrorException answer && CancellationUtil.isCancelledByClient(answer)) {
            showErrorHint(editor, LanguageServerBundle.message("lsp.intention.code.action.server.stopped",
                    codeAction.getTitle(), name));
            return;
        }
        LOGGER.debug("Error while resolving the code action '{}' with the language server '{}'", codeAction.getTitle(),
                languageServer.getServerDefinition().getId(), cause);
        showErrorHint(editor, LanguageServerBundle.message("lsp.intention.code.action.resolve.error",
                codeAction.getTitle(), name, cause.getMessage() != null ? cause.getMessage() : cause.toString()));
    }

    /**
     * Returns true if the given code action, as the language server gave it, has no change and no command, and tells
     * the user so, rather than do nothing.
     */
    private static boolean isNothingToApply(@NotNull CodeAction codeAction,
                                            @NotNull Editor editor,
                                            @NotNull LanguageServerItem languageServer) {
        if (codeAction.getCommand() != null || !isEmpty(codeAction.getEdit())) {
            return false;
        }
        showErrorHint(editor, LanguageServerBundle.message("lsp.intention.code.action.empty",
                codeAction.getTitle(), languageServer.getServerDefinition().getDisplayName()));
        return true;
    }

    private static boolean isEmpty(@Nullable WorkspaceEdit edit) {
        if (edit == null) {
            return true;
        }
        if (edit.getDocumentChanges() != null) {
            return edit.getDocumentChanges().stream()
                    .allMatch(change -> change.isLeft() && change.getLeft().getEdits().isEmpty());
        }
        return edit.getChanges() == null || edit.getChanges().values().stream().allMatch(List::isEmpty);
    }

    private static void showErrorHint(@NotNull Editor editor, @NotNull String text) {
        // Logged too: IntelliJ shows no hint in an editor which is hidden by then
        LOGGER.warn(text);
        if (!editor.isDisposed()) {
            HintManager.getInstance().showErrorHint(editor, StringUtil.escapeXmlEntities(text));
        }
    }

    /**
     * Returns the code action that this intention offers in the given editor, for the given file: the one which
     * {@link #invoke} applies there, or null if it offers none there.
     *
     * @param editor the editor where the intention is invoked.
     * @param file   the file where the intention is invoked.
     * @return the code action that this intention offers there, or null if it offers none.
     */
    protected @Nullable CodeActionData getOfferedCodeAction(@Nullable Editor editor, @NotNull PsiFile file) {
        var loaded = this.action;
        return isValidCodeAction(loaded) ? loaded.getLeft() : null;
    }

    /**
     * Returns the documents which the edit of the code action is for, if it is applied after this intention's command:
     * those of the language server now, as the user invokes the intention.
     *
     * @param languageServer the language server of the code action.
     * @return the documents which the edit of the code action is for.
     */
    @ApiStatus.Internal
    protected @NotNull WorkspaceEditSnapshot getSnapshot(@NotNull LanguageServerItem languageServer) {
        return WorkspaceEditSnapshot.capture(languageServer);
    }

    /**
     * Applies a code action resolved after its intention's command ended, in a command of its own, and
     * only if its edit still applies to the documents it was resolved for.
     */
    private void applyResolved(@NotNull CodeAction resolved,
                               @NotNull WorkspaceEditSnapshot snapshot,
                               @NotNull Project project,
                               @NotNull PsiFile file,
                               @NotNull Editor editor,
                               @NotNull LanguageServerItem languageServer) {
        if (project.isDisposed() || isNothingToApply(resolved, editor, languageServer)) {
            return;
        }
        CodeAction toApply = resolved;
        if (resolved.getEdit() != null) {
            // The changes whose change annotation needs confirmation are applied if the user confirms them
            WorkspaceEdit edit = ChangeAnnotations.confirm(project, resolved.getTitle(), resolved.getEdit());
            if (edit == null) {
                // Cancel applies nothing, and doesn't execute the command either
                return;
            }
            if (edit != resolved.getEdit()) {
                toApply = new CodeAction(resolved.getTitle());
                toApply.setEdit(edit);
                toApply.setCommand(resolved.getCommand());
            }
        }
        CodeAction codeActionToApply = toApply;
        WriteCommandAction.runWriteCommandAction(project, resolved.getTitle(), null, () -> {
            // Validate every target before applying any part of the edit, without releasing write access
            String reason = codeActionToApply.getEdit() != null ? snapshot.validate(codeActionToApply.getEdit()) : null;
            if (reason != null) {
                if (!editor.isDisposed()) {
                    HintManager.getInstance().showErrorHint(editor, reason);
                }
                return;
            }
            apply(codeActionToApply, file, editor, languageServer);
        });
    }

    private void apply(@Nullable CodeAction codeaction,
                       @NotNull PsiFile file,
                       @NotNull Editor editor,
                       @NotNull LanguageServerItem languageServerItem) {
        if (codeaction != null) {
            if (codeaction.getEdit() != null) {
                String failure = LSPIJUtils.applyWorkspaceEdit(codeaction.getEdit(), codeaction.getTitle(), true,
                        new LinkedHashSet<>());
                if (failure != null) {
                    // The changes before the failed one stay applied, but the command is for the whole edit
                    showErrorHint(editor, LanguageServerBundle.message("lsp.intention.code.action.edit.failed",
                            codeaction.getTitle(), failure));
                    return;
                }
            }
            if (codeaction.getCommand() != null) {
                executeCommand(codeaction.getCommand(), file, editor, languageServerItem);
            }
        }
    }

    private static void executeCommand(@NotNull Command command,
                                @NotNull PsiFile file,
                                @NotNull Editor editor,
                                @NotNull LanguageServerItem languageServer) {
        CommandExecutor.executeCommand(new LSPCommandContext(command, file, LSPCommandContext.ExecutedBy.CODE_ACTION, editor, languageServer));
    }

    @Override
    public boolean startInWriteAction() {
        return true;
    }

    private void loadCodeActionIfNeeded() {
        if (lazyCodeActions == null) {
            return;
        }
        if (action != null) {
            // The LSP code action has been already loaded.
            return;
        }
        if (ProjectIndexingManager.isIndexingAll()) {
            // Asked for its text while indexing too, as this action is DumbAware
            return;
        }
        load(lazyCodeActions);
    }

    /**
     * Loads the LSP code action at the index of this intention from the given provider, as the one which the intention
     * shows, and returns it.
     *
     * @param lazyCodeActions the provider of the code actions.
     * @return the code action at the index, false if there is none there, or if the code action feature ignores it, or
     * null if the code actions are not loaded.
     */
    protected @Nullable Either<CodeActionData, Boolean> load(@NotNull LSPLazyCodeActionProvider lazyCodeActions) {
        // Try to get the LSP code action from the given index
        var currentAction = this.action = lazyCodeActions.getCodeActionAt(index);
        if (isValidCodeAction(currentAction)) {
            var codeActionFeature = getLanguageServer(currentAction).getClientFeatures().getCodeActionFeature();
            var action = currentAction.getLeft().codeAction();
            // The text of this load, which another one of the intention, on another thread, doesn't change
            String text = null;
            if (action.isRight()) {
                // Read from the load's own variable: another check of the intention, which IntelliJ shares between
                // its editors, may clear the field meanwhile (setLazyCodeActions)
                var offered = action.getRight();
                codeAction = offered;
                text = codeActionFeature.getText(offered);
                if (text != null) {
                    familyName = codeActionFeature.getFamilyName(offered);
                }
            } else if (currentAction.getLeft().documentation()) {
                // The "Learn more" entry, whose text is the title which the code action feature gave its command
                documentation = true;
                text = action.getLeft().getTitle();
                familyName = LanguageServerBundle.message("lsp.intention.code.action.documentation.family");
            } else if (action.isLeft()) {
                var command = action.getLeft();
                text = codeActionFeature.getText(command);
                if (text != null) {
                    familyName = codeActionFeature.getFamilyName(command);
                }
            }
            title = text;
            if (text == null) {
                // The LSP code action feature returns null, ignore the code action
                currentAction = this.action = Either.forRight(Boolean.FALSE);
            }
        }
        return currentAction;
    }

    /**
     * Returns the index of the code action of this intention.
     *
     * @return the index of the code action of this intention.
     */
    protected int getIndex() {
        return index;
    }


    @Nullable
    private static LanguageServerItem getLanguageServer(@Nullable Either<CodeActionData, Boolean> action) {
        return action != null && action.isLeft() ? action.getLeft().languageServer() : null;
    }
    
    protected static boolean isValidCodeAction(@Nullable Either<CodeActionData, Boolean> action) {
        return action != null && action.isLeft();
    }

    /**
     * Returns a high priority for a code action which the language server marks as preferred, so that IntelliJ
     * lists it before the others, and a low one for the "Learn more" entry of the documentation, so that IntelliJ lists
     * it after them. It doesn't load the code action: one that is not loaded yet has a normal priority.
     */
    @Override
    public @NotNull Priority getPriority() {
        if (documentation) {
            return Priority.LOW;
        }
        return codeAction != null && Boolean.TRUE.equals(codeAction.getIsPreferred()) ? Priority.HIGH : Priority.NORMAL;
    }
}
