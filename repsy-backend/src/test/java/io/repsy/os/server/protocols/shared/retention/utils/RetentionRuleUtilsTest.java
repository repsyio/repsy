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

import static org.assertj.core.api.Assertions.assertThat;

import io.repsy.os.server.protocols.shared.retention.dtos.RetentionCriteria;
import io.repsy.os.server.protocols.shared.retention.dtos.RetentionVersion;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("RetentionRuleUtils")
class RetentionRuleUtilsTest {

  private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");
  private static final int NO_LIMIT = 1000;

  private static RetentionVersion version(
      final String packageName, final String version, final int ageDays) {

    return RetentionVersion.of(
        packageName, version, NOW.minus(Duration.ofDays(ageDays)), false, false, 1L);
  }

  private static RetentionCriteria keep(final int keepLastN, final int keepDays) {

    return new RetentionCriteria(".*", null, keepLastN, keepDays, false);
  }

  private static List<String> names(final List<RetentionVersion> versions) {

    return versions.stream().map(v -> v.packageName() + "@" + v.version()).toList();
  }

  @Nested
  @DisplayName("select")
  class Select {

    @Test
    @DisplayName("keeps the newest N versions of each package and deletes the older ones")
    void keepsTheNewestVersionsOfEachPackage() {

      final var versions =
          List.of(
              version("a", "1", 40),
              version("a", "2", 30),
              version("a", "3", 20),
              version("b", "1", 50),
              version("b", "2", 10));

      final var selected = RetentionRuleUtils.select(keep(1, 0), versions, NOW, NO_LIMIT);

      assertThat(names(selected)).containsExactly("b@1", "a@1", "a@2");
    }

    @Test
    @DisplayName("deletes only versions older than keepDays")
    void deletesOnlyVersionsOlderThanKeepDays() {

      final var versions =
          List.of(version("a", "1", 40), version("a", "2", 20), version("a", "3", 1));

      final var selected = RetentionRuleUtils.select(keep(1, 30), versions, NOW, NO_LIMIT);

      assertThat(names(selected)).containsExactly("a@1");
    }

    @Test
    @DisplayName("never deletes the last version of a package, even with keepLastN 0")
    void neverDeletesTheLastVersion() {

      final var versions = List.of(version("a", "1", 400));

      final var selected = RetentionRuleUtils.select(keep(0, 0), versions, NOW, NO_LIMIT);

      assertThat(selected).isEmpty();
    }

    @Test
    @DisplayName("keeps the versions whose whole name matches keepVersionRegex")
    void keepsVersionsMatchingTheKeepRegex() {

      final var versions =
          List.of(
              version("a", "1.0.0", 40), version("a", "1.0.0-lts", 39), version("a", "2.0.0", 1));
      final var criteria = new RetentionCriteria(".*", ".*-lts", 1, 0, false);

      final var selected = RetentionRuleUtils.select(criteria, versions, NOW, NO_LIMIT);

      assertThat(names(selected)).containsExactly("a@1.0.0");
    }

    @Test
    @DisplayName("applies only to the packages whose whole name matches packageRegex")
    void appliesOnlyToMatchingPackages() {

      final var versions =
          List.of(
              version("app", "1", 40),
              version("app", "2", 1),
              version("app-tools", "1", 40),
              version("app-tools", "2", 1));
      final var criteria = new RetentionCriteria("app", null, 1, 0, false);

      final var selected = RetentionRuleUtils.select(criteria, versions, NOW, NO_LIMIT);

      assertThat(names(selected)).containsExactly("app@1");
    }

    @Test
    @DisplayName("with prereleaseOnly deletes only prereleases and keeps the newest of them")
    void prereleaseOnlyDeletesOnlyPrereleases() {

      final var versions =
          List.of(
              new RetentionVersion(
                  "a", "a", "1.0.0", NOW.minus(Duration.ofDays(50)), false, false, null),
              new RetentionVersion(
                  "a", "a", "2.0.0-rc.1", NOW.minus(Duration.ofDays(40)), true, false, null),
              new RetentionVersion(
                  "a", "a", "2.0.0-rc.2", NOW.minus(Duration.ofDays(30)), true, false, null),
              new RetentionVersion(
                  "a", "a", "2.0.0", NOW.minus(Duration.ofDays(20)), false, false, null));
      final var criteria = new RetentionCriteria(".*", null, 1, 0, true);

      final var selected = RetentionRuleUtils.select(criteria, versions, NOW, NO_LIMIT);

      assertThat(names(selected)).containsExactly("a@2.0.0-rc.1");
    }

    @Test
    @DisplayName("never deletes a pinned version")
    void neverDeletesAPinnedVersion() {

      final var versions =
          List.of(
              new RetentionVersion(
                  "a", "a", "1", NOW.minus(Duration.ofDays(40)), false, true, null),
              version("a", "2", 30),
              version("a", "3", 1));

      final var selected = RetentionRuleUtils.select(keep(1, 0), versions, NOW, NO_LIMIT);

      assertThat(names(selected)).containsExactly("a@2");
    }

    @Test
    @DisplayName("keeps the newest N of each group, not of each package")
    void keepsTheNewestOfEachGroup() {

      final var versions =
          List.of(
              new RetentionVersion(
                  "g:a",
                  "g:a:1.0-SNAPSHOT",
                  "1.0-20261101.000000-1",
                  NOW.minus(Duration.ofDays(30)),
                  true,
                  false,
                  null),
              new RetentionVersion(
                  "g:a",
                  "g:a:1.0-SNAPSHOT",
                  "1.0-20261102.000000-2",
                  NOW.minus(Duration.ofDays(29)),
                  true,
                  false,
                  null),
              new RetentionVersion(
                  "g:a",
                  "g:a:2.0-SNAPSHOT",
                  "2.0-20261101.000000-1",
                  NOW.minus(Duration.ofDays(30)),
                  true,
                  false,
                  null));

      final var selected = RetentionRuleUtils.select(keep(1, 0), versions, NOW, NO_LIMIT);

      assertThat(names(selected)).containsExactly("g:a@1.0-20261101.000000-1");
    }

    @Test
    @DisplayName("returns at most the limit, oldest first")
    void returnsAtMostTheLimitOldestFirst() {

      final var versions =
          List.of(
              version("a", "1", 40),
              version("a", "2", 30),
              version("a", "3", 20),
              version("a", "4", 1));

      final var selected = RetentionRuleUtils.select(keep(1, 0), versions, NOW, 2);

      assertThat(names(selected)).containsExactly("a@1", "a@2");
    }
  }

  @Nested
  @DisplayName("isValidRegex")
  class IsValidRegex {

    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = {"", ".*", "app-.*", "1\\.[0-9]+\\..*"})
    @DisplayName("accepts a blank or well-formed RE2 pattern")
    void acceptsWellFormedPatterns(final String regex) {

      assertThat(RetentionRuleUtils.isValidRegex(regex)).isTrue();
    }

    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = {"(", "a{1000}{1000}", "(?<=a)b"})
    @DisplayName("refuses a malformed, unbounded or non-RE2 pattern")
    void refusesBadPatterns(final String regex) {

      assertThat(RetentionRuleUtils.isValidRegex(regex)).isFalse();
    }
  }

  @Nested
  @DisplayName("prerelease conventions")
  class Prereleases {

    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = {"1.0.0-beta.1", "2.0.0-rc.1+build.5", "0.0.0-20240101000000-abcdef"})
    @DisplayName("a SemVer version with a hyphen before the build metadata is a prerelease")
    void semVerPrereleases(final String version) {

      assertThat(RetentionRuleUtils.isSemVerPrerelease(version)).isTrue();
    }

    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = {"1.0.0", "1.0.0+build-5"})
    @DisplayName("a SemVer version without a prerelease part is a release")
    void semVerReleases(final String version) {

      assertThat(RetentionRuleUtils.isSemVerPrerelease(version)).isFalse();
    }

    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = {"1.0a1", "2.0rc1", "1.0.dev3", "1.0.0b2", "3.1.0.post1.dev2"})
    @DisplayName("a PEP 440 pre or development release is a prerelease")
    void pep440Prereleases(final String version) {

      assertThat(RetentionRuleUtils.isPep440Prerelease(version)).isTrue();
    }

    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = {"1.0", "2.0.1", "1.0.post1", "2!1.0"})
    @DisplayName("a PEP 440 final or post release is a release")
    void pep440Releases(final String version) {

      assertThat(RetentionRuleUtils.isPep440Prerelease(version)).isFalse();
    }

    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = {"1.0.0.pre", "2.0.0.rc1", "1.0.a"})
    @DisplayName("a RubyGems version with a letter is a prerelease")
    void rubyGemsPrereleases(final String version) {

      assertThat(RetentionRuleUtils.isRubyGemsPrerelease(version)).isTrue();
    }
  }
}
