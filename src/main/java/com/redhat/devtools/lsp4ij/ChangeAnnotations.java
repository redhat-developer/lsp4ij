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
package com.redhat.devtools.lsp4ij;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.redhat.devtools.lsp4ij.ui.ChangeAnnotationsDialog;
import org.eclipse.lsp4j.AnnotatedTextEdit;
import org.eclipse.lsp4j.ChangeAnnotation;
import org.eclipse.lsp4j.CreateFile;
import org.eclipse.lsp4j.DeleteFile;
import org.eclipse.lsp4j.RenameFile;
import org.eclipse.lsp4j.ResourceOperation;
import org.eclipse.lsp4j.SnippetTextEdit;
import org.eclipse.lsp4j.TextDocumentEdit;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.WorkspaceEdit;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The change annotations of a workspace edit (LSP 3.16): a text edit or a resource operation can refer to an annotation
 * of the edit, whose {@code needsConfirmation} asks the client to let the user confirm the change before it is applied,
 * as rust-analyzer does for a change outside the workspace (#2246). The user confirms the changes of each label, as
 * {@code groupsOnLabel} announces, and the changes without such an annotation are applied as they are.
 */
@ApiStatus.Internal
public final class ChangeAnnotations {

    private static final Logger LOGGER = Logger.getInstance(ChangeAnnotations.class);

    /**
     * The changes with one label that the user is asked to confirm.
     *
     * @param label       the label of their change annotations.
     * @param description the description of the first of those annotations that has one, or null.
     * @param changes     how many text edits and resource operations they are.
     * @param files       the names of the files they change, in the order of the edit.
     */
    public record Group(@NotNull String label, @Nullable String description, int changes, @NotNull List<String> files) {
    }

    /**
     * Asks the user which groups of changes to apply.
     */
    @FunctionalInterface
    public interface Confirmer {

        /**
         * @return the labels of the groups to apply, or null to apply no change at all.
         */
        @Nullable Set<String> confirm(@NotNull Project project, @Nullable String title, @NotNull List<Group> groups);
    }

    private static volatile @NotNull Confirmer confirmer = ChangeAnnotationsDialog::confirm;

    private ChangeAnnotations() {
    }

    /**
     * Returns true if a change of the given edit has a change annotation that needs confirmation.
     */
    public static boolean needsConfirmation(@NotNull WorkspaceEdit edit) {
        var toConfirm = annotationsToConfirm(edit);
        return !toConfirm.isEmpty() && changes(edit).anyMatch(change -> toConfirm.containsKey(change.annotationId()));
    }

    /**
     * Asks the user to confirm the changes of the given edits whose change annotation needs confirmation, on the EDT
     * and outside a write action, and returns the edits to apply: the given ones when none needs confirmation, the
     * edits without the changes the user didn't check, or null when the user applies no change at all.
     *
     * @param title the title of the edits, as the code action's, or null.
     */
    public static @Nullable List<WorkspaceEdit> confirm(@NotNull Project project,
                                                        @Nullable String title,
                                                        @NotNull List<WorkspaceEdit> edits) {
        if (edits.stream().noneMatch(ChangeAnnotations::needsConfirmation)) {
            return edits;
        }
        var groups = getGroups(edits);
        var allLabels = groups.stream().map(Group::label).collect(Collectors.toSet());
        if (ApplicationManager.getApplication().isWriteAccessAllowed()) {
            // No dialog in a write action: the user hasn't confirmed them
            LOGGER.warn("Changes to confirm aren't applied in a write action: " + allLabels);
            return edits.stream().map(edit -> without(edit, allLabels)).toList();
        }
        Set<String> accepted = confirmer.confirm(project, title, groups);
        if (accepted == null) {
            return null;
        }
        var rejected = allLabels.stream().filter(label -> !accepted.contains(label)).collect(Collectors.toSet());
        return rejected.isEmpty() ? edits : edits.stream().map(edit -> without(edit, rejected)).toList();
    }

    /**
     * Asks the user to confirm the changes of the given edit, as {@link #confirm(Project, String, List)} does.
     */
    public static @Nullable WorkspaceEdit confirm(@NotNull Project project,
                                                  @Nullable String title,
                                                  @NotNull WorkspaceEdit edit) {
        var edits = confirm(project, title, List.of(edit));
        return edits != null ? edits.get(0) : null;
    }

    /**
     * Returns the given edit without the changes whose change annotation needs confirmation, for an edit applied
     * where the user can't be asked, as during a VFS event.
     */
    public static @NotNull WorkspaceEdit withoutChangesToConfirm(@NotNull WorkspaceEdit edit) {
        var labels = annotationsToConfirm(edit).values().stream()
                .map(ChangeAnnotation::getLabel)
                .collect(Collectors.toSet());
        return labels.isEmpty() ? edit : without(edit, labels);
    }

    /**
     * Returns the groups of the changes of the given edits that need confirmation, by label, in the order of the edits.
     */
    public static @NotNull List<Group> getGroups(@NotNull List<WorkspaceEdit> edits) {
        record Builder(@NotNull String label, @NotNull List<String> descriptions, @NotNull List<Change> changes) {
        }
        Map<String, Builder> byLabel = new LinkedHashMap<>();
        for (var edit : edits) {
            var toConfirm = annotationsToConfirm(edit);
            changes(edit).forEach(change -> {
                // A change without an annotation, as of an edit without any, as another language server of a rename
                // gives: the map of an edit without annotations takes no null key
                var annotationId = change.annotationId();
                var annotation = annotationId != null ? toConfirm.get(annotationId) : null;
                if (annotation != null) {
                    var group = byLabel.computeIfAbsent(annotation.getLabel(),
                            label -> new Builder(label, new ArrayList<>(), new ArrayList<>()));
                    if (annotation.getDescription() != null) {
                        group.descriptions().add(annotation.getDescription());
                    }
                    group.changes().add(change);
                }
            });
        }
        return byLabel.values().stream()
                .map(group -> new Group(group.label(),
                        group.descriptions().isEmpty() ? null : group.descriptions().get(0),
                        group.changes().size(),
                        group.changes().stream().map(Change::fileName).distinct().toList()))
                .toList();
    }

    /**
     * Returns the given edit without the changes whose change annotation needs confirmation and has one of the given
     * labels, and without a text document edit whose text edits are all left out.
     */
    public static @NotNull WorkspaceEdit without(@NotNull WorkspaceEdit edit, @NotNull Set<String> labels) {
        Set<String> leftOut = annotationsToConfirm(edit).entrySet().stream()
                .filter(entry -> labels.contains(entry.getValue().getLabel()))
                .map(Map.Entry::getKey)
                .collect(Collectors.toSet());
        if (leftOut.isEmpty()) {
            return edit;
        }
        Predicate<@Nullable String> kept = annotationId -> annotationId == null || !leftOut.contains(annotationId);
        var result = new WorkspaceEdit();
        result.setChangeAnnotations(edit.getChangeAnnotations());
        if (edit.getDocumentChanges() != null) {
            List<Either<TextDocumentEdit, ResourceOperation>> documentChanges = new ArrayList<>();
            for (var change : edit.getDocumentChanges()) {
                if (change.isLeft()) {
                    var textDocumentEdit = change.getLeft();
                    var edits = textDocumentEdit.getEdits().stream()
                            .filter(textEdit -> kept.test(annotationId(textEdit)))
                            .toList();
                    if (edits.size() == textDocumentEdit.getEdits().size()) {
                        documentChanges.add(change);
                    } else if (!edits.isEmpty()) {
                        documentChanges.add(Either.forLeft(new TextDocumentEdit(textDocumentEdit.getTextDocument(),
                                new ArrayList<>(edits))));
                    }
                } else if (change.isRight() && kept.test(change.getRight().getAnnotationId())) {
                    documentChanges.add(change);
                }
            }
            result.setDocumentChanges(documentChanges);
        }
        if (edit.getChanges() != null) {
            Map<String, List<TextEdit>> changes = new LinkedHashMap<>();
            edit.getChanges().forEach((uri, textEdits) -> {
                var edits = textEdits.stream().filter(textEdit -> kept.test(annotationId(textEdit))).toList();
                if (!edits.isEmpty()) {
                    changes.put(uri, new ArrayList<>(edits));
                }
            });
            result.setChanges(changes);
        }
        return result;
    }

    /**
     * Replaces the dialog which asks the user to confirm changes until the given disposable is disposed.
     */
    @TestOnly
    public static void setConfirmer(@NotNull Confirmer testConfirmer, @NotNull Disposable parentDisposable) {
        confirmer = testConfirmer;
        Disposer.register(parentDisposable, () -> confirmer = ChangeAnnotationsDialog::confirm);
    }

    /**
     * A text edit or a resource operation, with the annotation ID it refers to, or null.
     */
    private record Change(@Nullable String annotationId, @NotNull String uri) {

        @NotNull String fileName() {
            String path;
            try {
                path = Objects.requireNonNullElse(URI.create(uri).getPath(), uri);
            } catch (IllegalArgumentException e) {
                path = uri;
            }
            if (path.endsWith("/")) {
                path = path.substring(0, path.length() - 1);
            }
            return path.substring(path.lastIndexOf('/') + 1);
        }
    }

    private static @NotNull Stream<Change> changes(@NotNull WorkspaceEdit edit) {
        var documentChanges = edit.getDocumentChanges() == null ? Stream.<Change>empty()
                : edit.getDocumentChanges().stream().flatMap(change -> change.isLeft()
                ? change.getLeft().getEdits().stream()
                .map(textEdit -> new Change(annotationId(textEdit), change.getLeft().getTextDocument().getUri()))
                : Stream.of(new Change(change.getRight().getAnnotationId(), uri(change.getRight()))));
        var changes = edit.getChanges() == null ? Stream.<Change>empty()
                : edit.getChanges().entrySet().stream().flatMap(entry -> entry.getValue().stream()
                .map(textEdit -> new Change(annotationId(textEdit), entry.getKey())));
        return Stream.concat(documentChanges, changes);
    }

    /**
     * Returns the change annotations of the given edit that need confirmation, by ID.
     */
    private static @NotNull Map<String, ChangeAnnotation> annotationsToConfirm(@NotNull WorkspaceEdit edit) {
        if (edit.getChangeAnnotations() == null) {
            return Map.of();
        }
        return edit.getChangeAnnotations().entrySet().stream()
                .filter(entry -> entry.getValue() != null
                        && Boolean.TRUE.equals(entry.getValue().getNeedsConfirmation())
                        && entry.getValue().getLabel() != null)
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    private static @Nullable String annotationId(@NotNull Either<TextEdit, SnippetTextEdit> textEdit) {
        return textEdit.isLeft() ? annotationId(textEdit.getLeft()) : textEdit.getRight().getAnnotationId();
    }

    private static @Nullable String annotationId(@NotNull TextEdit textEdit) {
        return textEdit instanceof AnnotatedTextEdit annotated ? annotated.getAnnotationId() : null;
    }

    private static @NotNull String uri(@NotNull ResourceOperation operation) {
        String uri = null;
        if (operation instanceof CreateFile createFile) {
            uri = createFile.getUri();
        } else if (operation instanceof RenameFile renameFile) {
            uri = renameFile.getOldUri();
        } else if (operation instanceof DeleteFile deleteFile) {
            uri = deleteFile.getUri();
        }
        return Objects.requireNonNullElse(uri, "");
    }
}
