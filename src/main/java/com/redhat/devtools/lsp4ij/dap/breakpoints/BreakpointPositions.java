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
package com.redhat.devtools.lsp4ij.dap.breakpoints;

import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.xdebugger.XDebuggerUtil;
import com.intellij.xdebugger.XSourcePosition;
import com.intellij.xdebugger.breakpoints.XBreakpoint;
import com.intellij.xdebugger.breakpoints.XBreakpointProperties;
import com.intellij.xdebugger.breakpoints.XLineBreakpoint;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * The source position of a breakpoint, which the DAP breakpoint handlers read through {@link #of(XBreakpoint)}.
 * <p>
 * IntelliJ 2026.3 caches the position of a line breakpoint, and resets it from a background thread whenever the editor
 * reports where the breakpoint's marker is, as it does just after the breakpoint is added. Its
 * {@code XLineBreakpointImpl.getSourcePosition()} reads that cache again after it fills it, so that a reset meanwhile
 * makes it return null for a breakpoint which has a position. A handler would then leave the breakpoint out of the
 * breakpoints it sends, or mark it invalid, as not in a file which the debug adapter debugs.
 */
@ApiStatus.Internal
public final class BreakpointPositions {

    private BreakpointPositions() {
    }

    /**
     * Returns the source position of the given breakpoint, or null when it has none. For a line breakpoint whose
     * {@link XBreakpoint#getSourcePosition()} answers null, the position is made as that method makes it, without its
     * cache: the position which its type gives it, or else its line in its file.
     *
     * @param breakpoint the breakpoint.
     * @return the source position of the breakpoint, or null when it has none.
     */
    public static @Nullable XSourcePosition of(@NotNull XBreakpoint<?> breakpoint) {
        XSourcePosition position = breakpoint.getSourcePosition();
        if (position != null || !(breakpoint instanceof XLineBreakpoint<?> lineBreakpoint)) {
            return position;
        }
        position = ofType(lineBreakpoint);
        if (position != null) {
            return position;
        }
        String fileUrl = lineBreakpoint.getFileUrl();
        VirtualFile file = fileUrl != null ? VirtualFileManager.getInstance().findFileByUrl(fileUrl) : null;
        return file != null ? XDebuggerUtil.getInstance().createPosition(file, lineBreakpoint.getLine()) : null;
    }

    private static <P extends XBreakpointProperties<?>> @Nullable XSourcePosition ofType(@NotNull XLineBreakpoint<P> breakpoint) {
        return breakpoint.getType().getSourcePosition(breakpoint);
    }
}
