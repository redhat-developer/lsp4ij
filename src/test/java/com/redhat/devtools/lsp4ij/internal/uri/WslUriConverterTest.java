/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.internal.uri;

import org.junit.Test;

import java.io.File;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

public class WslUriConverterTest {

    private final WslUriConverter converter = new WslUriConverter();

    @Test
    public void toUri_wslLocalhost() {
        File file = new File("\\\\wsl.localhost\\Ubuntu-22.04\\home\\user\\file.txt");
        URI uri = converter.toUri(file);
        assertNotNull(uri);
        assertEquals("file://wsl.localhost/Ubuntu-22.04/home/user/file.txt", uri.toString());
    }

    @Test
    public void toUri_wslDollar() {
        File file = new File("\\\\wsl$\\Ubuntu\\home\\user\\file.txt");
        URI uri = converter.toUri(file);
        assertNotNull(uri);
        assertEquals("file://wsl$/Ubuntu/home/user/file.txt", uri.toString());
    }

    /**
     * @see <a href="https://github.com/redhat-developer/lsp4ij/issues/1794">Issue #1794</a>
     */
    @Test
    public void toUri_nonAsciiCharacters() {
        File file = new File("\\\\wsl.localhost\\Ubuntu-22.04\\home\\user\\projects\\Промпт для пересказа.md");
        URI uri = converter.toUri(file);
        assertNotNull(uri);
        assertEquals("file", uri.getScheme());
        assertEquals("wsl.localhost", uri.getAuthority());
        assertEquals("/Ubuntu-22.04/home/user/projects/Промпт для пересказа.md", uri.getPath());
    }

    @Test
    public void toUri_nonWslPath() {
        File file = new File("C:\\Users\\user\\file.txt");
        URI uri = converter.toUri(file);
        assertNull(uri);
    }

    @Test
    public void toUncPath_wslLocalhost() {
        assertEquals("\\\\wsl.localhost\\Ubuntu-22.04\\home\\user\\file.txt",
                WslUriConverter.toUncPath("file://wsl.localhost/Ubuntu-22.04/home/user/file.txt"));
    }

    @Test
    public void toUncPath_wslDollar() {
        assertEquals("\\\\wsl$\\Ubuntu\\home\\user\\file.txt",
                WslUriConverter.toUncPath("file://wsl$/Ubuntu/home/user/file.txt"));
    }

    /**
     * {@link UriConverterManager#findResourceFor(String)} decodes the URI that {@link WslUriConverter#toUri(File)}
     * creates for a path with a space before it asks the converters.
     */
    @Test
    public void toUncPath_spaceDecodedByTheManager() {
        String path = "\\\\wsl.localhost\\Ubuntu-22.04\\home\\user\\robot project\\file.txt";
        String uri = converter.toUri(new File(path)).toString();
        assertEquals("file://wsl.localhost/Ubuntu-22.04/home/user/robot%20project/file.txt", uri);
        assertEquals(path, WslUriConverter.toUncPath(URLDecoder.decode(uri, StandardCharsets.UTF_8)));
    }

    /**
     * @see <a href="https://github.com/redhat-developer/lsp4ij/issues/1794">Issue #1794</a>
     */
    @Test
    public void toUncPath_nonAsciiCharacters() {
        String path = "\\\\wsl.localhost\\Ubuntu-22.04\\home\\user\\projects\\Промпт для пересказа.md";
        String uri = converter.toUri(new File(path)).toString();
        assertEquals(path, WslUriConverter.toUncPath(URLDecoder.decode(uri, StandardCharsets.UTF_8)));
    }

    @Test
    public void toUncPath_nonWslUri() {
        assertNull(WslUriConverter.toUncPath("file:///C:/Users/user/file.txt"));
    }
}
