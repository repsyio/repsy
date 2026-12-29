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
package io.repsy.protocols.nuget.shared.proxy;

import io.repsy.protocols.nuget.shared.utils.NuGetVersionUtils;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.experimental.UtilityClass;

/** The spelling of ids and versions in the addresses of a NuGet feed; others are not asked for. */
@UtilityClass
public class NuGetUpstreamNames {

  private static final int MAX_ID_LENGTH = 100;
  private static final int MAX_VERSION_LENGTH = 128;

  /** Words with one dot or hyphen between them. */
  private static final Pattern ID = Pattern.compile("(?![.-])(?!.*[.-]{2})[\\w.-]+(?<![.-])");

  private static final Pattern NUMBERS = Pattern.compile("\\d+(?:\\.\\d+){0,3}");
  private static final Pattern LABEL = Pattern.compile("[0-9A-Za-z.-]+");

  /** The id in lower case; empty when it is not one. */
  public static Optional<String> normalizeId(final String packageId) {

    return packageId.length() <= MAX_ID_LENGTH && ID.matcher(packageId).matches()
        ? Optional.of(packageId.toLowerCase(Locale.ROOT))
        : Optional.empty();
  }

  /** The normalized version in lower case, without build metadata; empty when it is not one. */
  public static Optional<String> normalizeVersion(final String version) {

    return version.length() <= MAX_VERSION_LENGTH && isVersion(version)
        ? Optional.of(NuGetVersionUtils.normalizeNuGetVersion(version))
        : Optional.empty();
  }

  private static boolean isVersion(final String version) {

    final var build = version.indexOf('+');
    final var release = build < 0 ? version : version.substring(0, build);
    final var label = release.indexOf('-');
    final var numbers = label < 0 ? release : release.substring(0, label);

    return NUMBERS.matcher(numbers).matches() && isLabel(release, label) && isLabel(version, build);
  }

  /** Whether what follows the separator is a label; {@code true} without a separator. */
  private static boolean isLabel(final String version, final int separator) {
    return separator < 0 || LABEL.matcher(version.substring(separator + 1)).matches();
  }
}
