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
package io.repsy.os.server.protocols.ruby.protocol.facades;

import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.libs.protocol.router.ProtocolContext;
import io.repsy.os.server.protocols.ruby.shared.proxy.services.RubyProxyService;
import io.repsy.os.server.protocols.ruby.shared.proxy.services.RubyVersionsProxyService;
import io.repsy.os.server.protocols.ruby.shared.ruby_gem.services.RubyGemService;
import io.repsy.os.server.protocols.ruby.shared.storage.services.RubyStorageService;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.protocols.ruby.protocol.facades.AbstractRubyProtocolFacade;
import io.repsy.protocols.ruby.shared.proxy.RubyGemNameUtils;
import io.repsy.protocols.ruby.shared.proxy.RubyUpstreamInfo;
import io.repsy.protocols.ruby.shared.proxy.RubyVersionsIndex;
import io.repsy.protocols.ruby.shared.proxy.RubyVersionsMerger;
import io.repsy.protocols.shared.utils.ProtocolContextUtils;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.SneakyThrows;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

/**
 * A gem the repository holds is its own, with every version and platform, also when all of them are
 * yanked: an upstream gem of the same name is neither mixed with it nor served in its place.
 */
@Component
public class RubyProtocolFacade extends AbstractRubyProtocolFacade<UUID> {

  private static final String GEM_EXTENSION = ".gem";

  private final RubyGemService gemService;
  private final RubyProxyService rubyProxyService;
  private final RubyVersionsProxyService rubyVersionsProxyService;

  public RubyProtocolFacade(
      final RubyGemService gemService,
      final RubyStorageService storageService,
      final RubyProxyService rubyProxyService,
      final RubyVersionsProxyService rubyVersionsProxyService) {

    super(gemService, storageService);
    this.gemService = gemService;
    this.rubyProxyService = rubyProxyService;
    this.rubyVersionsProxyService = rubyVersionsProxyService;
  }

  @Override
  public Optional<RubyVersionsIndex> findProxyVersionsIndex(final ProtocolContext context)
      throws IOException {

    final var repoInfo = repoOf(context);

    return repoInfo.isProxyEnabled()
        ? this.rubyVersionsProxyService.findVersions(
            repoInfo,
            RubyVersionsMerger.of(
                this.gemService.getGemNames(repoInfo), this.getVersionsIndex(context)))
        : Optional.empty();
  }

  @Override
  public boolean requiresCompactIndex(final ProtocolContext context) {
    return repoOf(context).isProxyEnabled();
  }

  @Override
  @SneakyThrows
  public String getGemInfo(final ProtocolContext context, final String gemName) {

    try {
      return super.getGemInfo(context, gemName);
    } catch (final ItemNotFoundException e) {
      return this.findUpstreamInfo(context, gemName)
          .map(RubyUpstreamInfo::content)
          .orElseThrow(() -> e);
    }
  }

  @Override
  @SneakyThrows
  public boolean gemExists(final ProtocolContext context, final String gemName) {
    return super.gemExists(context, gemName) || this.findUpstreamInfo(context, gemName).isPresent();
  }

  private Optional<RubyUpstreamInfo> findUpstreamInfo(
      final ProtocolContext context, final String gemName) throws IOException {

    final var repoInfo = repoOf(context);

    return repoInfo.isProxyEnabled()
        ? this.rubyProxyService.findInfo(repoInfo, gemName)
        : Optional.empty();
  }

  @Override
  @SneakyThrows
  public Resource downloadGem(final ProtocolContext context, final String filename) {

    try {
      return super.downloadGem(context, filename);
    } catch (final ItemNotFoundException e) {
      return this.rubyProxyService
          .findGem(repoOf(context), this.upstreamNamesOf(context, filename), filename)
          .orElseThrow(() -> e);
    }
  }

  @Override
  @SneakyThrows
  public boolean gemFileExists(final ProtocolContext context, final String filename) {
    return super.gemFileExists(context, filename)
        || this.rubyProxyService.hasGem(
            repoOf(context), this.upstreamNamesOf(context, filename), filename);
  }

  @Override
  @SneakyThrows
  public byte[] getGemspec(final ProtocolContext context, final String gemspecName) {

    try {
      return super.getGemspec(context, gemspecName);
    } catch (final ItemNotFoundException e) {
      return this.rubyProxyService
          .findGemspec(
              repoOf(context),
              this.upstreamNamesOf(context, gemspecName + GEM_EXTENSION),
              gemspecName)
          .orElseThrow(() -> e);
    }
  }

  @Override
  @SneakyThrows
  public boolean gemspecExists(final ProtocolContext context, final String gemspecName) {
    return super.gemspecExists(context, gemspecName)
        || this.rubyProxyService
            .findIndexedGem(
                repoOf(context),
                this.upstreamNamesOf(context, gemspecName + GEM_EXTENSION),
                gemspecName)
            .isPresent();
  }

  /**
   * The names a file may have upstream, the longest first. The first one the repository holds ends
   * the list: the file could be a version of that gem, and a shorter name must not stand in for it.
   */
  private List<String> upstreamNamesOf(final ProtocolContext context, final String filename) {

    final var repoInfo = repoOf(context);

    return repoInfo.isProxyEnabled()
        ? RubyGemNameUtils.candidatesOf(filename).stream()
            .takeWhile(name -> !this.gemService.gemNameExists(repoInfo, name))
            .toList()
        : List.of();
  }

  private static RepoInfo repoOf(final ProtocolContext context) {
    return (RepoInfo) ProtocolContextUtils.<UUID>getRepoInfo(context);
  }
}
