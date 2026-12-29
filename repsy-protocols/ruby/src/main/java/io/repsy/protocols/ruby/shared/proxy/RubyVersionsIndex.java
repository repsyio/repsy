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
package io.repsy.protocols.ruby.shared.proxy;

import org.jspecify.annotations.Nullable;
import org.springframework.core.io.Resource;

/**
 * The compact index file {@code /versions} of a proxy repository: its own gems and those of its
 * upstreams.
 *
 * @param content The file
 * @param digests Those of the file; {@code null} while it is passed on as it arrives, when only its
 *     end tells what it is
 */
public record RubyVersionsIndex(Resource content, @Nullable Digests digests) {

  /**
   * The digests Bundler checks its copy with, before and after it asked for the end of the file
   * only.
   *
   * @param md5 In hex; Bundler before 2.5 expects it as the {@code ETag}
   * @param sha256 In base64, for {@code Repr-Digest}
   */
  public record Digests(String md5, String sha256) {}
}
