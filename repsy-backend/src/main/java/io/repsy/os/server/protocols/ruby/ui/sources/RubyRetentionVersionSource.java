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
package io.repsy.os.server.protocols.ruby.ui.sources;

import io.repsy.libs.storage.core.dtos.BaseUsages;
import io.repsy.os.server.protocols.ruby.shared.ruby_gem.repositories.RubyGemVersionRepository;
import io.repsy.os.server.protocols.ruby.ui.facades.RubyApiFacade;
import io.repsy.os.server.protocols.shared.retention.dtos.RetentionVersion;
import io.repsy.os.server.protocols.shared.retention.sources.RetentionVersionSource;
import io.repsy.os.server.protocols.shared.retention.utils.RetentionRuleUtils;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

/**
 * The gem versions a retention policy may delete (RPS-2800). Each (version, platform) row is a
 * version of its own, and all of a gem's rows share the gem as their group. {@link
 * RetentionVersion} has no platform, so it is written into the version: {@code 1.0.0} for the
 * {@code ruby} platform, {@code 1.0.0-java} for any other. A RubyGems version holds no {@code -}
 * ({@code Gem::Version} turns one into {@code .pre.}), so the first {@code -} splits them again. A
 * yanked version is a version like any other. RubyGems records no size per version.
 */
@Component
@RequiredArgsConstructor
public class RubyRetentionVersionSource implements RetentionVersionSource {

  static final String DEFAULT_PLATFORM = "ruby";
  private static final String PLATFORM_SEPARATOR = "-";

  private final RubyGemVersionRepository versionRepository;
  private final RubyApiFacade rubyApiFacade;

  @Override
  public RepoType repoType() {

    return RepoType.RUBY;
  }

  @Override
  public List<RetentionVersion> findVersions(final RepoInfo repoInfo) {

    return this.versionRepository.findAllCompactByRepoId(repoInfo.getStorageKey()).stream()
        .map(
            v ->
                new RetentionVersion(
                    v.getGemName(),
                    // Each platform keeps its own newest builds: a java build of the newest
                    // version must not lose its place to the ruby build of the same version.
                    v.getGemName() + "@" + v.getPlatform(),
                    encode(v.getVersion(), v.getPlatform()),
                    v.getCreatedAt(),
                    RetentionRuleUtils.isRubyGemsPrerelease(v.getVersion()),
                    false,
                    null))
        .toList();
  }

  /** The panel's {@code DELETE .../versions/{version}?platform=}. */
  @Override
  public BaseUsages deleteVersion(final RepoInfo repoInfo, final RetentionVersion version) {

    final var encoded = version.version();
    final var gemVersion = StringUtils.substringBefore(encoded, PLATFORM_SEPARATOR);
    final var platform =
        StringUtils.defaultIfEmpty(
            StringUtils.substringAfter(encoded, PLATFORM_SEPARATOR), DEFAULT_PLATFORM);

    return this.rubyApiFacade.deleteGemVersion(
        repoInfo, version.packageName(), gemVersion, platform);
  }

  /** The version a policy sees: the gem version, and the platform unless it is {@code ruby}. */
  static String encode(final String version, final String platform) {

    return DEFAULT_PLATFORM.equals(platform) ? version : version + PLATFORM_SEPARATOR + platform;
  }
}
