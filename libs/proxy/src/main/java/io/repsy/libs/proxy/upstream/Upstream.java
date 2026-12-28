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
package io.repsy.libs.proxy.upstream;

import java.time.Duration;
import org.jspecify.annotations.Nullable;

/**
 * A registry a proxy repository reads from.
 *
 * @param url The base URL; a path is appended to it
 * @param sslValidationDisabled Whether every certificate chain is accepted
 * @param connectTimeout How long a connection may take
 * @param credentials What to sign in with, {@code null} for an anonymous upstream
 */
public record Upstream(
    String url,
    boolean sslValidationDisabled,
    Duration connectTimeout,
    @Nullable Credentials credentials) {

  /** Sent as HTTP Basic, to the host of the upstream only. */
  public record Credentials(String username, String password) {

    /** Without the password, so it never reaches a log. */
    @Override
    public String toString() {
      return "Credentials[username=" + this.username + "]";
    }
  }
}
