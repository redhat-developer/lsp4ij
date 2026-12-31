/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.breakpoints;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XExpression;
import com.intellij.xdebugger.XSourcePosition;
import com.intellij.xdebugger.breakpoints.SuspendPolicy;
import com.intellij.xdebugger.breakpoints.XBreakpoint;
import com.intellij.xdebugger.breakpoints.XBreakpointType;
import com.intellij.xdebugger.breakpoints.XLineBreakpoint;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DAPErrors;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptor;
import com.redhat.devtools.lsp4ij.internal.CompletableFutures;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import org.eclipse.lsp4j.debug.*;
import org.eclipse.lsp4j.debug.services.IDebugProtocolServer;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import static com.redhat.devtools.lsp4ij.dap.DAPIJUtils.*;

/**
 * Abstract Debug Adapter Protocol (DAP) breakpoint handler.
 */
public abstract class DAPBreakpointHandlerBase<B extends XBreakpoint<?>> extends BreakpointHandlerBase<B> {

    private static final Logger LOGGER = LoggerFactory.getLogger(DAPBreakpointHandlerBase.class);

    private static final SourceBreakpoint[] EMPTY_SOURCE_BREAKPOINTS = new SourceBreakpoint[0];

    private final @NotNull DAPExceptionBreakpointsPanel exceptionBreakpointsPanel;
    private final Set<B> shadowedBreakpoints = ConcurrentHashMap.newKeySet();
    // The sources which have breakpoints in the debug adapter, with a token of their latest 'setBreakpoints' request.
    // A cleared source stays until its clear succeeded, so that a failed clear is sent again.
    private final Map<Source, Object> sentSources = new ConcurrentHashMap<>();
    // The token of the latest 'setBreakpoints' request of each DAP server for each source. Each server answers its own
    // requests: a request to one server must not make the pending answer of another one stale, as when a session of a
    // tree starts while the request of another session is not answered yet.
    private final Map<ServerSource, Object> latestRequests = new ConcurrentHashMap<>();

    public DAPBreakpointHandlerBase(@NotNull Class<? extends XBreakpointType<B, ?>> breakpointTypeClass,
                                    @NotNull XDebugSession debugSession,
                                    @NotNull DebugAdapterDescriptor debugAdapterDescriptor,
                                    @NotNull Project project) {
        super(breakpointTypeClass, debugSession, debugAdapterDescriptor, project);
        this.exceptionBreakpointsPanel = new DAPExceptionBreakpointsPanel(this);
    }

    /**
     * Returns whether this target can install the given breakpoint.
     *
     * @param breakpoint breakpoint to consider
     * @return whether this target can install the given breakpoint
     */
    @Override
    public boolean supportsBreakpoint(B breakpoint) {
        if (!supportsBreakpointType(breakpoint)) {
            return false;
        }

        XSourcePosition sourcePosition = BreakpointPositions.of(breakpoint);
        if (sourcePosition == null) {
            return false;
        }
        return debugAdapterDescriptor.isDebuggableFile(sourcePosition.getFile(), project);
    }

    private static @NotNull SetBreakpointsArguments createSetBreakpointsArguments(@NotNull Source source,
                                                                                  @NotNull List<SourceBreakpoint> sourceBreakpoints) {
        int[] lines = sourceBreakpoints
                .stream()
                .mapToInt(SourceBreakpoint::getLine)
                .toArray();

        final var arguments = new SetBreakpointsArguments();
        arguments.setSource(source);
        arguments.setLines(lines);
        arguments.setBreakpoints(sourceBreakpoints.toArray(EMPTY_SOURCE_BREAKPOINTS));
        arguments.setSourceModified(false);
        return arguments;
    }

    private static void addSourceBreakpoint(@NotNull XSourcePosition sourcePosition,
                                            int column,
                                            @Nullable XExpression conditionExpression,
                                            @Nullable String hitCondition,
                                            @Nullable String logMessage,
                                            @NotNull Map<Source, List<SourceBreakpoint>> targetBreakpoints) {
        Source source = toDAPSource(sourcePosition);
        int lineNumber = getLineNumber(sourcePosition);
        SourceBreakpoint sourceBreakpoint = new SourceBreakpoint();
        sourceBreakpoint.setLine(lineNumber);
        if (column > 0) {
            // A breakpoint on one location of the line, which the DAP server gave with 'breakpointLocations' (#2110)
            sourceBreakpoint.setColumn(column);
        }
        if (conditionExpression != null) {
            // Breakpoint with condition
            sourceBreakpoint.setCondition(conditionExpression.getExpression());
        }
        if (hitCondition != null) {
            // Breakpoint with hit condition
            sourceBreakpoint.setHitCondition(hitCondition);
        }
        if (logMessage != null) {
            // Logpoint: the debug adapter logs the message instead of stopping
            sourceBreakpoint.setLogMessage(logMessage);
        }
        List<SourceBreakpoint> sourceBreakpoints = targetBreakpoints
                .computeIfAbsent(source, s -> new ArrayList<>());
        sourceBreakpoints.add(sourceBreakpoint);
    }

    /**
     * Returns the column of a DAP breakpoint on one location of its line, and 0 for one on the whole line, as every
     * other breakpoint is.
     *
     * @param breakpoint the IntelliJ breakpoint.
     * @return the column of the breakpoint, and 0 for the whole line.
     */
    static int getColumn(@NotNull XBreakpoint<?> breakpoint) {
        return breakpoint.getProperties() instanceof DAPBreakpointProperties properties ? properties.getColumn() : 0;
    }

    /**
     * Returns the hit condition of a DAP breakpoint, and null if it has none.
     *
     * @param breakpoint the IntelliJ breakpoint.
     * @return the hit condition of a DAP breakpoint, and null if it has none.
     */
    @ApiStatus.Internal
    @Override
    protected @Nullable String getHitCondition(@NotNull B breakpoint) {
        if (breakpoint.getProperties() instanceof DAPBreakpointProperties properties
                && StringUtils.isNotBlank(properties.getHitCondition())) {
            return properties.getHitCondition();
        }
        return null;
    }

    /**
     * Returns the DAP log message of a breakpoint which doesn't suspend, and null otherwise.
     * <p>
     * For such a breakpoint, IntelliJ logs "Breakpoint reached" and the value of the "Evaluate and log" expression.
     * As a DAP logpoint, the debug adapter logs them without stopping, with the expression in braces to be
     * interpolated. A debug adapter which doesn't support logpoints ignores the message and stops: the client then
     * evaluates the expression, logs and resumes.
     * <p>
     * A breakpoint which logs what a logpoint can't is not sent as a logpoint: the debug adapter stops, and IntelliJ
     * logs and resumes. That is a breakpoint which logs its stack trace, as a logpoint never stops, and one whose
     * "Evaluate and log" expression contains braces, as DAP interpolates the text in braces and defines no escaping.
     *
     * @param breakpoint the IntelliJ breakpoint.
     * @return the DAP log message of a breakpoint which doesn't suspend, and null otherwise.
     */
    static @Nullable String getLogMessage(@NotNull XBreakpoint<?> breakpoint) {
        if (breakpoint.getSuspendPolicy() != SuspendPolicy.NONE || breakpoint.isLogStack()) {
            return null;
        }
        XExpression logExpression = breakpoint.getLogExpressionObject();
        String expression = logExpression != null && StringUtils.isNotBlank(logExpression.getExpression())
                ? logExpression.getExpression()
                : null;
        if (expression != null && (expression.indexOf('{') != -1 || expression.indexOf('}') != -1)) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        XSourcePosition sourcePosition = BreakpointPositions.of(breakpoint);
        if (breakpoint.isLogMessage() && sourcePosition != null) {
            parts.add("Breakpoint reached at " + sourcePosition.getFile().getName() + ":" + getLineNumber(sourcePosition));
        }
        if (expression != null) {
            parts.add("{" + expression + "}");
        }
        return parts.isEmpty() ? null : String.join("\n", parts);
    }

    /**
     * Returns true if the given breakpoint is sent as a logpoint, which a debug adapter that supports logpoints logs
     * without stopping: a breakpoint which doesn't suspend, logs a message or the value of an expression, and logs
     * nothing that a logpoint can't (see {@link #getLogMessage}).
     *
     * @param breakpoint the IntelliJ breakpoint.
     * @return true if the breakpoint is sent as a logpoint, and false otherwise.
     */
    public static boolean isSentAsLogpoint(@NotNull XBreakpoint<?> breakpoint) {
        return getLogMessage(breakpoint) != null;
    }

    private static @NotNull Source toDAPSource(@NotNull XSourcePosition sourcePosition) {
        Source source = new Source();
        source.setPath(getFilePath(sourcePosition.getFile()));
        source.setName(getFileName(sourcePosition.getFile()));
        return source;
    }

    private static int getLineNumber(@NotNull XSourcePosition sourcePosition) {
        return sourcePosition.getLine() + 1;
    }

    @Override
    protected @NotNull CompletableFuture<@Nullable Void> doSendBreakpoints(@Nullable IDebugProtocolServer debugProtocolServer,
                                                                           @Nullable TemporaryBreakpoint temporaryBreakpoint) {
        // Convert list of IJ XBreakpoint -> LSP SourceBreakpoint
        Map<Source, List<SourceBreakpoint>> targetBreakpoints = new HashMap<>();
        // The IJ breakpoint of each source breakpoint, in the same order, and null for the temporary breakpoint
        Map<Source, List<@Nullable B>> targetIJBreakpoints = new HashMap<>();
        Set<LineLocation> dapBreakpointLines = getDAPBreakpointLines();
        for (B breakpoint : breakpoints) {
            var sourcePosition = BreakpointPositions.of(breakpoint);
            if (sourcePosition != null && !isShadowed(breakpoint, dapBreakpointLines)) {
                addSourceBreakpoint(sourcePosition, getColumn(breakpoint), breakpoint.getConditionExpression(), getHitCondition(breakpoint), getLogMessage(breakpoint), targetBreakpoints);
                targetIJBreakpoints.computeIfAbsent(toDAPSource(sourcePosition), s -> new ArrayList<>()).add(breakpoint);
            }
        }

        // The registered temporary breakpoint, as of "Run to Cursor", stays in each request for its source
        XSourcePosition registered = getRegisteredTemporaryBreakpoint();
        if (registered != null) {
            addSourceBreakpoint(registered, 0, null, null, null, targetBreakpoints);
            targetIJBreakpoints.computeIfAbsent(toDAPSource(registered), s -> new ArrayList<>()).add(null);
        }

        if (temporaryBreakpoint != null) {
            if (temporaryBreakpoint.add()) {
                addSourceBreakpoint(temporaryBreakpoint.sourcePosition(), 0, null, null, null, targetBreakpoints);
                targetIJBreakpoints.computeIfAbsent(toDAPSource(temporaryBreakpoint.sourcePosition()), s -> new ArrayList<>()).add(null);
            } else {
                // Removed IntelliJ breakpoint
                // Create a Source with empty source breakpoints if it doesn't exist,
                // in order to disable removed breakpoint
                // if the source contained only this breakpoint.
                Source source = toDAPSource(temporaryBreakpoint.sourcePosition());
                targetBreakpoints
                        .computeIfAbsent(source, s -> new ArrayList<>());
            }
        }

        // Also send the sources which had breakpoints and have none anymore, so that they are cleared even when
        // the removed breakpoint doesn't know its old source (ex: its file was moved or renamed)
        for (Source source : sentSources.keySet()) {
            targetBreakpoints.computeIfAbsent(source, s -> new ArrayList<>());
        }

        final var setBreakpointsFutures = new ArrayList<CompletableFuture<Void>>();
        for (Iterator<Map.Entry<Source, List<SourceBreakpoint>>> iterator = targetBreakpoints.entrySet()
                .iterator(); iterator.hasNext(); ) {
            Map.Entry<Source, List<SourceBreakpoint>> entry = iterator.next();

            Source source = entry.getKey();
            List<SourceBreakpoint> sourceBreakpoints = entry.getValue();

            // Call 'setBreakpoints' DAP request for each Source keys.
            final var arguments = createSetBreakpointsArguments(source, sourceBreakpoints);
            List<@Nullable B> ijBreakpoints = targetIJBreakpoints.getOrDefault(source, List.of());
            // A later request for this source replaces the token: of each DAP server it is sent to, so that the
            // response of an earlier request of that server is not applied anymore, and of the source, so that the
            // response of an earlier clear cannot stop tracking it
            final var token = new Object();
            sentSources.put(source, token);
            final var sourceFutures = new ArrayList<CompletableFuture<Void>>();
            if (debugProtocolServer != null) {
                // Call 'setBreakpoints' DAP request for each Source keys
                // and the given debug protocol server
                latestRequests.put(new ServerSource(debugProtocolServer, source), token);
                sourceFutures.add(setBreakpoints(debugProtocolServer, arguments, ijBreakpoints, token));
            } else {
                // Call 'setBreakpoints' DAP request for each Source keys
                // for each registered debug protocol server
                for (var server : debugProtocolServers) {
                    latestRequests.put(new ServerSource(server, source), token);
                    sourceFutures.add(setBreakpoints(server, arguments, ijBreakpoints, token));
                }
            }
            setBreakpointsFutures.addAll(sourceFutures);

            if (sourceBreakpoints.isEmpty()) {
                iterator.remove();
                // Once the adapter accepted that there are no breakpoints for a source file, we can stop
                // tracking that file
                CompletableFuture.allOf(sourceFutures.toArray(EMPTY_COMPLETABLE_FUTURES))
                        .thenRun(() -> sentSources.remove(source, token));
            }
        }
        // A refused request fails the start of a debug session at once, without the answers for the other files (#2939)
        return CompletableFutures.allOfOrFirstFailure(setBreakpointsFutures);
    }

    /**
     * Sends the 'setBreakpoints' request, and gives each IJ breakpoint the id of its DAP breakpoint.
     *
     * @param debugProtocolServer the DAP server.
     * @param arguments           the 'setBreakpoints' arguments.
     * @param ijBreakpoints       the IJ breakpoint of each source breakpoint of the arguments, in the same order, and
     *                            null for the temporary breakpoint.
     * @param token               the token of the request in {@link #latestRequests}.
     * @return the future.
     */
    private CompletableFuture<Void> setBreakpoints(@NotNull IDebugProtocolServer debugProtocolServer,
                                                   @NotNull SetBreakpointsArguments arguments,
                                                   @NotNull List<@Nullable B> ijBreakpoints,
                                                   @NotNull Object token) {
        CompletableFuture<SetBreakpointsResponse> future = debugProtocolServer.setBreakpoints(arguments);
        return future
                .whenComplete((response, error) -> {
                    if (error != null) {
                        // The future still fails, as a refusal ends the start of a debug session (#2939)
                        inTurn(() -> {
                            applyRefusal(debugProtocolServer, arguments, ijBreakpoints, token, error);
                            return null;
                        });
                    }
                })
                .thenAccept(response -> {
                    var breakpoints = response.getBreakpoints();
                    if (breakpoints == null) {
                        return;
                    }
                    inTurn(() -> {
                        applyAnswer(debugProtocolServer, arguments, ijBreakpoints, token, breakpoints);
                        return null;
                    });
                });
    }

    /**
     * Shows the IJ breakpoints of the given refused request as invalid, with the message of the DAP server, unless a
     * later request replaced it (see {@link #applyAnswer}). During a session, nothing else says that the DAP server
     * refused them (#3029).
     */
    private void applyRefusal(@NotNull IDebugProtocolServer debugProtocolServer,
                              @NotNull SetBreakpointsArguments arguments,
                              @NotNull List<@Nullable B> ijBreakpoints,
                              @NotNull Object token,
                              @NotNull Throwable error) {
        if (isReplaced(debugProtocolServer, arguments, token)) {
            return;
        }
        String message = DAPErrors.getMessage(error);
        LOGGER.warn("The debug adapter refused the breakpoints of '{}': {}", arguments.getSource().getPath(), message);
        updateBreakpointsOfFailedRequest(debugProtocolServer, ijBreakpoints.stream()
                .filter(breakpoint -> breakpoint != null && !shadowedBreakpoints.contains(breakpoint))
                .toList(), message);
    }

    /**
     * Returns true if a later request of the given DAP server for the same source replaced the one with the given
     * token: its breakpoints may have changed or moved to another source since, so the answer to the older one must
     * not override the state of the later one.
     */
    private boolean isReplaced(@NotNull IDebugProtocolServer debugProtocolServer,
                               @NotNull SetBreakpointsArguments arguments,
                               @NotNull Object token) {
        return latestRequests.get(new ServerSource(debugProtocolServer, arguments.getSource())) != token;
    }

    /**
     * Gives each IJ breakpoint the id, the line and the status of its DAP breakpoint of the given answer, unless a
     * later request replaced its request. The token of a source is replaced while sending the breakpoints: as that and
     * this take turns, an older answer doesn't write after a newer one.
     *
     * @param debugProtocolServer the DAP server which answered.
     * @param arguments           the 'setBreakpoints' arguments of the request.
     * @param ijBreakpoints       the IJ breakpoint of each source breakpoint of the arguments, in the same order, and
     *                            null for the temporary breakpoint.
     * @param token               the token of the request in {@link #latestRequests}.
     * @param breakpoints         the DAP breakpoints of the answer.
     */
    private void applyAnswer(@NotNull IDebugProtocolServer debugProtocolServer,
                             @NotNull SetBreakpointsArguments arguments,
                             @NotNull List<@Nullable B> ijBreakpoints,
                             @NotNull Object token,
                             @NotNull Breakpoint @NotNull [] breakpoints) {
        if (isReplaced(debugProtocolServer, arguments, token)) {
            return;
        }
        for (int i = 0; i < breakpoints.length; i++) {
            Breakpoint breakpointResponse = breakpoints[i];
            B ijBreakpoint;
            if (breakpoints.length == ijBreakpoints.size()) {
                // The response has a breakpoint per source breakpoint, in the same order: when two are on the same
                // line, such as a breakpoint and the temporary breakpoint, each keeps its own id
                ijBreakpoint = ijBreakpoints.get(i);
            } else {
                ijBreakpoint = findBreakpoint(breakpointResponse, arguments, i);
            }
            // A native breakpoint shadowed since the request was sent is not sent anymore: a late response must not
            // give it back the DAP id it had
            if (ijBreakpoint != null && !shadowedBreakpoints.contains(ijBreakpoint)) {
                setBreakpointId(debugProtocolServer, ijBreakpoint, breakpointResponse.getId());
                // Forget a line which an earlier response reported, when this one reports none
                setBreakpointLine(debugProtocolServer, ijBreakpoint, breakpointResponse.getLine());
                updateBreakpoint(debugProtocolServer, breakpointResponse, ijBreakpoint);
            }
        }
    }

    /**
     * A forwarded native line breakpoint and a DAP breakpoint can be on the same line. Only the DAP
     * breakpoint is sent: two breakpoints at one location with different settings (condition, log,
     * suspend policy) cannot be merged without silently dropping one of them, and the DAP protocol
     * leaves it to each debug adapter how it handles duplicates. The native breakpoint is shown as
     * inactive for this debug session only, with the icon IntelliJ uses for a breakpoint which is
     * inactive because of another breakpoint; it stays enabled and keeps working with the language's
     * own debugger.
     */
    @Override
    protected void onBreakpointsChanged(@NotNull B breakpoint) {
        // Check all breakpoints, not only the changed line: when a breakpoint moves to another line,
        // IntelliJ unregisters it with its new position, so the old line is not known anymore.
        Set<LineLocation> dapBreakpointLines = getDAPBreakpointLines();
        for (B candidate : breakpoints) {
            updateShadowedPresentation(candidate, isShadowed(candidate, dapBreakpointLines));
        }
        if (!breakpoints.contains(breakpoint)) {
            updateShadowedPresentation(breakpoint, false);
        }
    }

    private void updateShadowedPresentation(@NotNull B breakpoint, boolean shadowed) {
        if (!(breakpoint instanceof XLineBreakpoint<?> lineBreakpoint)) {
            return;
        }
        if (shadowed) {
            if (shadowedBreakpoints.add(breakpoint)) {
                // The breakpoint is not sent anymore: forget what the DAP servers answered for it before
                forgetAnswers(breakpoint);
                // Not an error: the inactive dependent icon instead of the invalid one
                show(() -> updateBreakpointPresentation(breakpoint,
                        lineBreakpoint.getType().getInactiveDependentIcon(),
                        DAPBundle.message("dap.breakpoints.shadowed")));
            }
        } else if (shadowedBreakpoints.remove(breakpoint)) {
            // Reset the presentation; the response of the debug adapter updates it when the breakpoint is sent
            show(() -> updateBreakpointPresentation(breakpoint, null, null));
        }
    }

    /**
     * Returns true if the given breakpoint is a native line breakpoint with a DAP breakpoint on the same line.
     *
     * @param breakpoint the breakpoint.
     * @return true if the given breakpoint is a native line breakpoint with a DAP breakpoint on the same line.
     */
    boolean isShadowed(@NotNull B breakpoint) {
        return isShadowed(breakpoint, getDAPBreakpointLines());
    }

    /**
     * Returns true if the given breakpoint is a native line breakpoint on one of the given DAP breakpoint lines.
     * <p>
     * The DAP breakpoint lines are collected once by the caller (see {@link #getDAPBreakpointLines()}), so that
     * checking all breakpoints stays linear instead of scanning all breakpoints for each of them.
     *
     * @param breakpoint         the breakpoint.
     * @param dapBreakpointLines the lines of the DAP breakpoints.
     * @return true if the given breakpoint is a native line breakpoint on one of the given DAP breakpoint lines.
     */
    private static boolean isShadowed(@NotNull XBreakpoint<?> breakpoint,
                                      @NotNull Set<LineLocation> dapBreakpointLines) {
        if (breakpoint.getType() instanceof DAPBreakpointTypeBase<?> || dapBreakpointLines.isEmpty()) {
            return false;
        }
        XSourcePosition position = BreakpointPositions.of(breakpoint);
        return position != null && dapBreakpointLines.contains(new LineLocation(position.getFile(), position.getLine()));
    }

    /**
     * Returns the file and line of each DAP breakpoint.
     *
     * @return the file and line of each DAP breakpoint.
     */
    private @NotNull Set<LineLocation> getDAPBreakpointLines() {
        Set<LineLocation> lines = new HashSet<>();
        for (B breakpoint : breakpoints) {
            if (breakpoint.getType() instanceof DAPBreakpointTypeBase<?>) {
                XSourcePosition position = BreakpointPositions.of(breakpoint);
                if (position != null) {
                    lines.add(new LineLocation(position.getFile(), position.getLine()));
                }
            }
        }
        return lines;
    }

    /**
     * A line (0-based) of a file.
     */
    private record LineLocation(@NotNull VirtualFile file, int line) {
    }

    /**
     * A source in the requests of a DAP server.
     */
    private record ServerSource(@NotNull IDebugProtocolServer server, @NotNull Source source) {
    }

    @Override
    public void forgetSession(@NotNull IDebugProtocolServer debugProtocolServer) {
        super.forgetSession(debugProtocolServer);
        latestRequests.keySet().removeIf(request -> request.server() == debugProtocolServer);
    }

    @Override
    protected boolean hasSentBreakpoints() {
        return !sentSources.isEmpty();
    }

    @Override
    public void dispose() {
        super.dispose();
        shadowedBreakpoints.clear();
        sentSources.clear();
        latestRequests.clear();
    }

    private @Nullable B findBreakpoint(@NotNull Breakpoint breakpointResponse,
                                       @NotNull SetBreakpointsArguments arguments,
                                       int index) {
        Source source = breakpointResponse.getSource();
        if (source == null) {
            source = arguments.getSource();
        }
        Integer line = breakpointResponse.getLine();
        if (line == null && arguments.getBreakpoints().length > index) {
            var sourceBreakpoint = arguments.getBreakpoints()[index];
            line = sourceBreakpoint.getLine();
        }
        return source != null && line != null ? findBreakpoint(source, line) : null;
    }

    private <B extends XBreakpoint<?>> boolean supportsBreakpointType(B breakpoint) {
        // A DAP breakpoint is always supported. A language's NATIVE line breakpoint is supported when
        // its file is mapped to this DAP server, so that while a DAP session runs it can be forwarded
        // (by DAPForwardedLineBreakpointHandler) while keeping its native type for other sessions.
        if (breakpoint.getType() instanceof DAPBreakpointTypeBase<?>) {
            return true;
        }
        return debugAdapterDescriptor.isDebuggableLineBreakpoint(breakpoint, project);
    }

    /**
     * Returns the IntelliJ breakpoint from the DAP stack frame and null otherwise.
     * <p>
     * A breakpoint is found on the line where a DAP server installed it, when one reported a line: a debug adapter
     * can move a breakpoint to another line. Prefer {@link #findBreakpoint(IDebugProtocolServer, StackFrame)} with
     * the DAP server which stopped: two sessions can install a breakpoint on two lines.
     *
     * @param stackFrame the DAP stack frame.
     * @return the IntelliJ breakpoint from the DAP stack frame and null otherwise.
     */
    @Nullable
    public B findBreakpoint(@NotNull StackFrame stackFrame) {
        return findBreakpoint(null, stackFrame);
    }

    /**
     * Returns the IntelliJ breakpoint on the line of the given DAP stack frame, as the given DAP server installed
     * it, and null otherwise.
     * <p>
     * A breakpoint is compared by the line where the DAP server installed it, which it reports in the
     * 'setBreakpoints' response or a 'changed' breakpoint event, and by its IntelliJ line while it reported none: a
     * debug adapter can move a breakpoint to another line, as debugpy moves a breakpoint on a blank line or a comment
     * to the line before. A breakpoint which it moved away from the line is not returned. When several breakpoints
     * are on the line, one which suspends is returned first, as the program stopped where it suspends (#2426), and
     * then in the order of {@link #findBreakpoints(IDebugProtocolServer, StackFrame)}.
     *
     * @param debugProtocolServer the DAP server which stopped, or null to compare by the line which any DAP server
     *                            reported.
     * @param stackFrame          the DAP stack frame.
     * @return the IntelliJ breakpoint on the line of the given DAP stack frame and null otherwise.
     */
    @Nullable
    public B findBreakpoint(@Nullable IDebugProtocolServer debugProtocolServer,
                            @NotNull StackFrame stackFrame) {
        List<B> onLine = findBreakpoints(debugProtocolServer, stackFrame);
        return onLine.stream()
                .filter(breakpoint -> breakpoint.getSuspendPolicy() != SuspendPolicy.NONE)
                .findFirst()
                .orElse(onLine.isEmpty() ? null : onLine.get(0));
    }

    /**
     * Returns the IntelliJ breakpoints on the line of the given DAP stack frame, as the given DAP server installed
     * them, compared by line as {@link #findBreakpoint(IDebugProtocolServer, StackFrame)} does: the one on the location
     * where the program stopped first (#2110), then those on the whole line, those on another location of the line,
     * and those which the DAP server moved to the line.
     *
     * @param debugProtocolServer the DAP server which stopped, or null to compare by the line which any DAP server
     *                            reported.
     * @param stackFrame          the DAP stack frame.
     * @return the IntelliJ breakpoints on the line of the given DAP stack frame, in that order.
     */
    public @NotNull List<B> findBreakpoints(@Nullable IDebugProtocolServer debugProtocolServer,
                                            @NotNull StackFrame stackFrame) {
        Source source = stackFrame.getSource();
        Path filePath = source != null ? getValidFilePath(source) : null;
        if (filePath == null) {
            return List.of();
        }
        int lineNumber = stackFrame.getLine();
        Set<LineLocation> dapBreakpointLines = getDAPBreakpointLines();
        List<B> atColumn = new ArrayList<>();
        List<B> wholeLine = new ArrayList<>();
        List<B> otherColumn = new ArrayList<>();
        List<B> moved = new ArrayList<>();
        for (B breakpoint : breakpoints) {
            XSourcePosition breakpointPosition = BreakpointPositions.of(breakpoint);
            if (breakpointPosition == null || isShadowed(breakpoint, dapBreakpointLines)
                    || !isSameFile(breakpointPosition.getFile(), filePath)) {
                // A shadowed breakpoint is not sent: the DAP breakpoint on the same line is the one reached
                continue;
            }
            boolean onIntelliJLine = getLineNumber(breakpointPosition) == lineNumber;
            Collection<Integer> installedLines = getBreakpointLines(debugProtocolServer, breakpoint);
            boolean onInstalledLine = installedLines.isEmpty() || installedLines.contains(lineNumber);
            if (onIntelliJLine && onInstalledLine) {
                int column = getColumn(breakpoint);
                if (column > 0 && column == stackFrame.getColumn()) {
                    atColumn.add(breakpoint);
                } else if (column == 0) {
                    wholeLine.add(breakpoint);
                } else {
                    otherColumn.add(breakpoint);
                }
            } else if (!installedLines.isEmpty() && installedLines.contains(lineNumber)) {
                moved.add(breakpoint);
            }
        }
        List<B> onLine = new ArrayList<>(atColumn);
        onLine.addAll(wholeLine);
        onLine.addAll(otherColumn);
        onLine.addAll(moved);
        return onLine;
    }

    /**
     * Returns the IntelliJ breakpoint from the DAP source and given line and null otherwise.
     *
     * @param source     the DAP source.
     * @param lineNumber the line number.
     * @return the IntelliJ breakpoint from the DAP source and given line and null otherwise.
     */
    @Nullable
    private B findBreakpoint(@Nullable Source source,
                             int lineNumber) {
        if (source == null) {
            return null;
        }
        Path filePath = getValidFilePath(source);
        if (filePath == null) {
            return null;
        }
        Set<LineLocation> dapBreakpointLines = getDAPBreakpointLines();
        for (B breakpoint : breakpoints) {
            XSourcePosition breakpointPosition = BreakpointPositions.of(breakpoint);
            if (breakpointPosition == null || isShadowed(breakpoint, dapBreakpointLines)) {
                // A shadowed breakpoint is not sent: the DAP breakpoint on the same line is the one reached
                continue;
            }
            if (isSameFile(breakpointPosition.getFile(), filePath) && getLineNumber(breakpointPosition) == lineNumber) {
                return breakpoint;
            }
        }
        return null;
    }

    private static boolean isSameFile(@NotNull VirtualFile fileInBreakpoint,
                                      @NotNull Path filePath) {
        if (fileInBreakpoint.isInLocalFileSystem()) {
            return fileInBreakpoint.toNioPath().equals(filePath);
        }
        // Virtual files (e.g. DAPFile backed by LightVirtualFile) don't support toNioPath().
        // Fall back to comparing the VirtualFile path as a string. See #1447.
        return fileInBreakpoint.getPath().equals(filePath.toString());
    }

    /**
     * Returns the exception breakpoints panel which host exception breakpoint filter
     * get during the initialization of the DAP server.
     *
     * @return the exception breakpoints panel which host exception breakpoint filter
     * * get during the initialization of the DAP server.
     */
    public @NotNull DAPExceptionBreakpointsPanel getExceptionBreakpointsPanel() {
        return exceptionBreakpointsPanel;
    }

    /**
     * Returns the DAP server descriptor.
     *
     * @return the DAP server descriptor.
     */
    public @NotNull DebugAdapterDescriptor getDebugAdapterDescriptor() {
        return debugAdapterDescriptor;
    }

    /**
     * Send exception breakpoint filters to the all initialized DAP servers.
     */
    public void sendExceptionBreakpointFilters() {
        var applicableFilters = getExceptionBreakpointsPanel().getApplicableFilters();
        for (var server : debugProtocolServers) {
            sendExceptionBreakpointFilters(applicableFilters, server);
        }
    }

    /**
     * Send exception breakpoint filters to the given server.
     *
     * @param filters             all filters (enabled/disabled) coming from the DAP server.
     * @param debugProtocolServer the DAP server.
     * @return the future.
     */
    public CompletableFuture<Void> sendExceptionBreakpointFilters(ExceptionBreakpointsFilter[] filters,
                                                                  IDebugProtocolServer debugProtocolServer) {
        var applicableFilters = getExceptionBreakpointsPanel()
                .refresh(filters);
        return sendExceptionBreakpointFilters(
                applicableFilters, debugProtocolServer);
    }

    /**
     * Send exception breakpoint filters to the given server.
     *
     * @param applicableFilters   the applicable exception breakpoint filters.
     * @param debugProtocolServer the DAP server.
     * @return the future.
     */
    private CompletableFuture<Void> sendExceptionBreakpointFilters(Collection<ExceptionBreakpointsFilter> applicableFilters,
                                                                   IDebugProtocolServer debugProtocolServer) {
        boolean supportsFilterOptions = Boolean.TRUE.equals(getCapabilities(debugProtocolServer).getSupportsExceptionFilterOptions());
        SetExceptionBreakpointsArguments args = createSetExceptionBreakpointsArguments(applicableFilters,
                getExceptionBreakpointsPanel()::getCondition,
                supportsFilterOptions);
        return debugProtocolServer
                .setExceptionBreakpoints(args)
                .thenAccept(r -> {
                });
    }

    /**
     * Returns the 'setExceptionBreakpoints' arguments for the given enabled filters. A filter which supports a
     * condition and has one is sent with it in the filter options, when the DAP server supports them; any other
     * filter is sent by its id.
     *
     * @param applicableFilters     the enabled exception breakpoint filters.
     * @param conditions            the condition of a filter id, or null.
     * @param supportsFilterOptions whether the DAP server supports exception filter options.
     * @return the 'setExceptionBreakpoints' arguments.
     */
    static @NotNull SetExceptionBreakpointsArguments createSetExceptionBreakpointsArguments(@NotNull Collection<ExceptionBreakpointsFilter> applicableFilters,
                                                                                           @NotNull Function<String, @Nullable String> conditions,
                                                                                           boolean supportsFilterOptions) {
        List<String> filters = new ArrayList<>();
        List<ExceptionFilterOptions> filterOptions = new ArrayList<>();
        for (var filter : applicableFilters) {
            String condition = conditions.apply(filter.getFilter());
            if (supportsFilterOptions && Boolean.TRUE.equals(filter.getSupportsCondition()) && StringUtils.isNotBlank(condition)) {
                ExceptionFilterOptions options = new ExceptionFilterOptions();
                options.setFilterId(filter.getFilter());
                options.setCondition(condition);
                filterOptions.add(options);
            } else {
                filters.add(filter.getFilter());
            }
        }
        SetExceptionBreakpointsArguments args = new SetExceptionBreakpointsArguments();
        args.setFilters(filters.toArray(String[]::new));
        if (!filterOptions.isEmpty()) {
            args.setFilterOptions(filterOptions.toArray(ExceptionFilterOptions[]::new));
        }
        return args;
    }

}
