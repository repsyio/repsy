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

import io.repsy.os.shared.token.utils.TokenHash;
import java.security.SecureRandom;
import java.util.Base64;
import lombok.experimental.UtilityClass;

/** The one-time secrets of an SSO sign-in (RPS-2931): 256 random bits, stored as SHA-256 only. */
@UtilityClass
public class SsoTokenUtils {

  private static final SecureRandom RANDOM = new SecureRandom();
  private static final int BYTES = 32;

  public static String generate(final String prefix) {
    final var bytes = new byte[BYTES];
    RANDOM.nextBytes(bytes);
    return prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  public static String hash(final String secret) {
    return TokenHash.hash(secret);
  }
}
