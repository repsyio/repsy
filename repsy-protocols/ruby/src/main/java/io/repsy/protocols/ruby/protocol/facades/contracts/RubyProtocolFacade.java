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
package io.repsy.protocols.ruby.protocol.facades.contracts;

import io.repsy.libs.protocol.router.ProtocolContext;
import io.repsy.protocols.ruby.shared.proxy.RubyVersionsIndex;
import io.repsy.protocols.shared.utils.SpooledUpload;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import org.springframework.core.io.Resource;

public interface RubyProtocolFacade {

  String getNames(ProtocolContext context);

  String getVersionsIndex(ProtocolContext context);

  /**
   * The {@code /versions} file of a proxy repository, which lists the gems of its upstreams too:
   * Bundler never asks for the {@code /info} of a gem that is not in it (RPS-2998). Empty when
   * {@link #getVersionsIndex} has everything there is.
   */
  default Optional<RubyVersionsIndex> findProxyVersionsIndex(final ProtocolContext context)
      throws IOException {
    return Optional.empty();
  }

  /**
   * Whether only the compact index lists every gem of the repository, as in a proxy repository: the
   * gems of its upstreams are not in {@code specs.4.8.gz} (RPS-2998).
   */
  default boolean requiresCompactIndex(final ProtocolContext context) {
    return false;
  }

  String getGemInfo(ProtocolContext context, String gemName);

  Resource downloadGem(ProtocolContext context, String filename);

  /** Cheap existence check for {@code /info/<gemName>}, used by HEAD (RPS-1237). */
  boolean gemExists(ProtocolContext context, String gemName);

  /** Cheap existence check for {@code /gems/<filename>.gem}, used by HEAD (RPS-1237). */
  boolean gemFileExists(ProtocolContext context, String filename);

  /**
   * Cheap existence check for {@code /quick/Marshal.4.8/<gemspecName>.gemspec.rz}, used by HEAD
   * (RPS-1237). Mirrors {@link #getGemspec}'s own filtering: a yanked version does not count.
   *
   * @param gemspecName {@code <name>-<version>[-<platform>]}, the filename without {@code
   *     .gemspec.rz}
   */
  boolean gemspecExists(ProtocolContext context, String gemspecName);

  /**
   * The Marshal bytes of the gemspec {@code /quick/Marshal.4.8/<gemspecName>.gemspec.rz} serves,
   * for the stored non-yanked row whose {@code .gem} filename is {@code <gemspecName>.gem}.
   * Resolving against the stored rows, not by splitting the name, keeps a multi-segment platform
   * such as {@code x86_64-linux} and a gem name containing {@code -<digit>} apart (RPS-1553).
   *
   * @throws io.repsy.core.error_handling.exceptions.ItemNotFoundException when there is none
   */
  byte[] getGemspec(ProtocolContext context, String gemspecName);

  void publishGem(ProtocolContext context, SpooledUpload gem) throws IOException;

  void yankGem(ProtocolContext context, String gemName, String version, String platform);

  byte[] getSpecs(ProtocolContext context);

  byte[] getLatestSpecs(ProtocolContext context);

  byte[] getPrereleaseSpecs(ProtocolContext context);

  /**
   * The Marshal bytes of the legacy {@code GET /api/v1/dependencies?gems=name1,name2} (RPS-1554):
   * one hash per non-yanked version of each requested gem that exists in the repo, with its name,
   * number, platform and runtime dependencies. A requested name with no match in the repo is
   * omitted, not an error, matching the real RubyGems API.
   */
  byte[] getDependencies(ProtocolContext context, List<String> gemNames);
}
