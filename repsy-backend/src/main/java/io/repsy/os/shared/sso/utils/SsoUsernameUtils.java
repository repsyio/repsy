/*
 * Copyright 2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.repsy.os.shared.sso.utils;

import java.util.Locale;
import java.util.regex.Pattern;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * The username of a user that SSO makes (RPS-2931, decision 4): the IdP's {@code
 * preferred_username}, else the local part of the address, in the OS username rules (3 to 25 of
 * {@code a-z 0-9 _ -}). It is made unique by a suffix: {@code name}, {@code name-2}, ...
 */
@UtilityClass
public class SsoUsernameUtils {

  /** The most suffixes tried before the sign-in gives up. */
  public static final int MAX_CANDIDATES = 99;

  private static final int MIN_LENGTH = 3;
  // 25, the longest username, less the longest suffix ("-99").
  private static final int MAX_BASE_LENGTH = 22;
  private static final Pattern NOT_ALLOWED = Pattern.compile("[^a-z0-9_-]+");
  private static final String FALLBACK = "user";

  /** The username the person would get without a suffix. */
  public static String base(final @Nullable String preferredUsername, final String email) {
    final var source =
        preferredUsername == null || preferredUsername.isBlank()
            ? email.substring(0, Math.max(0, email.indexOf('@')))
            : preferredUsername;
    var name = NOT_ALLOWED.matcher(source.strip().toLowerCase(Locale.ROOT)).replaceAll("-");
    name = strip(name.length() > MAX_BASE_LENGTH ? name.substring(0, MAX_BASE_LENGTH) : name);

    if (name.isEmpty()) {
      return FALLBACK;
    }

    return name.length() < MIN_LENGTH ? name + "-" + FALLBACK : name;
  }

  /** The {@code n}th username to try, counted from 1. */
  public static String candidate(final String base, final int n) {
    return n == 1 ? base : base + "-" + n;
  }

  private static String strip(final String name) {
    var start = 0;
    var end = name.length();

    while (start < end && name.charAt(start) == '-') {
      start++;
    }

    while (end > start && name.charAt(end - 1) == '-') {
      end--;
    }

    return name.substring(start, end);
  }
}
