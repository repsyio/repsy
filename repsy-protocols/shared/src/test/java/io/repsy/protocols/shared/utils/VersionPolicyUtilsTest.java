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
package io.repsy.protocols.shared.utils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.repsy.core.error_handling.exceptions.AccessNotAllowedException;
import io.repsy.protocols.shared.repo.dtos.BaseRepoInfo;
import io.repsy.protocols.shared.repo.dtos.VersionPolicy;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** RPS-2785: which version names a repo's version policy accepts on upload. */
@DisplayName("VersionPolicyUtils")
class VersionPolicyUtilsTest {

  private static BaseRepoInfo<UUID> repo(
      final VersionPolicy policy, final String pattern, final List<String> exemptTags) {
    return BaseRepoInfo.<UUID>builder()
        .id(UUID.randomUUID())
        .name("repo")
        .versionPolicy(policy)
        .versionPattern(pattern)
        .versionPolicyExemptTags(exemptTags)
        .build();
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(
      strings = {"1.0.0", "0.1.2", "10.20.30", "1.2.3-rc.1", "1.2.3-SNAPSHOT", "1.0.0+build.5"})
  @DisplayName("SEMVER accepts a semver.org 2.0.0 version")
  void semVerAccepts(final String version) {
    assertThat(VersionPolicyUtils.isAccepted(VersionPolicy.SEMVER, null, version)).isTrue();
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"1.0", "v1.2.3", "01.2.3", "1.2.3.4", "1.2.3-", "latest", " 1.2.3"})
  @DisplayName("SEMVER refuses anything else, a Maven 1.0 too")
  void semVerRefuses(final String version) {
    assertThat(VersionPolicyUtils.isAccepted(VersionPolicy.SEMVER, null, version)).isFalse();
  }

  @ParameterizedTest(name = "{0} {1}")
  @CsvSource({
    "YYYY.0M.0D, 2026.12.01, true",
    "YYYY.0M.0D, 2026.13.01, false",
    "YYYY.0M.0D, 2026.12.32, false",
    "YYYY.0M.0D, 2026.1.01, false",
    "YYYY.MM.DD, 2026.1.5, true",
    "YYYY.0M.MICRO, 2026.04.7, true",
    "YYYY.0M.MICRO, 2026.04.07, false",
    "YY.0M.MICRO, 26.04.0, true",
    "YYYY.0W, 2026.53, true",
    "YYYY.0W, 2026.54, false",
    "YYYY.0M.0D-MODIFIER, 2026.12.01-beta.1, true",
    "YYYY.0M.0D-MODIFIER, 2026.12.01, false",
  })
  @DisplayName("CALVER matches its calver.org format, with month, week and day in range")
  void calVer(final String format, final String version, final boolean accepted) {
    assertThat(VersionPolicyUtils.isAccepted(VersionPolicy.CALVER, format, version))
        .isEqualTo(accepted);
  }

  @Test
  @DisplayName("REGEX matches the whole version, never a part of it")
  void regexMatchesInFull() {
    final var pattern = "[0-9]+\\.[0-9]+(-SNAPSHOT)?";

    assertThat(VersionPolicyUtils.isAccepted(VersionPolicy.REGEX, pattern, "1.0")).isTrue();
    assertThat(VersionPolicyUtils.isAccepted(VersionPolicy.REGEX, pattern, "1.0-SNAPSHOT"))
        .isTrue();
    assertThat(VersionPolicyUtils.isAccepted(VersionPolicy.REGEX, pattern, "1.0.0")).isFalse();
    assertThat(VersionPolicyUtils.isAccepted(VersionPolicy.REGEX, pattern, "x1.0")).isFalse();
  }

  @Test
  @DisplayName("a pattern that backtracks without end in java.util.regex answers at once")
  void regexDoesNotRunAway() {
    final var version = "a".repeat(5000) + "!";

    assertThat(VersionPolicyUtils.isAccepted(VersionPolicy.REGEX, "(a+)+", version)).isFalse();
  }

  @Test
  @DisplayName("a repo info without a policy (built before the column existed) restricts nothing")
  void missingPolicyRestrictsNothing() {
    final var repo = repo(VersionPolicy.SEMVER, null, List.of());
    repo.setVersionPolicy(null);
    repo.setVersionPolicyExemptTags(null);

    assertThat(VersionPolicyUtils.isEnforced(repo)).isFalse();
    assertThatCode(() -> VersionPolicyUtils.checkUploadVersion(repo, "1.0"))
        .doesNotThrowAnyException();
    assertThatCode(() -> VersionPolicyUtils.checkDockerTag(repo, "nightly"))
        .doesNotThrowAnyException();
  }

  @Test
  @DisplayName("NONE accepts any version")
  void noneAcceptsAny() {
    assertThat(VersionPolicyUtils.isAccepted(VersionPolicy.NONE, null, "anything at all")).isTrue();
  }

  @Test
  @DisplayName("a CALVER or REGEX policy without a usable pattern accepts nothing")
  void brokenPatternAcceptsNothing() {
    assertThat(VersionPolicyUtils.isAccepted(VersionPolicy.REGEX, null, "1.0.0")).isFalse();
    assertThat(VersionPolicyUtils.isAccepted(VersionPolicy.REGEX, "(", "1.0.0")).isFalse();
    assertThat(VersionPolicyUtils.isAccepted(VersionPolicy.CALVER, "YYYY.x", "2026.x")).isFalse();
  }

  @ParameterizedTest(name = "{0} {1} -> {2}")
  @CsvSource(
      nullValues = "null",
      value = {
        "NONE, null, true",
        "NONE, '[0-9]+', false",
        "SEMVER, null, true",
        "SEMVER, '[0-9]+', false",
        "CALVER, YYYY.0M.MICRO, true",
        "CALVER, YYYY/0M, false",
        "CALVER, '.-', false",
        "CALVER, null, false",
        "REGEX, '[0-9]+(\\.[0-9]+)*', true",
        "REGEX, '(', false",
        "REGEX, '', false",
        "REGEX, null, false",
      })
  @DisplayName("a setting is valid only with the pattern its policy needs")
  void validSettings(final VersionPolicy policy, final String pattern, final boolean valid) {
    assertThat(VersionPolicyUtils.isValidSetting(policy, pattern)).isEqualTo(valid);
  }

  // RE2/J copies what a counted repetition repeats while it compiles, so nested counts multiply: a
  // short pattern can need more memory than the server has.
  @ParameterizedTest(name = "{0}")
  @ValueSource(
      strings = {
        "(a{100}){100}",
        "((a{1000}){1000}){1000}",
        "((a{10}){10}){11}",
        "(a{40,}){40}",
        "(a{1,40}){40}",
        "(a{100})(?i){100}",
        "(a{100})\\Q\\E{100}",
        "a{99999999999}",
      })
  @DisplayName("a REGEX whose repetition counts multiply past the limit is neither stored nor used")
  void repetitionOverTheLimitIsRefused(final String pattern) {
    assertThat(VersionPolicyUtils.isValidSetting(VersionPolicy.REGEX, pattern)).isFalse();
    assertThat(VersionPolicyUtils.isAccepted(VersionPolicy.REGEX, pattern, "a")).isFalse();
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(
      strings = {
        "a{1000}",
        "((a{10}){10}){10}",
        "v[0-9]{1,3}\\.0\\.0-[0-9]{14}-[0-9a-f]{12}",
        "[0-9]{4}\\.[0-9]{2}\\.[0-9]{2}(-rc\\.[0-9]{1,3})?",
      })
  @DisplayName("a REGEX whose repetition counts multiply up to the limit is a valid setting")
  void repetitionWithinTheLimitIsValid(final String pattern) {
    assertThat(VersionPolicyUtils.isValidSetting(VersionPolicy.REGEX, pattern)).isTrue();
  }

  @Test
  @DisplayName("the repetition limit does not apply to a CALVER format, whose counts never nest")
  void longCalVerFormatStaysValid() {
    assertThat(
            VersionPolicyUtils.isValidSetting(
                VersionPolicy.CALVER, "YYYY.YYYY.YYYY.YYYY.YYYY.YYYY"))
        .isTrue();
  }

  @Test
  @DisplayName("a pattern longer than the column is not a valid setting")
  void tooLongPatternIsInvalid() {
    final var pattern = "a".repeat(VersionPolicyUtils.MAX_PATTERN_LENGTH + 1);

    assertThat(VersionPolicyUtils.isValidSetting(VersionPolicy.REGEX, pattern)).isFalse();
  }

  @Test
  @DisplayName("an upload the policy refuses is refused with versionPolicyViolated")
  void uploadIsRefused() {
    final var repo = repo(VersionPolicy.SEMVER, null, List.of());

    assertThatThrownBy(() -> VersionPolicyUtils.checkUploadVersion(repo, "1.0"))
        .isInstanceOf(AccessNotAllowedException.class)
        .hasMessage("versionPolicyViolated");
    assertThatCode(() -> VersionPolicyUtils.checkUploadVersion(repo, "1.0.0"))
        .doesNotThrowAnyException();
  }

  @Test
  @DisplayName("a Docker push by digest or by an exempt tag is never checked")
  void dockerDigestAndExemptTagsPass() {
    final var repo = repo(VersionPolicy.SEMVER, null, List.of("latest", "stable"));
    final var digest = "sha256:" + "a".repeat(64);

    assertThatCode(() -> VersionPolicyUtils.checkDockerTag(repo, digest))
        .doesNotThrowAnyException();
    assertThatCode(() -> VersionPolicyUtils.checkDockerTag(repo, "latest"))
        .doesNotThrowAnyException();
    assertThatThrownBy(() -> VersionPolicyUtils.checkDockerTag(repo, "nightly"))
        .isInstanceOf(AccessNotAllowedException.class);
    assertThatCode(() -> VersionPolicyUtils.checkDockerTag(repo, "1.2.3"))
        .doesNotThrowAnyException();
  }
}
