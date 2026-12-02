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
package com.redhat.devtools.lsp4ij.features.semanticTokens;

import com.intellij.testFramework.UsefulTestCase;
import com.intellij.util.ThreeState;
import org.eclipse.lsp4j.SemanticTokenModifiers;
import org.eclipse.lsp4j.SemanticTokenTypes;

import java.util.List;

/**
 * The custom semantic token types and modifiers that a language server declares (#871): a custom type gets the colors
 * and the behavior of its super type, a standard type or another custom type, unless it says otherwise, and a custom
 * modifier adds its super modifier.
 */
public class SemanticTokenTypeResolverTest extends UsefulTestCase {

    public void testACustomTypeGetsTheBehaviorOfItsSuperType() {
        // RobotCode's keywordCall, as a function
        var resolver = types(new LSPSemanticTokenType("keywordCall", SemanticTokenTypes.Function));

        assertTrue(resolver.isDeclared("keywordCall"));
        assertEquals(SemanticTokenTypes.Function, resolver.getStandardType("keywordCall"));
        assertEquals(ThreeState.YES, resolver.isIdentifier("keywordCall"));
        assertEquals(ThreeState.NO, resolver.isType("keywordCall"));
        assertFalse(resolver.isKeyword("keywordCall"));
        assertFalse(resolver.isDeclaration("keywordCall"));
        assertNull(resolver.getTextAttributesKey("keywordCall"));
    }

    public void testASuperTypeMayBeAnotherCustomType() {
        // TypeScript's member, built in, is a method
        var resolver = types(
                new LSPSemanticTokenType("field", "member"),
                new LSPSemanticTokenType("privateField", "field"));

        assertEquals(SemanticTokenTypes.Method, resolver.getStandardType("field"));
        assertEquals(SemanticTokenTypes.Method, resolver.getStandardType("privateField"));
        assertEquals(ThreeState.YES, resolver.isIdentifier("privateField"));
    }

    public void testWhatACustomTypeSaysReplacesWhatItsSuperTypeSays() {
        var resolver = types(
                new LSPSemanticTokenType("keywordName", SemanticTokenTypes.Function).withDeclaration(true),
                new LSPSemanticTokenType("controlFlow", SemanticTokenTypes.Function).withIdentifier(false).withKeyword(true),
                new LSPSemanticTokenType("alias", SemanticTokenTypes.Variable).withType(true));

        assertTrue(resolver.isDeclaration("keywordName"));
        assertEquals(ThreeState.YES, resolver.isIdentifier("keywordName"));
        assertEquals(ThreeState.NO, resolver.isIdentifier("controlFlow"));
        assertTrue(resolver.isKeyword("controlFlow"));
        // Still colored as its super type
        assertEquals(SemanticTokenTypes.Function, resolver.getStandardType("controlFlow"));
        assertEquals(ThreeState.YES, resolver.isType("alias"));
    }

    public void testWhatTheSuperTypeSaysIsInheritedThroughTheCustomTypes() {
        var resolver = types(
                new LSPSemanticTokenType("definition", SemanticTokenTypes.Function).withDeclaration(true),
                new LSPSemanticTokenType("testDefinition", "definition"));

        assertTrue(resolver.isDeclaration("testDefinition"));
    }

    public void testATypeThatTheLanguageServerDeclaresReplacesABuiltInType() {
        assertEquals("jdtls's record, built in", SemanticTokenTypes.Class,
                SemanticTokenTypeResolver.BUILT_IN.getStandardType("record"));

        var resolver = types(new LSPSemanticTokenType("record", SemanticTokenTypes.Struct));

        assertEquals(SemanticTokenTypes.Struct, resolver.getStandardType("record"));
        assertEquals("Another built-in type stays", SemanticTokenTypes.Type, resolver.getStandardType("builtinType"));
        assertFalse(resolver.isDeclared("builtinType"));
    }

    public void testATextAttributesKeyIsInheritedUnlessReplaced() {
        var resolver = types(
                new LSPSemanticTokenType("gotoLabel", "label"),
                new LSPSemanticTokenType("special", SemanticTokenTypes.Keyword).withTextAttributesKey("DEFAULT_KEYWORD"),
                new LSPSemanticTokenType("verySpecial", "special").withTextAttributesKey("DEFAULT_CONSTANT"));

        assertEquals("the built-in label's", SemanticTokensHighlightingColors.LABEL.getExternalName(),
                resolver.getTextAttributesKey("gotoLabel"));
        assertEquals("DEFAULT_KEYWORD", resolver.getTextAttributesKey("special"));
        assertEquals("DEFAULT_CONSTANT", resolver.getTextAttributesKey("verySpecial"));
    }

    public void testACustomTypeWithoutASuperTypeIsNeitherAnIdentifierNorAType() {
        var resolver = types(new LSPSemanticTokenType("punctuation", null));

        assertNull(resolver.getStandardType("punctuation"));
        assertEquals(ThreeState.NO, resolver.isIdentifier("punctuation"));
        assertEquals(ThreeState.NO, resolver.isType("punctuation"));
    }

    public void testATypeWhichIsNeitherStandardNorCustomIsUnknown() {
        var resolver = types(new LSPSemanticTokenType("keywordCall", SemanticTokenTypes.Function));

        assertNull(resolver.getStandardType("lifetime"));
        assertEquals(ThreeState.UNSURE, resolver.isIdentifier("lifetime"));
        assertEquals(ThreeState.UNSURE, resolver.isType("lifetime"));
        assertEquals(ThreeState.UNSURE, resolver.isIdentifier(null));
    }

    public void testACycleOfSuperTypesLeadsToNoStandardType() {
        var resolver = types(
                new LSPSemanticTokenType("a", "b"),
                new LSPSemanticTokenType("b", "a"),
                new LSPSemanticTokenType("self", "self"));

        assertNull(resolver.getStandardType("a"));
        assertNull(resolver.getStandardType("self"));
        assertEquals(ThreeState.NO, resolver.isIdentifier("a"));
    }

    public void testAStandardTypeIsItself() {
        var resolver = types(new LSPSemanticTokenType("keywordCall", SemanticTokenTypes.Function));

        assertEquals(SemanticTokenTypes.Class, resolver.getStandardType(SemanticTokenTypes.Class));
        assertEquals(ThreeState.YES, resolver.isType(SemanticTokenTypes.Class));
        assertEquals(ThreeState.NO, resolver.isIdentifier(SemanticTokenTypes.Keyword));
        assertTrue(resolver.isKeyword(SemanticTokenTypes.Modifier));
    }

    public void testANameDeclaredTwiceCountsAsFirstDeclared() {
        var resolver = types(
                new LSPSemanticTokenType("twice", SemanticTokenTypes.Function),
                new LSPSemanticTokenType("twice", SemanticTokenTypes.Class));

        assertEquals(SemanticTokenTypes.Function, resolver.getStandardType("twice"));
    }

    public void testACustomModifierAddsItsSuperModifiers() {
        var resolver = new SemanticTokenTypeResolver(List.of(), List.of(
                new LSPSemanticTokenModifier("constant", SemanticTokenModifiers.Readonly),
                new LSPSemanticTokenModifier("obsolete", "old"),
                new LSPSemanticTokenModifier("old", SemanticTokenModifiers.Deprecated),
                new LSPSemanticTokenModifier("loop", "loop"),
                new LSPSemanticTokenModifier("plain", null)));

        assertEquals(List.of("constant", SemanticTokenModifiers.Readonly),
                resolver.withSuperModifiers(List.of("constant")));
        assertEquals(List.of("obsolete", "old", SemanticTokenModifiers.Deprecated),
                resolver.withSuperModifiers(List.of("obsolete")));
        assertEquals("A super modifier that the token has already is not added again",
                List.of(SemanticTokenModifiers.Readonly, "constant"),
                resolver.withSuperModifiers(List.of(SemanticTokenModifiers.Readonly, "constant")));
        assertEquals(List.of("loop"), resolver.withSuperModifiers(List.of("loop")));

        var standard = List.of(SemanticTokenModifiers.Static, "plain");
        assertSame("Modifiers without a custom super modifier are left as they are", standard,
                resolver.withSuperModifiers(standard));
    }

    private static SemanticTokenTypeResolver types(LSPSemanticTokenType... types) {
        return new SemanticTokenTypeResolver(List.of(types), List.of());
    }
}
