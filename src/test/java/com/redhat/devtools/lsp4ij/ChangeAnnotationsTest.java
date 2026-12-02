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

import com.google.gson.Gson;
import com.intellij.openapi.application.WriteAction;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.internal.capabilities.ClientCapabilitiesFactory;
import org.eclipse.lsp4j.AnnotatedTextEdit;
import org.eclipse.lsp4j.ChangeAnnotation;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.RenameFile;
import org.eclipse.lsp4j.ResourceOperation;
import org.eclipse.lsp4j.SnippetTextEdit;
import org.eclipse.lsp4j.TextDocumentEdit;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier;
import org.eclipse.lsp4j.WorkspaceEdit;
import org.eclipse.lsp4j.jsonrpc.json.MessageJsonHandler;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.jsonrpc.services.ServiceEndpoints;
import org.eclipse.lsp4j.services.LanguageServer;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The change annotations of a workspace edit (#2246): a text edit's annotation ID is read, the changes whose annotation
 * needs confirmation are grouped by label, and those the user doesn't check are left out.
 */
public class ChangeAnnotationsTest extends BasePlatformTestCase {

    private static final String OUTSIDE = "Edit outside of the workspace";

    public void testLSP4IJSaysItHonorsChangeAnnotations() {
        var capabilities = ClientCapabilitiesFactory.create(null);
        assertEquals("the changes are confirmed by label", Boolean.TRUE,
                capabilities.getWorkspace().getWorkspaceEdit().getChangeAnnotationSupport().getGroupsOnLabel());
        assertEquals(Boolean.TRUE, capabilities.getTextDocument().getRename().getHonorsChangeAnnotations());
        assertEquals(Boolean.TRUE, capabilities.getTextDocument().getCodeAction().getHonorsChangeAnnotations());
    }

    public void testATextEditWithAnAnnotationIdIsReadAsAnAnnotatedTextEdit() {
        // language=JSON
        String json = """
                {
                  "documentChanges": [
                    {
                      "textDocument": { "uri": "file:///lib/a.rs", "version": null },
                      "edits": [
                        { "range": { "start": { "line": 0, "character": 0 }, "end": { "line": 0, "character": 3 } }, "newText": "bar", "annotationId": "outside" },
                        { "range": { "start": { "line": 1, "character": 0 }, "end": { "line": 1, "character": 3 } }, "newText": "baz" },
                        { "range": { "start": { "line": 2, "character": 0 }, "end": { "line": 2, "character": 0 } }, "snippet": { "kind": "snippet", "value": "x$0" }, "annotationId": "outside" }
                      ]
                    }
                  ],
                  "changeAnnotations": { "outside": { "label": "Edit outside of the workspace", "needsConfirmation": true } }
                }""";

        var edit = launcherGson().fromJson(json, WorkspaceEdit.class);

        var edits = edit.getDocumentChanges().get(0).getLeft().getEdits();
        assertInstanceOf(edits.get(0).getLeft(), AnnotatedTextEdit.class);
        assertEquals("outside", ((AnnotatedTextEdit) edits.get(0).getLeft()).getAnnotationId());
        assertFalse("an edit without an annotation ID stays a text edit", edits.get(1).getLeft() instanceof AnnotatedTextEdit);
        assertEquals("outside", edits.get(2).getRight().getAnnotationId());
        assertTrue(ChangeAnnotations.needsConfirmation(edit));
        assertFalse("LSP4J alone leaves the annotation ID out",
                JSONUtils.getLsp4jGson().fromJson(json, WorkspaceEdit.class)
                        .getDocumentChanges().get(0).getLeft().getEdits().get(0).getLeft() instanceof AnnotatedTextEdit);

        var written = launcherGson().fromJson(launcherGson().toJson(edit), WorkspaceEdit.class);
        assertEquals("an annotated text edit is written with its annotation ID", "outside",
                ((AnnotatedTextEdit) written.getDocumentChanges().get(0).getLeft().getEdits().get(0).getLeft()).getAnnotationId());
    }

    public void testOnlyAChangeWithAnAnnotationThatNeedsConfirmationNeedsConfirmation() {
        assertFalse(ChangeAnnotations.needsConfirmation(edit(Map.of("label", annotation("Label", false)),
                textDocumentEdit("file:///a.rs", annotated("label"), plain()))));
        assertFalse("an annotation that no change refers to", ChangeAnnotations.needsConfirmation(
                edit(Map.of("outside", annotation(OUTSIDE, true)), textDocumentEdit("file:///a.rs", plain()))));
        assertFalse("an annotation ID that the edit doesn't have", ChangeAnnotations.needsConfirmation(
                edit(Map.of(), textDocumentEdit("file:///a.rs", annotated("outside")))));
        assertTrue(ChangeAnnotations.needsConfirmation(
                edit(Map.of("outside", annotation(OUTSIDE, true)), renameFile("file:///lib/b.rs", "outside"))));
    }

    public void testTheChangesToConfirmAreGroupedByLabel() {
        var outside = annotation(OUTSIDE, true);
        outside.setDescription("The file is in a dependency");
        var edit = edit(Map.of("1", annotation(OUTSIDE, true), "2", outside, "3", annotation("Generated", true),
                        "4", annotation("Imports", false)),
                textDocumentEdit("file:///lib/a.rs", annotated("1"), annotated("4"), plain()),
                textDocumentEdit("file:///gen/c.rs", annotated("3")),
                renameFile("file:///lib/b%20c.rs", "2"));

        var groups = ChangeAnnotations.getGroups(List.of(edit));

        assertEquals(List.of(
                        new ChangeAnnotations.Group(OUTSIDE, "The file is in a dependency", 2, List.of("a.rs", "b c.rs")),
                        new ChangeAnnotations.Group("Generated", null, 1, List.of("c.rs"))),
                groups);
    }

    public void testTheEditOfALanguageServerWithoutChangeAnnotationsIsGroupedWithTheOthers() {
        // As in a rename by two language servers, one of which annotates its changes
        var annotated = edit(Map.of("1", annotation(OUTSIDE, true)), textDocumentEdit("file:///lib/a.rs", annotated("1")));
        var plain = new WorkspaceEdit(new ArrayList<>(List.of(textDocumentEdit("file:///src/b.rs", plain()))));

        var groups = ChangeAnnotations.getGroups(List.of(annotated, plain));

        assertEquals(List.of(new ChangeAnnotations.Group(OUTSIDE, null, 1, List.of("a.rs"))), groups);
    }

    public void testTheChangesOfALabelThatTheUserDoesntCheckAreLeftOut() {
        var edit = edit(Map.of("1", annotation(OUTSIDE, true), "2", annotation(OUTSIDE, true),
                        "3", annotation("Generated", true), "4", annotation("Imports", false)),
                textDocumentEdit("file:///src/a.rs", annotated("1"), annotated("4"), annotated("unknown"), plain()),
                textDocumentEdit("file:///lib/b.rs", annotated("2")),
                textDocumentEdit("file:///gen/c.rs", annotated("3")),
                renameFile("file:///lib/d.rs", "2"));
        edit.setChanges(Map.of("file:///lib/e.rs", new ArrayList<>(List.of(annotated("1").getLeft(), plain().getLeft()))));

        var without = ChangeAnnotations.without(edit, Set.of(OUTSIDE));

        var documentChanges = without.getDocumentChanges();
        assertEquals("the text document edit of b.rs, and the renaming of d.rs, are left out", 2, documentChanges.size());
        assertEquals("an annotation that doesn't need confirmation, an unknown one and none are kept",
                List.of("4", "unknown", "-"), annotationIds(documentChanges.get(0).getLeft()));
        assertEquals("file:///gen/c.rs", documentChanges.get(1).getLeft().getTextDocument().getUri());
        assertEquals(1, without.getChanges().get("file:///lib/e.rs").size());
        assertSame(edit.getChangeAnnotations(), without.getChangeAnnotations());
        assertSame("nothing to leave out", edit, ChangeAnnotations.without(edit, Set.of("Imports")));
        assertEquals("where the user can't be asked, all the changes to confirm are left out", List.of("4", "unknown", "-"),
                annotationIds(ChangeAnnotations.withoutChangesToConfirm(edit).getDocumentChanges().get(0).getLeft()));
        assertEquals(1, ChangeAnnotations.withoutChangesToConfirm(edit).getDocumentChanges().size());
    }

    public void testTheUserConfirmsTheChangesOfEachLabel() {
        var edit = edit(Map.of("1", annotation(OUTSIDE, true), "2", annotation("Generated", true)),
                textDocumentEdit("file:///src/a.rs", annotated("1"), annotated("2"), plain()));
        var plain = edit(Map.of(), textDocumentEdit("file:///src/a.rs", plain()));
        var asked = new ArrayList<List<ChangeAnnotations.Group>>();
        var answer = new AtomicReference<Set<String>>(Set.of(OUTSIDE, "Generated"));
        ChangeAnnotations.setConfirmer((project, title, groups) -> {
            asked.add(groups);
            return answer.get();
        }, getTestRootDisposable());

        assertSame("all checked", edit, ChangeAnnotations.confirm(getProject(), "Rename", edit));
        assertEquals(List.of(OUTSIDE, "Generated"), asked.get(0).stream().map(ChangeAnnotations.Group::label).toList());

        answer.set(Set.of("Generated"));
        assertEquals(List.of("2", "-"), annotationIds(ChangeAnnotations.confirm(getProject(), "Rename", edit)
                .getDocumentChanges().get(0).getLeft()));

        answer.set(null);
        assertNull("Cancel", ChangeAnnotations.confirm(getProject(), "Rename", edit));

        asked.clear();
        assertSame(plain, ChangeAnnotations.confirm(getProject(), "Rename", plain));
        assertEmpty("an edit without changes to confirm doesn't ask", asked);
    }

    public void testInAWriteActionTheChangesToConfirmAreLeftOutWithoutAsking() {
        var edit = edit(Map.of("1", annotation(OUTSIDE, true)),
                textDocumentEdit("file:///src/a.rs", annotated("1"), plain()));
        ChangeAnnotations.setConfirmer((project, title, groups) -> {
            fail("a dialog doesn't open in a write action");
            return null;
        }, getTestRootDisposable());

        var confirmed = WriteAction.compute(() -> ChangeAnnotations.confirm(getProject(), null, edit));

        assertEquals(List.of("-"), annotationIds(confirmed.getDocumentChanges().get(0).getLeft()));
    }

    private static @NotNull Gson launcherGson() {
        return new MessageJsonHandler(ServiceEndpoints.getSupportedMethods(LanguageServer.class),
                JSONUtils::configureCompatibilityAdapters).getGson();
    }

    private static @NotNull List<String> annotationIds(@NotNull TextDocumentEdit textDocumentEdit) {
        return textDocumentEdit.getEdits().stream()
                .map(edit -> edit.isRight() ? edit.getRight().getAnnotationId()
                        : edit.getLeft() instanceof AnnotatedTextEdit annotated ? annotated.getAnnotationId() : "-")
                .toList();
    }

    private static @NotNull ChangeAnnotation annotation(@NotNull String label, boolean needsConfirmation) {
        var annotation = new ChangeAnnotation(label);
        annotation.setNeedsConfirmation(needsConfirmation);
        return annotation;
    }

    @SafeVarargs
    private static @NotNull WorkspaceEdit edit(@NotNull Map<String, ChangeAnnotation> annotations,
                                               @NotNull Either<TextDocumentEdit, ResourceOperation>... changes) {
        var edit = new WorkspaceEdit(new ArrayList<>(List.of(changes)));
        edit.setChangeAnnotations(annotations);
        return edit;
    }

    @SafeVarargs
    private static @NotNull Either<TextDocumentEdit, ResourceOperation> textDocumentEdit(
            @NotNull String uri, @NotNull Either<TextEdit, SnippetTextEdit>... edits) {
        return Either.forLeft(new TextDocumentEdit(new VersionedTextDocumentIdentifier(uri, null), new ArrayList<>(List.of(edits))));
    }

    private static @NotNull Either<TextDocumentEdit, ResourceOperation> renameFile(@NotNull String oldUri,
                                                                                @NotNull String annotationId) {
        var renameFile = new RenameFile(oldUri, oldUri + ".old");
        renameFile.setAnnotationId(annotationId);
        return Either.forRight(renameFile);
    }

    private static @NotNull Either<TextEdit, SnippetTextEdit> annotated(@NotNull String annotationId) {
        return Either.forLeft(new AnnotatedTextEdit(range(), "x", annotationId));
    }

    private static @NotNull Either<TextEdit, SnippetTextEdit> plain() {
        return Either.forLeft(new TextEdit(range(), "y"));
    }

    private static @NotNull Range range() {
        return new Range(new Position(0, 0), new Position(0, 0));
    }
}
