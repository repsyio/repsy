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
package io.repsy.protocols.golang.shared.proxy;

import io.repsy.protocols.golang.shared.utils.GoVersionUtils;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * A path of the GOPROXY protocol that may be asked for upstream (RPS-2994).
 *
 * @param modulePath The module path as it is written in a {@code go.mod}
 * @param path The path below the URL of an upstream, with every upper case letter escaped
 * @param changing Whether the answer may change: the version list, the latest version, and what a
 *     query such as a branch name stands for
 */
public record GoProxyPath(String modulePath, String path, boolean changing) {

  private static final String LATEST = "/@latest";
  private static final String VERSIONS = "/@v/";
  private static final String LIST = "list";
  private static final String INFO = ".info";
  private static final String ZIP = ".zip";
  private static final String INCOMPATIBLE = "+incompatible";

  /** No element starts with a dot, so none leaves the directory it is cached in. */
  private static final Pattern MODULE_PATH =
      Pattern.compile("[\\w~-][\\w.~-]*+(?:/[\\w~-][\\w.~-]*+)*+");

  private static final Pattern VERSION_FILE =
      Pattern.compile("([\\w~-][\\w.~+-]*)(\\.info|\\.mod|\\.zip)");

  /** Empty for every other path, such as that of the checksum database. */
  public static Optional<GoProxyPath> parse(final String path) {

    if (path.endsWith(LATEST) && path.length() > LATEST.length()) {
      return of(path.substring(1, path.length() - LATEST.length()), LATEST, true);
    }

    final var modulePath = GoVersionUtils.extractModulePath(path);

    if (modulePath == null) {
      return Optional.empty();
    }

    final var file = path.substring(modulePath.length() + 1 + VERSIONS.length());

    return LIST.equals(file) ? of(modulePath, VERSIONS + LIST, true) : ofVersion(modulePath, file);
  }

  /** A query has only an {@code .info}; it names the version the other two are asked for with. */
  private static Optional<GoProxyPath> ofVersion(final String modulePath, final String file) {

    final var matcher = VERSION_FILE.matcher(GoVersionUtils.decodeModulePath(file));

    if (!matcher.matches()) {
      return Optional.empty();
    }

    final var version = matcher.group(1);
    final var extension = matcher.group(2);
    final var canonical = isCanonical(version);

    return canonical || INFO.equals(extension)
        ? of(
            modulePath, VERSIONS + GoVersionUtils.escapeModulePath(version) + extension, !canonical)
        : Optional.empty();
  }

  private static Optional<GoProxyPath> of(
      final String escapedModulePath, final String suffix, final boolean changing) {

    final var modulePath = GoVersionUtils.decodeModulePath(escapedModulePath);

    return MODULE_PATH.matcher(modulePath).matches()
        ? Optional.of(
            new GoProxyPath(
                modulePath, "/" + GoVersionUtils.escapeModulePath(modulePath) + suffix, changing))
        : Optional.empty();
  }

  /** Go drops every build metadata but {@code +incompatible}, so such a version is a query. */
  private static boolean isCanonical(final String version) {

    final var plain =
        version.endsWith(INCOMPATIBLE)
            ? version.substring(0, version.length() - INCOMPATIBLE.length())
            : version;

    return plain.indexOf('+') < 0 && GoVersionUtils.isValidSemver(plain);
  }

  public boolean isZip() {
    return this.path.endsWith(ZIP);
  }

  /** The {@code .info} of the version whose zip this is. */
  public GoProxyPath infoOfZip() {

    final var base = this.path.substring(0, this.path.length() - ZIP.length());

    return new GoProxyPath(this.modulePath, base + INFO, false);
  }
}
