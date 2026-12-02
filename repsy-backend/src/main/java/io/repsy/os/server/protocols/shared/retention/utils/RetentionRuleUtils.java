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
package io.repsy.os.server.protocols.shared.retention.utils;

import com.google.re2j.Pattern;
import io.repsy.os.server.protocols.shared.retention.dtos.RetentionCriteria;
import io.repsy.os.server.protocols.shared.retention.dtos.RetentionVersion;
import io.repsy.protocols.shared.repo.dtos.VersionPolicy;
import io.repsy.protocols.shared.utils.VersionPolicyUtils;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;

/**
 * The rules of a retention policy (RPS-2799), apart from any storage: which versions a policy
 * selects, and the prerelease conventions of the formats. Patterns run on RE2/J, which matches in
 * linear time, and are bounded like the version policy's (RPS-2789), so no pattern a user writes
 * can hang a run.
 */
public final class RetentionRuleUtils {

  /** A PEP 440 pre or development release: {@code 1.0a1}, {@code 2.0rc1}, {@code 1.0.dev3}. */
  private static final Pattern PEP_440_PRERELEASE =
      Pattern.compile("(?i).*[0-9](?:[._-]?(?:a|b|c|rc|alpha|beta|pre|preview|dev)[._-]?[0-9]*).*");

  private static final Comparator<RetentionVersion> NEWEST_FIRST =
      Comparator.comparing(RetentionVersion::createdAt)
          .thenComparing(RetentionVersion::version)
          .reversed();

  private static final Comparator<RetentionVersion> OLDEST_FIRST =
      Comparator.comparing(RetentionVersion::createdAt)
          .thenComparing(RetentionVersion::packageName)
          .thenComparing(RetentionVersion::version);

  private RetentionRuleUtils() {}

  /** Whether the pattern is blank or an RE2 pattern a policy may hold. */
  public static boolean isValidRegex(final @Nullable String regex) {

    return StringUtils.isBlank(regex)
        || VersionPolicyUtils.isValidSetting(VersionPolicy.REGEX, regex);
  }

  /**
   * The versions the rules delete now, oldest first, at most {@code limit}. Within a group the
   * {@code keepLastN} newest versions the policy considers are kept, so a group never loses every
   * version.
   */
  public static List<RetentionVersion> select(
      final RetentionCriteria criteria,
      final List<RetentionVersion> versions,
      final Instant now,
      final int limit) {

    final var packagePattern = compile(StringUtils.defaultIfBlank(criteria.packageRegex(), ".*"));
    final var keepPattern =
        StringUtils.isBlank(criteria.keepVersionRegex())
            ? null
            : compile(criteria.keepVersionRegex());
    final var threshold = now.minus(Duration.ofDays(criteria.keepDays()));

    final var groups =
        versions.stream()
            .filter(v -> packagePattern.matcher(v.packageName()).matches())
            .filter(v -> !criteria.prereleaseOnly() || v.prerelease())
            .collect(
                Collectors.groupingBy(
                    RetentionVersion::groupKey, LinkedHashMap::new, Collectors.toList()));

    final var selected = new ArrayList<RetentionVersion>();

    for (final var group : groups.values()) {
      group.stream()
          .sorted(NEWEST_FIRST)
          .skip(Math.max(1, criteria.keepLastN()))
          .filter(v -> v.createdAt().isBefore(threshold))
          .filter(v -> !v.pinned())
          .filter(v -> keepPattern == null || !keepPattern.matcher(v.version()).matches())
          .forEach(selected::add);
    }

    return selected.stream().sorted(OLDEST_FIRST).limit(Math.max(0, limit)).toList();
  }

  /** A SemVer 2.0.0 prerelease: a hyphen before any build metadata ({@code 1.0.0-beta.1}). */
  public static boolean isSemVerPrerelease(final String version) {

    final var core = StringUtils.substringBefore(version, "+");

    return core.indexOf('-') > 0;
  }

  /** A PEP 440 pre or development release (PyPI). */
  public static boolean isPep440Prerelease(final String version) {

    return PEP_440_PRERELEASE.matcher(version.toLowerCase(Locale.ROOT)).matches();
  }

  /** A RubyGems prerelease: any letter in the version ({@code 1.0.0.pre}, {@code 2.0.0.rc1}). */
  public static boolean isRubyGemsPrerelease(final String version) {

    return version.chars().anyMatch(Character::isLetter);
  }

  private static Pattern compile(final String regex) {

    return Pattern.compile(regex);
  }
}
