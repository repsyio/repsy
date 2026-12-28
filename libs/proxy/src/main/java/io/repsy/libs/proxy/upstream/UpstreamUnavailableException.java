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

import java.io.IOException;

/**
 * No upstream had the file and at least one could not be asked. It is not "not found": a client
 * such as Maven remembers a 404 and would not ask again once the upstream is back.
 */
public class UpstreamUnavailableException extends IOException {

  public UpstreamUnavailableException(final String message) {
    super(message);
  }

  public UpstreamUnavailableException(final String message, final Throwable cause) {
    super(message, cause);
  }
}
