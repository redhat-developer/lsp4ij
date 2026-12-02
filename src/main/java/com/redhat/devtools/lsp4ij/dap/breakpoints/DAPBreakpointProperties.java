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

import com.intellij.xdebugger.breakpoints.XBreakpointProperties;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 *  Debug Adapter Protocol (DAP) breakpoint properties: the hit condition, which IntelliJ breakpoints don't have.
 */
public class DAPBreakpointProperties extends XBreakpointProperties<DAPBreakpointProperties> {

    private @NotNull String hitCondition = "";
    // The column of a breakpoint on one location of its line, 1-based in UTF-16 code units as the DAP client declares
    // them, and 0 for a breakpoint on the whole line (#2110)
    private int column;
    // The end column of that location, when the DAP server gave one, and 0 otherwise
    private int endColumn;

    /**
     * Returns the hit condition, which the DAP server interprets, and an empty string if there is none.
     *
     * @return the hit condition, and an empty string if there is none.
     */
    public @NotNull String getHitCondition() {
        return hitCondition;
    }

    public void setHitCondition(@NotNull String hitCondition) {
        this.hitCondition = hitCondition;
    }

    /**
     * Returns the column of a breakpoint on one location of its line, 1-based in UTF-16 code units, and 0 for a
     * breakpoint on the whole line.
     *
     * @return the column of the breakpoint, and 0 for the whole line.
     */
    public int getColumn() {
        return column;
    }

    public void setColumn(int column) {
        this.column = column;
    }

    /**
     * Returns the end column of the location of a breakpoint on one location of its line, when the DAP server gave one,
     * and 0 otherwise.
     *
     * @return the end column of the location of the breakpoint, and 0 if it has none.
     */
    public int getEndColumn() {
        return endColumn;
    }

    public void setEndColumn(int endColumn) {
        this.endColumn = endColumn;
    }

    @Override
    public @Nullable DAPBreakpointProperties getState() {
        return this;
    }

    @Override
    public void loadState(@NotNull DAPBreakpointProperties state) {
        hitCondition = state.hitCondition;
        column = state.column;
        endColumn = state.endColumn;
    }
}
