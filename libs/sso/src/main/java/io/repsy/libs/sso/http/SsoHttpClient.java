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
package io.repsy.libs.sso.http;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Map;

/**
 * How the protocol code reaches an IdP. The product gives it an implementation that dials only the
 * addresses it allows (public ones, checked on the address that is dialled), follows no redirect
 * and keeps no cookie: {@link ResolvingSsoHttpClient} with the product's own resolver.
 */
public interface SsoHttpClient {

  /**
   * The body of a {@code 200} answer to a GET, at most {@code maxBytes}.
   *
   * @throws IOException when the IdP cannot be reached, answers another status or a larger body
   */
  String get(URI uri, String accept, int maxBytes) throws IOException;

  /**
   * A POST of {@code body} with {@code headers}; the answer whatever its status, its body at most
   * {@code maxBytes}.
   *
   * @throws IOException when the IdP cannot be reached or answers a larger body
   */
  SsoHttpResponse post(URI uri, Map<String, List<String>> headers, String body, int maxBytes)
      throws IOException;
}
