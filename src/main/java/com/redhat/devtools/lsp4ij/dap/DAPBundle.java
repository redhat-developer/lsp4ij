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
package com.redhat.devtools.lsp4ij.dap;

import com.redhat.devtools.lsp4ij.UiTextBundle;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.PropertyKey;

import java.util.function.Supplier;

/**
 * Debug Adapter Protocol (DAP) messages bundle.
 */
public final class DAPBundle {

  @NonNls public static final String BUNDLE = "messages.DAPBundle";
  private static final UiTextBundle INSTANCE = new UiTextBundle(DAPBundle.class, BUNDLE);

  private DAPBundle() {
  }

  @NotNull
  public static @Nls String message(@NotNull @PropertyKey(resourceBundle = BUNDLE) String key, Object @NotNull ... params) {
    return INSTANCE.message(key, params);
  }

  @ApiStatus.Internal
  @NotNull
  public static @Nls String messageHtml(@NotNull @PropertyKey(resourceBundle = BUNDLE) String key, Object @NotNull ... params) {
    return INSTANCE.messageHtml(key, params);
  }

  @ApiStatus.Internal
  @NotNull
  public static @Nls String messageHtmlBody(@NotNull @PropertyKey(resourceBundle = BUNDLE) String key, Object @NotNull ... params) {
    return INSTANCE.messageHtmlBody(key, params);
  }

  @ApiStatus.Internal
  @NotNull
  public static @Nls String messagePlain(@NotNull @PropertyKey(resourceBundle = BUNDLE) String key, Object @NotNull ... params) {
    return INSTANCE.messagePlain(key, params);
  }

  @NotNull
  public static Supplier<@Nls String> messagePointer(@NotNull @PropertyKey(resourceBundle = BUNDLE) String key, Object @NotNull ... params) {
    return INSTANCE.messagePointer(key, params);
  }

  @ApiStatus.Internal
  @NotNull
  public static Supplier<@Nls String> messageHtmlPointer(@NotNull @PropertyKey(resourceBundle = BUNDLE) String key, Object @NotNull ... params) {
    return INSTANCE.messageHtmlPointer(key, params);
  }

  @ApiStatus.Internal
  @NotNull
  public static Supplier<@Nls String> messageHtmlBodyPointer(@NotNull @PropertyKey(resourceBundle = BUNDLE) String key, Object @NotNull ... params) {
    return INSTANCE.messageHtmlBodyPointer(key, params);
  }

  @ApiStatus.Internal
  @NotNull
  public static Supplier<@Nls String> messagePlainPointer(@NotNull @PropertyKey(resourceBundle = BUNDLE) String key, Object @NotNull ... params) {
    return INSTANCE.messagePlainPointer(key, params);
  }

}
