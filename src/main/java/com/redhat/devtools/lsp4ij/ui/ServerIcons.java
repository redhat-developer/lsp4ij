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

import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.util.IconLoader;
import com.intellij.ui.scale.ScaleContext;
import com.intellij.util.ImageLoader;
import com.intellij.util.io.DigestUtil;
import com.intellij.util.io.HttpRequests;
import com.intellij.util.ui.ImageUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import javax.imageio.ImageIO;
import javax.swing.Icon;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.StringWriter;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The icons which the user gives their own language servers (#3081). An icon is the text of an SVG image, which the
 * settings, a folder of a project and a template keep as they keep their other texts: a PNG image is stored in an SVG
 * one, scaled down, so that there is one format. IntelliJ loads nothing else from an SVG image than what the image has
 * in itself, so an icon which a project shares can't make the IDE connect to a site.
 */
@ApiStatus.Internal
public final class ServerIcons {

    private static final Logger LOGGER = LoggerFactory.getLogger(ServerIcons.class);

    /**
     * The largest image file, and the largest answer of a URL, which is read.
     */
    public static final int MAX_FILE_SIZE = 1024 * 1024;

    /**
     * The longest text of an icon, which the settings keep for each language server.
     */
    public static final int MAX_ICON_LENGTH = 256 * 1024;

    private static final int ICON_SIZE = 16;
    // Four times the icon, for a zoomed IDE on a HiDPI screen
    private static final int MAX_PNG_SIZE = 4 * ICON_SIZE;
    private static final int MAX_PIXELS_PER_SIDE = 4096;
    private static final int TIMEOUT_MILLIS = 15_000;
    private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};
    private static final Pattern LENGTH = Pattern.compile("\\s*(\\d+(?:\\.\\d+)?|\\.\\d+)\\s*(?:px)?\\s*");
    private static final String SVG_NAMESPACE = "http://www.w3.org/2000/svg";

    private ServerIcons() {
    }

    /**
     * Returns the icon of the given image file.
     *
     * @param image the content of an SVG or a PNG image.
     * @return the text of the icon, an SVG image.
     * @throws IOException if the content is no such image, or too large, with a message for the user.
     */
    public static @NotNull String fromImage(byte @NotNull [] image) throws IOException {
        if (image.length > MAX_FILE_SIZE) {
            throw tooLarge();
        }
        String icon = Arrays.equals(image, 0, Math.min(image.length, PNG_SIGNATURE.length),
                PNG_SIGNATURE, 0, PNG_SIGNATURE.length) ? fromPng(image) : normalize(image);
        if (toIcon(icon) == null) {
            throw notAnImage(null);
        }
        return icon;
    }

    /**
     * Downloads the image of the given URL, and returns its icon, which needs the URL no more.
     *
     * @param url       the HTTP or HTTPS URL of an SVG or a PNG image.
     * @param indicator the progress, which can cancel the download, or null.
     * @return the text of the icon, an SVG image.
     * @throws IOException if the download fails, or if the URL gives no such image, or one which is too large.
     */
    public static @NotNull String download(@NotNull String url, @Nullable ProgressIndicator indicator)
            throws IOException {
        byte[] image = HttpRequests.request(url.trim())
                .connectTimeout(TIMEOUT_MILLIS)
                .readTimeout(TIMEOUT_MILLIS)
                .connect(request -> {
                    var content = new ByteArrayOutputStream();
                    byte[] buffer = new byte[16 * 1024];
                    var in = request.getInputStream();
                    for (int read = in.read(buffer); read >= 0; read = in.read(buffer)) {
                        if (indicator != null) {
                            indicator.checkCanceled();
                        }
                        content.write(buffer, 0, read);
                        if (content.size() > MAX_FILE_SIZE) {
                            throw tooLarge();
                        }
                    }
                    return content.toByteArray();
                });
        return fromImage(image);
    }

    /**
     * Returns true if the given text is an HTTP or HTTPS URL, which {@link #download} takes.
     *
     * @param url the text.
     * @return true if it is such a URL.
     */
    public static boolean isImageUrl(@Nullable String url) {
        if (StringUtils.isBlank(url)) {
            return false;
        }
        try {
            URI uri = new URI(url.trim());
            return ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null;
        } catch (URISyntaxException e) {
            return false;
        }
    }

    /**
     * Returns the icon of the given text to show, in the size of the icons of a tree, whatever the size of the image.
     *
     * @param icon the text of an icon, an SVG image, which may come from a file which the user wrote.
     * @return the icon, or null if there is none, or if it can't be shown, as the log then says.
     */
    public static @Nullable Icon toIcon(@Nullable String icon) {
        if (StringUtils.isBlank(icon)) {
            return null;
        }
        if (icon.length() > MAX_ICON_LENGTH) {
            LOGGER.warn("The icon of a language server is too large: {} characters", icon.length());
            return null;
        }
        try {
            // IntelliJ loads an icon from a file, for the scale of each screen
            var file = fileOf(normalize(icon.getBytes(StandardCharsets.UTF_8)));
            Icon loaded = IconLoader.findIcon(file.toUri().toURL(), false);
            // With a scale: without one, IntelliJ gives no image where there is no display
            if (loaded != null && IconLoader.toImage(loaded, ScaleContext.create()) != null) {
                return loaded;
            }
            LOGGER.warn("The icon of a language server can't be shown");
        } catch (IOException e) {
            LOGGER.warn("The icon of a language server can't be shown: {}", e.getMessage());
        }
        return null;
    }

    private static @NotNull Path fileOf(@NotNull String svg) throws IOException {
        byte[] content = svg.getBytes(StandardCharsets.UTF_8);
        String name = HexFormat.of().formatHex(DigestUtil.sha256().digest(content)) + ".svg";
        Path folder = PathManager.getSystemDir().resolve("lsp4ij").resolve("icons");
        Path file = folder.resolve(name);
        if (!Files.exists(file)) {
            Files.createDirectories(folder);
            // Whole at once, as another thread may load the same icon
            Path written = Files.createTempFile(folder, "icon", ".tmp");
            try {
                Files.write(written, content);
                Files.move(written, file, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                // Another thread wrote the same content meanwhile, and Windows doesn't replace a file which is read
                if (!Files.exists(file)) {
                    throw e;
                }
            } finally {
                Files.deleteIfExists(written);
            }
        }
        return file;
    }

    private static @NotNull String fromPng(byte @NotNull [] png) throws IOException {
        BufferedImage image = readPng(png);
        int largest = Math.max(image.getWidth(), image.getHeight());
        byte[] content = png;
        if (largest > MAX_PNG_SIZE) {
            double scale = (double) MAX_PNG_SIZE / largest;
            image = ImageUtil.toBufferedImage(ImageLoader.scaleImage(image,
                    Math.max(1, (int) Math.round(image.getWidth() * scale)),
                    Math.max(1, (int) Math.round(image.getHeight() * scale))));
            var scaled = new ByteArrayOutputStream();
            ImageIO.write(image, "png", scaled);
            content = scaled.toByteArray();
        }
        String size = "width=\"" + image.getWidth() + "\" height=\"" + image.getHeight() + "\"";
        return normalize(("<svg xmlns=\"" + SVG_NAMESPACE + "\" " + size + "><image " + size
                + " href=\"data:image/png;base64," + Base64.getEncoder().encodeToString(content) + "\"/></svg>")
                .getBytes(StandardCharsets.UTF_8));
    }

    private static @NotNull BufferedImage readPng(byte @NotNull [] png) throws IOException {
        var readers = ImageIO.getImageReadersByFormatName("png");
        if (!readers.hasNext()) {
            throw notAnImage(null);
        }
        var reader = readers.next();
        try (var input = ImageIO.createImageInputStream(new ByteArrayInputStream(png))) {
            reader.setInput(input);
            // Before the pixels are read: a small file can have a huge image
            if (reader.getWidth(0) > MAX_PIXELS_PER_SIDE || reader.getHeight(0) > MAX_PIXELS_PER_SIDE) {
                throw new ImageException(LanguageServerBundle.message("language.server.icon.failure.pixels",
                        String.valueOf(MAX_PIXELS_PER_SIDE)));
            }
            return reader.read(0);
        } catch (ImageException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            // The reader throws unchecked exceptions for some broken images
            throw notAnImage(e);
        } finally {
            reader.dispose();
        }
    }

    /**
     * Returns the given SVG image in the size of an icon, in UTF-8, without its document type.
     */
    private static @NotNull String normalize(byte @NotNull [] svg) throws IOException {
        try {
            Document document = parse(svg);
            Element root = document.getDocumentElement();
            if (!"svg".equals(root.getLocalName())) {
                throw notAnImage(null);
            }
            if (root.getAttribute("viewBox").isBlank()) {
                // The coordinates of the image, which its size gives without a view box
                String width = lengthOf(root, "width");
                String height = lengthOf(root, "height");
                if (width != null && height != null) {
                    root.setAttribute("viewBox", "0 0 " + width + " " + height);
                }
            }
            root.setAttribute("width", String.valueOf(ICON_SIZE));
            root.setAttribute("height", String.valueOf(ICON_SIZE));
            var transformer = TransformerFactory.newDefaultInstance().newTransformer();
            transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes");
            var text = new StringWriter();
            transformer.transform(new DOMSource(root), new StreamResult(text));
            if (text.getBuffer().length() > MAX_ICON_LENGTH) {
                // Also once the entities of a document type are expanded
                throw tooLarge();
            }
            return text.toString();
        } catch (ParserConfigurationException | SAXException | TransformerException e) {
            throw notAnImage(e);
        }
    }

    private static @NotNull Document parse(byte @NotNull [] svg)
            throws ParserConfigurationException, SAXException, IOException {
        var factory = DocumentBuilderFactory.newDefaultInstance();
        factory.setNamespaceAware(true);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        // Many images have a document type, which isn't loaded, nor is anything else which the file refers to
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        var builder = factory.newDocumentBuilder();
        // Its errors are thrown, rather than printed too
        builder.setErrorHandler(new DefaultHandler());
        return builder.parse(new InputSource(new ByteArrayInputStream(svg)));
    }

    private static @Nullable String lengthOf(@NotNull Element root, @NotNull String attribute) {
        Matcher length = LENGTH.matcher(root.getAttribute(attribute));
        return length.matches() ? length.group(1) : null;
    }

    private static @NotNull ImageException tooLarge() {
        return new ImageException(LanguageServerBundle.message("language.server.icon.failure.tooLarge"));
    }

    private static @NotNull ImageException notAnImage(@Nullable Exception cause) {
        var failure = new ImageException(LanguageServerBundle.message("language.server.icon.failure.notAnImage"));
        if (cause != null) {
            failure.initCause(cause);
        }
        return failure;
    }

    /**
     * Tells the user why an image can't be an icon.
     */
    private static final class ImageException extends IOException {

        private ImageException(@NotNull String message) {
            super(message);
        }
    }
}
