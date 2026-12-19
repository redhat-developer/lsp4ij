/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.project;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/**
 * The paths of the project and of the home in a command which a project shares, with fixed paths, so that the forms of
 * Windows are tested on every OS.
 */
public class ProjectServerPathCodecTest {

    private static final ProjectServerPathCodec WINDOWS = new ProjectServerPathCodec("C:/Users/me/proj", "C:\\Users\\me", false);
    private static final ProjectServerPathCodec UNIX = new ProjectServerPathCodec("/home/me/proj", "/home/me/", true);

    @Test
    public void aWindowsPathIsFoundWithEitherSeparatorAndInAnyCase() {
        assertEquals("$PROJECT_DIR$\\bin\\server.exe --log $USER_HOME$\\logs",
                WINDOWS.collapse("C:\\Users\\me\\proj\\bin\\server.exe --log c:\\users\\ME\\logs"));
        assertEquals("\"$PROJECT_DIR$/bin/server.exe\" --cwd=$PROJECT_DIR$",
                WINDOWS.collapse("\"C:/Users/me/proj/bin/server.exe\" --cwd=C:\\Users\\me\\proj"));
    }

    @Test
    public void aUnixPathIsFoundInItsCaseOnly() {
        assertEquals("$PROJECT_DIR$/bin/server --log $USER_HOME$/logs", UNIX.collapse("/home/me/proj/bin/server --log /home/me/logs"));
        assertEquals("/HOME/me/proj/bin/server", UNIX.collapse("/HOME/me/proj/bin/server"));
    }

    @Test
    public void aPathWhichOnlyStartsWithTheProjectOrTheHomeStays() {
        assertEquals("in the home, not in the project", "/home/me2/server $USER_HOME$/proj-old/server",
                UNIX.collapse("/home/me2/server /home/me/proj-old/server"));
        assertEquals("C:\\Users\\me.backup", WINDOWS.collapse("C:\\Users\\me.backup"));
    }

    @Test
    public void onlyWholeComponentsOfAPathAreAMacro() {
        var codec = new ProjectServerPathCodec("/work/app", "/home/me", true);

        assertEquals("/work/app+tools/bin/server /home/me+old/logs", codec.collapse("/work/app+tools/bin/server /home/me+old/logs"));
        assertEquals("$PROJECT_DIR$/tools/bin/server $USER_HOME$/logs", codec.collapse("/work/app/tools/bin/server /home/me/logs"));
        assertEquals("\"$PROJECT_DIR$\" --cwd=$PROJECT_DIR$ '$USER_HOME$'", codec.collapse("\"/work/app\" --cwd=/work/app '/home/me'"));
        assertEquals("C:\\Users\\me+old\\logs $USER_HOME$\\logs", WINDOWS.collapse("C:\\Users\\me+old\\logs C:\\Users\\me\\logs"));
    }

    @Test
    public void aPathWhichNeedsBackslashesStays() {
        assertEquals("\\\\?\\C:\\Users\\me\\proj\\server.exe --cwd=\\\\.\\C:\\Users\\me \"\\\\?\\C:\\Users\\me\\proj\" $USER_HOME$\\logs",
                WINDOWS.collapse("\\\\?\\C:\\Users\\me\\proj\\server.exe --cwd=\\\\.\\C:\\Users\\me \"\\\\?\\C:\\Users\\me\\proj\" C:\\Users\\me\\logs"));
    }

    @Test
    public void aRootOrNoPathIsNoMacro() {
        var roots = new ProjectServerPathCodec("/", "C:\\", true);
        assertEquals("/usr/bin/server C:\\server", roots.collapse("/usr/bin/server C:\\server"));
        assertEquals("/home/me/server", new ProjectServerPathCodec(null, null, true).collapse("/home/me/server"));
        assertEquals("{\"a\": \"/home/me/server\"}", roots.collapseJson("{\"a\": \"/home/me/server\"}"));
    }

    @Test
    public void aPathInAJsonStringIsFoundAsItsEscapesWriteIt() {
        // In the text of the JSON, C:\Users\me is C:\\Users\\me, and any character may be escaped, as / and C here,
        // whose escapes stay as they are around the macro, as those of the other characters of the string
        assertEquals("""
                        {"a": "$USER_HOME$\\\\logs\\n", "b": "$USER_HOME$\\/logs", "c": "$PROJECT_DIR$\\\\caf\\u00e9"}""",
                WINDOWS.collapseJson("""
                        {"a": "C:\\\\Users\\\\me\\\\logs\\n", "b": "C:\\/Users\\/me\\/logs", "c": "\\u0043:/users/ME/proj\\\\caf\\u00e9"}"""));
    }

    @Test
    public void aPathInAJsonStringEndsOnlyWithASeparatorOrWithTheString() {
        // A name can have a space, a quote, an apostrophe or =, which end a path in a command line
        assertEquals("""
                        ["/home/me old/cache", "/home/me\\"x", "/home/me'x", "/home/me=x", "/home/me-old", "/home/me+old"]""",
                UNIX.collapseJson("""
                        ["/home/me old/cache", "/home/me\\"x", "/home/me'x", "/home/me=x", "/home/me-old", "/home/me+old"]"""));
        assertEquals("""
                        ["$USER_HOME$", "$USER_HOME$/", "$USER_HOME$\\\\logs", "$PROJECT_DIR$"]""",
                UNIX.collapseJson("""
                        ["/home/me", "/home/me/", "/home/me\\\\logs", "/home/me/proj"]"""));
    }

    @Test
    public void aPathInAJsonStringStartsWithTheStringOrAfterACharacterWhichCantContinueAName() {
        // As the commands of an installer, and a list of paths
        assertEquals("""
                        ["--x=$USER_HOME$/a b", "-data \\"$PROJECT_DIR$/data\\"", "/usr/bin:$USER_HOME$/bin", "/opt/home/me/x"]""",
                UNIX.collapseJson("""
                        ["--x=/home/me/a b", "-data \\"/home/me/proj/data\\"", "/usr/bin:/home/me/bin", "/opt/home/me/x"]"""));
    }

    @Test
    public void theNamesOfJsonStayWhenOnlyItsValuesAreMacros() {
        String json = """
                {"/home/me/a": "/home/me/b", "list": ["/home/me/c"], "map": {"/home/me/d" : {"/home/me/e": null}}}""";

        assertEquals("""
                {"/home/me/a": "$USER_HOME$/b", "list": ["$USER_HOME$/c"], "map": {"/home/me/d" : {"/home/me/e": null}}}""",
                UNIX.collapseJsonValues(json));
        assertEquals("""
                {"$USER_HOME$/a": "$USER_HOME$/b", "list": ["$USER_HOME$/c"], "map": {"$USER_HOME$/d" : {"$USER_HOME$/e": null}}}""",
                UNIX.collapseJson(json));
    }

    @Test
    public void aNameWhichACommentSeparatesFromItsColonStays() {
        // As JSON with comments, which debug configurations may be, has them before the colon of a member
        assertEquals("""
                        {"/home/me/src" /* source */: "/tmp/src",
                         "/home/me/out" // output
                           : "$USER_HOME$/out"}""",
                UNIX.collapseJsonValues("""
                        {"/home/me/src" /* source */: "/tmp/src",
                         "/home/me/out" // output
                           : "/home/me/out"}"""));
    }

    @Test
    public void theCommentsOfJsonAndAStringWhichIsNotValidStay() {
        assertEquals("""
                        {
                          // the "cache of /home/me
                          /* in /home/me */ "a": "$USER_HOME$/a",
                          "b": "/home/me/\\x",
                          "c": "/home/me/c""",
                UNIX.collapseJson("""
                        {
                          // the "cache of /home/me
                          /* in /home/me */ "a": "/home/me/a",
                          "b": "/home/me/\\x",
                          "c": "/home/me/c"""));
    }

    @Test
    public void aPathInAJsonStringWhichNeedsBackslashesStays() {
        // \\?\C:\Users\me\proj, as JSON writes it
        assertEquals("""
                        ["\\\\\\\\?\\\\C:\\\\Users\\\\me\\\\proj", "$USER_HOME$\\\\logs"]""",
                WINDOWS.collapseJson("""
                        ["\\\\\\\\?\\\\C:\\\\Users\\\\me\\\\proj", "C:\\\\Users\\\\me\\\\logs"]"""));
    }
}
