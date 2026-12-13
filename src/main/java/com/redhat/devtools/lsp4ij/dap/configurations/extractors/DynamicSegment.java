/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.configurations.extractors;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dynamic segment identified with ${...}.
 */
public class DynamicSegment extends Segment {

    public enum DynamicSegmentType {
        ADDRESS, PORT;
    }

    // Compiled once: the segments of ${address} and ${port} are shared by all the extractors, which the threads that
    // read the output of debug adapters use at the same time
    private final Pattern pattern;

    private String regexp;

    private DynamicSegmentType type;

    public DynamicSegment(String value, String regexp, DynamicSegmentType type) {
        super(value);
        this.regexp = regexp;
        this.type = type;
        this.pattern = Pattern.compile(regexp);
    }

    /**
     * Returns the text which the segment matches at the start of the given input, where the pattern puts it, and not
     * further on, as a port in another part of the line, or null if the input doesn't start with it.
     */
    @Override
    protected String matches(String input) {
        Matcher matcher = pattern.matcher(input);
        if (matcher.lookingAt()) {
            return matcher.group();
        }
        return null;
    }

    /**
     * Returns the value of the given text which the segment matched.
     *
     * @param matched the text which the segment matched.
     * @return the value, the matched text itself by default.
     */
    protected String toValue(String matched) {
        return matched;
    }

    public DynamicSegmentType getType() {
        return type;
    }


    @Override
    protected boolean isDynamic() {
        return true;
    }

    @Override
    public String toString() {
        return "dynamic(\"" + getValue() + "\",\"" + regexp + "\")";
    }

}
