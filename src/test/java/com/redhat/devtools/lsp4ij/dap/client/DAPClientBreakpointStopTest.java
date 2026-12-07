/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.client;

import com.intellij.xdebugger.breakpoints.SuspendPolicy;
import com.intellij.xdebugger.breakpoints.XBreakpoint;
import org.eclipse.lsp4j.debug.StoppedEventArguments;
import org.eclipse.lsp4j.debug.StoppedEventArgumentsReason;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A stop is a stop at a breakpoint only when the debug adapter says that a breakpoint stopped the program, not
 * whenever the program stops on the line of a breakpoint; and at the breakpoints it names, when it names them.
 */
public class DAPClientBreakpointStopTest {

    @Test
    void aBreakpointStopsTheProgram() {
        assertTrue(DAPClient.isBreakpointStop(stop(StoppedEventArgumentsReason.BREAKPOINT)));
    }

    @Test
    void theBreakpointsWhichStoppedTheProgramAreNamed() {
        assertTrue(DAPClient.isBreakpointStop(stop(StoppedEventArgumentsReason.STEP, 3)));
    }

    @Test
    void aStepAPauseOrAnExceptionDoesNotStopAtABreakpoint() {
        for (String reason : List.of(StoppedEventArgumentsReason.STEP, StoppedEventArgumentsReason.PAUSE,
                StoppedEventArgumentsReason.EXCEPTION, StoppedEventArgumentsReason.ENTRY)) {
            assertFalse(DAPClient.isBreakpointStop(stop(reason)), reason);
            var noBreakpoints = stop(reason);
            noBreakpoints.setHitBreakpointIds(new Integer[0]);
            assertFalse(DAPClient.isBreakpointStop(noBreakpoints), reason + " with no breakpoints");
        }
    }

    @Test
    void theBreakpointOnTheLineStopsTheProgramWhenNoneIsNamed() {
        var onLine = breakpoint("on line", SuspendPolicy.NONE);

        assertSame(onLine, DAPClient.getStopBreakpoint(stop(StoppedEventArgumentsReason.BREAKPOINT), breakpoints(), () -> onLine));
    }

    @Test
    void aStepDoesNotStopAtTheBreakpointOnTheLine() {
        var onLine = breakpoint("on line", SuspendPolicy.NONE);

        assertNull(DAPClient.getStopBreakpoint(stop(StoppedEventArgumentsReason.STEP), breakpoints(), () -> onLine));
    }

    @Test
    void theNamedBreakpointStopsTheProgram() {
        var named = breakpoint("named", SuspendPolicy.NONE);
        var onLine = breakpoint("on line", SuspendPolicy.ALL);

        assertSame(named, DAPClient.getStopBreakpoint(stop(StoppedEventArgumentsReason.BREAKPOINT, 1), breakpoints(named), () -> onLine));
    }

    @Test
    void aNamedBreakpointWhichSuspendsIsPreferred() {
        var logs = breakpoint("logs", SuspendPolicy.NONE);
        var suspends = breakpoint("suspends", SuspendPolicy.ALL);

        assertSame(suspends, DAPClient.getStopBreakpoint(stop(StoppedEventArgumentsReason.BREAKPOINT, 1, 2, 3), breakpoints(logs, suspends), () -> logs));
    }

    @Test
    void aNamedBreakpointWhichIsNotAnIntelliJBreakpointKeepsTheProgramStopped() {
        // as the temporary breakpoint of "Run to Cursor", on the line of a breakpoint which doesn't suspend
        var logs = breakpoint("logs", SuspendPolicy.NONE);

        assertNull(DAPClient.getStopBreakpoint(stop(StoppedEventArgumentsReason.BREAKPOINT, 1, 2), breakpoints(logs), () -> logs));
    }

    @Test
    void eachBreakpointOnTheLineIsReachedAndOneWhichSuspendsDecides() {
        // A debug adapter without logpoints stops for both, and names neither (#2426)
        var logs = breakpoint("logs", SuspendPolicy.NONE);
        var suspends = breakpoint("suspends", SuspendPolicy.ALL);

        assertReached(List.of(logs, suspends), DAPClient.getStopBreakpoints(stop(StoppedEventArgumentsReason.BREAKPOINT),
                id -> List.of(), () -> List.of(suspends, logs), breakpoint -> false));
    }

    @Test
    void aBreakpointWhichTheDebugAdapterLogsItselfDidNotStopTheProgram() {
        // A debug adapter with logpoints logs a breakpoint which doesn't suspend, without stopping at it (#2426)
        var logpoint = breakpoint("logpoint", SuspendPolicy.NONE);
        var suspends = breakpoint("suspends", SuspendPolicy.ALL);

        assertReached(List.of(suspends), DAPClient.getStopBreakpoints(stop(StoppedEventArgumentsReason.BREAKPOINT),
                id -> List.of(), () -> List.of(logpoint, suspends), breakpoint -> breakpoint == logpoint));
        // Another breakpoint, as the temporary one of "Run to Cursor", stopped the program on the line of a logpoint:
        // the program stays stopped
        assertReached(List.of(), DAPClient.getStopBreakpoints(stop(StoppedEventArgumentsReason.BREAKPOINT),
                id -> List.of(), () -> List.of(logpoint), breakpoint -> breakpoint == logpoint));
    }

    @Test
    void eachNamedBreakpointIsReachedAndOneWhichSuspendsDecides() {
        var logs = breakpoint("logs", SuspendPolicy.NONE);
        var suspends = breakpoint("suspends", SuspendPolicy.ALL);
        var logsToo = breakpoint("logs too", SuspendPolicy.NONE);

        assertReached(List.of(logs, logsToo, suspends), DAPClient.getStopBreakpoints(
                stop(StoppedEventArgumentsReason.BREAKPOINT, 1, 2, 3), id -> listOf(breakpoints(logs, suspends, logsToo).apply(id)),
                List::of, breakpoint -> false));
    }

    @Test
    void eachBreakpointWithANamedIdIsReached() {
        // A debug adapter which gives two breakpoints one id, as when it collapses them to one instruction (#2426)
        var logs = breakpoint("logs", SuspendPolicy.NONE);
        var suspends = breakpoint("suspends", SuspendPolicy.ALL);

        assertReached(List.of(logs, suspends), DAPClient.getStopBreakpoints(stop(StoppedEventArgumentsReason.BREAKPOINT, 7),
                id -> id == 7 ? List.of(suspends, logs) : List.of(), List::of, breakpoint -> false));
    }

    /**
     * Checks that the given breakpoints are the expected ones, in order, compared by identity.
     */
    private static void assertReached(List<XBreakpoint<?>> expected, List<XBreakpoint<?>> reached) {
        assertEquals(expected.toString(), reached.toString());
        for (int i = 0; i < expected.size(); i++) {
            assertSame(expected.get(i), reached.get(i));
        }
    }

    private static List<XBreakpoint<?>> listOf(XBreakpoint<?> breakpoint) {
        return breakpoint != null ? List.of(breakpoint) : List.of();
    }

    /**
     * Returns the breakpoints by DAP id: the first has the id 1, the second 2, and so on.
     */
    private static Function<Integer, XBreakpoint<?>> breakpoints(XBreakpoint<?>... breakpoints) {
        return id -> id >= 1 && id <= breakpoints.length ? breakpoints[id - 1] : null;
    }

    private static XBreakpoint<?> breakpoint(String name, SuspendPolicy suspendPolicy) {
        return (XBreakpoint<?>) Proxy.newProxyInstance(XBreakpoint.class.getClassLoader(), new Class<?>[]{XBreakpoint.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getSuspendPolicy" -> suspendPolicy;
                    case "toString" -> name;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static StoppedEventArguments stop(String reason, Integer... hitBreakpointIds) {
        var args = new StoppedEventArguments();
        args.setReason(reason);
        args.setThreadId(7);
        if (hitBreakpointIds.length > 0) {
            args.setHitBreakpointIds(hitBreakpointIds);
        }
        return args;
    }
}
