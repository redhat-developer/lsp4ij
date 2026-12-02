/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.breakpoints;

import com.intellij.openapi.util.TextRange;
import org.eclipse.lsp4j.debug.BreakpointLocation;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * A location of a line where a breakpoint can be set, as a DAP server gives it with the 'breakpointLocations' request
 * (#2110): its column, 1-based in UTF-16 code units, as are the offsets of a document, its end column, if the DAP server
 * gave one on the same line, and its range and text in the document.
 *
 * @param column    the column, 1-based.
 * @param endColumn the end column, 1-based and exclusive, or 0 if the DAP server gave none on the same line.
 * @param range     the range of the location in the document: to its end column, or to the end of the line.
 * @param text      the text of the range.
 */
record DAPBreakpointLocationRange(int column, int endColumn, @NotNull TextRange range, @NotNull String text) {

    /**
     * Returns the locations of the given line where a breakpoint can be set, in the order of their columns, when there
     * are two or more: with one location or none, a breakpoint is on the whole line, as without the request. A location
     * without a column, on another line, or past the end of the line, is left out.
     *
     * @param locations the locations that the DAP server gave.
     * @param line      the line, 1-based.
     * @param lineStart the offset of the start of the line in the document.
     * @param lineText  the text of the line, without its line break.
     * @return the locations, or an empty list for a breakpoint on the whole line.
     */
    static @NotNull List<DAPBreakpointLocationRange> of(BreakpointLocation @NotNull [] locations,
                                                       int line,
                                                       int lineStart,
                                                       @NotNull CharSequence lineText) {
        int lineLength = lineText.length();
        var ranges = Arrays.stream(locations)
                .filter(Objects::nonNull)
                .filter(location -> location.getLine() == line && location.getColumn() != null
                        && location.getColumn() >= 1 && location.getColumn() - 1 < lineLength)
                .map(location -> {
                    int start = location.getColumn() - 1;
                    Integer endLine = location.getEndLine();
                    Integer endColumn = location.getEndColumn();
                    boolean endOnLine = endColumn != null && (endLine == null || endLine == line)
                            && endColumn - 1 > start;
                    int end = endOnLine ? Math.min(endColumn - 1, lineLength) : lineLength;
                    return new DAPBreakpointLocationRange(location.getColumn(), endOnLine ? endColumn : 0,
                            new TextRange(lineStart + start, lineStart + end), lineText.subSequence(start, end).toString());
                })
                // The first location of each column, in the order of the columns
                .collect(Collectors.toMap(DAPBreakpointLocationRange::column, range -> range, (first, next) -> first,
                        TreeMap::new))
                .values();
        return ranges.size() >= 2 ? List.copyOf(ranges) : List.of();
    }
}
