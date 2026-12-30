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
package com.redhat.devtools.lsp4ij.launching;

import org.jetbrains.annotations.ApiStatus;

/**
 * Backward-compatible
 *
 * @deprecated use {@link com.redhat.devtools.lsp4ij.templates.ServerMappingSettings}.
 */
@Deprecated(since = "0.14.0", forRemoval = true)
@ApiStatus.ScheduledForRemoval(inVersion = "0.32.0")
public class ServerMappingSettings extends com.redhat.devtools.lsp4ij.templates.ServerMappingSettings {
}
