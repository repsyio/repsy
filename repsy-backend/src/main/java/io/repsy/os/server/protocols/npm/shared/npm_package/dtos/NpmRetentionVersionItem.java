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
package io.repsy.os.server.protocols.npm.shared.npm_package.dtos;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/** A version of an npm package, as the retention policy sees it (RPS-2800). */
public interface NpmRetentionVersionItem {

  /** The scope without its {@code @}, null for an unscoped package. */
  @Nullable String getScope();

  String getName();

  String getVersion();

  Instant getCreatedAt();

  /** Whether a dist-tag points to the version, {@code latest} included. */
  boolean getPinned();
}
