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
package com.redhat.devtools.lsp4ij.dap.memory;

import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.table.AbstractTableModel;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.Locale;

/**
 * The rows of the Memory view (#2112): each row is an address, 16 bytes in hexadecimal, then the same 16 bytes as
 * ASCII characters. The view shows the {@link #WINDOW} bytes before the memory reference and the {@link #WINDOW}
 * bytes from it; its rows start at addresses which are multiples of 16, once the address of the memory reference is
 * known.
 * <p>
 * A byte whose page is being read shows nothing, and an unreadable byte shows as {@code ??}.
 * </p>
 */
public final class MemoryTableModel extends AbstractTableModel {

    /**
     * The number of bytes of a row.
     */
    static final int BYTES_PER_ROW = 16;
    /**
     * The number of bytes shown before the memory reference, and from it.
     */
    static final int WINDOW = 64 * 1024;
    static final int ADDRESS_COLUMN = 0;
    static final int FIRST_HEX_COLUMN = 1;
    static final int FIRST_ASCII_COLUMN = FIRST_HEX_COLUMN + BYTES_PER_ROW;

    private final @NotNull MemoryPageCache cache;
    // The address of the memory reference, once the debug adapter gave it, or null
    private volatile @Nullable BigInteger referenceAddress;
    // The offset from the memory reference of the first byte of a row, from a multiple of 16: the address of the
    // memory reference, modulo 16, so that the rows start at addresses which are multiples of 16
    private volatile int shift;
    // Whether the program runs: the bytes are those of its last stop
    private volatile boolean running;
    // What writes a byte, or null when the debug adapter doesn't write memory
    private volatile @Nullable ByteWriter writer;

    /**
     * Writes a byte of memory.
     */
    interface ByteWriter {

        /**
         * Writes the given byte at the given offset from the memory reference.
         */
        void write(int offset, byte value);
    }

    /**
     * A range of memory.
     *
     * @param offset the offset of its first byte from the memory reference.
     * @param length the number of its bytes.
     */
    record ByteRange(int offset, int length) {
    }

    MemoryTableModel(@NotNull MemoryPageCache cache) {
        this.cache = cache;
    }

    /**
     * Returns the address of the memory reference, or null when the rows show the offsets from it.
     */
    @Nullable BigInteger getReferenceAddress() {
        return referenceAddress;
    }

    /**
     * Sets the address of the memory reference, which the read of its page gives, or null when it has none: the rows
     * then show the offsets from the memory reference.
     */
    void setReferenceAddress(@Nullable BigInteger address) {
        this.referenceAddress = address;
        this.shift = address != null ? address.mod(BigInteger.valueOf(BYTES_PER_ROW)).intValue() : 0;
    }

    @Override
    public int getRowCount() {
        // One row more for the bytes that the shift moves after the last row
        return 2 * WINDOW / BYTES_PER_ROW + 1;
    }

    @Override
    public int getColumnCount() {
        return FIRST_ASCII_COLUMN + BYTES_PER_ROW;
    }

    @Override
    public @NotNull String getColumnName(int column) {
        if (column == ADDRESS_COLUMN) {
            return DAPBundle.message("dap.memory.column.address");
        }
        // The index of the byte in its row, as hex editors show it: 00 to 0F over the bytes, 0 to F over the characters
        if (column < FIRST_ASCII_COLUMN) {
            return String.format(Locale.ROOT, "%02X", column - FIRST_HEX_COLUMN);
        }
        return String.format(Locale.ROOT, "%X", column - FIRST_ASCII_COLUMN);
    }

    @Override
    public @NotNull Object getValueAt(int row, int column) {
        if (column == ADDRESS_COLUMN) {
            return getAddressText(row);
        }
        if (column < FIRST_ASCII_COLUMN) {
            return hex(cache.byteAt(getOffset(row, column)));
        }
        return ascii(cache.byteAt(getOffset(row, column)));
    }

    /**
     * Returns the offset from the memory reference of the first byte of the given row.
     */
    int getRowOffset(int row) {
        return -WINDOW - shift + row * BYTES_PER_ROW;
    }

    /**
     * Returns the offset from the memory reference of the byte of the given cell, a hexadecimal or an ASCII one.
     */
    int getOffset(int row, int column) {
        int index = column < FIRST_ASCII_COLUMN ? column - FIRST_HEX_COLUMN : column - FIRST_ASCII_COLUMN;
        return getRowOffset(row) + index;
    }

    /**
     * Returns the bytes of the selected cells, hexadecimal or ASCII ones, or null if they are none, or aren't one
     * range: they are one in a row, and in several rows only when the rows are whole.
     *
     * @param rows    the selected rows, in ascending order.
     * @param columns the selected columns.
     */
    @Nullable ByteRange getByteRange(int @NotNull [] rows, int @NotNull [] columns) {
        int[] bytes = Arrays.stream(columns)
                .filter(column -> column != ADDRESS_COLUMN)
                .map(column -> (column - FIRST_HEX_COLUMN) % BYTES_PER_ROW)
                .distinct()
                .sorted()
                .toArray();
        if (rows.length == 0 || bytes.length == 0 || !isContiguous(rows) || !isContiguous(bytes)
                || rows.length > 1 && bytes.length < BYTES_PER_ROW) {
            return null;
        }
        return new ByteRange(getRowOffset(rows[0]) + bytes[0], rows.length * bytes.length);
    }

    private static boolean isContiguous(int @NotNull [] ascending) {
        return ascending[ascending.length - 1] - ascending[0] == ascending.length - 1;
    }

    /**
     * Returns the address of the byte at the given offset from the memory reference, or null when it has none.
     */
    @Nullable BigInteger getAddress(int offset) {
        var reference = referenceAddress;
        var address = reference != null ? reference.add(BigInteger.valueOf(offset)) : null;
        // A debug adapter may number the bytes of a value from 0, as vscode-js-debug does for a buffer: the bytes
        // before it have no address
        return address != null && address.signum() >= 0 ? address : null;
    }

    /**
     * Returns the row of the byte at the given offset from the memory reference.
     */
    int getRow(int offset) {
        return Math.floorDiv(offset + WINDOW + shift, BYTES_PER_ROW);
    }

    /**
     * Returns the row of the memory reference.
     */
    public int getReferenceRow() {
        return getRow(0);
    }

    /**
     * Returns the error of the read of the bytes of the given row, or null when it has none.
     */
    @Nullable String getError(int row) {
        String error = cache.errorAt(getRowOffset(row));
        return error != null ? error : cache.errorAt(getRowOffset(row) + BYTES_PER_ROW - 1);
    }

    /**
     * Says that the page of the given index was read: the rows which show its bytes are drawn again.
     */
    void pageRead(int index) {
        int first = Math.max(0, getRow(index * MemoryPage.SIZE));
        int last = Math.min(getRowCount() - 1, getRow((index + 1) * MemoryPage.SIZE - 1));
        if (first <= last) {
            fireTableRowsUpdated(first, last);
        }
    }

    /**
     * Returns the given row as text, as {@code 00007FFEEFBFF5A0  48 65 6C 6C 6F 2C 20 77  6F 72 6C 64 21 00 00 00
     * Hello, world!...}, with nothing for the bytes being read.
     *
     * @param row the row.
     * @return the row as text.
     */
    public @NotNull String getRowText(int row) {
        var text = new StringBuilder(getAddressText(row)).append(' ');
        for (int i = 0; i < BYTES_PER_ROW; i++) {
            text.append(i == BYTES_PER_ROW / 2 ? "  " : " ").append(getValueAt(row, FIRST_HEX_COLUMN + i));
        }
        text.append("  ");
        for (int i = 0; i < BYTES_PER_ROW; i++) {
            text.append(getValueAt(row, FIRST_ASCII_COLUMN + i));
        }
        return text.toString();
    }

    /**
     * Returns true when the bytes of the given row are read, readable or not.
     *
     * @param row the row.
     * @return true when the bytes of the given row are read.
     */
    public boolean isRead(int row) {
        return cache.isRead(getRowOffset(row)) && cache.isRead(getRowOffset(row) + BYTES_PER_ROW - 1);
    }

    /**
     * Returns true when the byte of the given cell changed since the last stop of the program.
     *
     * @param row    the row.
     * @param column the column of the byte, a hexadecimal or an ASCII one.
     * @return true when the byte of the given cell changed.
     */
    public boolean isChanged(int row, int column) {
        return column != ADDRESS_COLUMN && cache.isChanged(getOffset(row, column));
    }

    /**
     * Returns true while the program runs: the rows show the bytes of its last stop.
     *
     * @return true while the program runs.
     */
    public boolean isRunning() {
        return running;
    }

    void setRunning(boolean running) {
        this.running = running;
    }

    /**
     * Sets what writes the bytes that are typed, at a stop once the rows have the address of the memory reference at
     * the stop, or null while nothing can be typed: the debug adapter doesn't write memory, the program runs, or the
     * rows may still have the address of the memory reference at the stop before.
     */
    void setWriter(@Nullable ByteWriter writer) {
        this.writer = writer;
    }

    /**
     * Returns true when the bytes can be typed: the debug adapter writes memory, the program stopped, and the rows have
     * the address of the memory reference at the stop.
     *
     * @return true when the bytes can be typed.
     */
    public boolean isWritable() {
        return writer != null && !running;
    }

    /**
     * Returns true for a byte that can be typed: the bytes can be typed ({@link #isWritable()}), and the byte is read
     * since the stop, and readable.
     */
    @Override
    public boolean isCellEditable(int row, int column) {
        if (column == ADDRESS_COLUMN || !isWritable()) {
            return false;
        }
        int offset = getOffset(row, column);
        return cache.isRead(offset) && cache.byteAt(offset) >= 0;
    }

    /**
     * Writes the byte typed in the given cell: two hexadecimal digits at most in a hexadecimal cell, or one ASCII
     * character in an ASCII one. Anything else is not written.
     */
    @Override
    public void setValueAt(Object value, int row, int column) {
        var writer = this.writer;
        Integer typed = parse(String.valueOf(value), column < FIRST_ASCII_COLUMN);
        if (writer != null && typed != null && isCellEditable(row, column)) {
            writer.write(getOffset(row, column), (byte) typed.intValue());
        }
    }

    /**
     * Returns the byte of the given text, typed in a hexadecimal cell or in an ASCII one, or null when it is none: one
     * or two hexadecimal digits, or one printable ASCII character.
     *
     * @param text the typed text.
     * @param hex  true for a hexadecimal cell, and false for an ASCII one.
     * @return the byte, from 0 to 255, or null.
     */
    static @Nullable Integer parse(@NotNull String text, boolean hex) {
        if (hex) {
            String digits = text.trim();
            if (digits.isEmpty() || digits.length() > 2) {
                return null;
            }
            try {
                return Integer.parseInt(digits, 16);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return text.length() == 1 && text.charAt(0) >= 0x20 && text.charAt(0) < 0x7F ? (int) text.charAt(0) : null;
    }

    private @NotNull String getAddressText(int row) {
        int offset = getRowOffset(row);
        var address = getAddress(offset);
        // The bytes without an address show their offset
        return address != null ? MemoryAddress.format(address) : MemoryAddress.formatOffset(offset);
    }

    private static @NotNull String hex(int value) {
        if (value == MemoryPageCache.NOT_READ) {
            return "";
        }
        return value == MemoryPage.UNREADABLE ? "??" : String.format(Locale.ROOT, "%02X", value);
    }

    private static @NotNull String ascii(int value) {
        if (value == MemoryPageCache.NOT_READ) {
            return "";
        }
        if (value == MemoryPage.UNREADABLE) {
            return "?";
        }
        return value >= 0x20 && value < 0x7F ? String.valueOf((char) value) : ".";
    }
}
