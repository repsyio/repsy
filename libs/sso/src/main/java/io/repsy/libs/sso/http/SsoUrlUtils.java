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
package io.repsy.libs.sso.http;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Which IdP URLs the protocol code calls or sends a browser to: https, or plain http to a host the
 * product allow-lists (its test harness).
 */
public final class SsoUrlUtils {

  private static final String HTTPS = "https";
  private static final String HTTP = "http";

  private SsoUrlUtils() {}

  /** Whether {@code uri} is an https URL with a host, or http to one of {@code httpHosts}. */
  public static boolean isIdpUrl(final @Nullable URI uri, final Set<String> httpHosts) {
    if (uri == null || uri.getHost() == null || uri.getScheme() == null) {
      return false;
    }

    final var scheme = uri.getScheme().toLowerCase(Locale.ROOT);

    return HTTPS.equals(scheme)
        || (HTTP.equals(scheme) && httpHosts.contains(uri.getHost().toLowerCase(Locale.ROOT)));
  }

  /** {@link #isIdpUrl(URI, Set)} of a text; false when it is no URI. */
  public static boolean isIdpUrl(final String text, final Set<String> httpHosts) {
    try {
      return isIdpUrl(new URI(text.trim()), httpHosts);
    } catch (final URISyntaxException _) {
      return false;
    }
  }

  /** The allow-listed hosts, lower case, for {@link #isIdpUrl}. */
  public static Set<String> normalize(final Iterable<String> hosts) {
    final var normalized = new HashSet<String>();
    hosts.forEach(host -> normalized.add(host.toLowerCase(Locale.ROOT)));
    return Set.copyOf(normalized);
  }
}
