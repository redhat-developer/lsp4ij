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
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.ui;

import com.intellij.openapi.util.IconLoader;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.scale.ScaleContext;
import com.intellij.util.ui.ImageUtil;
import com.sun.net.httpserver.HttpServer;
import org.jetbrains.annotations.NotNull;

import javax.imageio.ImageIO;
import javax.swing.Icon;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The icon which the user gives a language server is made from an SVG or a PNG image, of any size (#3081).
 */
public class ServerIconsTest extends BasePlatformTestCase {

    private static final String RED_SVG = "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"200px\" height=\"200px\">"
            + "<rect width=\"200\" height=\"200\" fill=\"#ff0000\"/></svg>";

    public void testALargeSvgImageIsShownInTheSizeOfAnIcon() throws IOException {
        String icon = ServerIcons.fromImage(utf8(RED_SVG));

        assertTrue(icon, icon.contains("viewBox=\"0 0 200 200\""));
        assertIcon(Color.RED, icon);
    }

    public void testAnImageWithADocumentTypeLoadsNothingElse() throws IOException {
        String icon = ServerIcons.fromImage(utf8("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE svg PUBLIC \"-//W3C//DTD SVG 1.1//EN\" \"http://localhost:1/svg11.dtd\" "
                + "[<!ENTITY secret SYSTEM \"file:///etc/hosts\">]>\n"
                + RED_SVG.replace("</svg>", "<title>&secret;</title></svg>")));

        assertFalse(icon, icon.contains("DOCTYPE"));
        assertFalse(icon, icon.contains("localhost"));
        assertIcon(Color.RED, icon);
    }

    public void testAPngImageIsStoredInAnSvgImageScaledDown() throws IOException {
        String icon = ServerIcons.fromImage(png(512, 512, Color.BLUE));

        assertTrue(icon, icon.startsWith("<svg"));
        assertTrue(icon, icon.contains("viewBox=\"0 0 64 64\""));
        assertTrue(icon, icon.contains("data:image/png;base64,"));
        assertIcon(Color.BLUE, icon);
    }

    public void testAnIconIsTheSameOnceItIsReadAgain() throws IOException {
        for (byte[] image : new byte[][]{utf8(RED_SVG), png(512, 256, Color.BLUE)}) {
            String icon = ServerIcons.fromImage(image);
            assertEquals(icon, ServerIcons.fromImage(utf8(icon)));
        }
    }

    public void testWhatIsNoImageGivesNoIcon() {
        for (String text : new String[]{"", "no image", "<html><body>404</body></html>", "<svg", "{}"}) {
            assertNotAnIcon(utf8(text));
            assertNull(text, ServerIcons.toIcon(text));
        }
        // The signature of a PNG image, and no more
        assertNotAnIcon(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'});
        assertNull(ServerIcons.toIcon(null));
    }

    public void testATooLargeImageGivesNoIcon() throws IOException {
        assertNotAnIcon(new byte[ServerIcons.MAX_FILE_SIZE + 1]);
        String svg = RED_SVG.replace("</svg>", "<desc>" + "a".repeat(ServerIcons.MAX_ICON_LENGTH) + "</desc></svg>");
        assertNotAnIcon(utf8(svg));
        assertNull(ServerIcons.toIcon(svg));
        assertNotAnIcon(png(4097, 1, Color.BLUE));
        // A short text which its document type makes a long one
        String expanding = "<!DOCTYPE svg [<!ENTITY long \"" + "a".repeat(10_000) + "\">]>"
                + RED_SVG.replace("</svg>", "<desc>" + "&long;".repeat(30) + "</desc></svg>");
        assertNotAnIcon(utf8(expanding));
        assertNull(ServerIcons.toIcon(expanding));
    }

    public void testOnlyAnHttpUrlIsTheUrlOfAnImage() {
        assertTrue(ServerIcons.isImageUrl("https://example.com/icon.svg"));
        assertTrue(ServerIcons.isImageUrl(" http://example.com/icon.png "));
        for (String url : new String[]{null, "", "icon.svg", "file:///tmp/icon.svg", "https://", "https://a b/c"}) {
            assertFalse(url, ServerIcons.isImageUrl(url));
        }
    }

    public void testAnImageIsDownloadedOnce() throws IOException {
        var requests = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            byte[] image = switch (exchange.getRequestURI().getPath()) {
                case "/icon.svg" -> utf8(RED_SVG);
                case "/large.svg" -> new byte[2 * ServerIcons.MAX_FILE_SIZE];
                default -> null;
            };
            try (exchange) {
                exchange.sendResponseHeaders(image != null ? 200 : 404, image != null ? image.length : -1);
                if (image != null) {
                    exchange.getResponseBody().write(image);
                }
            } catch (IOException e) {
                // The client stopped reading the large image
            }
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort();
            String icon = ServerIcons.download(url + "/icon.svg", null);

            assertIcon(Color.RED, icon);
            assertIcon(Color.RED, icon);
            assertEquals(1, requests.get());
            assertThrows(IOException.class, () -> ServerIcons.download(url + "/missing.svg", null));
            assertThrows(IOException.class, () -> ServerIcons.download(url + "/large.svg", null));
        } finally {
            server.stop(0);
        }
    }

    private static void assertNotAnIcon(byte @NotNull [] image) {
        assertThrows(IOException.class, () -> ServerIcons.fromImage(image));
    }

    /**
     * Asserts that the given icon is shown in the size of an icon, with the given color in its middle.
     */
    private static void assertIcon(@NotNull Color expected, @NotNull String text) {
        Icon icon = ServerIcons.toIcon(text);
        assertNotNull(text, icon);
        // The image, as IntelliJ paints no icon without a display
        var image = ImageUtil.toBufferedImage(IconLoader.toImage(icon, ScaleContext.createIdentity()));
        assertEquals(16, image.getWidth());
        assertEquals(16, image.getHeight());
        assertEquals(expected, new Color(image.getRGB(8, 8), true));
    }

    private static byte @NotNull [] utf8(@NotNull String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static byte @NotNull [] png(int width, int height, @NotNull Color color) throws IOException {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        graphics.setColor(color);
        graphics.fillRect(0, 0, width, height);
        graphics.dispose();
        var png = new ByteArrayOutputStream();
        ImageIO.write(image, "png", png);
        return png.toByteArray();
    }
}
