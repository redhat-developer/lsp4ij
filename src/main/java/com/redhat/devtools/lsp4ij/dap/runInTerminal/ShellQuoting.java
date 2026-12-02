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
package com.redhat.devtools.lsp4ij.dap.runInTerminal;

import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Quotes the arguments of a {@code runInTerminal} request for the shell of a terminal, so that the program gets each
 * as it is, as VS Code does: the shell interprets them only when the debug adapter says argsCanBeInterpretedByShell,
 * and then gets them as they are (see {@link RunInTerminalService#isArgsInterpretedByShell}).
 */
@ApiStatus.Internal
public final class ShellQuoting {

    // The words which the POSIX shells read as they are, without quotes
    private static final Pattern POSIX_WORD = Pattern.compile("[\\w@%/+=,.:-]+");
    // The characters that cmd.exe interprets outside double quotes
    private static final Pattern CMD_SPECIAL = Pattern.compile("([&|<>^()])");

    private ShellQuoting() {
    }

    /**
     * Returns the given arguments, each quoted with the given function, separated by spaces. An argument which is a
     * redirection alone, {@code <} or {@code >}, stays one, as in VS Code.
     *
     * @param args  the arguments of the request.
     * @param quote the quoting of the shell.
     * @return the arguments that the shell reads.
     */
    public static @NotNull String join(@NotNull String[] args, @NotNull UnaryOperator<String> quote) {
        return Arrays.stream(args)
                .map(arg -> "<".equals(arg) || ">".equals(arg) ? arg : quote.apply(arg))
                .collect(Collectors.joining(" "));
    }

    /**
     * Returns the given word quoted for a POSIX shell, which reads it as it is: sh, bash and zsh, and fish. A quote and
     * a backslash are escaped outside the single quotes, since fish reads them as escapes inside.
     *
     * @param word the word.
     * @return the quoted word.
     */
    public static @NotNull String posix(@NotNull String word) {
        if (POSIX_WORD.matcher(word).matches()) {
            return word;
        }
        StringBuilder quoted = new StringBuilder("'");
        for (char c : word.toCharArray()) {
            switch (c) {
                case '\'' -> quoted.append("'\\''");
                case '\\' -> quoted.append("'\\\\'");
                default -> quoted.append(c);
            }
        }
        return quoted.append('\'').toString();
    }

    /**
     * Returns the given word quoted for cmd.exe, and for the program, which splits its command line as the Microsoft C
     * runtime does. A word with a space, a tab or a quote, or an empty one, is in double quotes, in which cmd.exe reads
     * {@code & | < > ^ ( )} as they are, with its quotes doubled and its backslashes before a quote doubled; elsewhere,
     * those characters are escaped with {@code ^}. cmd.exe expands {@code %VARIABLE%} also in double quotes.
     *
     * @param word the word.
     * @return the quoted word.
     */
    public static @NotNull String cmd(@NotNull String word) {
        if (!word.isEmpty() && word.chars().noneMatch(c -> c == ' ' || c == '\t' || c == '"')) {
            return CMD_SPECIAL.matcher(word).replaceAll("^$1");
        }
        StringBuilder quoted = new StringBuilder("\"");
        int backslashes = 0;
        for (char c : word.toCharArray()) {
            if (c == '\\') {
                backslashes++;
                continue;
            }
            if (c == '"') {
                quoted.append("\\".repeat(backslashes * 2)).append("\"\"");
            } else {
                quoted.append("\\".repeat(backslashes)).append(c);
            }
            backslashes = 0;
        }
        // Before the closing quote, the backslashes are doubled
        return quoted.append("\\".repeat(backslashes * 2)).append('"').toString();
    }

    /**
     * Returns the given word quoted for PowerShell, which reads it as it is: in single quotes, with its single quotes,
     * which PowerShell also reads in their typographic forms, doubled. PowerShell passes it to a program in double
     * quotes when it has a space; Windows PowerShell 5.1 escapes neither a quote nor a final backslash then, and
     * passes no empty argument.
     *
     * @param word the word.
     * @return the quoted word.
     */
    public static @NotNull String powerShell(@NotNull String word) {
        StringBuilder quoted = new StringBuilder("'");
        for (char c : word.toCharArray()) {
            if (c == '\'' || c == '‘' || c == '’' || c == '‚' || c == '‛') {
                quoted.append(c);
            }
            quoted.append(c);
        }
        return quoted.append('\'').toString();
    }
}
