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

import com.google.re2j.Pattern;
import com.google.re2j.PatternSyntaxException;
import io.repsy.core.error_handling.exceptions.AccessNotAllowedException;
import io.repsy.protocols.shared.constants.ProtocolErrorCodes;
import io.repsy.protocols.shared.repo.dtos.BaseRepoInfo;
import io.repsy.protocols.shared.repo.dtos.VersionPolicy;
import java.math.BigInteger;
import java.util.List;
import java.util.Optional;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;
import org.semver4j.Semver;

/**
 * The version policy of a repo (RPS-2785): which version names an upload of a new version may use.
 * Every format calls {@link #checkUploadVersion} where the version of a new upload is known, before
 * anything is stored; Docker calls {@link #checkDockerTag} for the tag of a manifest push. Changes
 * to existing versions, downloads and proxied content are never checked.
 *
 * <p>Patterns are run on RE2/J, which matches in linear time, so a pattern a user writes cannot
 * make a match run away (ReDoS).
 */
@UtilityClass
public final class VersionPolicyUtils {

  /** The longest pattern or CalVer format a repo may store ({@code version_pattern}). */
  public static final int MAX_PATTERN_LENGTH = 255;

  /**
   * What the repetition counts of a regular expression may multiply to: RE2/J's own limit of a
   * single count.
   */
  public static final int MAX_REPETITION_PRODUCT = 1000;

  /** {@code {n}}, {@code {n,}} or {@code {n,m}}: group 1 is n, group 2 is m when there is one. */
  private static final Pattern REPETITION = Pattern.compile("\\{([0-9]+)(?:,([0-9]*))?\\}");

  /** A number without leading zeros: the pattern of the MAJOR, MINOR and MICRO tokens. */
  private static final String NUMBER = "(?:0|[1-9][0-9]*)";

  /** The calver.org tokens, longest first so that {@code YYYY} is not read as {@code YY}. */
  private static final List<CalVerToken> CALVER_TOKENS =
      List.of(
          new CalVerToken("MODIFIER", "[0-9A-Za-z][0-9A-Za-z.-]*"),
          new CalVerToken("MAJOR", NUMBER),
          new CalVerToken("MINOR", NUMBER),
          new CalVerToken("MICRO", NUMBER),
          new CalVerToken("YYYY", "[0-9]{4}"),
          new CalVerToken("YY", "(?:0|[1-9][0-9]{0,2})"),
          new CalVerToken("0Y", "(?:0[0-9]|[1-9][0-9]{1,2})"),
          new CalVerToken("MM", "(?:1[0-2]|[1-9])"),
          new CalVerToken("0M", "(?:0[1-9]|1[0-2])"),
          new CalVerToken("WW", "(?:5[0-3]|[1-4][0-9]|[1-9])"),
          new CalVerToken("0W", "(?:0[1-9]|[1-4][0-9]|5[0-3])"),
          new CalVerToken("DD", "(?:3[01]|[12][0-9]|[1-9])"),
          new CalVerToken("0D", "(?:0[1-9]|[12][0-9]|3[01])"));

  /** The characters a CalVer format may put between its tokens. */
  private static final String CALVER_SEPARATORS = ".-_+";

  private record CalVerToken(String name, String pattern) {}

  /**
   * Whether the repo restricts version names at all. Callers that must look up whether a version is
   * new ask this first, so a repo without a policy pays for no query.
   *
   * @param repoInfo The repo
   * @return False for {@code NONE}
   */
  public static boolean isEnforced(final BaseRepoInfo<?> repoInfo) {

    return policyOf(repoInfo) != VersionPolicy.NONE;
  }

  /**
   * Refuses the version of a new upload that the repo's policy does not accept.
   *
   * @param repoInfo The repo the version is uploaded to
   * @param version The version name of the upload
   * @throws AccessNotAllowedException {@code versionPolicyViolated} when the policy refuses it
   */
  public static void checkUploadVersion(final BaseRepoInfo<?> repoInfo, final String version) {

    if (!isAccepted(policyOf(repoInfo), repoInfo.getVersionPattern(), version)) {
      throw new AccessNotAllowedException(ProtocolErrorCodes.VERSION_POLICY_VIOLATED);
    }
  }

  /**
   * Refuses a Docker manifest push by a tag that the repo's policy does not accept. A push by
   * digest has no tag and is never checked, and neither is a tag on the repo's exempt list ({@code
   * latest}, {@code stable}, ...).
   *
   * @param repoInfo The repo the manifest is pushed to
   * @param reference The tag or digest from the push path
   * @throws AccessNotAllowedException {@code versionPolicyViolated} when the policy refuses the tag
   */
  public static void checkDockerTag(final BaseRepoInfo<?> repoInfo, final String reference) {

    final var exemptTags = repoInfo.getVersionPolicyExemptTags();

    if (reference.indexOf(':') >= 0 || (exemptTags != null && exemptTags.contains(reference))) {
      return;
    }

    checkUploadVersion(repoInfo, reference);
  }

  /**
   * Whether {@code version} is accepted by the policy. A {@code CALVER} or {@code REGEX} policy
   * without a usable pattern accepts nothing, so a broken setting never lets everything through.
   *
   * @param policy The repo's policy
   * @param pattern The repo's CalVer format or regular expression, null for the other policies
   * @param version The version name to judge
   * @return True when the policy accepts the version
   */
  public static boolean isAccepted(
      final VersionPolicy policy, final @Nullable String pattern, final String version) {

    return switch (policy) {
      case NONE -> true;
      case SEMVER -> isSemVer(version);
      case CALVER, REGEX ->
          compile(policy, pattern)
              .map(compiled -> compiled.matcher(version).matches())
              .orElse(false);
    };
  }

  /**
   * Whether a policy and its pattern can be stored: {@code CALVER} and {@code REGEX} need a valid
   * pattern of at most {@link #MAX_PATTERN_LENGTH} characters, the other policies none. The
   * repetition counts of a {@code REGEX} may multiply to {@link #MAX_REPETITION_PRODUCT} at most.
   *
   * @param policy The policy to store
   * @param pattern Its pattern, possibly absent
   * @return True when the pair is valid
   */
  public static boolean isValidSetting(final VersionPolicy policy, final @Nullable String pattern) {

    return switch (policy) {
      case NONE, SEMVER -> pattern == null;
      case CALVER, REGEX -> compile(policy, pattern).isPresent();
    };
  }

  /**
   * The repo's policy, {@code NONE} when the repo info carries none: a repo info built before the
   * column existed (a product that has not yet ported the setting, or a test double) restricts
   * nothing.
   */
  @SuppressWarnings("ConstantValue")
  private static VersionPolicy policyOf(final BaseRepoInfo<?> repoInfo) {

    final @Nullable VersionPolicy policy = repoInfo.getVersionPolicy();

    return policy == null ? VersionPolicy.NONE : policy;
  }

  /** A strict semver.org 2.0.0 version: no {@code v} prefix, no missing or zero-padded part. */
  static boolean isSemVer(final String version) {

    // semver4j also reads "v1.2.3" and surrounding blanks; only the exact text of a version is one.
    final var parsed = Semver.parse(version);

    return parsed != null && parsed.getVersion().equals(version);
  }

  private static Optional<Pattern> compile(
      final VersionPolicy policy, final @Nullable String pattern) {

    if (pattern == null || !isSafeToCompile(policy, pattern)) {
      return Optional.empty();
    }

    try {
      return Optional.of(
          Pattern.compile(policy == VersionPolicy.CALVER ? calVerRegex(pattern) : pattern));
    } catch (final PatternSyntaxException | IllegalArgumentException _) {
      return Optional.empty();
    }
  }

  /** A CalVer format becomes a regex of our own making, in which no count repeats another. */
  private static boolean isSafeToCompile(final VersionPolicy policy, final String pattern) {

    return !pattern.isBlank()
        && pattern.length() <= MAX_PATTERN_LENGTH
        && (policy != VersionPolicy.REGEX || isWithinRepetitionLimit(pattern));
  }

  /**
   * Whether RE2/J can compile the regex in bounded memory. It copies what a counted repetition
   * repeats, so nested counts multiply and a short pattern could exhaust the heap. All counts of
   * the text are multiplied, nested or not: telling nesting apart needs a parser, and one that
   * disagreed with RE2/J's would be a way around the limit. An escaped brace is counted too, which
   * only errs on the strict side.
   */
  private static boolean isWithinRepetitionLimit(final String regex) {

    final var repetitions = REPETITION.matcher(regex);
    var product = BigInteger.ONE;

    while (repetitions.find()) {
      final var upper = repetitions.group(2);
      final var count = upper == null || upper.isEmpty() ? repetitions.group(1) : upper;

      product = product.multiply(new BigInteger(count).max(BigInteger.ONE));
    }

    return product.compareTo(BigInteger.valueOf(MAX_REPETITION_PRODUCT)) <= 0;
  }

  /**
   * The regular expression of a calver.org format such as {@code YYYY.0M.MICRO}: each token becomes
   * the pattern of its values, each separator a literal.
   *
   * @throws IllegalArgumentException When the format holds anything but tokens and separators, or
   *     no token
   */
  static String calVerRegex(final String format) {

    final var regex = new StringBuilder();
    var tokens = 0;
    var index = 0;

    while (index < format.length()) {
      final var token = tokenAt(format, index);

      if (token != null) {
        regex.append(token.pattern());
        index += token.name().length();
        tokens++;
      } else if (CALVER_SEPARATORS.indexOf(format.charAt(index)) >= 0) {
        regex.append('\\').append(format.charAt(index));
        index++;
      } else {
        throw new IllegalArgumentException("Not a CalVer format: " + format);
      }
    }

    if (tokens == 0) {
      throw new IllegalArgumentException("A CalVer format names no token: " + format);
    }

    return regex.toString();
  }

  private static @Nullable CalVerToken tokenAt(final String format, final int index) {

    for (final var token : CALVER_TOKENS) {
      if (format.startsWith(token.name(), index)) {
        return token;
      }
    }

    return null;
  }
}
