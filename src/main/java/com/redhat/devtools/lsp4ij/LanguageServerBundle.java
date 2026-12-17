/*******************************************************************************
 * Copyright (c) 2023 Red Hat Inc. and others.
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
package com.redhat.devtools.lsp4ij;

import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.PropertyKey;

import java.util.function.Supplier;

/**
 * Language server messages bundle.
 */
public final class LanguageServerBundle {

  @NonNls public static final String BUNDLE = "messages.LanguageServerBundle";
  private static final UiTextBundle INSTANCE = new UiTextBundle(LanguageServerBundle.class, BUNDLE);

  private LanguageServerBundle() {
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
