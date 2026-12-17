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
    }
}
