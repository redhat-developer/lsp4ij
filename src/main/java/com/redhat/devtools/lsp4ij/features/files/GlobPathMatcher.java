/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
 * All rights reserved. This program and the accompanying materials
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.features.files;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.text.BreakIterator;
import java.text.Normalizer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.function.IntPredicate;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Matches a path with a glob pattern in a time which grows with the length of the path times the length of the pattern,
 * whatever its number of {@code **}&#47; (#2547). It matches the paths which the regular expression of
 * {@link PathPatternMatcher#toRegex(String, boolean)} matches, as the file system compiles it, and on macOS, which
 * matches canonically equivalent characters alike, as é and e followed by a combining acute accent, every path which it
 * matches in either form of its name (see {@link #compile(String, boolean, boolean)}): the pattern is read as
 * that method reads it, into an automaton which reads the path once, in all the states which the pattern can be in at
 * once, instead of the regular expression, whose engine backtracks, as with {@code **}&#47;{@code a} followed by many
 * &#47;{@code **}&#47;{@code a}, in a time which grows faster than the number of optional directories to match a path
 * which doesn't match.
 */
final class GlobPathMatcher implements PathMatcher {

    /**
     * A part of a pattern: a sequence of them makes a pattern, or an alternative of a group.
     */
    private sealed interface Node {
    }

    /**
     * One character which the first predicate accepts, as a literal, {@code ?} or a bracket expression, or, on a file
     * system which matches canonically equivalent paths alike, one whole character which the second one accepts (see
     * {@link #endOfWholeCharacter(String, int, BreakIterator, IntPredicate)}), as {@code ?} and a bracket expression.
     */
    private record One(@Nullable IntPredicate accepts, @Nullable IntPredicate whole) implements Node {

        One(@NotNull IntPredicate accepts) {
            this(accepts, null);
        }
    }

    /**
     * Any number of characters which the given predicate accepts, as {@code *} or a {@code **} which isn't {@code **}&#47;.
     */
    private record Many(@NotNull IntPredicate accepts) implements Node {
    }

    /**
     * The given parts, or nothing, as {@code **}&#47; and &#47;{@code **}.
     */
    private record Optional(@NotNull List<Node> parts) implements Node {
    }

    /**
     * One of the given alternatives, as a group {@code {a,b}}.
     */
    private record Group(@NotNull List<List<Node>> alternatives) implements Node {
    }

    // The states of the automaton: a state reads one character, or none
    private final List<IntPredicate> accepts = new ArrayList<>();
    // What a state reads as one whole character, composed, which can be several characters of the path, or null
    private final List<IntPredicate> wholes = new ArrayList<>();
    // The state after the character which a state reads, or -1 for a state which reads none
    private final List<Integer> next = new ArrayList<>();
    // The states which a state goes to without reading a character
    private final List<int[]> epsilon = new ArrayList<>();
    private final int start;
    private final int accept;
    // The Unicode form which a path is normalized to before it is matched, as the pattern is, or null for none
    private final @Nullable Normalizer.Form form;
    // On a file system which matches canonically equivalent paths alike, the matcher of the composed form of the
    // pattern, which matches the composed form of a path which this one, of the decomposed forms, doesn't match
    private final @Nullable GlobPathMatcher composed;

    private GlobPathMatcher(@NotNull List<Node> pattern, @Nullable Normalizer.Form form,
                            @Nullable GlobPathMatcher composed) {
        accept = addState(null, null, -1, new int[0]);
        start = build(pattern, accept);
        this.form = form;
        this.composed = composed;
    }

    /**
     * Returns the matcher of the given glob pattern, which matches the paths of a file system with the given separator.
     *
     * @param glob      the pattern, with / as separator.
     * @param dos       true for a file system with \ as separator, whose paths it then matches ignoring case, as Windows.
     * @param canonical true for a file system which matches canonically equivalent paths alike, as macOS compiles the
     *                  regular expression of a path matcher with CANON_EQ. The decomposed form (NFD) of a path then
     *                  matches the decomposed form of the pattern, in which é is an e followed by a combining acute
     *                  accent: a literal e matches the e of an é, as in {@code cafe*}; {@code ?} matches one character,
     *                  as the e or the accent of an é, or one whole character, as the é; and a bracket expression,
     *                  which is read in its composed form, in which é is one member and {@code é-ê} a range, matches
     *                  one whole character, and, unless it is negated, one character, which it has as a member, as
     *                  CANON_EQ matches {@code [é]} with é, but not with e. It matches each path which CANON_EQ
     *                  matches, whichever form its name has, as a name created in either form keeps it on APFS, and
     *                  gives both forms of a name the same answer, which CANON_EQ doesn't, as for {@code caf?/cafe*}.
     *                  A path also matches when its composed form (NFC) matches the composed form of the pattern, as
     *                  {@code ?} followed by a combining cedilla matches á followed by one, whose decomposed form puts
     *                  the cedilla before the acute accent of the á.
     *                  Unlike CANON_EQ, whose character classes, as * and ?, don't match a character with a combining
     *                  mark which has no composed form, it matches those as the characters they are.
     * @return the matcher.
     * @throws PatternSyntaxException if the pattern isn't a valid glob.
     */
    static @NotNull GlobPathMatcher compile(@NotNull String glob, boolean dos, boolean canonical) {
        if (!canonical) {
            return new GlobPathMatcher(new Parser(glob, dos, false).parse(), null, null);
        }
        var composed = new GlobPathMatcher(new Parser(Normalizer.normalize(glob, Normalizer.Form.NFC), dos, false).parse(),
                Normalizer.Form.NFC, null);
        return new GlobPathMatcher(new Parser(Normalizer.normalize(glob, Normalizer.Form.NFD), dos, true).parse(),
                Normalizer.Form.NFD, composed);
    }

    @Override
    public boolean matches(@NotNull Path path) {
        return matches(path.toString());
    }

    /**
     * Returns true if the given text matches the whole pattern.
     *
     * @param path the text, as the string of a path.
     * @return true if it matches.
     */
    boolean matches(@NotNull String path) {
        return matchesInItsForm(path) || (composed != null && composed.matches(path));
    }

    private boolean matchesInItsForm(@NotNull String path) {
        String text = form != null ? Normalizer.normalize(path, form) : path;
        int length = text.length();
        // The states which the pattern can be in at each index of the text: a state which reads a whole character can
        // go several characters ahead
        BitSet[] states = new BitSet[length + 1];
        states[0] = new BitSet();
        addClosure(start, states[0]);
        int furthest = 0;
        BreakIterator characters = null;
        for (int i = 0; i < length && i <= furthest; ) {
            int c = text.codePointAt(i);
            int after = i + Character.charCount(c);
            BitSet current = states[i];
            states[i] = null;
            for (int state = current != null ? current.nextSetBit(0) : -1; state >= 0; state = current.nextSetBit(state + 1)) {
                var predicate = accepts.get(state);
                if (predicate != null && predicate.test(c)) {
                    addClosure(next.get(state), statesAt(states, after));
                    furthest = Math.max(furthest, after);
                }
                var whole = wholes.get(state);
                if (whole != null) {
                    if (characters == null) {
                        characters = BreakIterator.getCharacterInstance();
                        characters.setText(text);
                    }
                    int end = endOfWholeCharacter(text, i, characters, whole);
                    if (end > i) {
                        addClosure(next.get(state), statesAt(states, end));
                        furthest = Math.max(furthest, end);
                    }
                }
            }
            i = after;
        }
        return states[length] != null && states[length].get(accept);
    }

    private static @NotNull BitSet statesAt(@NotNull BitSet[] states, int index) {
        if (states[index] == null) {
            states[index] = new BitSet();
        }
        return states[index];
    }

    /**
     * Returns the index after the whole character which starts at the given index of the given decomposed text, when
     * the given predicate accepts it, or -1: the composed character which the grapheme cluster at that index starts
     * with, as é for an e followed by a combining acute accent, or a Hangul syllable for its jamo, in its decomposed
     * form, which the text has at that index.
     */
    private static int endOfWholeCharacter(@NotNull String text, int i, @NotNull BreakIterator characters,
                                           @NotNull IntPredicate accepts) {
        int c = text.codePointAt(i);
        int end = characters.following(i);
        if (end <= i + Character.charCount(c)) {
            // One character, which is its own composed form in a decomposed text
            return accepts.test(c) ? i + Character.charCount(c) : -1;
        }
        int composed = Normalizer.normalize(text.substring(i, end), Normalizer.Form.NFC).codePointAt(0);
        String decomposed = Normalizer.normalize(Character.toString(composed), Normalizer.Form.NFD);
        return accepts.test(composed) && text.startsWith(decomposed, i) ? i + decomposed.length() : -1;
    }

    /**
     * Adds the given state to the given states, and the states which it goes to without reading a character.
     */
    private void addClosure(int state, @NotNull BitSet states) {
        // Without recursion, whose depth would be the number of optional directories of the pattern, as **/ repeated
        var pending = new ArrayDeque<Integer>();
        pending.push(state);
        while (!pending.isEmpty()) {
            int current = pending.pop();
            if (!states.get(current)) {
                states.set(current);
                for (int target : epsilon.get(current)) {
                    pending.push(target);
                }
            }
        }
    }

    private int addState(IntPredicate predicate, IntPredicate whole, int nextState, int[] epsilonTargets) {
        accepts.add(predicate);
        wholes.add(whole);
        next.add(nextState);
        epsilon.add(epsilonTargets);
        return accepts.size() - 1;
    }

    /**
     * Builds the states of the given parts, which go to the given state once they are read, and returns the first one.
     */
    private int build(@NotNull List<Node> parts, int then) {
        int state = then;
        for (int i = parts.size() - 1; i >= 0; i--) {
            state = build(parts.get(i), state);
        }
        return state;
    }

    private int build(@NotNull Node node, int then) {
        return switch (node) {
            case One one -> addState(one.accepts(), one.whole(), then, new int[0]);
            case Many many -> {
                // A state which reads a character and comes back, or goes on without reading one
                int loop = addState(null, null, -1, new int[0]);
                int read = addState(many.accepts(), null, loop, new int[0]);
                epsilon.set(loop, new int[]{read, then});
                yield loop;
            }
            case Optional optional -> addState(null, null, -1, new int[]{build(optional.parts(), then), then});
            case Group group -> {
                int[] alternatives = group.alternatives().stream()
                        .mapToInt(alternative -> build(alternative, then))
                        .toArray();
                yield addState(null, null, -1, alternatives);
            }
        };
    }

    /**
     * Reads a glob pattern as {@link PathPatternMatcher#toRegex(String, boolean)} does.
     */
    private static final class Parser {

        // What '.' of a regular expression doesn't match, without DOTALL
        private static final IntPredicate NOT_LINE_TERMINATOR = c -> c != '\n' && c != '\r' && c != '\u0085'
                && c != '\u2028' && c != '\u2029';

        private final String glob;
        private final boolean dos;
        // True for a pattern in its decomposed form, of a file system which matches canonically equivalent paths alike
        private final boolean canonical;
        private final char separator;
        private final IntPredicate notSeparator;
        private int i;

        private Parser(@NotNull String glob, boolean dos, boolean canonical) {
            this.glob = glob;
            this.dos = dos;
            this.canonical = canonical;
            this.separator = dos ? '\\' : '/';
            this.notSeparator = c -> c != separator;
        }

        @NotNull List<Node> parse() {
            List<Node> parts = new ArrayList<>();
            List<List<Node>> alternatives = null;
            List<Node> alternative = parts;
            while (i < glob.length()) {
                if (glob.startsWith("/**", i)) {
                    // A separator and any directories, or nothing
                    alternative.add(new Optional(List.of(literal(separator), new Many(NOT_LINE_TERMINATOR))));
                    i += 3;
                    continue;
                }
                if (glob.startsWith("**/", i)) {
                    // Any directories and a separator, or nothing
                    alternative.add(new Optional(List.of(new Many(NOT_LINE_TERMINATOR), literal(separator))));
                    i += 3;
                    continue;
                }
                int c = glob.codePointAt(i);
                i += Character.charCount(c);
                switch (c) {
                    case '\\' -> {
                        if (i == glob.length()) {
                            throw new PatternSyntaxException("No character to escape", glob, i - 1);
                        }
                        int escaped = glob.codePointAt(i);
                        i += Character.charCount(escaped);
                        alternative.add(literal(escaped));
                    }
                    case '/' -> alternative.add(literal(separator));
                    case '[' -> alternative.add(bracketExpression());
                    case '{' -> {
                        if (alternatives != null) {
                            throw new PatternSyntaxException("Cannot nest groups", glob, i - 1);
                        }
                        alternatives = new ArrayList<>();
                        alternative = new ArrayList<>();
                        alternatives.add(alternative);
                    }
                    case '}' -> {
                        if (alternatives != null) {
                            parts.add(new Group(alternatives));
                            alternatives = null;
                            alternative = parts;
                        } else {
                            alternative.add(literal('}'));
                        }
                    }
                    case ',' -> {
                        if (alternatives != null) {
                            alternative = new ArrayList<>();
                            alternatives.add(alternative);
                        } else {
                            alternative.add(literal(','));
                        }
                    }
                    case '*' -> {
                        // Not the first * of a **/, as in ***/, which is a * and an optional directory
                        if (i < glob.length() && glob.charAt(i) == '*' && !glob.startsWith("**/", i)) {
                            // Across directories
                            alternative.add(new Many(NOT_LINE_TERMINATOR));
                            i++;
                        } else {
                            alternative.add(new Many(notSeparator));
                        }
                    }
                    case '?' -> alternative.add(canonical ? new One(notSeparator, notSeparator) : new One(notSeparator));
                    default -> alternative.add(literal(c));
                }
            }
            if (alternatives != null) {
                throw new PatternSyntaxException("Missing '}'", glob, i - 1);
            }
            return parts;
        }

        /**
         * Returns the part which reads the bracket expression whose [ is before the current index, as the class of its
         * regular expression, which matches one character at a time, and moves the index after its ]. In the
         * decomposed form of a pattern, it reads the composed form of the bracket expression, as CANON_EQ does, in
         * which é is one member, and {@code é-ê} a valid range, rather than an e, an accent, and a range from the
         * accent to e: it then reads one whole character, and, unless it is negated, one character, which it has as a
         * member, but not the e of é for {@code [é]}, nor the e, followed by the accent, for {@code [!é]}.
         */
        private @NotNull One bracketExpression() {
            var regex = new StringBuilder();
            if (!canonical) {
                i = PathPatternMatcher.appendBracketExpression(glob, i, dos, regex);
                return new One(classOf(regex));
            }
            // Its first ], which nothing escapes in a bracket expression, ends it, and composes with nothing
            int close = glob.indexOf(']', i);
            int end = close < 0 ? glob.length() : close + 1;
            String composed = Normalizer.normalize(glob.substring(i - 1, end), Normalizer.Form.NFC);
            PathPatternMatcher.appendBracketExpression(composed, 1, dos, regex);
            i = end;
            IntPredicate member = classOf(regex);
            return new One(composed.startsWith("[!") ? null : member, member);
        }

        private @NotNull IntPredicate classOf(@NotNull StringBuilder regex) {
            var pattern = dos
                    ? Pattern.compile(regex.toString(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)
                    : Pattern.compile(regex.toString());
            return ch -> pattern.matcher(Character.toString(ch)).matches();
        }

        /**
         * Returns the part which reads the given character, ignoring its case on a file system with \ as separator, as
         * a regular expression compiled with CASE_INSENSITIVE and UNICODE_CASE does (java.util.regex.Pattern.single):
         * a character without case matches itself only, and another one matches the characters whose lower case of
         * their upper case is its own.
         */
        private @NotNull One literal(int expected) {
            if (!dos) {
                return new One(c -> c == expected);
            }
            int upper = Character.toUpperCase(expected);
            int lower = Character.toLowerCase(upper);
            if (upper == lower) {
                return new One(c -> c == expected);
            }
            return new One(c -> c == lower || Character.toLowerCase(Character.toUpperCase(c)) == lower);
        }
    }
}
