/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.breakpoints;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.xdebugger.XDebugSessionListener;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.XSourcePosition;
import com.intellij.xdebugger.breakpoints.XLineBreakpoint;
import com.intellij.xdebugger.breakpoints.ui.XBreakpointCustomPropertiesPanel;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DAPDebugProcess;
import org.eclipse.lsp4j.debug.BreakpointLocation;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.concurrency.AsyncPromise;
import org.jetbrains.concurrency.Promise;
import org.jetbrains.concurrency.Promises;

import javax.swing.Icon;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Default Debug Adapter Protocol (DAP) breakpoint type.
 */
public class DAPBreakpointType extends DAPBreakpointTypeBase<DAPBreakpointProperties> {

    private static final String BREAKPOINT_ID = "dap-breakpoint";

    // How much of the code of a location the variant shows
    private static final int VARIANT_TEXT_LENGTH = 40;
    // How long the variants of a line wait for the locations that a DAP server gives, as long as the variable positions
    // of a debugger wait for a language server: a DAP server which doesn't answer leaves the breakpoint on the whole line
    private static final long BREAKPOINT_LOCATIONS_TIMEOUT_SECONDS = 2;

    // The locations of the lines that each running DAP session gave, which answer the synchronous variants, as IntelliJ
    // 2024.2's inline breakpoints ask for them: by file URL and line, for the version of the document they were given
    // for. A session's are forgotten when it stops, so that this type, which lives as long as the IDE, doesn't keep it.
    private final Map<DAPDebugProcess, Map<LineKey, Locations>> sessionLocations = new ConcurrentHashMap<>();

    private record LineKey(@NotNull String fileUrl, int line) {
    }

    private record Locations(long documentStamp, @NotNull List<DAPBreakpointLocationRange> ranges) {
    }

    public DAPBreakpointType() {
        super(BREAKPOINT_ID, DAPBundle.message("dap.breakpoints.title"));
    }

    @Override
    @Nullable
    public DAPBreakpointProperties createBreakpointProperties(@NotNull final VirtualFile file, final int line) {
        return new DAPBreakpointProperties();
    }

    @Override
    public @NotNull XBreakpointCustomPropertiesPanel<XLineBreakpoint<DAPBreakpointProperties>> createCustomPropertiesPanel(@NotNull Project project) {
        return new DAPBreakpointPropertiesPanel();
    }

    /**
     * Returns the variants of a breakpoint on the given line, as a running DAP session whose DAP server supports the
     * 'breakpointLocations' request gives its locations (#2110): the whole line, and each location, when there are two
     * or more. Without such a session, or with one location or none, there are no variants: a breakpoint is on the
     * whole line.
     */
    @Override
    public @NotNull Promise<List<? extends XLineBreakpointVariant>> computeVariantsAsync(@NotNull Project project,
                                                                                         @NotNull XSourcePosition position) {
        VirtualFile file = position.getFile();
        int line = position.getLine();
        // The text that the DAP server gives the locations for: an answer for an earlier one has other columns
        var document = ReadAction.compute(() -> FileDocumentManager.getInstance().getDocument(file));
        if (document == null) {
            return Promises.resolvedPromise(List.of());
        }
        long documentStamp = document.getModificationStamp();
        var promise = new AsyncPromise<List<? extends XLineBreakpointVariant>>();
        getBreakpointLocations(project, file, line).whenComplete((answer, error) -> {
            if (error != null || answer == null) {
                promise.setResult(List.of());
                return;
            }
            // The document is read off the thread of the answer
            ReadAction.nonBlocking(() -> {
                        var ranges = toRanges(document, documentStamp, line, answer.locations());
                        if (ranges != null) {
                            remember(answer.session(), new LineKey(file.getUrl(), line),
                                    new Locations(ranges.documentStamp(), ranges.ranges()));
                        }
                        return variants(position, ranges != null ? ranges.ranges() : List.of());
                    })
                    .submit(AppExecutorUtil.getAppExecutorService())
                    .onSuccess(promise::setResult)
                    .onError(e -> promise.setResult(List.of()));
        });
        return promise;
    }

    /**
     * Returns the variants of a breakpoint on the given line which a running DAP session gave for the current version of
     * the document, as {@link #computeVariantsAsync} asked for them, without asking the DAP server: IntelliJ 2024.2's
     * inline breakpoints ask for them synchronously.
     */
    @Override
    public @NotNull List<? extends XLineBreakpointVariant> computeVariants(@NotNull Project project,
                                                                            @NotNull XSourcePosition position) {
        var document = FileDocumentManager.getInstance().getCachedDocument(position.getFile());
        if (document == null) {
            return List.of();
        }
        var key = new LineKey(position.getFile().getUrl(), position.getLine());
        return sessionLocations.entrySet().stream()
                .filter(entry -> !entry.getKey().getSession().isStopped()
                        && entry.getKey().getSession().getProject() == project)
                .map(entry -> entry.getValue().get(key))
                .filter(locations -> locations != null && locations.documentStamp() == document.getModificationStamp())
                .findFirst()
                .map(locations -> variants(position, locations.ranges()))
                .orElse(List.of());
    }

    /**
     * Remembers the locations of a line that the given session gave, until it stops.
     */
    private void remember(@NotNull DAPDebugProcess session, @NotNull LineKey line, @NotNull Locations locations) {
        sessionLocations.computeIfAbsent(session, s -> {
            s.getSession().addSessionListener(new XDebugSessionListener() {
                @Override
                public void sessionStopped() {
                    sessionLocations.remove(s);
                }
            });
            return new ConcurrentHashMap<>();
        }).put(line, locations);
        // A session which stopped before its listener was added
        if (session.getSession().isStopped()) {
            sessionLocations.remove(session);
        }
    }

    @Override
    public boolean variantAndBreakpointMatch(@NotNull XLineBreakpoint<DAPBreakpointProperties> breakpoint,
                                             @NotNull XLineBreakpointVariant variant) {
        if (variant instanceof DAPLineBreakpointVariant dapVariant) {
            var properties = breakpoint.getProperties();
            return properties != null && properties.getColumn() == dapVariant.getColumn();
        }
        return super.variantAndBreakpointMatch(breakpoint, variant);
    }

    /**
     * Returns the range of the location of a breakpoint on one location of its line, where its inline icon shows, and
     * the whole line otherwise.
     */
    @Override
    public @Nullable TextRange getHighlightRange(@NotNull XLineBreakpoint<DAPBreakpointProperties> breakpoint) {
        var properties = breakpoint.getProperties();
        var position = breakpoint.getSourcePosition();
        if (properties == null || properties.getColumn() <= 0 || position == null) {
            return super.getHighlightRange(breakpoint);
        }
        var document = FileDocumentManager.getInstance().getDocument(position.getFile());
        if (document == null || position.getLine() >= document.getLineCount()) {
            return super.getHighlightRange(breakpoint);
        }
        int lineStart = document.getLineStartOffset(position.getLine());
        int lineLength = document.getLineEndOffset(position.getLine()) - lineStart;
        int start = properties.getColumn() - 1;
        if (start >= lineLength) {
            return super.getHighlightRange(breakpoint);
        }
        int end = properties.getEndColumn() - 1 > start ? Math.min(properties.getEndColumn() - 1, lineLength) : lineLength;
        return new TextRange(lineStart + start, lineStart + end);
    }

    /**
     * The locations of a line that a running DAP session gave, and that session.
     */
    private record SessionLocations(@NotNull DAPDebugProcess session, BreakpointLocation @NotNull [] locations) {
    }

    /**
     * Returns the locations of the given line that the first running DAP session which can ask gives, or null.
     */
    private static @NotNull CompletableFuture<@Nullable SessionLocations> getBreakpointLocations(@NotNull Project project,
                                                                                                @NotNull VirtualFile file,
                                                                                                int line) {
        var sessions = Arrays.stream(XDebuggerManager.getInstance(project).getDebugSessions())
                .filter(session -> !session.isStopped())
                .map(session -> session.getDebugProcess() instanceof DAPDebugProcess dap ? dap : null)
                .filter(Objects::nonNull)
                .toList();
        CompletableFuture<@Nullable SessionLocations> answer = CompletableFuture.completedFuture(null);
        for (var session : sessions) {
            // The first session whose DAP server gives locations, as a tree of sessions may have several that handle the file
            answer = answer.thenCompose(found -> found != null
                    ? CompletableFuture.completedFuture(found)
                    : session.getBreakpointLocations(file, line)
                    // A DAP server which doesn't answer is as one which gives no locations: the next one is asked
                    .orTimeout(BREAKPOINT_LOCATIONS_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .handle((locations, error) -> error == null && locations != null && locations.length > 0
                            ? new SessionLocations(session, locations) : null));
        }
        return answer;
    }

    private record Ranges(long documentStamp, @NotNull List<DAPBreakpointLocationRange> ranges) {
    }

    /**
     * Returns the location ranges of the given line of the document, or null when it no longer has the line, or has
     * changed since the locations were asked for: their columns are then those of an earlier text.
     */
    private static @Nullable Ranges toRanges(@NotNull Document document, long documentStamp, int line,
                                             BreakpointLocation @NotNull [] locations) {
        if (document.getModificationStamp() != documentStamp || line >= document.getLineCount()) {
            return null;
        }
        int lineStart = document.getLineStartOffset(line);
        var lineText = document.getImmutableCharSequence().subSequence(lineStart, document.getLineEndOffset(line));
        return new Ranges(document.getModificationStamp(), DAPBreakpointLocationRange.of(locations, line + 1, lineStart, lineText));
    }

    private @NotNull List<XLineBreakpointVariant> variants(@NotNull XSourcePosition position,
                                                           @NotNull List<DAPBreakpointLocationRange> ranges) {
        if (ranges.isEmpty()) {
            return List.of();
        }
        var variants = new ArrayList<XLineBreakpointVariant>();
        variants.add(new DAPLineBreakpointVariant(position, null));
        ranges.forEach(range -> variants.add(new DAPLineBreakpointVariant(position, range)));
        return variants;
    }

    /**
     * A variant of a DAP breakpoint: on the whole line, or on one location of it.
     */
    private class DAPLineBreakpointVariant extends XLineBreakpointVariant {

        private final @NotNull XSourcePosition position;
        private final @Nullable DAPBreakpointLocationRange location;

        DAPLineBreakpointVariant(@NotNull XSourcePosition position, @Nullable DAPBreakpointLocationRange location) {
            this.position = position;
            this.location = location;
        }

        int getColumn() {
            return location != null ? location.column() : 0;
        }

        @Override
        public @NotNull String getText() {
            return location != null
                    ? StringUtil.shortenTextWithEllipsis(location.text().strip(), VARIANT_TEXT_LENGTH, 0)
                    : DAPBundle.message("dap.breakpoints.variant.line");
        }

        @Override
        public @Nullable Icon getIcon() {
            return getEnabledIcon();
        }

        @Override
        public @Nullable TextRange getHighlightRange() {
            return location != null ? location.range() : null;
        }

        @Override
        public @NotNull DAPBreakpointProperties createProperties() {
            var properties = new DAPBreakpointProperties();
            if (location != null) {
                properties.setColumn(location.column());
                properties.setEndColumn(location.endColumn());
            }
            return properties;
        }

        @Override
        public String toString() {
            return getText() + " at " + position.getFile().getName() + ":" + (position.getLine() + 1)
                    + (location != null ? ":" + location.column() : "");
        }
    }
}
